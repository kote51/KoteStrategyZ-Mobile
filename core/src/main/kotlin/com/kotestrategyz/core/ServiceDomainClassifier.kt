package com.kotestrategyz.core

/**
 * Maps an already-extracted hostname (DNS question or TLS SNI) to a service.
 *
 * This class deliberately does not parse packets or decrypt traffic. The VPN
 * data plane must extract a hostname and call classify() before it can route
 * a flow using the returned service.
 */
class ServiceDomainClassifier(
    private val rules: Map<ServiceId, Set<String>> = DEFAULT_RULES,
) {
    private val normalizedRules: Map<ServiceId, Set<String>> =
        rules.mapValues { (_, domains) -> domains.map { normalize(it) }.toSet() }

    fun classify(hostname: String?): ServiceId? {
        val host = hostname?.let(::normalize)?.takeIf { it.isNotEmpty() } ?: return null
        return ServiceId.values().firstOrNull { service ->
            normalizedRules[service].orEmpty().any { domain ->
                host == domain || host.endsWith(".$domain")
            }
        }
    }

    private fun normalize(value: String): String =
        value.trim().trimEnd('.').lowercase()

    companion object {
        val DEFAULT_RULES: Map<ServiceId, Set<String>> = mapOf(
            ServiceId.YOUTUBE to setOf(
                "youtube.com", "youtube-nocookie.com", "youtu.be",
                "googlevideo.com", "ytimg.com", "youtubei.googleapis.com",
                "youtube.googleapis.com",
            ),
            ServiceId.DISCORD to setOf(
                "discord.com", "discord.gg", "discordapp.com",
                "discordapp.net", "discord.media", "discordcdn.com",
            ),
            ServiceId.TELEGRAM to setOf(
                "t.me", "telegram.org", "telegram.me", "telegra.ph",
                "telegram.dog", "telesco.pe", "tdesktop.com", "graph.org",
            ),
            ServiceId.INSTAGRAM to setOf("instagram.com", "cdninstagram.com", "ig.me"),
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
            ServiceId.SPOTIFY to setOf("spotify.com", "scdn.co", "spotifycdn.com", "spotify.net"),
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
