package com.shigarui.sorted.storage

import com.android.apksig.internal.apk.AndroidBinXmlParser
import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.ReleaseSources
import com.shigarui.sorted.games.UpdatePolicy
import kotlinx.coroutines.CancellationException
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Inflater

/** Display hints only. Never establishes identity or authorizes an install. */
internal object RemoteApkManifest {
    data class Hint(val pkg: String, val code: Long, val name: String)
    private const val MB = 1048576
    private val client by lazy { ReleaseSources.baseClient.newBuilder().callTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build() }
    private val manifest = "AndroidManifest.xml".toByteArray()
    private fun ByteArray.u16(p: Int) = (this[p].toInt() and 255) or ((this[p+1].toInt() and 255) shl 8)
    private fun ByteArray.u32(p: Int) = u16(p).toLong() or (u16(p+2).toLong() shl 16)

    suspend fun read(url: String, source: String, http: Call.Factory = client, assetId: Long = 0): Hint? = try {
        var endpoint = url.toHttpUrl()
        var total = 0L
        var hops = 0
        suspend fun range(at: Long, size: Int): ByteArray {
            require(at >= 0 && size in 1..4*MB && (total == 0L || at + size <= total))
            val end = at + size - 1
            while (true) {
                require(hops <= 5 && UpdatePolicy.allowed(endpoint,source,hops == 0))
                val req = Request.Builder().url(endpoint).header("Range","bytes=$at-$end")
                    .header("Accept-Encoding","identity").header("User-Agent",ReleaseSources.UA).build()
                http.newCall(req).executeCancellable().use { r ->
                    if (r.code == 404 && hops == 0) {
                        hops++
                        endpoint = requireNotNull(AppFeeds.privateLink(http, source, assetId))
                    } else if (r.isRedirect) {
                        hops++
                        endpoint = requireNotNull(endpoint.resolve(requireNotNull(r.header("Location"))))
                    } else {
                        require(r.code == 206)
                        val header = requireNotNull(r.header("Content-Range"))
                        val length = header.substringAfterLast('/').toLong()
                        require(length in 22..2147483648L && (total == 0L || total == length) &&
                            header == "bytes $at-$end/$length" && end < length)
                        total = length
                        val input = java.io.DataInputStream(requireNotNull(r.body).byteStream())
                        return ByteArray(size).also { input.readFully(it); require(input.read() == -1) }
                    }
                }
            }
        }
        range(0,1)
        val tailSize = minOf(total,65557L).toInt()
        val tail = range(total-tailSize,tailSize)
        val e = (tailSize-22 downTo 0).first { tail.u32(it)==0x06054b50L && it+22+tail.u16(it+20)==tailSize }
        val count = tail.u16(e+10)
        require(tail.u32(e+4)==0L && count in 1..20000 && tail.u16(e+8)==count)
        val cdStart = tail.u32(e+16)
        val cdSize = tail.u32(e+12)
        require(cdSize in 46L..4L*MB && cdStart+cdSize == total-tailSize+e)
        val cd = range(cdStart,cdSize.toInt())
        var pos = 0
        var index = -1
        repeat(count) {
            require(cd.u32(pos)==0x02014b50L && cd.u16(pos+34)==0)
            val n = cd.u16(pos+28)
            if (n == manifest.size && manifest.indices.all { cd[pos+46+it] == manifest[it] }) {
                require(index == -1)
                index = pos
            }
            pos += 46+n+cd.u16(pos+30)+cd.u16(pos+32)
            require(pos <= cd.size)
        }
        require(index >= 0 && pos == cd.size && cd.u16(index+8) and 1 == 0)
        val method = cd.u16(index+10)
        val compressed = cd.u32(index+20).toInt()
        val size = cd.u32(index+24).toInt()
        val at = cd.u32(index+42)
        require(compressed in 1..2*MB && size in 1..4*MB && at < cdStart)
        val local = range(at, minOf(cdStart-at, compressed+65535L+30+manifest.size).toInt())
        require(local.u32(0)==0x04034b50L && local.u16(8)==method && local.u16(26)==manifest.size &&
            manifest.indices.all { local[30+it]==manifest[it] })
        val start = 30 + manifest.size + local.u16(28)
        require(start+compressed <= local.size)
        val xml = when (method) {
            0 -> local.copyOfRange(start,start+compressed)
            8 -> {
                val inflater = Inflater(true)
                try {
                    // Raw DEFLATE needs a trailing byte on some Android runtimes.
                    val input = ByteArray(compressed + 1)
                    local.copyInto(input, 0, start, start + compressed)
                    inflater.setInput(input)
                    val output = ByteArray(size)
                    var offset = 0
                    while (offset < size) {
                        val n = inflater.inflate(output, offset, size - offset)
                        require(n > 0)
                        offset += n
                    }
                    require(inflater.finished() || (inflater.inflate(ByteArray(1)) == 0 && inflater.finished()))
                    output
                } finally { inflater.end() }
            }
            else -> error("Unsupported compression")
        }
        require(xml.size==size && CRC32().apply { update(xml) }.value==cd.u32(index+16))
        parse(xml)
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    private fun parse(xml: ByteArray): Hint {
        val parser = AndroidBinXmlParser(ByteBuffer.wrap(xml).order(ByteOrder.LITTLE_ENDIAN))
        require(parser.next()==AndroidBinXmlParser.EVENT_START_ELEMENT && parser.name=="manifest")
        var pkg = ""
        var code = -1L
        var major = 0L
        var name = ""
        require(parser.attributeCount in 1..128)
        for (i in 0 until parser.attributeCount) {
            val attr = parser.getAttributeName(i)
            if (attr=="package" && parser.getAttributeNamespace(i).isNullOrEmpty()) pkg = parser.getAttributeStringValue(i)
            if (parser.getAttributeNamespace(i)!="http://schemas.android.com/apk/res/android") continue
            when (attr) {
                "versionCode" -> code = parser.getAttributeIntValue(i).toLong() and 0xffffffffL
                "versionCodeMajor" -> major = parser.getAttributeIntValue(i).toLong()
                "versionName" -> if (parser.getAttributeValueType(i)==AndroidBinXmlParser.VALUE_TYPE_STRING)
                    name = parser.getAttributeStringValue(i).take(120)
            }
        }
        require(code >= 0 && major >= 0 && pkg.length in 3..255 && pkg.matches(Regex("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+")))
        return Hint(pkg,(major shl 32) or code,name)
    }
}
