package com.cdgapp.plexoh

import com.cdgapp.plexoh.data.url.SocialUrlNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialUrlNormalizerTest {
    @Test
    fun extractsUrlFromDescriptionAndPreservesQueryParameters() {
        val text = "Título del video\nDescripción: mira esto https://example.com/watch?v=abc123&t=42s (compartido)"
        val urls = SocialUrlNormalizer.extractAllHttpUrls(text)
        assertEquals(listOf("https://example.com/watch?v=abc123&t=42s"), urls)
    }

    @Test
    fun normalizesInstagramAndStripsTrackingParams() {
        val raw = "https://www.instagram.com/reel/ABC123xyz/?igsh=NTc4MTIwNjQ2YQ==&fqnt=foo&utm_source=ig_web_copy_link"
        val normalized = SocialUrlNormalizer.normalize(raw)
        assertEquals("https://www.instagram.com/reel/ABC123xyz/", normalized)
        assertEquals("INSTAGRAM", SocialUrlNormalizer.detectPlatform(normalized))
        assertTrue(SocialUrlNormalizer.isSupportedSocialPostUrl(normalized))
    }

    @Test
    fun acceptsInstagramShareLinksForRedirectResolutionAndStripsTrackingParams() {
        val raw = "https://www.instagram.com/share/reel/AbC123/?igsh=abc123&utm_source=copy_link"
        val normalized = SocialUrlNormalizer.normalize(raw)
        assertEquals("https://www.instagram.com/share/reel/AbC123/", normalized)
        assertTrue(SocialUrlNormalizer.isShortShareRedirectCandidate(normalized))
        assertTrue(SocialUrlNormalizer.isSupportedSocialPostUrl(normalized))
        assertNull(SocialUrlNormalizer.getNonDownloadableReason(normalized))
        assertEquals(
            listOf(normalized),
            SocialUrlNormalizer.extractAllHttpUrls(raw)
        )
    }

    @Test
    fun unwrapsFacebookRedirectAndKeepsVideoId() {
        val raw = "https://l.facebook.com/l.php?u=https%3A%2F%2Fwww.facebook.com%2Fwatch%2F%3Fv%3D987654321%26mibextid%3DNif5oz&h=AT0"
        val normalized = SocialUrlNormalizer.normalize(raw)
        assertEquals("https://www.facebook.com/watch/?v=987654321", normalized)
        assertEquals("FACEBOOK", SocialUrlNormalizer.detectPlatform(normalized))
        assertTrue(SocialUrlNormalizer.isSupportedSocialPostUrl(normalized))
    }

    @Test
    fun extractsMultipleDeduplicatedSocialUrlsFromSharedText() {
        val sharedText = """
            Mira estos videos:
            https://youtube.com/shorts/dQw4w9WgXcQ?si=share123!
            https://youtube.com/shorts/dQw4w9WgXcQ?feature=share
            https://fb.watch/abcd1234/?mibextid=xyz
            https://www.instagram.com/reels/C9xyz123/?fqnt=1
        """.trimIndent()

        val urls = SocialUrlNormalizer.extractAllHttpUrls(sharedText)
        assertEquals(3, urls.size)
        assertEquals("https://youtube.com/shorts/dQw4w9WgXcQ", urls[0])
        assertEquals("YOUTUBE", SocialUrlNormalizer.detectPlatform(urls[0]))
        assertTrue(SocialUrlNormalizer.isSupportedSocialPostUrl(urls[1]))
        assertTrue(SocialUrlNormalizer.isSupportedSocialPostUrl(urls[2]))
        assertFalse(SocialUrlNormalizer.isSupportedSocialPostUrl("https://www.wikipedia.org/wiki/Kotlin"))
    }

    @Test
    fun rewritesMobileSocialHostsToWwwForFullHdExtraction() {
        assertEquals(
            "https://www.facebook.com/reel/123456789/",
            SocialUrlNormalizer.normalize("https://m.facebook.com/reel/123456789/?mibextid=xyz")
        )
        assertEquals(
            "https://www.facebook.com/watch/?v=98765",
            SocialUrlNormalizer.normalize("https://mbasic.facebook.com/watch/?v=98765")
        )
        assertEquals(
            "https://www.instagram.com/reel/ABC999/",
            SocialUrlNormalizer.normalize("https://m.instagram.com/reel/ABC999/?igsh=foo")
        )
        assertEquals(
            "https://www.youtube.com/watch?v=_QY_QblgBn0",
            SocialUrlNormalizer.normalize("https://m.youtube.com/watch?v=_QY_QblgBn0&si=abc")
        )
    }

    @Test
    fun recognizesSocialPostAndStoryLinksForBrowserExtraction() {
        assertTrue(
            SocialUrlNormalizer.isSupportedSocialPostUrl(
                "https://www.instagram.com/stories/creator/1234567890/"
            )
        )
        assertTrue(
            SocialUrlNormalizer.isSupportedSocialPostUrl(
                "https://www.facebook.com/share/r/AbCdEf123/"
            )
        )
        assertTrue(
            SocialUrlNormalizer.isSupportedSocialPostUrl(
                "https://www.tiktok.com/@creator/video/7345678901234567890"
            )
        )
    }

    @Test
    fun extractsCanonicalMediaKeysAcrossPlatformVariantsAndStripsExtraParams() {
        val ytWatch = "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s&ab_channel=RickAstley&pp=ygU&cnvx=1"
        val ytShortUrl = "https://youtu.be/dQw4w9WgXcQ?si=share123&t=10"
        val ytShorts = "https://www.youtube.com/shorts/dQw4w9WgXcQ?feature=share"
        val ytMusic = "https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=music99"

        assertEquals("yt:dQw4w9WgXcQ", SocialUrlNormalizer.extractCanonicalMediaKey(ytWatch))
        assertEquals("yt:dQw4w9WgXcQ", SocialUrlNormalizer.extractCanonicalMediaKey(ytShortUrl))
        assertEquals("yt:dQw4w9WgXcQ", SocialUrlNormalizer.extractCanonicalMediaKey(ytShorts))
        assertEquals("yt:dQw4w9WgXcQ", SocialUrlNormalizer.extractCanonicalMediaKey(ytMusic))
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", SocialUrlNormalizer.normalizeForDeduplication(ytWatch))

        assertEquals(
            "ig:C9xyz123",
            SocialUrlNormalizer.extractCanonicalMediaKey("https://m.instagram.com/reel/C9xyz123/?igsh=abc")
        )
        assertEquals(
            "ig:C9xyz123",
            SocialUrlNormalizer.extractCanonicalMediaKey("https://www.instagram.com/p/C9xyz123/?utm_source=ig_web")
        )
        assertEquals(
            "tt:7345678901234567890",
            SocialUrlNormalizer.extractCanonicalMediaKey("https://www.tiktok.com/@creator/video/7345678901234567890?is_from_webapp=1&sender_device=pc")
        )
        assertEquals(
            "fb:987654321",
            SocialUrlNormalizer.extractCanonicalMediaKey("https://m.facebook.com/watch/?v=987654321&mibextid=xyz")
        )
        assertEquals(
            "fb:987654321",
            SocialUrlNormalizer.extractCanonicalMediaKey("https://www.facebook.com/reel/987654321")
        )
        assertTrue(SocialUrlNormalizer.isShortShareRedirectCandidate("https://www.facebook.com/share/r/AbCdEf123/"))
        assertTrue(SocialUrlNormalizer.isShortShareRedirectCandidate("https://fb.watch/abcd1234/"))
    }
}
