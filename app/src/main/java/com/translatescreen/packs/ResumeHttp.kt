package com.translatescreen.packs

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Transient network failure: safe to retry, partial bytes stay on disk. */
internal class RetryableDownloadFailure(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Permanent failure (bad status, size mismatch): retrying cannot succeed. */
internal class FatalDownloadFailure(message: String) : IOException(message)

/**
 * Pure RFC 7233 resume decisions, kept free of Android and network types so
 * the corruption-sensitive branches are unit-testable on the JVM.
 */
internal object ResumePolicy {
    /** Open-ended range from [offset] to end of resource; none for a fresh file. */
    fun rangeHeader(offset: Long): String? {
        require(offset >= 0) { "Negative resume offset" }
        return if (offset > 0) "bytes=$offset-" else null
    }

    /** Start offset of `bytes <start>-<end>/<total|*>`, or null when malformed. */
    fun contentRangeStart(value: String?): Long? {
        val trimmed = value?.trim() ?: return null
        val match = Regex("""^bytes\s+(\d+)-(\d+)/(\d+|\*)$""").matchEntire(trimmed) ?: return null
        val start = match.groupValues[1].toLong()
        val end = match.groupValues[2].toLong()
        if (end < start) return null
        return start
    }

    sealed interface Plan {
        /** Truncate the local file and write the response from byte zero. */
        data class WriteFromStart(val offset: Long) : Plan
        /** Append the response after the local [offset] bytes. */
        data class Append(val offset: Long) : Plan
        /** Give up: the response cannot produce a correct archive. */
        data class Fail(val reason: String) : Plan
    }

    /**
     * Decides how to consume a response given the local partial length.
     * Appending a 206 whose start does not match the local offset would
     * silently corrupt the archive, so any mismatch restarts instead.
     */
    fun plan(status: Int, localOffset: Long, contentRangeStart: Long?): Plan = when {
        status == 206 && localOffset > 0 && contentRangeStart == localOffset -> Plan.Append(localOffset)
        status == 206 && localOffset == 0L && contentRangeStart == 0L -> Plan.WriteFromStart(0)
        status == 206 -> Plan.Fail("unexpected Content-Range for offset $localOffset")
        status == 200 -> Plan.WriteFromStart(0)
        status == 416 && localOffset > 0 -> Plan.WriteFromStart(0)
        else -> Plan.Fail("HTTP $status")
    }
}

/**
 * Resumable asset downloader for pack archives.
 *
 * Contract:
 * - Writes exactly [expectedBytes] bytes to [output] or throws.
 * - Existing partial bytes are resumed with `Range: bytes=<n>-`; a server
 *   that ignores Range restarts the file instead of splicing it.
 * - Transient failures (I/O, 5xx) are retried with a bounded backoff and
 *   the partial file is kept; permanent statuses fail immediately.
 * - A file that already holds [expectedBytes] returns without touching
 *   the network, so a finished download is never fetched twice.
 * - Only HTTPS hosts in [allowedHosts] are contacted, including after the
 *   manual redirect hops this client performs.
 * - Cancellation (coroutine) aborts immediately and keeps the partial file.
 */
internal class ResumeHttp(
    private val allowedHosts: Set<String>,
    private val backoffMs: List<Long> = listOf(500, 1_000, 2_000, 4_000),
    private val progressIntervalNanos: Long = 500_000_000L,
    /**
     * Production callers keep this true: only HTTPS on port 443 is accepted.
     * The JVM tests point at a loopback plain-HTTP server and opt out.
     */
    private val requireHttps: Boolean = true,
) {
    init {
        require(backoffMs.isNotEmpty()) { "At least one retry delay is required" }
    }

    suspend fun fetch(url: String, output: File, expectedBytes: Long, onProgress: (Long) -> Unit) {
        require(expectedBytes in 1..2L * 1024 * 1024 * 1024) { "Pack size outside supported bounds" }
        if (output.length() == expectedBytes) {
            onProgress(expectedBytes)
            return
        }
        if (output.length() > expectedBytes) output.delete()

        var attempt = 0
        while (true) {
            try {
                attemptOnce(url, output, expectedBytes, onProgress)
                return
            } catch (failure: FatalDownloadFailure) {
                output.delete()
                throw failure
            } catch (failure: RetryableDownloadFailure) {
                if (attempt >= backoffMs.size) throw failure
                delay(backoffMs[attempt])
                attempt++
            } catch (failure: IOException) {
                if (attempt >= backoffMs.size) {
                    throw RetryableDownloadFailure("Download interrupted after $attempt retries: ${failure.message}", failure)
                }
                delay(backoffMs[attempt])
                attempt++
            }
        }
    }

    private suspend fun attemptOnce(url: String, output: File, expectedBytes: Long, onProgress: (Long) -> Unit) {
        val existing = output.length()
        require(existing <= expectedBytes) { "Stale partial larger than the pack" }
        val rangeHeader = ResumePolicy.rangeHeader(existing)
        val connection = openFollow(url, rangeHeader)
        try {
            val status = connection.responseCode
            if (status in 500..599) throw RetryableDownloadFailure("Pack download failed (HTTP $status)")
            val plan = ResumePolicy.plan(
                status,
                existing,
                ResumePolicy.contentRangeStart(connection.getHeaderField("Content-Range")),
            )
            val append = when (plan) {
                is ResumePolicy.Plan.Fail -> throw FatalDownloadFailure("Pack download failed (${plan.reason})")
                is ResumePolicy.Plan.WriteFromStart -> false
                is ResumePolicy.Plan.Append -> true
            }
            val resumeOffset = if (append) existing else 0L
            val contentLength = connection.contentLengthLong
            if (contentLength > 0 && resumeOffset + contentLength != expectedBytes) {
                throw FatalDownloadFailure("Pack size differs from catalog")
            }

            var received = resumeOffset
            var lastProgressAt = Long.MIN_VALUE / 2
            FileOutputStream(output, append).use { file ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = try {
                            input.read(buffer)
                        } catch (failure: IOException) {
                            throw RetryableDownloadFailure("Connection lost after $received bytes", failure)
                        }
                        if (read < 0) break
                        received += read
                        if (received > expectedBytes) throw FatalDownloadFailure("Pack exceeds declared size")
                        file.write(buffer, 0, read)
                        val now = System.nanoTime()
                        if (now - lastProgressAt >= progressIntervalNanos || received == expectedBytes) {
                            onProgress(received)
                            lastProgressAt = now
                        }
                    }
                }
                file.fd.sync()
            }
            if (received < expectedBytes) {
                throw RetryableDownloadFailure("Connection closed after $received of $expectedBytes bytes")
            }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Opens [address] following at most five HTTPS redirects, validating
     * every hop against [allowedHosts] and attaching the Range header to
     * each attempt before the response is read.
     */
    private fun openFollow(address: String, rangeHeader: String?): HttpURLConnection {
        var url = URL(address)
        repeat(6) { hop ->
            val protocolOk = if (requireHttps) {
                url.protocol == "https" && url.port in setOf(-1, 443)
            } else {
                url.protocol in setOf("http", "https")
            }
            require(protocolOk && url.host.lowercase(Locale.ROOT) in allowedHosts) { "Unapproved download host" }
            val connection = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "TranslateYourScreen/0.1")
                if (rangeHeader != null) setRequestProperty("Range", rangeHeader)
            }
            val code = try {
                connection.responseCode
            } catch (failure: java.io.IOException) {
                connection.disconnect()
                throw failure
            }
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                require(!location.isNullOrBlank() && hop < 5) { "Too many or malformed pack-server redirects" }
                url = URL(url, location)
            } else return connection
        }
        error("Too many pack-server redirects")
    }
}
