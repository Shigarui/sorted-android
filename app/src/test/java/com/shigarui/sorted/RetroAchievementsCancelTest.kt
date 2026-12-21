package com.shigarui.sorted

import com.shigarui.sorted.games.RetroAchievements
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The RetroAchievements list download against a local fake server: the 250 ms cancel poll must abort a stuck call. */
class RetroAchievementsCancelTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A bare-bones HTTP/1.1 server (the Android unit-test classpath has no com.sun.net.httpserver or MockWebServer). */
    private lateinit var server: ServerSocket
    private val release = CountDownLatch(1)
    private val requests = AtomicInteger()
    @Volatile private var hang = false
    @Volatile private var status = "200 OK"
    @Volatile private var lastQuery = ""

    private fun serve(socket: Socket) = socket.use { s ->
        val input = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val requestLine = input.readLine() ?: return@use
        while (true) { val h = input.readLine(); if (h.isNullOrEmpty()) break }
        requests.incrementAndGet()
        lastQuery = requestLine.substringAfter('?', "").substringBefore(' ')
        if (hang) release.await(30, TimeUnit.SECONDS)
        try {
            s.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 2\r\nConnection: close\r\n\r\n[]".toByteArray())
            s.getOutputStream().flush()
        } catch (_: IOException) { /* the client already cancelled and hung up */ }
    }

    @Before fun startServer() {
        server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        Thread {
            try { while (true) { val c = server.accept(); Thread { serve(c) }.apply { isDaemon = true }.start() } }
            catch (_: IOException) { /* server closed */ }
        }.apply { isDaemon = true }.start()
    }

    @After fun stopServer() {
        release.countDown()
        server.close()
    }

    private fun client(): RetroAchievements =
        RetroAchievements(tmp.newFolder("ra"), { "u" }, { "k" }).also { it.baseUrl = "http://127.0.0.1:${server.localPort}" }

    @Test fun cancelPollAbortsAStuckDownload() {
        hang = true
        val ra = client()
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        ra.cancellation.set { cancelled.get() }
        try {
            // Flip the flag shortly after the request is in flight; the 250 ms poll must notice and cancel the call.
            val flipper = Thread { Thread.sleep(300); cancelled.set(true) }.also { it.start() }
            val started = System.nanoTime()
            assertThrows(IOException::class.java) { ra.fetch(1) }
            val tookMs = (System.nanoTime() - started) / 1_000_000
            flipper.join()
            assertEquals(1, requests.get())
            // Without the poll this would wait for the 30 s latch (or the 90 s read timeout).
            assertTrue("cancel took ${tookMs} ms", tookMs in 250L..5_000L)
        } finally { ra.cancellation.remove() }
    }

    @Test fun cancelCallbackThatStaysFalseLetsTheDownloadFinish() {
        val ra = client()
        ra.cancellation.set { false }
        try {
            assertEquals("[]", ra.fetch(7))
        } finally { ra.cancellation.remove() }
        assertTrue("console id and credentials are sent", lastQuery.contains("i=7") && lastQuery.contains("z=u") && lastQuery.contains("y=k"))
    }

    @Test fun downloadWithoutACancelCallbackStillWorks() {
        val ra = client()
        assertEquals("[]", ra.fetch(3))
    }

    @Test fun refusedKeyIsReportedWithoutPolling() {
        status = "401 Unauthorized"
        val ra = client()
        ra.cancellation.set { false }
        try {
            val e = assertThrows(IOException::class.java) { ra.fetch(1) }
            assertEquals("RetroAchievements refused the key (check Settings)", e.message)
        } finally { ra.cancellation.remove() }
    }
}
