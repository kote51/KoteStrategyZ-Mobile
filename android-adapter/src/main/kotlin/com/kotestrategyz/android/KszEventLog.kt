package com.kotestrategyz.android

import android.content.Context
import java.io.File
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
    private const val MAX_BYTES = 512 * 1024
    private const val KEEP_BYTES = 384 * 1024
    private val lock = Any()
    private val timestamp = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US)
    }
    private val allowedKeys = setOf("service", "result", "reason", "port", "mode", "component")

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
            append(timestamp.get().format(Date()))
            append(" [").append(safeLevel).append("] ")
            append(safeEvent)
            if (safeDetails.isNotEmpty()) append(' ').append(safeDetails)
            append('\n')
        }
        synchronized(lock) {
            runCatching {
                val file = File(context.applicationContext.filesDir, FILE_NAME)
                file.parentFile?.mkdirs()
                if (file.exists() && file.length() + line.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
                    val old = file.readBytes()
                    val tail = old.takeLast(KEEP_BYTES).toByteArray()
                    file.writeBytes(tail)
                }
                file.appendText(line, Charsets.UTF_8)
            }
        }
    }

    fun read(context: Context): String = synchronized(lock) {
        runCatching {
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            if (file.isFile) file.readText(Charsets.UTF_8) else ""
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
