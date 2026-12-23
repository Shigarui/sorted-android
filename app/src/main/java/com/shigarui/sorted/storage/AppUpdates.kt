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

internal data class UpdateJob(val repo: String, val asset: AppFeeds.Asset, val releaseKey: String, val publishedMs: Long = 0L) : TransferJob

internal object AppUpdates {
    data class Ready(val file: File, val identity: Identity, val hash: String, val asset: AppFeeds.Asset,
        val releaseKey: String, val publishedMs: Long = 0L)
    data class Result(val ready: Ready? = null, val error: String? = null)
    val results = MutableStateFlow<Map<String, Result>>(emptyMap())
    private val http by lazy {
        ReleaseSources.baseClient.newBuilder().followRedirects(false).readTimeout(45, TimeUnit.SECONDS).build()
    }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    private fun fingerprint(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    internal fun prefs(ctx: Context) = ctx.getSharedPreferences("update_identities", Context.MODE_PRIVATE)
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
    private val packages = mapOf(
        ReleaseSources.RETRO to listOf("com.retroarch.aarch64","com.retroarch","com.retroarch.ra32"),
        "azahar-emu/azahar" to listOf("org.azahar_emu.azahar","io.github.lime3ds.android"),
        "flyinghead/flycast" to listOf("com.flycast.emulator"),
        "rafaelvcaetano/melonds-android" to listOf("me.magnum.melonds"),
        "skylersaleh/skyemu" to listOf("com.sky.SkyEmu")
    )
    fun matchInstalled(ctx: Context, id: String, release: AppFeeds.Release?): Identity? {
        expected(ctx,id)?.let { return installed(ctx,it) }
        val prefs = WatchChecks.prefs(ctx)
        val hint = if (release != null && WatchChecks.validHint(prefs,id,release))
            prefs.getString("manifestPkg:$id",null) else null
        val options = packages[WatchImport.source(id)]
        if (hint != null && (options == null || hint in options)) installed(ctx,hint)?.let { return it }
        return options?.firstNotNullOfOrNull { installed(ctx,it) }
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

    /** Staged APKs are tracked only in memory, so one from an earlier process (e.g. Sorted's own update) is never offered again. Partial downloads stay resumable. */
    internal fun sweepStaged(dir: File, startedMs: Long) {
        dir.listFiles()?.filter { it.extension == "apk" && it.lastModified() < startedMs }?.forEach { it.delete() }
    }

    private class Refused(val why: String) : Exception(why)

    fun download(ctx: Context, job: UpdateJob, ticket: QueueTicket) {
        val asset = job.asset
        var temp: File? = null
        try {
            val dir = File(ctx.cacheDir, "app-updates").apply { mkdirs() }
            dir.listFiles()?.filter { it.extension in setOf("apk", "part") && it.lastModified() < System.currentTimeMillis() - 86400000L }
                ?.forEach { it.delete() }
            val key = fingerprint(listOf(job.repo, job.releaseKey, asset.name, asset.url, asset.size, asset.digest)
                .joinToString("\u0000").toByteArray())
            val file = File(dir, "$key.part")
            if (file.length() >= asset.size) file.delete()
            if (asset.size !in 1..2147483648L || dir.usableSpace < asset.size - file.length() + 33554432L)
                throw Refused("Check free space and APK size (2 GiB maximum)")
            clear(job.repo)
            temp = file
            val hash = try { fetch(job, file, ticket) } catch (e: java.io.IOException) {
                if (ticket.phase != QueuePhase.CANCELLING && file.length() in 1 until asset.size) temp = null
                throw e
            }
            if (asset.digest.isNotBlank() && !asset.digest.equals("sha256:$hash", true))
                throw Refused("Release checksum mismatch")
            ticket.report(TransferProgress(0, 1, currentName = asset.name, phase = "Verifying APK"))
            val complete = File(dir, "$key.apk")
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
            results.update { it + (job.repo to Result(Ready(complete, identity, hash, asset, job.releaseKey, job.publishedMs))) }
            temp = null
        } catch (e: CancellationException) {
            results.update { it - job.repo }
            throw e
        } catch (_: LinkageError) {
            results.update { it + (job.repo to Result(error = "Signature verification unsupported on this device")) }
        } catch (e: Exception) {
            if (ticket.phase == QueuePhase.CANCELLING) { results.update { it - job.repo }; throw CancellationException("Cancelled") }
            val failure = (e as? Refused)?.why ?: "Download or APK verification failed. Retry on a stable connection."
            results.update { it + (job.repo to Result(error = failure)) }
        } finally { temp?.delete() }
    }

    internal fun fetch(job: UpdateJob, file: File, ticket: QueueTicket, client: okhttp3.Call.Factory = http): String {
        val asset = job.asset
        var url = asset.url.toHttpUrl()
        var offset = file.length().takeIf { it in 1 until asset.size } ?: 0L
        var hops = 0
        while (hops <= 5) {
            if (!UpdatePolicy.allowed(url, WatchImport.source(job.repo), hops == 0)) throw Refused("Unrecognized download host or path")
            val request = Request.Builder().url(url).header("User-Agent", ReleaseSources.UA).header("Accept-Encoding", "identity")
            if (offset > 0) request.header("Range","bytes=$offset-")
            val call = client.newCall(request.build())
            ticket.networkCall = call
            try {
                ticket.checkpoint()
                call.execute().use { response ->
                    if (response.code == 404 && hops == 0) {
                        val tracked = okhttp3.Call.Factory { r -> client.newCall(r).also { ticket.networkCall = it } }
                        url = try {
                            kotlinx.coroutines.runBlocking { AppFeeds.privateLink(tracked, WatchImport.source(job.repo), asset.assetId) }
                        } catch (e: AppFeeds.CheckError) { throw Refused(e.reason) } ?: throw Refused("Download returned HTTP 404")
                        hops++
                        return@use
                    }
                    if (response.isRedirect) {
                        url = checkNotNull(url.resolve(checkNotNull(response.header("Location"))))
                        hops++
                        return@use
                    }
                    if (offset > 0 && (response.code == 416 || response.code == 206 &&
                        response.header("Content-Range") != "bytes $offset-" + (asset.size-1) + "/" + asset.size)) {
                        offset = 0
                        file.outputStream().close()
                        return@use
                    }
                    if (response.code == 200) offset = 0
                    else if (response.code != 206 || offset == 0L) throw Refused("Download returned HTTP " + response.code)
                    val input = checkNotNull(response.body).byteStream()
                    var count = offset
                    var last = 0L
                    val buf = ByteArray(128 * 1024)
                    java.io.FileOutputStream(file, offset > 0).use { out ->
                        while (true) {
                            ticket.checkpoint()
                            val n = input.read(buf)
                            if (n < 0) break
                            count += n
                            if (count > asset.size) throw Refused("APK exceeds release size")
                            out.write(buf, 0, n)
                            val now = System.nanoTime()/1000000L
                            if (now-last >= 150 || count == asset.size) {
                                ticket.report(TransferProgress(0,1,count,asset.size,currentName = asset.name))
                                last = now
                            }
                        }
                    }
                    if (count != asset.size || file.length() != asset.size) throw java.io.IOException("Incomplete APK")
                    val digest = MessageDigest.getInstance("SHA-256")
                    file.inputStream().use { full ->
                        while (true) {
                            ticket.checkpoint()
                            val n = full.read(buf)
                            if (n < 0) break
                            digest.update(buf,0,n)
                        }
                    }
                    return digest.digest().hex()
                }
            } catch (e: java.io.IOException) {
                if (ticket.phase == QueuePhase.CANCELLING) throw CancellationException("Cancelled")
                throw e
            } finally { ticket.networkCall = null }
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
        val lineage = result.signingCertificateLineage
        val history = if ((result.isVerifiedUsingV3Scheme || result.isVerifiedUsingV31Scheme) &&
            result.signerCertificates.size == 1 && lineage != null &&
            lineage.isCertificateLatestInLineage(result.signerCertificates.single()))
            lineage.certificatesInLineage.map { fingerprint(it.encoded) }.toSet() else emptySet()
        return Identity(info.packageName, info.longVersionCode, info.versionName.orEmpty(),
            result.signerCertificates.map { fingerprint(it.encoded) }.sorted().joinToString(", "),
            history, history.size > 1)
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
        val block = reason(ctx, id, ready.identity, current)
        check(current == reviewed && (block == null || block == "Already installed"))
        check(WatchChecks.blocked(WatchChecks.prefs(ctx), id, ready.releaseKey) == null)
        approve(ctx, id, ready.identity)
        WatchChecks.prefs(ctx).edit().putLong("code:$id", ready.identity.code)
            .putString("codeKey:$id", ready.releaseKey).putString("codeAsset:$id", ready.asset.name).apply()
    }
}
