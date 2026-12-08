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

    @Test fun matchingUsesDnsLabelBoundaries() {
        assertNull(classifier.classify("notyoutube.com"))
        assertNull(classifier.classify("discord.com.attacker.example"))
        assertNull(classifier.classify("mytelegram.org"))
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
