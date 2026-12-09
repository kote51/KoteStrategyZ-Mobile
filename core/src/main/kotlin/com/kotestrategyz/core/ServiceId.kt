package com.kotestrategyz.core

/**
 * Independent routing/strategy slots. OTHER is a reserved user-defined bucket;
 * it is never selected by hostname heuristics without an explicit rule.
 */
enum class ServiceId {
    YOUTUBE,
    DISCORD,
    TELEGRAM,
    INSTAGRAM,
    TIKTOK,
    X,
    FACEBOOK,
    WHATSAPP,
    TWITCH,
    SPOTIFY,
    ROBLOX,
    OPENAI,
    GEMINI,
    CLAUDE,
    PERPLEXITY,
    GROK,
    DEEPSEEK,
    THREADS,
    LINKEDIN,
    REDDIT,
    SNAPCHAT,
    PINTEREST,
    SIGNAL,
    VIBER,
    VIMEO,
    OTHER,
}
