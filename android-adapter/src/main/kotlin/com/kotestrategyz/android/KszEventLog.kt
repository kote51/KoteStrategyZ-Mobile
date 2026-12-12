package com.kotestrategyz.android

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Small append-only application event journal.
 *
 * Only fixed event names and allow-listed scalar metadata are persisted.
 * Config text, keys, credentials, profile arguments and exception messages
 * are intentionally never accepted by this API.
 */
object KszEventLog {
    private const val FILE_NAME = "ksz-events.log"
    private const val MAX_BYTES = 128 * 1024
    private const val KEEP_BYTES = 96 * 1024
    private const val LATEST_REPORT_FILE = "network-latest.txt"
    private val lock = Any()
    private val allowedKeys = setOf(
        "service", "result", "reason", "port", "mode", "component", "attempt",
        "endpoint", "transport", "network", "duration_ms", "dc", "phase",
        "detail", "wait_ms", "waited_ms", "remaining_ms", "failures", "retry_in_ms", "suppressed",
        "address", "family", "ipv4_count", "ipv6_ignored", "argument_count", "bind_vpn", "tls_profile", "host",
        "handshake_age_s", "uptime_ms", "cause", "stage",
        "event", "kind", "validated", "vpn_candidates", "session", "session_ids", "exact_matches", "source_address", "source", "vpn_address_count", "bytes", "expected_bytes", "received_bytes", "elapsed_ms", "timeout_ms", "candidate_host", "candidate_ip", "tls_protocol", "sni", "http_status", "code", "reason", "after_bytes"
    )

    fun record(
        context: Context,
        event: String,
        level: String = "INFO",
        details: Map<String, String> = emptyMap(),
    ) {
        val safeEvent = safeToken(event, 48)
        val safeLevel = safeToken(level.uppercase(Locale.ROOT), 8)
        val safeDetails = details.entries
            .filter { it.key in allowedKeys }
            .sortedBy { it.key }
            .joinToString(" ") { (key, value) -> "$key=${safeToken(value, 80)}" }
        val line = buildString {
            append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date()))
            append(" [").append(safeLevel).append("] ")
            append(safeEvent)
            if (safeDetails.isNotEmpty()) append(' ').append(safeDetails)
            append('\n')
        }
        synchronized(lock) {
            runCatching {
                val file = File(context.applicationContext.filesDir, FILE_NAME)
                file.parentFile?.mkdirs()
                RandomAccessFile(file, "rw").use { raf ->
                    val channel = raf.channel
                    val fileLock = channel.lock()
                    try {
                        val bytes = line.toByteArray(Charsets.UTF_8)
                        if (raf.length() + bytes.size > MAX_BYTES) {
                            val keep = minOf(raf.length(), KEEP_BYTES.toLong()).toInt()
                            val tail = ByteArray(keep)
                            raf.seek(raf.length() - keep)
                            raf.readFully(tail)
                            // Drop a partial first line after truncation.
                            val firstLineEnd = tail.indexOf('\n'.code.toByte())
                            val start = if (firstLineEnd >= 0) firstLineEnd + 1 else tail.size
                            raf.setLength(0)
                            if (start < tail.size) raf.write(tail, start, tail.size - start)
                        }
                        raf.seek(raf.length())
                        raf.write(bytes)
                    } finally {
                        fileLock.release()
                    }
                }
            }
        }
    }

    /**
     * Atomically replaces the previous diagnostic snapshot. This is a
     * single current-state document, not an accumulating history file.
     */
    fun writeLatestReport(context: Context, report: String) {
        synchronized(lock) {
            val atomicFile = AtomicFile(File(context.applicationContext.filesDir, LATEST_REPORT_FILE))
            var stream: java.io.FileOutputStream? = null
            try {
                stream = atomicFile.startWrite()
                stream.write(report.take(256 * 1024).toByteArray(Charsets.UTF_8))
                atomicFile.finishWrite(stream)
                stream = null
            } catch (_: Exception) {
                if (stream != null) atomicFile.failWrite(stream)
            }
        }
    }


    /**
     * Adds or replaces one named section in the shared diagnostics snapshot.
     * Re-running a probe replaces its previous section instead of growing the
     * report indefinitely. The whole update is atomic and bounded.
     */
    fun appendLatestReportSection(context: Context, heading: String, section: String) {
        synchronized(lock) {
            val atomicFile = AtomicFile(File(context.applicationContext.filesDir, LATEST_REPORT_FILE))
            val current = runCatching {
                atomicFile.openRead().bufferedReader(Charsets.UTF_8).use { it.readText().take(256 * 1024) }
            }.getOrDefault("")
            val safeHeading = heading.replace(Regex("[^A-Za-z0-9 _-]"), "_").take(64)
            val marker = "\n\n===== $safeHeading =====\n"
            val replacement = marker + section.take(64 * 1024).trimEnd() + "\n"
            val start = current.indexOf(marker)
            val updated = if (start >= 0) {
                val next = current.indexOf("\n\n===== ", start + marker.length)
                if (next >= 0) current.substring(0, start) + replacement + current.substring(next)
                else current.substring(0, start) + replacement
            } else {
                val base = if (current.isBlank()) {
                    "KOTESTRATEGYZ — NETWORK LAB\nВремя формирования: " +
                        SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()) + "\n"
                } else current.trimEnd()
                base + replacement
            }
            val bounded = if (updated.length <= 256 * 1024) updated
                else updated.take(192 * 1024) + updated.takeLast(64 * 1024)
            var stream: java.io.FileOutputStream? = null
            try {
                stream = atomicFile.startWrite()
                stream.write(bounded.toByteArray(Charsets.UTF_8))
                atomicFile.finishWrite(stream)
                stream = null
            } catch (_: Exception) {
                if (stream != null) atomicFile.failWrite(stream)
            }
        }
    }

    /** Reads the last completed snapshot; its own timestamp identifies its age. */
    fun readLatestReport(context: Context): String = synchronized(lock) {
        runCatching {
            val atomicFile = AtomicFile(File(context.applicationContext.filesDir, LATEST_REPORT_FILE))
            atomicFile.openRead().bufferedReader(Charsets.UTF_8).use { it.readText().take(256 * 1024) }
        }.getOrDefault("")
    }

    /** Returns only Telegram relay events for safe sharing. */
    fun readMtProto(context: Context): String = read(context)
        .lineSequence()
        .filter { it.substringAfter("] ", "").startsWith("mtproto_") }
        .joinToString("\n")
        .let { if (it.isBlank()) "" else "$it\n" }

    fun read(context: Context): String = synchronized(lock) {
        runCatching {
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            if (!file.isFile) return@synchronized ""
            RandomAccessFile(file, "r").use { raf ->
                val channel = raf.channel
                val fileLock = channel.lock(0L, Long.MAX_VALUE, true)
                try {
                    val length = minOf(raf.length(), MAX_BYTES.toLong()).toInt()
                    val bytes = ByteArray(length)
                    raf.seek(raf.length() - length)
                    raf.readFully(bytes)
                    String(bytes, Charsets.UTF_8)
                } finally {
                    fileLock.release()
                }
            }
        }.getOrDefault("")
    }

    private fun safeToken(value: String, maxLength: Int): String {
        val normalized = value
            .replace(Regex("(?i)(private.?key|preshared.?key|password|token|secret|authorization)\\s*[:=]\\s*\\S+"), "$1=[REDACTED]")
            .replace(Regex("[^A-Za-z0-9_.:/-]"), "_")
            .take(maxLength)
        return normalized.ifBlank { "unknown" }
    }
}
