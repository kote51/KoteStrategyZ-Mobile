package com.kotestrategyz.android

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Bounded event journal plus a replace-in-place snapshot of the latest diagnostics.
 *
 * Only fixed event names and allow-listed scalar metadata are persisted.
 * Config text, keys, credentials, profile arguments and exception messages
 * are intentionally never accepted by this API.
 */
object KszEventLog {
    private const val FILE_NAME = "ksz-events.log"
    private const val LATEST_REPORT_FILE_NAME = "ksz-latest-diagnostics.txt"
    private const val MAX_BYTES = 128 * 1024
    private const val KEEP_BYTES = 96 * 1024
    private const val MAX_REPORT_BYTES = 48 * 1024
    private val lock = Any()
    private val allowedKeys = setOf(
        "service", "result", "reason", "port", "mode", "component", "attempt",
        "endpoint", "transport", "network", "duration_ms", "dc", "phase",
        "detail", "wait_ms", "failures", "retry_in_ms", "suppressed",
        "address", "family", "ipv4_count", "ipv6_ignored", "argument_count",
        "handshake_age_s", "uptime_ms", "cause", "stage",
        "event", "vpn_candidates", "session", "session_ids", "exact_matches", "source_address", "source", "vpn_address_count"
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
            append('\\n')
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
                            val firstNewline = tail.indexOf('\\n'.code.toByte())
                            val cleanTail = if (firstNewline >= 0 && firstNewline + 1 < tail.size) {
                                tail.copyOfRange(firstNewline + 1, tail.size)
                            } else {
                                ByteArray(0)
                            }
                            raf.setLength(0)
                            raf.write(cleanTail)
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

    /** Replace the previous diagnostics snapshot; never append stale reports. */
    fun replaceLatestReport(context: Context, report: String) {
        synchronized(lock) {
            runCatching {
                val directory = context.applicationContext.filesDir
                directory.mkdirs()
                val target = File(directory, LATEST_REPORT_FILE_NAME)
                val temporary = File(directory, "$LATEST_REPORT_FILE_NAME.tmp")
                val bytes = report.toByteArray(Charsets.UTF_8)
                val bounded = if (bytes.size <= MAX_REPORT_BYTES) bytes else {
                    val tail = bytes.copyOfRange(bytes.size - MAX_REPORT_BYTES, bytes.size)
                    val newline = tail.indexOf('\\n'.code.toByte())
                    if (newline >= 0 && newline + 1 < tail.size) tail.copyOfRange(newline + 1, tail.size) else tail
                }
                temporary.writeBytes(bounded)
                if (target.exists() && !target.delete()) {
                    throw IllegalStateException("Could not replace previous diagnostics report")
                }
                if (!temporary.renameTo(target)) {
                    target.writeBytes(bounded)
                    temporary.delete()
                }
            }
        }
    }

    /** Remove the previous snapshot as soon as a new diagnostic run starts. */
    fun clearLatestReport(context: Context) {
        synchronized(lock) {
            runCatching {
                File(context.applicationContext.filesDir, LATEST_REPORT_FILE_NAME).delete()
                File(context.applicationContext.filesDir, "$LATEST_REPORT_FILE_NAME.tmp").delete()
            }
        }
    }

    fun readLatestReport(context: Context): String = synchronized(lock) {
        runCatching {
            val file = File(context.applicationContext.filesDir, LATEST_REPORT_FILE_NAME)
            if (!file.isFile) return@synchronized ""
            val bytes = file.readBytes().takeLast(MAX_REPORT_BYTES).toByteArray()
            String(bytes, Charsets.UTF_8)
        }.getOrDefault("")
    }

    /** Returns only Telegram relay events for safe sharing. */
    fun readMtProto(context: Context): String = read(context)
        .lineSequence()
        .filter { it.substringAfter("] ", "").startsWith("mtproto_") }
        .joinToString("\\n")
        .let { if (it.isBlank()) "" else "$it\\n" }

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
            .replace(Regex("(?i)(private.?key|preshared.?key|password|token|secret|authorization)\\\\s*[:=]\\\\s*\\\\S+"), "$1=[REDACTED]")
            .replace(Regex("[^A-Za-z0-9_.:/-]"), "_")
            .take(maxLength)
        return normalized.ifBlank { "unknown" }
    }
}
