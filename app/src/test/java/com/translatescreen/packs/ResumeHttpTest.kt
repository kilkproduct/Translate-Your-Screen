package com.translatescreen.packs

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * Resumable download behavior against a real local HTTP server. The core
 * claim these tests protect: an interrupted transfer keeps its partial bytes,
 * the next attempt asks for exactly that offset, and the finished file is
 * byte-identical to the resource. Also covered: servers that ignore Range,
 * permanent statuses that must not retry, and a complete cached file that
 * must not touch the network at all.
 */
class ResumeHttpTest {

    private lateinit var server: HttpServer
    private lateinit var workDir: File
    private val rangeRequests = ConcurrentLinkedQueue<String?>()
    private val requestCount = AtomicInteger(0)
    private val payload = ByteArray(262_143) { index -> (index * 31 + 7).toByte() }

    /** Set per test: how the server behaves. */
    private var behavior: (HttpExchange) -> Unit = { exchange -> serveRange(exchange) }

    @Before
    fun setUp() {
        // Each test binds its own HttpServer; pooled keep-alive sockets from a
        // stopped server surface as EOF-at-headers on the next test's requests.
        System.setProperty("http.keepAlive", "false")
        workDir = Files.createTempDirectory("tys-resume-").toFile()
        rangeRequests.clear()
        requestCount.set(0)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/pack.zip") { exchange ->
            requestCount.incrementAndGet()
            rangeRequests.add(exchange.requestHeaders.getFirst("Range"))
            try {
                behavior(exchange)
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        workDir.deleteRecursively()
    }

    private fun url() = "http://127.0.0.1:${server.address.port}/pack.zip"

    /** Full support for Range:206 slices,200 otherwise. */
    private fun serveRange(exchange: HttpExchange) {
        val range = exchange.requestHeaders.getFirst("Range")
        if (range != null) {
            val match = Regex("""^bytes=(\d+)-$""").matchEntire(range)
            if (match != null) {
                val start = match.groupValues[1].toInt()
                if (start >= payload.size) {
                    exchange.responseHeaders.add("Content-Range", "bytes */${payload.size}")
                    exchange.sendResponseHeaders(416, -1)
                    return
                }
                val remaining = payload.size - start
                exchange.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                exchange.sendResponseHeaders(206, remaining.toLong())
                exchange.responseBody.write(payload, start, remaining)
                return
            }
        }
        exchange.sendResponseHeaders(200, payload.size.toLong())
        exchange.responseBody.write(payload)
    }

    private fun fetchInto(file: File): List<Long> {
        val progress = mutableListOf<Long>()
        val client = ResumeHttp(
            allowedHosts = setOf("127.0.0.1"),
            backoffMs = listOf(5, 5, 5, 5),
            progressIntervalNanos = 0,
            requireHttps = false,
        )
        runBlocking { client.fetch(url(), file, payload.size.toLong()) { progress.add(it) } }
        return progress
    }

    @Test
    fun freshDownloadWritesEveryByteAndReportsFinalProgress() {
        val target = File(workDir, "fresh.zip")
        val progress = fetchInto(target)
        assertArrayEquals(payload, target.readBytes())
        assertEquals(1, requestCount.get())
        assertEquals(null, rangeRequests.peek())
        assertEquals(payload.size.toLong(), progress.last())
        // Break caught: a truncated file that still reports success would
        // later fail the SHA-256 check with no bytes left to resume.
        assertTrue("progress must be monotonic", progress == progress.sorted())
    }

    @Test
    fun interruptedDownloadKeepsPartialAndResumesAtExactOffset() {
        // Server behavior: declare the full length, deliver exactly100000
        // bytes, then close. The client must persist those bytes, retry with
        // "bytes=100000-" (hand-derived literal), and finish the file.
        val deliveredBeforeClose = 100_000
        behavior = { exchange ->
            if (requestCount.get() == 1) {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.write(payload, 0, deliveredBeforeClose)
                exchange.responseBody.flush()
                // Closing early leaves the declared Content-Length unsatisfied.
            } else {
                serveRange(exchange)
            }
        }
        val target = File(workDir, "interrupted.zip")
        val client = ResumeHttp(
            allowedHosts = setOf("127.0.0.1"),
            backoffMs = listOf(5, 5, 5, 5),
            progressIntervalNanos = 0,
            requireHttps = false,
        )
        runBlocking { client.fetch(url(), target, payload.size.toLong()) { } }

        // The first request was the interrupted one; the client's retry must
        // carry the exact offset of the bytes it kept on disk.
        val observed = rangeRequests.toList()
        assertTrue("expected at least two requests, got $observed", observed.size >= 2)
        assertEquals("bytes=$deliveredBeforeClose-", observed[1])
        assertArrayEquals(payload, target.readBytes())
    }

    @Test
    fun serverThatIgnoresRangeStillProducesCorrectFile() {
        behavior = { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.write(payload)
        }
        val target = File(workDir, "ignored-range.zip")
        // Seed a stale partial so the first attempt must ask for a range.
        target.writeBytes(payload.copyOfRange(0, 50_000))
        fetchInto(target)
        assertArrayEquals(payload, target.readBytes())
        // Break caught: the client must have asked (so a Range-capable server
        // can resume) and must have restarted within the same attempt when
        // the answer was a full 200 instead of a 206 slice.
        assertEquals("bytes=50000-", rangeRequests.peek())
        assertEquals(1, requestCount.get())
    }

    @Test
    fun completeCachedFileSkipsTheNetworkEntirely() {
        val target = File(workDir, "cached.zip")
        target.writeBytes(payload)
        val progress = fetchInto(target)
        // Break caught: re-downloading a finished archive wastes the cache
        // the user was promised; a single progress report and no requests.
        assertEquals(0, requestCount.get())
        assertEquals(listOf(payload.size.toLong()), progress)
    }

    @Test
    fun permanentHttpFailureDoesNotRetry() {
        behavior = { exchange ->
            exchange.sendResponseHeaders(404, -1)
        }
        val target = File(workDir, "missing.zip")
        try {
            fetchInto(target)
            fail("expected FatalDownloadFailure")
        } catch (expected: FatalDownloadFailure) {
            assertTrue(expected.message!!.contains("404"))
        }
        // Break caught: retrying a permanent status multiplies load and
        // delays the user-visible error for nothing.
        assertEquals(1, requestCount.get())
    }

    @Test
    fun fiveHundredRetriesUntilBackoffBudgetIsExhausted() {
        behavior = { exchange ->
            exchange.sendResponseHeaders(503, -1)
        }
        val target = File(workDir, "flaky.zip")
        try {
            fetchInto(target)
            fail("expected RetryableDownloadFailure")
        } catch (expected: RetryableDownloadFailure) {
            assertTrue(expected.message!!.contains("503"))
        }
        // One initial attempt plus four configured retries.
        assertEquals(5, requestCount.get())
    }

    @Test
    fun oversizedStalePartialIsTruncatedBeforeRefetch() {
        behavior = { exchange -> serveRange(exchange) }
        val target = File(workDir, "oversized.zip")
        target.writeBytes(payload + ByteArray(64) { 0x7f }) // stale bytes past the resource
        fetchInto(target)
        // Break caught: resuming from an offset beyond the resource would
        // either416-loop or produce a file nobody can verify.
        assertArrayEquals(payload, target.readBytes())
        assertEquals(null, rangeRequests.peek()) // truncated to a fresh request
        assertEquals(1, requestCount.get())
    }
}
