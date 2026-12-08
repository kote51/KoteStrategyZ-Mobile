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
    fun doesNotMatchLookalikeOrUnrelatedDomains() {
        assertNull(classifier.classify("youtube.com.example.org"))
        assertNull(classifier.classify("notdiscord.com"))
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
