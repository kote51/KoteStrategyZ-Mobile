package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServiceHostClassifierTest {
    private val classifier = ServiceHostClassifier()

    @Test fun classifiesKnownServiceDomainsAndSubdomains() {
        assertEquals(ServiceId.YOUTUBE, classifier.classify("www.youtube.com"))
        assertEquals(ServiceId.YOUTUBE, classifier.classify("r3---sn.googlevideo.com"))
        assertEquals(ServiceId.DISCORD, classifier.classify("cdn.discordapp.com"))
        assertEquals(ServiceId.TELEGRAM, classifier.classify("api.telegram.org"))
        assertEquals(ServiceId.TELEGRAM, classifier.classify("t.me"))
        assertEquals(ServiceId.INSTAGRAM, classifier.classify("i.instagram.com"))
        assertEquals(ServiceId.TIKTOK, classifier.classify("v16.tiktokcdn.com"))
        assertEquals(ServiceId.X, classifier.classify("pbs.twimg.com"))
        assertEquals(ServiceId.FACEBOOK, classifier.classify("graph.facebook.com"))
        assertEquals(ServiceId.WHATSAPP, classifier.classify("web.whatsapp.com"))
        assertEquals(ServiceId.TWITCH, classifier.classify("usher.ttvnw.net"))
        assertEquals(ServiceId.SPOTIFY, classifier.classify("api.spotify.com"))
        assertEquals(ServiceId.ROBLOX, classifier.classify("assetgame.roblox.com"))
    }

    @Test fun classifiesAiProviderDomains() {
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

    @Test fun matchingUsesDnsLabelBoundaries() {
        assertNull(classifier.classify("notyoutube.com"))
        assertNull(classifier.classify("discord.com.attacker.example"))
        assertNull(classifier.classify("mytelegram.org"))
        assertNull(classifier.classify("notchatgpt.com"))
    }

    @Test fun normalizesCaseTrailingDotAndIdn() {
        assertEquals(ServiceId.DISCORD, classifier.classify("CDN.DISCORD.COM."))
        assertNull(classifier.classify("пример.рф"))
    }

    @Test fun unknownAndIpLiteralDestinationsRemainUnclassified() {
        assertNull(classifier.classify(null))
        assertNull(classifier.classify(""))
        assertNull(classifier.classify("192.0.2.1"))
        assertNull(classifier.classify("[2001:db8::1]"))
        assertNull(classifier.classify("unrelated.example"))
    }
}
