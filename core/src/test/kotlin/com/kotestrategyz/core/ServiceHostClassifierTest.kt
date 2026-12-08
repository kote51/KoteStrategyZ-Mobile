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
