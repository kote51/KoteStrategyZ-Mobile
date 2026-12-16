package com.kotestrategyz.android

import com.kotestrategyz.core.ReleaseChannel
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

internal data class KszPublishedAsset(
    val name: String,
    val sizeBytes: Long,
    val sha256: String?,
)

internal data class KszPublishedRelease(
    val tag: String,
    val title: String,
    val channel: ReleaseChannel,
    val publishedAtEpochMs: Long?,
    val notes: String,
    val releasePageUrl: String?,
    val apkAssets: List<KszPublishedAsset>,
)

internal class KszReleaseLookupException(val reasonCode: String) : Exception(reasonCode)

/**
 * Read-only GitHub Releases client. It never downloads APKs or persists remote URLs.
 * Stable is GitHub's non-prerelease channel; Preview is GitHub's prerelease channel.
 */
internal object KszGitHubReleaseRepository {
    private const val API_URL =
        "https://api.github.com/repos/kote51/KoteStrategyZ-Mobile/releases?per_page=100"
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    private const val MAX_RELEASES = 50
    private const val MAX_ASSETS_PER_RELEASE = 100
    private val sha256Pattern = Regex("(?i)^sha256:([a-f0-9]{64})$")

    fun fetch(channel: ReleaseChannel): List<KszPublishedRelease> {
        val connection = (URL(API_URL).openConnection() as HttpsURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "KoteStrategyZ-Android")
        }
        try {
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) {
                throw KszReleaseLookupException(
                    when (status) {
                        403, 429 -> "GITHUB_RATE_LIMITED"
                        in 500..599 -> "GITHUB_UNAVAILABLE"
                        else -> "GITHUB_HTTP_ERROR"
                    },
                )
            }
            val bytes = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8_192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_RESPONSE_BYTES) {
                        throw KszReleaseLookupException("GITHUB_RESPONSE_TOO_LARGE")
                    }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            val json = JSONArray(String(bytes, Charsets.UTF_8))
            val releases = ArrayList<KszPublishedRelease>()
            val seenTags = HashSet<String>()
            for (index in 0 until minOf(json.length(), MAX_RELEASES * 2)) {
                val item = json.optJSONObject(index) ?: continue
                if (item.optBoolean("draft", true)) continue
                val isPreview = item.optBoolean("prerelease", false)
                val releaseChannel = if (isPreview) ReleaseChannel.PREVIEW else ReleaseChannel.STABLE
                if (releaseChannel != channel) continue
                val tag = item.optString("tag_name").takeIf {
                    it.isNotBlank() && it.length <= 128 && it.matches(Regex("[A-Za-z0-9._-]+"))
                } ?: continue
                if (!seenTags.add(tag)) continue
                val assetsJson = item.optJSONArray("assets") ?: JSONArray()
                val assets = ArrayList<KszPublishedAsset>()
                for (assetIndex in 0 until minOf(assetsJson.length(), MAX_ASSETS_PER_RELEASE)) {
                    val asset = assetsJson.optJSONObject(assetIndex) ?: continue
                    val name = asset.optString("name")
                    if (name.length !in 5..160 || !name.endsWith(".apk", ignoreCase = true) ||
                        name.contains('/') || name.contains('\\') || name.contains("://")) continue
                    val digest = sha256Pattern.matchEntire(asset.optString("digest"))
                        ?.groupValues?.get(1)?.lowercase()
                    assets += KszPublishedAsset(
                        name = name,
                        sizeBytes = asset.optLong("size", 0L).coerceAtLeast(0L),
                        sha256 = digest,
                    )
                }
                val htmlUrl = item.optString("html_url").takeIf { value ->
                    runCatching {
                        val uri = java.net.URI(value)
                        uri.scheme == "https" && uri.host == "github.com" &&
                            uri.path.startsWith("/kote51/KoteStrategyZ-Mobile/releases/tag/")
                    }.getOrDefault(false)
                }
                val publishedAt = item.optString("published_at").takeIf { it.isNotBlank() }
                    ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                releases += KszPublishedRelease(
                    tag = tag,
                    title = item.optString("name").takeIf { it.isNotBlank() } ?: tag,
                    channel = releaseChannel,
                    publishedAtEpochMs = publishedAt,
                    notes = item.optString("body").take(20_000),
                    releasePageUrl = htmlUrl,
                    apkAssets = assets,
                )
                if (releases.size >= MAX_RELEASES) break
            }
            return releases.sortedWith(
                compareByDescending<KszPublishedRelease> { it.publishedAtEpochMs ?: Long.MIN_VALUE }
                    .thenBy { it.tag },
            )
        } catch (error: KszReleaseLookupException) {
            throw error
        } catch (_: java.net.SocketTimeoutException) {
            throw KszReleaseLookupException("GITHUB_TIMEOUT")
        } catch (_: java.io.IOException) {
            throw KszReleaseLookupException("GITHUB_IO_ERROR")
        } catch (_: Exception) {
            throw KszReleaseLookupException("GITHUB_RESPONSE_INVALID")
        } finally {
            connection.disconnect()
        }
    }
}
