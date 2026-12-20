package com.shigarui.sorted

import com.shigarui.sorted.data.BeforeUpdate
import com.shigarui.sorted.games.*
import com.shigarui.sorted.storage.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.security.MessageDigest

class UpdateUpgradeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val url = "https://github.com/fixture/app/releases/download/v2/test.apk"
    private fun response(req: Request, code: Int, body: ByteArray) =
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("fixture").body(body.toResponseBody())
    // Synthetic AAPT2 manifest, org.example.fixture v2.5 (42), no executable code.
    private val zip = java.util.Base64.getDecoder().decode("UEsDBAAAAAAIAAAAIQDKYDm/cgEAAIgDAAATAAAAQW5kcm9pZE1hbmlmZXN0LnhtbJWSO08CQRSFz7AiCGowWvigJBYUEA1aUGpvo7GwIzyEIEh2V2JpaWlpbWll4e/wL+k34/BUEp3NYe6ce+6ZO8MESusxkIzyqiSkdU3GxVS8CyrgCjyBZ/AC3sEH2DdSFTTAELyCrIZqKlSkjm7V1ym/DZifmTPV1HOZDdVhehqQuYE5p6Kryxm1tPMH1Wi3/tg7oQMdMwc6VElHRClyfVQh2g6z7ayG6wDXDnvUFI/3LKrNKiZXVZkvIt/Gt4cqwm/WqeQ7LDu/LnOINnLr2R3TzqHPquUUMdwm2VDXuDR17/ofuHOW0HRgYt05P3uCAfk6O9TQW2bbaW3nLefS0wlqe0+NBTf0n5rJPyU9mDSV0l7CmDwIk8ZEQCbneJ6APhnL7pTcP/zbFG/HCvEWX8q/s7SfbY44V/ScrUl+x0Fy5DelK3iOp6wlr1vy+SxzxnMZz63O1dp4bYrL+X4Lc/2mfL+jEcyddaT5jbdnNQvu5gtQSwMEAAAAAAAAAAAhAAtQNhMoAAAAKAAAAA4AAQByZXNvdXJjZXMuYXJzYwACAAwAKAAAAAAAAAABABwAHAAAAAAAAAAAAAAAAAEAABwAAAAAAAAAUEsBAgAAAAAAAAgAAAAhAMpgOb9yAQAAiAMAABMAAAAAAAAAAAAAAAAAAAAAAEFuZHJvaWRNYW5pZmVzdC54bWxQSwECAAAAAAAAAAAAACEAC1A2EygAAAAoAAAADgAAAAAAAAAAAAAAAACjAQAAcmVzb3VyY2VzLmFyc2NQSwUGAAAAAAIAAgB9AAAA+AEAAAAA")

    @Test fun manifestRanges() = runTest {
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor {
            requests++
            val req = it.request()
            val (start,end) = req.header("Range")!!.removePrefix("bytes=").split("-").map(String::toInt)
            response(req,206,zip.copyOfRange(start,end+1)).header("Content-Range","bytes $start-$end/"+zip.size).build()
        }.build()
        assertEquals(RemoteApkManifest.Hint("org.example.fixture",42,"2.5"),RemoteApkManifest.read(url,"fixture/app",client))
        assertEquals(4,requests)
        zip.fill(127,zip.size-10,zip.size-6)
        assertNull(RemoteApkManifest.read(url,"fixture/app",client))
        assertEquals(6,requests)
    }

    @Test fun rejectFullBodyOrOffsiteRedirect() = runTest {
        for (code in listOf(200,302)) {
            var calls = 0
            val client = OkHttpClient.Builder().addInterceptor {
                calls++
                response(it.request(),code,zip).header("Location","https://example.org/test.apk").build()
            }.build()
            assertNull(RemoteApkManifest.read(url,"fixture/app",client))
            assertEquals(1,calls)
        }
    }

    @Test fun resumeAndRestart() = runTest {
        val job = UpdateJob("fixture/app",AppFeeds.Asset("test.apk",url,zip.size.toLong(),""),"v2")
        val expected = MessageDigest.getInstance("SHA-256").digest(zip).joinToString("") { "%02x".format(it) }
        for (mode in listOf(200,206,416)) {
            val ticket = QueueTicket(1,TransferQueue(this)).apply { phase = QueuePhase.RUNNING }
            val file = tmp.newFile()
            var calls = 0
            val client = OkHttpClient.Builder().addInterceptor {
                val req = it.request()
                when (++calls) {
                    1 -> response(req,200,zip.copyOfRange(0,100)).build()
                    2 -> {
                        assertEquals("bytes=100-",req.header("Range"))
                        response(req,mode,if (mode==206) zip.copyOfRange(100,zip.size) else zip)
                            .header("Content-Range","bytes 100-"+zip.lastIndex+"/"+zip.size).build()
                    }
                    else -> { assertNull(req.header("Range")); response(req,200,zip).build() }
                }
            }.build()
            assertThrows(IOException::class.java) { AppUpdates.fetch(job,file,ticket,client) }
            assertEquals(expected,AppUpdates.fetch(job,file,ticket,client))
            assertArrayEquals(zip,file.readBytes())
            assertNull(ticket.networkCall)
        }
    }

    @Test fun cancellingNetworkCall() = runTest {
        val ticket = QueueTicket(1,TransferQueue(this)).apply { phase = QueuePhase.RUNNING }
        val client = OkHttpClient.Builder().addInterceptor {
            ticket.phase = QueuePhase.CANCELLING
            ticket.networkCall!!.cancel()
            throw IOException("Canceled")
        }.build()
        val job = UpdateJob("fixture/app",AppFeeds.Asset("test.apk",url,500,""),"release")
        assertThrows(CancellationException::class.java) { AppUpdates.fetch(job,tmp.newFile(),ticket,client) }
        assertNull(ticket.networkCall)
        assertNull(AppUpdates.results.value[job.repo])
    }

    @Test fun rotationRequiresVerifiedForwardChain() {
        val old = UpdatePolicy.Identity("pkg",1,"1","old")
        val fresh = old.copy(code=2,signer="new",signerHistory=setOf("old","new"))
        assertNotNull(UpdatePolicy.blocked(fresh,old,null,"old"))
        val rotated = fresh.copy(verifiedRotation=true)
        assertNull(UpdatePolicy.blocked(rotated,old,null,"old"))
        assertNotNull(UpdatePolicy.blocked(rotated,old,null,"other"))
        assertNotNull(UpdatePolicy.blocked(old.copy(code=3),rotated,null,null))
        assertNotNull(UpdatePolicy.blocked(rotated.copy(signer="new, extra"),old,null,null))
    }

    @Test fun ageAndFailures() {
        assertEquals(1L,WatchTools.remaining(100,1,86400099))
        assertEquals(0L,WatchTools.remaining(100,1,86400100))
        assertEquals(0L,WatchTools.remaining(0,7,500))
        assertEquals(2,WatchTools.failureCount(2,true))
        val flags = WatchTools.flags(null,null,null,false,0,failures=3,skipped=2)
        assertTrue(flags.contains("Repeated check failures (3)"))
        assertTrue(flags.contains("Newer releases filtered out (2)"))
    }

    @Test fun unwritableBackupStops() {
        assertThrows(BeforeUpdate.AccessError::class.java) { BeforeUpdate.requireWritable(tmp.newFile(),true) }
        assertThrows(BeforeUpdate.AccessError::class.java) { BeforeUpdate.requireWritable(tmp.root,false) }
    }
}
