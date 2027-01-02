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
    private var sessionHeaderWritten = false
    private val allowedKeys = setOf(
        "service", "result", "reason", "port", "mode", "route", "component", "attempt",
        "endpoint", "transport", "network", "duration_ms", "dc", "phase",
        "detail", "probe_detail", "latency_ms", "max_attempts", "failure_stage", "tcp_elapsed_ms", "tls_elapsed_ms", "tcp_attempts", "wait_ms", "waited_ms", "error_type", "settings_count", "skipped_sensitive", "remaining_ms", "failures", "retry_in_ms", "suppressed",
        "address", "family", "ipv4_count", "ipv6_ignored", "argument_count", "bind_vpn", "tls_profile", "host",
        "handshake_age_s", "uptime_ms", "cause", "stage",
        "event", "kind", "validated", "vpn_candidates", "session", "session_id", "session_ids", "exact_matches", "source_address", "source", "vpn_address_count", "bytes", "expected_bytes", "received_bytes", "elapsed_ms", "timeout_ms", "candidate_host", "candidate_ip", "tls_protocol", "sni", "http_status", "code", "reason", "after_bytes",
        // MTProto relay lifecycle and handshake diagnostics.
        "action", "route_mode", "service_owner", "startup_complete", "start_id",
        "client_port", "secret_configured", "tunnel_up", "ipv6_count", "network_handle", "address_family",
        "sessions_per_sec", "window_ms", "active_sessions", "first_bytes_class", "transport_tag_guess",
        "hold_ms", "consecutive_cycles", "all_addresses_timed_out", "recommendation", "avg_wait_ms", "limit_ms",
        "store_error_class"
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
            .joinToString(" ") { (key, value) -> "$key=${safeToken(value, if (key == "cause") 512 else 80)}" }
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
                        val payload = if (sessionHeaderWritten) line else buildSessionHeader(context) + line
                        val bytes = payload.toByteArray(Charsets.UTF_8)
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
                        sessionHeaderWritten = true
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
        .filter { it.startsWith("build=") || it.substringAfter("] ", "").startsWith("mtproto_") }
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

    /** Clears the bounded event journal. */
    fun clear(context: Context): Boolean = synchronized(lock) {
        runCatching {
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            if (file.isFile) {
                RandomAccessFile(file, "rw").use { raf ->
                    val fileLock = raf.channel.lock()
                    try {
                        raf.setLength(0L)
                        sessionHeaderWritten = false
                    } finally {
                        fileLock.release()
                    }
                }
            }
            true
        }.getOrDefault(false)
    }

    /** Removes the single persisted diagnostic snapshot. */
    fun clearLatestReport(context: Context): Boolean = synchronized(lock) {
        runCatching {
            AtomicFile(File(context.applicationContext.filesDir, LATEST_REPORT_FILE)).delete()
            true
        }.getOrDefault(false)
    }

    private fun buildSessionHeader(context: Context): String {
        val buildConfig = runCatching {
            Class.forName("io.github.dovecoteescapee.byedpi.BuildConfig")
        }.getOrNull()
        fun buildField(name: String): String = runCatching {
            buildConfig?.getField(name)?.get(null) as? String
        }.getOrNull().orEmpty()
        val version = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
        return "build=${safeToken(buildField("KSZ_BUILD_HASH"), 24)} " +
            "built=${safeToken(buildField("KSZ_BUILD_TIME"), 32)} " +
            "version=${safeToken(version, 48)}\n"
    }

    private fun safeToken(value: String, maxLength: Int): String {
        val normalized = value
            .replace(Regex("(?i)((?:private.?key|preshared.?key|api.?key|access.?key|client.?secret|password|token|secret|authorization|cookie|credential)\\s*[:=]\\s*)\\S+"), "$1[REDACTED]")
            .replace(Regex("(?i)\\bBearer\\s+[A-Za-z0-9._~+/-]+=*"), "Bearer=[REDACTED]")
            .replace(Regex("(?i)([?&](?:access_token|refresh_token|token|api_key|apikey|secret|password|auth)=)[^&#\\s]+"), "$1[REDACTED]")
            .replace(Regex("(?<![0-9])(?:10\\.(?:[0-9]{1,3}\\.){2}[0-9]{1,3}|192\\.168\\.(?:[0-9]{1,3}\\.)[0-9]{1,3}|172\\.(?:1[6-9]|2[0-9]|3[01])\\.(?:[0-9]{1,3})\\.(?:[0-9]{1,3})|169\\.254\\.(?:[0-9]{1,3})\\.(?:[0-9]{1,3}))(?![0-9])"), "[LOCAL_IP]")
            .replace(Regex("[^A-Za-z0-9_.:/-]"), "_")
            .take(maxLength)
        return normalized.ifBlank { "unknown" }
    }
}
