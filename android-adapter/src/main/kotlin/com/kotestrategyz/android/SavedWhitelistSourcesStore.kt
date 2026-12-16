package com.kotestrategyz.android

import android.content.Context
import android.util.AtomicFile
import com.kotestrategyz.core.WhitelistSource
import com.kotestrategyz.core.WhitelistSourceRegistry
import com.kotestrategyz.core.WhitelistSourceTier
import com.kotestrategyz.core.WhitelistPurpose
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.nio.charset.StandardCharsets

/** Public source metadata only; credentials are forbidden by the core HTTPS URL validator. */
object SavedWhitelistSourcesStore {
    private const val FILE_NAME = "ksz-whitelist-sources-v1.json"
    private const val MAX_FILE_BYTES = 256 * 1024
    private const val MAX_SOURCES = 100
    private val lock = Any()

    fun list(context: Context): List<WhitelistSource> = synchronized(lock) {
        readAll(context)
    }

    fun upsertCommunity(context: Context, source: WhitelistSource): Boolean = synchronized(lock) {
        require(source.tier == WhitelistSourceTier.COMMUNITY) { "USER_SOURCE_MUST_REMAIN_COMMUNITY" }
        WhitelistSourceRegistry(listOf(source))
        val sources = readAll(context).toMutableList()
        val index = sources.indexOfFirst { it.id == source.id }
        if (index >= 0) sources[index] = source else {
            check(sources.size < MAX_SOURCES) { "WHITELIST_SOURCE_LIMIT_REACHED" }
            sources += source
        }
        persist(context, sources)
        true
    }

    fun delete(context: Context, sourceId: String): Boolean = synchronized(lock) {
        val sources = readAll(context).toMutableList()
        val removed = sources.removeAll { it.id == sourceId }
        if (removed) persist(context, sources)
        removed
    }

    private fun readAll(context: Context): List<WhitelistSource> {
        val atomic = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))
        val bytes = try {
            atomic.openRead().use { it.readBytes() }
        } catch (_: FileNotFoundException) {
            return emptyList()
        }
        require(bytes.size <= MAX_FILE_BYTES) { "WHITELIST_SOURCE_STORE_TOO_LARGE" }
        val json = JSONArray(String(bytes, StandardCharsets.UTF_8))
        require(json.length() <= MAX_SOURCES) { "WHITELIST_SOURCE_STORE_LIMIT" }
        val sources = ArrayList<WhitelistSource>(json.length())
        val sourceIds = HashSet<String>(json.length())
        for (index in 0 until json.length()) {
            val item = json.getJSONObject(index)
            val source = WhitelistSource(
                id = item.getString("id"),
                name = item.getString("name"),
                manifestUrl = item.getString("url"),
                maintainer = item.getString("maintainer"),
                license = item.getString("license"),
                tier = WhitelistSourceTier.valueOf(item.getString("tier")),
                format = com.kotestrategyz.core.WhitelistSourceFormat.valueOf(item.getString("format")),
                enabled = item.optBoolean("enabled", true),
                expectedSha256 = item.optString("sha256").takeIf { it.isNotBlank() },
                purpose = runCatching { WhitelistPurpose.valueOf(item.optString("purpose", "UNCLASSIFIED")) }
                    .getOrDefault(WhitelistPurpose.UNCLASSIFIED),
            )
            require(source.tier == WhitelistSourceTier.COMMUNITY) { "USER_SOURCE_TIER_INVALID" }
            require(sourceIds.add(source.id)) { "WHITELIST_SOURCE_DUPLICATE" }
            WhitelistSourceRegistry(listOf(source))
            sources += source
        }
        return sources
    }

    private fun persist(context: Context, sources: List<WhitelistSource>) {
        require(sources.size <= MAX_SOURCES) { "WHITELIST_SOURCE_STORE_LIMIT" }
        val json = JSONArray()
        sources.forEach { source ->
            require(source.tier == WhitelistSourceTier.COMMUNITY) { "USER_SOURCE_MUST_REMAIN_COMMUNITY" }
            WhitelistSourceRegistry(listOf(source))
            json.put(JSONObject()
                .put("id", source.id)
                .put("name", source.name)
                .put("url", source.manifestUrl)
                .put("maintainer", source.maintainer)
                .put("license", source.license)
                .put("tier", source.tier.name)
                .put("format", source.format.name)
                .put("enabled", source.enabled)
                .put("sha256", source.expectedSha256 ?: "")
                .put("purpose", source.purpose.name))
        }
        val bytes = json.toString().toByteArray(StandardCharsets.UTF_8)
        require(bytes.size <= MAX_FILE_BYTES) { "WHITELIST_SOURCE_STORE_TOO_LARGE" }
        val atomic = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
    }
}
