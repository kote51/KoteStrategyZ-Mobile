package com.kotestrategyz.core

import java.net.IDN
import java.util.Locale

/**
 * Conservative domain-to-service classifier for the future SOCKS/TUN router.
 *
 * It deliberately uses DNS hostnames and label-boundary suffix matching;
 * substring matching is unsafe (e.g. notyoutube.com must not match YouTube).
 * Unknown and IP-literal destinations remain unclassified for safe fallback.
 */
class ServiceHostClassifier(
    domains: Map<ServiceId, Set<String>> = DEFAULT_DOMAINS,
) {
    private val normalized = domains.mapValues { (_, hosts) ->
        hosts.mapNotNull(::normalizeHost).toSet()
    }

    fun classify(host: String?): ServiceId? {
        val candidate = normalizeHost(host) ?: return null
        return ServiceId.values().firstOrNull { service ->
            normalized[service].orEmpty().any { suffix ->
                candidate == suffix || candidate.endsWith(".$suffix")
            }
        }
    }

    private fun normalizeHost(host: String?): String? {
        if (host.isNullOrBlank()) return null
        val trimmed = host.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (trimmed.isBlank() || trimmed.any { it.isWhitespace() }) return null
        if (trimmed.startsWith("[") || trimmed.contains(':')) return null
        if (trimmed.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))) return null
        return runCatching { IDN.toASCII(trimmed, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() && it.length <= 253 }
    }

    companion object {
        val DEFAULT_DOMAINS: Map<ServiceId, Set<String>> = mapOf(
            ServiceId.YOUTUBE to setOf(
                "youtube.com", "youtube-nocookie.com", "youtu.be",
                "googlevideo.com", "ytimg.com", "youtubei.googleapis.com",
            ),
            ServiceId.DISCORD to setOf(
                "discord.com", "discordapp.com", "discord.gg",
                "discord.media", "discordapp.net",
            ),
            ServiceId.TELEGRAM to setOf(
                "telegram.org", "t.me", "telegram.me", "telegram.dog",
                "telegra.ph", "telesco.pe", "tdesktop.com", "graph.org",
            ),
            ServiceId.INSTAGRAM to setOf(
                "instagram.com", "cdninstagram.com", "ig.me",
            ),
            ServiceId.TIKTOK to setOf(
                "tiktok.com", "tiktokcdn.com", "tiktokv.com", "byteoversea.com",
                "ibytedtos.com", "musical.ly",
            ),
            ServiceId.X to setOf("x.com", "twitter.com", "twimg.com", "t.co"),
            ServiceId.FACEBOOK to setOf(
                "facebook.com", "fb.com", "fbcdn.net", "fbsbx.com", "messenger.com",
            ),
            ServiceId.WHATSAPP to setOf("whatsapp.com", "whatsapp.net"),
            ServiceId.TWITCH to setOf("twitch.tv", "twitchcdn.net", "ttvnw.net", "jtvnw.net"),
            ServiceId.SPOTIFY to setOf(
                "spotify.com", "scdn.co", "spotifycdn.com", "spotify.net",
            ),
            ServiceId.ROBLOX to setOf("roblox.com", "rbxcdn.com", "rbx.com"),
            ServiceId.OPENAI to setOf(
                "chatgpt.com", "openai.com", "oaistatic.com", "oaiusercontent.com",
            ),
            ServiceId.GEMINI to setOf(
                "gemini.google.com", "ai.google.dev", "generativelanguage.googleapis.com",
            ),
            ServiceId.CLAUDE to setOf(
                "claude.ai", "anthropic.com", "claudeusercontent.com",
            ),
            ServiceId.PERPLEXITY to setOf("perplexity.ai", "pplx.ai"),
            ServiceId.GROK to setOf("grok.com", "x.ai"),
            ServiceId.DEEPSEEK to setOf("deepseek.com", "deepseek.ai"),
            ServiceId.YOUTUBE to setOf("youtube.com", "youtu.be", "youtube-nocookie.com", "googlevideo.com", "ytimg.com", "youtubei.googleapis.com"),
            ServiceId.DISCORD to setOf("discord.com", "discordapp.com", "discord.gg", "discord.media", "discordapp.net", "discordcdn.com"),
            ServiceId.TELEGRAM to setOf("telegram.org", "t.me", "telegram.me", "telegram.dog", "telegra.ph", "tdesktop.com", "tg.dev", "telesco.pe", "graph.org"),
            ServiceId.INSTAGRAM to setOf("instagram.com", "cdninstagram.com", "ig.me"),
            ServiceId.TIKTOK to setOf("tiktok.com", "tiktokcdn.com", "tiktokv.com", "byteoversea.com", "ibytedtos.com", "musical.ly"),
            ServiceId.X to setOf("x.com", "twitter.com", "twimg.com", "t.co"),
            ServiceId.FACEBOOK to setOf("facebook.com", "fb.com", "fbcdn.net", "fbsbx.com", "messenger.com"),
            ServiceId.WHATSAPP to setOf("whatsapp.com", "whatsapp.net"),
            ServiceId.TWITCH to setOf("twitch.tv", "twitchcdn.net", "ttvnw.net", "jtvnw.net"),
            ServiceId.SPOTIFY to setOf("spotify.com", "scdn.co", "spotifycdn.com", "spotify.net"),
            ServiceId.ROBLOX to setOf("roblox.com", "rbxcdn.com", "rbx.com"),
            ServiceId.OPENAI to setOf("chatgpt.com", "openai.com", "oaistatic.com", "oaiusercontent.com"),
            ServiceId.GEMINI to setOf("gemini.google.com", "ai.google.dev", "generativelanguage.googleapis.com"),
            ServiceId.CLAUDE to setOf("claude.ai", "anthropic.com", "claudeusercontent.com"),
            ServiceId.PERPLEXITY to setOf("perplexity.ai", "pplx.ai"),
            ServiceId.GROK to setOf("grok.com", "x.ai"),
            ServiceId.DEEPSEEK to setOf("deepseek.com", "deepseek.ai"),
            ServiceId.THREADS to setOf("threads.net", "threads.com"),
            ServiceId.LINKEDIN to setOf("linkedin.com", "licdn.com", "lnkd.in"),
            ServiceId.REDDIT to setOf("reddit.com", "redd.it", "redditmedia.com", "redditstatic.com"),
            ServiceId.SNAPCHAT to setOf("snapchat.com", "sc-cdn.net", "snapkit.com", "snap.com"),
            ServiceId.PINTEREST to setOf("pinterest.com", "pinimg.com", "pin.it"),
            ServiceId.SIGNAL to setOf("signal.org", "signal.me", "signal.art"),
            ServiceId.VIBER to setOf("viber.com", "viber.me", "vb.me"),
            ServiceId.VIMEO to setOf("vimeo.com", "vimeocdn.com"),
        )
    }
}
