package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServiceDomainClassifierTest {
    private val classifier = ServiceDomainClassifier()

    @Test
    fun classifiesKnownServiceDomainsAndSubdomains() {
        assertEquals(ServiceId.YOUTUBE, classifier.classify("WWW.YouTube.com."))
        assertEquals(ServiceId.YOUTUBE, classifier.classify("r3---sn.googlevideo.com"))
        assertEquals(ServiceId.DISCORD, classifier.classify("gateway.discord.gg"))
        assertEquals(ServiceId.TELEGRAM, classifier.classify("api.telegram.org"))
        assertEquals(ServiceId.INSTAGRAM, classifier.classify("i.instagram.com"))
        assertEquals(ServiceId.TIKTOK, classifier.classify("v16.tiktokcdn.com"))
        assertEquals(ServiceId.X, classifier.classify("pbs.twimg.com"))
        assertEquals(ServiceId.FACEBOOK, classifier.classify("graph.facebook.com"))
        assertEquals(ServiceId.WHATSAPP, classifier.classify("web.whatsapp.com"))
        assertEquals(ServiceId.TWITCH, classifier.classify("usher.ttvnw.net"))
        assertEquals(ServiceId.SPOTIFY, classifier.classify("api.spotify.com"))
        assertEquals(ServiceId.ROBLOX, classifier.classify("assetgame.roblox.com"))
    }

    @Test
    fun classifiesAiProviderDomains() {
        assertEquals(ServiceId.OPENAI, classifier.classify("chatgpt.com"))
        assertEquals(ServiceId.OPENAI, classifier.classify("auth.openai.com"))
        assertEquals(ServiceId.GEMINI, classifier.classify("gemini.google.com"))
        assertEquals(ServiceId.GEMINI, classifier.classify("generativelanguage.googleapis.com"))
        assertEquals(ServiceId.CLAUDE, classifier.classify("claude.ai"))
        assertEquals(ServiceId.CLAUDE, classifier.classify("api.anthropic.com"))
        assertEquals(ServiceId.PERPLEXITY, classifier.classify("www.perplexity.ai"))
        assertEquals(ServiceId.GROK, classifier.classify("grok.com"))
        assertEquals(ServiceId.DEEPSEEK, classifier.classify("chat.deepseek.com"))
        assertEquals(ServiceId.THREADS, classifier.classify("www.threads.net"))
        assertEquals(ServiceId.LINKEDIN, classifier.classify("www.linkedin.com"))
        assertEquals(ServiceId.REDDIT, classifier.classify("www.reddit.com"))
        assertEquals(ServiceId.SNAPCHAT, classifier.classify("sc-cdn.net"))
        assertEquals(ServiceId.PINTEREST, classifier.classify("i.pinimg.com"))
        assertEquals(ServiceId.SIGNAL, classifier.classify("signal.org"))
        assertEquals(ServiceId.VIBER, classifier.classify("www.viber.com"))
        assertEquals(ServiceId.VIMEO, classifier.classify("player.vimeo.com"))
    }

    @Test
    fun doesNotMatchLookalikeOrUnrelatedDomains() {
        assertNull(classifier.classify("youtube.com.example.org"))
        assertNull(classifier.classify("notdiscord.com"))
        assertNull(classifier.classify("notchatgpt.com"))
        assertNull(classifier.classify("example.com"))
        assertNull(classifier.classify(null))
    }

    @Test
    fun supportsCustomDomainRules() {
        val custom = ServiceDomainClassifier(
            mapOf(ServiceId.TELEGRAM to setOf("custom.example"))
        )
        assertEquals(ServiceId.TELEGRAM, custom.classify("api.custom.example"))
        assertNull(custom.classify("telegram.org"))
    }
}
