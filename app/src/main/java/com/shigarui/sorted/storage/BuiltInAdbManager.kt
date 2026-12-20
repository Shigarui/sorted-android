package com.shigarui.sorted.storage

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.BuildConfig
import com.shigarui.sorted.Prefs
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.android.AdbMdns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.PrivateKey
import java.security.cert.Certificate

enum class BuiltInAdbStatus(val label: String) {
    NOT_PAIRED("Not Paired"),
    DISCONNECTED("Standby"),
    CONNECTING("Connecting…"),
    CONNECTED("Connected"),
}

/**
 * Self-contained Wireless ADB manager + UID 2000 [LocalShellServer] lifecycle controller.
 *
 * Eliminates the need for the external Shizuku app:
 * 1. Pairs once with Android Wireless Debugging (6-digit code) using a Keystore-encrypted RSA-2048 key.
 * 2. Self-grants `WRITE_SECURE_SETTINGS` via ADB shell during first connect.
 * 3. Spawns Sorted's own UID 2000 [LocalShellServer] on `127.0.0.1` with a 256-bit token.
 * 4. After a phone reboot, automatically toggles Wireless Debugging on Wi-Fi (when `WRITE_SECURE_SETTINGS`
 *    is granted and Auto-Reconnect is enabled) to respawn the daemon transparently.
 */
object BuiltInAdbManager {
    private const val TAG = "BuiltInAdb"
    private const val SETTING_ADB_WIFI = "adb_wifi_enabled"
    internal const val SHELL_ERR_FILE = "/data/local/tmp/sorted_shell.err"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()

    private var appCtx: Context? = null
    private var prefs: Prefs? = null
    private var adbManager: SortedAdbConnectionManager? = null

    @Volatile private var activeClient: LocalShellClient? = null
    @Volatile private var pairingMdns: AdbMdns? = null

    private val _status = MutableStateFlow(BuiltInAdbStatus.NOT_PAIRED)
    val status: StateFlow<BuiltInAdbStatus> = _status

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    private val _discoveredPairingPort = MutableStateFlow<Int?>(null)
    val discoveredPairingPort: StateFlow<Int?> = _discoveredPairingPort

    private val _writeSecureGranted = MutableStateFlow(false)
    val writeSecureGranted: StateFlow<Boolean> = _writeSecureGranted

    fun init(ctx: Context, prefs: Prefs) {
        this.appCtx = ctx.applicationContext
        this.prefs = prefs
        refreshPermissionFlags()
        _status.value = if (prefs.adbPaired) BuiltInAdbStatus.DISCONNECTED else BuiltInAdbStatus.NOT_PAIRED
        probeOrAutoConnectAsync()
    }

    fun isPaired(): Boolean = prefs?.adbPaired == true

    fun isConnectedFast(): Boolean = activeClient != null && _status.value == BuiltInAdbStatus.CONNECTED

    fun hasWriteSecureSettings(ctx: Context? = appCtx): Boolean {
        val c = ctx ?: return false
        return ContextCompat.checkSelfPermission(c, Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
    }

    fun refreshPermissionFlags() {
        _writeSecureGranted.value = hasWriteSecureSettings()
    }

    fun isWirelessDebuggingEnabled(ctx: Context? = appCtx): Boolean {
        val c = ctx ?: return false
        return runCatching { Settings.Global.getInt(c.contentResolver, SETTING_ADB_WIFI, 0) == 1 }.getOrDefault(false)
    }

    fun isWifiConnected(ctx: Context? = appCtx): Boolean {
        val c = ctx ?: return false
        return runCatching {
            val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }.getOrDefault(false)
    }

    fun openDeveloperOptions(ctx: Context): Boolean {
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { ctx.startActivity(devIntent); true }.getOrElse {
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        }
    }

    /** Starts live mDNS discovery for Android Wireless Debugging pairing port (`_adb-tls-pairing._tcp`). */
    fun startPairingDiscovery() {
        val ctx = appCtx ?: return
        stopPairingDiscovery()
        _discoveredPairingPort.value = null
        runCatching {
            val mdns = AdbMdns(ctx, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { _: InetAddress?, port: Int ->
                if (port in 1..65535) {
                    _discoveredPairingPort.value = port
                    AppLog.i(TAG, "Discovered Wireless Debugging pairing port: $port")
                }
            }
            pairingMdns = mdns
            mdns.start()
        }.onFailure {
            AppLog.w(TAG, "Pairing mDNS discovery failed: ${it.message}")
        }
    }

    fun stopPairingDiscovery() {
        runCatching { pairingMdns?.stop() }
        pairingMdns = null
    }

    /**
     * One-time Wireless Debugging pairing with the 6-digit code + port shown in Developer Options.
     * Immediately connects, self-grants `WRITE_SECURE_SETTINGS`, and spawns the UID 2000 daemon.
     */
    suspend fun pairAndStart(port: Int, pairingCode: String): Result<String> = withContext(Dispatchers.IO) {
        val p = prefs ?: return@withContext Result.failure(IOException("Not initialized"))
        val cleanCode = pairingCode.trim().filter { it.isDigit() }
        if (port !in 1..65535) return@withContext Result.failure(IOException("Enter a valid pairing port (1–65535)"))
        if (cleanCode.length != 6) return@withContext Result.failure(IOException("Enter the 6-digit pairing code"))

        _status.value = BuiltInAdbStatus.CONNECTING
        _lastError.value = null
        try {
            connectMutex.withLock {
            val mgr = getOrCreateAdbManager(p)
            val ok = mgr.pair("127.0.0.1", port, cleanCode)
            if (!ok) {
                val msg = "Pairing rejected — double-check the 6-digit code and port"
                _lastError.value = msg
                _status.value = if (p.adbPaired) BuiltInAdbStatus.DISCONNECTED else BuiltInAdbStatus.NOT_PAIRED
                return@withContext Result.failure(IOException(msg))
            }
            p.adbPaired = true
            AppLog.i(TAG, "Wireless Debugging paired successfully on port $port")
            }
            val started = connectAndStartDaemon(allowEnableWifiAdb = false)
            if (started.isSuccess) {
                val autoNote = if (hasWriteSecureSettings()) " Auto-reconnect armed." else ""
                Result.success("Paired and connected!$autoNote")
            } else {
                val err = started.exceptionOrNull()?.message ?: "Could not start helper"
                Result.success("Paired! Tap Connect while Wireless Debugging is on ($err)")
            }
        } catch (e: Exception) {
            val msg = friendlyError(e)
            AppLog.e(TAG, "Pairing failed: $msg", e)
            _lastError.value = msg
            _status.value = if (p.adbPaired) BuiltInAdbStatus.DISCONNECTED else BuiltInAdbStatus.NOT_PAIRED
            Result.failure(IOException(msg, e))
        }
    }

    /**
     * Checks whether the previously spawned UID 2000 [LocalShellServer] is already alive; if not,
     * attempts silent reconnect when paired + Wireless Debugging is on (or auto-enables it via
     * `WRITE_SECURE_SETTINGS` when on Wi-Fi).
     */
    fun probeOrAutoConnectAsync() {
        val p = prefs ?: return
        if (!p.adbPaired) {
            _status.value = BuiltInAdbStatus.NOT_PAIRED
            return
        }
        scope.launch {
            if (probeSavedDaemon() != null) return@launch
            if (!p.adbAutoReconnect) return@launch
            val canAuto = isWirelessDebuggingEnabled() || (hasWriteSecureSettings() && isWifiConnected())
            if (canAuto) {
                connectAndStartDaemon(allowEnableWifiAdb = true)
            }
        }
    }

    /** Fast local check (<500ms) for an already-running [LocalShellServer]. Works even with Wi-Fi and ADB off. */
    private fun probeSavedDaemon(): LocalShellClient? {
        val p = prefs ?: return null
        val savedPort = p.localShellPort
        val savedToken = p.localShellToken
        if (savedPort !in 1..65535 || savedToken.isBlank()) {
            activeClient = null
            return null
        }
        val existing = activeClient?.takeIf { it.port == savedPort } ?: LocalShellClient(savedPort, savedToken)
        return if (existing.ping(timeoutMs = 500)) {
            activeClient = existing
            _status.value = BuiltInAdbStatus.CONNECTED
            _lastError.value = null
            ShizukuBridge.notifyBackendChanged()
            existing
        } else {
            activeClient = null
            if (_status.value == BuiltInAdbStatus.CONNECTED) {
                _status.value = BuiltInAdbStatus.DISCONNECTED
                ShizukuBridge.notifyBackendChanged()
            }
            null
        }
    }

    /**
     * Returns a live [LocalShellClient], re-connecting via Wireless ADB and spawning [LocalShellServer]
     * if needed. Safe for concurrent callers.
     */
    suspend fun ensureClient(allowAutoConnect: Boolean = true): LocalShellClient? = withContext(Dispatchers.IO) {
        val p = prefs ?: return@withContext null
        if (!p.adbPaired) return@withContext null
        probeSavedDaemon()?.let { return@withContext it }
        if (!allowAutoConnect) return@withContext null
        connectAndStartDaemon(allowEnableWifiAdb = p.adbAutoReconnect).getOrNull()
    }

    /** Connects to local `adbd`, self-grants `WRITE_SECURE_SETTINGS`, and spawns [LocalShellServer]. */
    suspend fun connectAndStartDaemon(allowEnableWifiAdb: Boolean = true): Result<LocalShellClient> = withContext(Dispatchers.IO) {
        connectMutex.withLock {
            val ctx = appCtx ?: return@withLock Result.failure(IOException("Not initialized"))
            val p = prefs ?: return@withLock Result.failure(IOException("Not initialized"))
            if (!p.adbPaired) {
                _status.value = BuiltInAdbStatus.NOT_PAIRED
                return@withLock Result.failure(IOException("Pair Sorted with Wireless Debugging once first"))
            }

            // Already alive?
            probeSavedDaemon()?.let { return@withLock Result.success(it) }

            _status.value = BuiltInAdbStatus.CONNECTING
            _lastError.value = null

            var weToggledWifiAdb = false
            val mgr = getOrCreateAdbManager(p)
            try {
                // If Wireless Debugging is off, auto-enable it via WRITE_SECURE_SETTINGS when on Wi-Fi
                if (!isWirelessDebuggingEnabled(ctx)) {
                    if (allowEnableWifiAdb && hasWriteSecureSettings(ctx) && isWifiConnected(ctx)) {
                        val toggled = runCatching {
                            Settings.Global.putInt(ctx.contentResolver, SETTING_ADB_WIFI, 1)
                        }.getOrDefault(false)
                        if (toggled) {
                            weToggledWifiAdb = true
                            AppLog.i(TAG, "Auto-enabled Wireless Debugging via WRITE_SECURE_SETTINGS")
                            delay(1_000L)
                        }
                    } else if (!isWifiConnected(ctx)) {
                        throw IOException("Connect to Wi-Fi once after reboot so Sorted can restart its local helper.")
                    } else {
                        throw IOException("Turn on Wireless Debugging (Developer Options) and tap Connect.")
                    }
                }

                // Discover & connect to local adbd over TLS mDNS (or TCP 5555 fallback)
                runCatching { mgr.disconnect() }
                val connected = mgr.autoConnect(ctx, 8_000L)
                if (!connected || !mgr.isConnected) {
                    throw IOException("Could not find local Wireless Debugging service. Make sure Wireless Debugging is on.")
                }

                // 1. Self-grant WRITE_SECURE_SETTINGS once so future post-reboot reconnects are automatic
                if (!hasWriteSecureSettings(ctx)) {
                    val grantOut = runAdbShell(mgr, "pm grant ${BuildConfig.APPLICATION_ID} ${Manifest.permission.WRITE_SECURE_SETTINGS}")
                    refreshPermissionFlags()
                    AppLog.i(TAG, "Self-grant WRITE_SECURE_SETTINGS: granted=${hasWriteSecureSettings(ctx)} out=${grantOut.trim()}")
                }

                // 2. Shut down any stale daemon on previous port
                val prevPort = p.localShellPort
                val prevToken = p.localShellToken
                if (prevPort in 1..65535 && prevToken.isNotBlank()) {
                    LocalShellClient(prevPort, prevToken).shutdown()
                }

                // 3. Pick a free local loopback port & random 256-bit token
                val newPort = findFreeLoopbackPort()
                val newToken = AdbCryptoUtil.generateRandomToken(32)
                p.localShellPort = newPort
                p.localShellToken = newToken

                // 4. Spawn LocalShellServer detached via setsid under UID 2000.
                //    ADB's `shell:` stream allocates a PTY and sends SIGHUP as soon as `sh` exits;
                //    `trap '' HUP` + `exec setsid ...` + `sleep 1` lets setsid detach cleanly before
                //    the PTY closes, and stderr is captured to SHELL_ERR_FILE for diagnostics.
                val launchCmd = buildLaunchCommand(BuildConfig.APPLICATION_ID, newToken, newPort)
                val launchOut = runAdbShell(mgr, launchCmd)
                AppLog.i(TAG, "Spawned LocalShellServer on 127.0.0.1:$newPort (${launchOut.trim().take(120)})")

                // 5. Wait for LocalShellServer to answer PING (up to ~8s for cold ART startup)
                val client = LocalShellClient(newPort, newToken)
                var ready = false
                repeat(40) {
                    if (client.ping(timeoutMs = 300)) {
                        ready = true
                        return@repeat
                    }
                    delay(200L)
                }

                // Read captured stderr if startup failed, or clean up the temp error file on success
                val startupErr = if (!ready) {
                    runCatching { runAdbShell(mgr, "cat $SHELL_ERR_FILE 2>/dev/null | head -c 400").trim() }.getOrDefault("")
                } else {
                    runCatching { runAdbShell(mgr, "rm -f $SHELL_ERR_FILE") }
                    ""
                }

                // Close the temporary ADB TLS socket now that our own daemon is running
                runCatching { mgr.disconnect() }

                if (!ready) {
                    if (startupErr.isNotBlank()) AppLog.w(TAG, "LocalShellServer stderr: $startupErr")
                    val detail = startupErr.lineSequence().firstOrNull { it.isNotBlank() }?.take(140)
                    val suffix = if (detail != null) " ($detail)" else ""
                    throw IOException("Local shell helper started but did not respond on loopback port $newPort.$suffix")
                }

                // Optional: restore Wireless Debugging off if we enabled it and user opted in
                if (weToggledWifiAdb && p.adbTurnOffAfterStart) {
                    runCatching { Settings.Global.putInt(ctx.contentResolver, SETTING_ADB_WIFI, 0) }
                    delay(1_200L)
                    if (!client.ping(timeoutMs = 500)) {
                        AppLog.w(TAG, "Device stopped LocalShellServer when Wireless Debugging turned off; leave 'Turn off Wireless Debugging after start' disabled on this device.")
                        activeClient = null
                        _status.value = BuiltInAdbStatus.DISCONNECTED
                        val msg = "Android stopped the helper when Wireless Debugging turned off. Disable 'Turn off after connect' in Settings."
                        _lastError.value = msg
                        ShizukuBridge.notifyBackendChanged()
                        return@withLock Result.failure(IOException(msg))
                    }
                }

                activeClient = client
                _status.value = BuiltInAdbStatus.CONNECTED
                _lastError.value = null
                ShizukuBridge.notifyBackendChanged()
                AppLog.i(TAG, "Built-in UID 2000 shell daemon READY on 127.0.0.1:$newPort")
                Result.success(client)
            } catch (e: AdbPairingRequiredException) {
                val msg = "Wireless Debugging pairing expired or reset — tap Pair to re-pair once."
                AppLog.w(TAG, msg)
                activeClient = null
                _lastError.value = msg
                _status.value = BuiltInAdbStatus.DISCONNECTED
                ShizukuBridge.notifyBackendChanged()
                Result.failure(IOException(msg, e))
            } catch (e: Exception) {
                val msg = friendlyError(e)
                AppLog.e(TAG, "Built-in ADB connect failed: $msg", e)
                activeClient = null
                _lastError.value = msg
                _status.value = if (p.adbPaired) BuiltInAdbStatus.DISCONNECTED else BuiltInAdbStatus.NOT_PAIRED
                ShizukuBridge.notifyBackendChanged()
                Result.failure(IOException(msg, e))
            } finally {
                runCatching { mgr.disconnect() }
            }
        }
    }

    suspend fun stopDaemon() = withContext(Dispatchers.IO) {
        val p = prefs ?: return@withContext
        activeClient?.shutdown()
        val savedPort = p.localShellPort
        val savedToken = p.localShellToken
        if (savedPort in 1..65535 && savedToken.isNotBlank()) {
            LocalShellClient(savedPort, savedToken).shutdown()
        }
        activeClient = null
        _status.value = if (p.adbPaired) BuiltInAdbStatus.DISCONNECTED else BuiltInAdbStatus.NOT_PAIRED
        ShizukuBridge.notifyBackendChanged()
    }

    suspend fun forgetPairing() = withContext(Dispatchers.IO) {
        connectMutex.withLock {
        stopDaemon()
        prefs?.clearBuiltInAdbPairing()
        runCatching { adbManager?.close() }
        adbManager = null
        _lastError.value = null
        _status.value = BuiltInAdbStatus.NOT_PAIRED
        ShizukuBridge.notifyBackendChanged()
        }
    }

    fun diagnosticSummary(): String {
        val p = prefs
        return "paired=${p?.adbPaired == true}, status=${_status.value.name}, writeSecure=${hasWriteSecureSettings()}, wifiAdb=${isWirelessDebuggingEnabled()}, autoReconnect=${p?.adbAutoReconnect == true}"
    }

    private fun getOrCreateAdbManager(p: Prefs): SortedAdbConnectionManager {
        adbManager?.let { return it }
        val mgr = SortedAdbConnectionManager(p)
        adbManager = mgr
        return mgr
    }

    private fun runAdbShell(mgr: AbsAdbConnectionManager, command: String): String {
        mgr.openStream("shell:$command").use { stream ->
            val timer = java.util.Timer(true)
            timer.schedule(object : java.util.TimerTask() {
                override fun run() { runCatching { stream.close() } }
            }, 15000)
            try {
            val buf = ByteArray(8 * 1024)
            val sb = StringBuilder()
            val inp = stream.openInputStream()
            while (true) {
                val r = runCatching { inp.read(buf) }.getOrDefault(-1)
                if (r <= 0) break
                sb.append(String(buf, 0, r, Charsets.UTF_8))
                if (sb.length > 8192) break
            }
            return sb.toString()
            } finally { timer.cancel() }
        }
    }

    internal fun buildLaunchCommand(
        appId: String,
        token: String,
        port: Int,
        errFile: String = SHELL_ERR_FILE,
    ): String = buildString {
        append("APK=\$(pm path ").append(appId).append(" | sed -n '1s/^package://p' | tr -d '\\r'); ")
        append("if [ -z \"\$APK\" ]; then echo NO_APK; exit 1; fi; ")
        append("trap '' HUP; ")
        append("rm -f '").append(errFile).append("'; ")
        append("(export ").append(LocalShellServer.ENV_TOKEN).append("='").append(token).append("'; ")
        append("export CLASSPATH=\"\$APK\"; ")
        append("exec setsid app_process /system/bin ")
        append(LocalShellServer::class.java.name).append(' ').append(port)
        append(" </dev/null >'").append(errFile).append("' 2>&1) & ")
        append("sleep 1; ")
        append("echo STARTED:\$APK")
    }

    private fun findFreeLoopbackPort(): Int =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun friendlyError(e: Throwable): String {
        val m = e.message?.trim().orEmpty()
        return when {
            m.contains("Connection refused", ignoreCase = true) -> "Connection refused — check that Wireless Debugging is on and the port matches."
            m.contains("timed out", ignoreCase = true) -> "Timed out connecting to Wireless Debugging."
            m.isNotBlank() -> m
            else -> e.javaClass.simpleName
        }
    }
}

private class SortedAdbConnectionManager(private val prefs: Prefs) : AbsAdbConnectionManager() {
    private val creds: AdbCryptoUtil.AdbCredentials = run {
        AdbCryptoUtil.decodeCredentials(prefs.adbPrivateKeyB64, prefs.adbCertB64)
            ?: AdbCryptoUtil.generateCredentials("Sorted").also { fresh ->
                prefs.adbPrivateKeyB64 = AdbCryptoUtil.encodePrivateKey(fresh.privateKey)
                prefs.adbCertB64 = AdbCryptoUtil.encodeCertificate(fresh.certificate)
            }
    }

    init {
        api = Build.VERSION.SDK_INT
        hostAddress = "127.0.0.1"
    }

    override fun getPrivateKey(): PrivateKey = creds.privateKey

    override fun getCertificate(): Certificate = creds.certificate

    override fun getDeviceName(): String = "Sorted"
}
