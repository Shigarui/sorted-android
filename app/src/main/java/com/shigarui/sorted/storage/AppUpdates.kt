package com.shigarui.sorted.storage

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.android.apksig.ApkVerifier
import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.WatchImport
import com.shigarui.sorted.data.WatchChecks
import com.shigarui.sorted.games.ReleaseSources
import com.shigarui.sorted.games.UpdatePolicy
import com.shigarui.sorted.games.UpdatePolicy.Identity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

internal data class UpdateJob(val repo: String, val asset: AppFeeds.Asset, val releaseKey: String) : TransferJob

internal object AppUpdates {
    data class Ready(val file: File, val identity: Identity, val hash: String, val asset: AppFeeds.Asset, val releaseKey: String)
    data class Result(val ready: Ready? = null, val error: String? = null)
    val results = MutableStateFlow<Map<String, Result>>(emptyMap())
    private val http by lazy {
        ReleaseSources.baseClient.newBuilder().followRedirects(false).readTimeout(45, TimeUnit.SECONDS).build()
    }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    private fun fingerprint(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("update_identities", Context.MODE_PRIVATE)
    fun forgetTrust(ctx: Context, id: String) {
        prefs(ctx).edit().remove(id).remove("sign:$id").apply()
        clear(id)
    }
    fun expected(ctx: Context, id: String): String? =
        when (WatchImport.source(id)) {
            "shigarui/sorted-android" -> "com.shigarui.sorted"
            ReleaseSources.DOLPHIN -> "org.dolphinemu.dolphinemu"
            ReleaseSources.PSP -> "org.ppsspp.ppsspp"
            else -> prefs(ctx).getString(id, null) ?: WatchChecks.prefs(ctx).getString("importPkg:$id", null)
        }

    @Suppress("DEPRECATION")
    fun installed(ctx: Context, pkg: String?): Identity? {
        if (pkg == null) return null
        return try {
            val info = ctx.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            val certs = info.signingInfo?.apkContentsSigners.orEmpty()
            Identity(pkg, info.longVersionCode, info.versionName.orEmpty(),
                certs.map { fingerprint(it.toByteArray()) }.sorted().joinToString(", "))
        } catch (_: PackageManager.NameNotFoundException) { null }
    }

    fun reason(ctx: Context, id: String, candidate: Identity, current: Identity?): String? {
        val watches = WatchChecks.prefs(ctx)
        val pinned = watches.getStringSet("repos", emptySet()).orEmpty().find {
            it != id && watches.getString("pinnedPackage:$it", null) == candidate.pkg
        }
        if (pinned != null) return "Unpin " + WatchImport.label(pinned, WatchChecks.channel(watches, pinned)) + " before updating this package"
        return UpdatePolicy.blocked(candidate, current, expected(ctx, id), prefs(ctx).getString("sign:$id", null))
    }

    fun approve(ctx: Context, id: String, candidate: Identity) {
        check(prefs(ctx).edit().putString(id, candidate.pkg).putString("sign:$id", candidate.signer).commit())
    }

    fun clear(id: String) {
        val ready = results.value[id]?.ready
        results.update { it - id }
        ready?.file?.delete()
    }

    private class Refused(val why: String) : Exception(why)

    fun download(ctx: Context, job: UpdateJob, ticket: QueueTicket) {
        val asset = job.asset
        var temp: File? = null
        try {
            val dir = File(ctx.cacheDir, "app-updates").apply { mkdirs() }
            dir.listFiles()?.filter { it.extension in setOf("apk", "part") && it.lastModified() < System.currentTimeMillis() - 86400000L }
                ?.forEach { it.delete() }
            if (asset.size !in 1..2147483648L || dir.usableSpace < asset.size + 33554432L)
                throw Refused("Check free space and APK size (2 GiB maximum)")
            val file = File.createTempFile("update-", ".part", dir)
            temp = file
            val hash = fetch(job, file, ticket)
            if (asset.digest.isNotBlank() && !asset.digest.equals("sha256:$hash", true))
                throw Refused("Release checksum mismatch")
            ticket.report(TransferProgress(0, 1, currentName = asset.name, phase = "Verifying APK"))
            val complete = File(dir, file.nameWithoutExtension + ".apk")
            check(file.renameTo(complete))
            temp = complete
            val identity = verify(ctx, complete)
            ticket.checkpoint()
            // Remember a match only when it is anchored by an existing Android signature.
            val current = installed(ctx, identity.pkg)

            if (current != null && current.signer == identity.signer && expected(ctx, job.repo) == identity.pkg) {
                WatchChecks.prefs(ctx).edit().putLong("code:${job.repo}", identity.code)
                    .putString("codeKey:${job.repo}", job.releaseKey)
                    .putString("codeAsset:${job.repo}", asset.name).apply()
            }
            results.update { it + (job.repo to Result(Ready(complete, identity, hash, asset, job.releaseKey))) }
            temp = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: LinkageError) {
            results.update { it + (job.repo to Result(error = "Signature verification unsupported on this device")) }
        } catch (e: Exception) {
            val failure = (e as? Refused)?.why ?: "Download or APK verification failed. Retry on a stable connection."
            results.update { it + (job.repo to Result(error = failure)) }
        } finally { temp?.delete() }
    }

    internal fun fetch(job: UpdateJob, file: File, ticket: QueueTicket): String {
        val asset = job.asset
        var url = asset.url.toHttpUrl()
        val digest = MessageDigest.getInstance("SHA-256")
        repeat(5) { hop ->
            if (!UpdatePolicy.allowed(url, WatchImport.source(job.repo), hop == 0)) throw Refused("Unrecognized download host or path")
            ticket.checkpoint()
            val call = http.newCall(Request.Builder().url(url).header("User-Agent", ReleaseSources.UA).header("Accept-Encoding", "identity").build())
            ticket.networkCall = call
            ticket.checkpoint()
            call.execute().use { response ->
                if (response.isRedirect) {
                    url = checkNotNull(url.resolve(checkNotNull(response.header("Location"))))
                    return@use
                }
                if (response.code != 200) throw Refused("Download returned HTTP ${response.code}")
                val input = checkNotNull(response.body).byteStream()
                var count = 0L
                var last = 0L
                file.outputStream().use { out ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        ticket.checkpoint()
                        val n = input.read(buf)
                        if (n < 0) break
                        count += n
                        if (count > asset.size) throw Refused("APK exceeds release size")
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        val now = System.nanoTime() / 1_000_000L
                        if (now - last >= 150 || count == asset.size) {
                            ticket.report(TransferProgress(0, 1, count, asset.size, currentName = asset.name))
                            last = now
                        }
                    }
                }
                if (count != asset.size) throw Refused("Incomplete APK")
                return digest.digest().hex()
            }
        }
        throw Refused("Too many redirects")
    }

    @Suppress("DEPRECATION")
    private fun verify(ctx: Context, file: File): Identity {
        val sdk = Build.VERSION.SDK_INT
        val result = ApkVerifier.Builder(file).setMinCheckedPlatformVersion(sdk)
            .setMaxCheckedPlatformVersion(sdk).build().verify()
        if (!result.isVerified || result.signerCertificates.isEmpty()) throw Refused("Invalid APK signature")
        val info = ctx.packageManager.getPackageArchiveInfo(file.path, 0) ?: throw Refused("Invalid package")
        if ((info.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) > sdk) throw Refused("Requires a newer Android version")
        ZipFile(file).use { zip ->
            val abis = zip.entries().asSequence().map { it.name }
                .filter { it.startsWith("lib/") && it.endsWith(".so") }.map { it.split('/')[1] }.toSet()
            if (abis.isNotEmpty() && Build.SUPPORTED_ABIS.none { it in abis }) throw Refused("Incompatible CPU architecture")
        }
        return Identity(info.packageName, info.longVersionCode, info.versionName.orEmpty(),
            result.signerCertificates.map { fingerprint(it.encoded) }.sorted().joinToString(", "))
    }

    // Recheck bytes and installed state after review, just before the Android prompt.
    fun confirm(ctx: Context, id: String, ready: Ready, reviewed: Identity?) {
        val digest = MessageDigest.getInstance("SHA-256")
        ready.file.inputStream().use { input ->
            val buf = ByteArray(131072)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        check(digest.digest().hex() == ready.hash)
        val current = installed(ctx, ready.identity.pkg)
        check(current == reviewed && reason(ctx, id, ready.identity, current) == null)
        check(WatchChecks.blocked(WatchChecks.prefs(ctx), id, ready.releaseKey) == null)
        approve(ctx, id, ready.identity)
        WatchChecks.prefs(ctx).edit().putLong("code:$id", ready.identity.code)
            .putString("codeKey:$id", ready.releaseKey).putString("codeAsset:$id", ready.asset.name).apply()
    }
}
