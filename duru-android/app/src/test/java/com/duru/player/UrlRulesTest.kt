package com.duru.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlRulesTest {
    @Test
    fun blocksAdRequestsOnly() {
        assertTrue(UrlRules.isAd("googleads.g.doubleclick.net", "/x"))
        assertTrue(UrlRules.isAd("m.youtube.com", "/pagead/adview"))
        assertTrue(UrlRules.isAd("www.youtube.com", "/api/stats/ads"))
        assertFalse(UrlRules.isAd("m.youtube.com", "/youtubei/v1/player"))
        assertFalse(UrlRules.isAd("m.youtube.com", "/api/stats/watchtime"))
        assertFalse(UrlRules.isAd("rr1---sn-abc.googlevideo.com", "/videoplayback"))
        assertFalse(UrlRules.isAd("notdoubleclick.net", "/"))
        assertFalse(UrlRules.isAd(null, null))
    }

    @Test
    fun keepsOnlyYouTubeAndSignInInside() {
        assertTrue(UrlRules.opensInApp("https", "m.youtube.com"))
        assertTrue(UrlRules.opensInApp("https", "accounts.google.com"))
        assertTrue(UrlRules.opensInApp("https", "accounts.google.com.tr"))
        assertTrue(UrlRules.opensInApp("https", "accounts.google.co.uk"))
        assertTrue(UrlRules.opensInApp("https", "accounts.google.de"))
        assertFalse(UrlRules.opensInApp("http", "m.youtube.com"))
        assertFalse(UrlRules.opensInApp("https", "youtube.com.example.org"))
        assertFalse(UrlRules.opensInApp("https", "notyoutube.com"))
        assertFalse(UrlRules.opensInApp("intent", "m.youtube.com"))
    }

    @Test
    fun turnsLinksIntoMobilePages() {
        val watch = "https://m.youtube.com/watch?v=abcdefghijk"
        assertEquals("$watch&t=42", UrlRules.pageFor("Bak: https://youtu.be/abcdefghijk?t=42"))
        assertEquals(watch, UrlRules.pageFor("https://www.youtube.com/watch?v=abcdefghijk"))
        assertEquals("https://m.youtube.com/@kanal", UrlRules.pageFor("https://youtube.com/@kanal"))
        assertEquals(watch, UrlRules.pageFor("https://example.org/a https://youtu.be/abcdefghijk"))
        assertNull(UrlRules.pageFor("https://example.org/watch?v=abcdefghijk"))
        assertNull(UrlRules.pageFor("https://youtu.be/"))
        assertNull(UrlRules.pageFor(null))
    }
}
