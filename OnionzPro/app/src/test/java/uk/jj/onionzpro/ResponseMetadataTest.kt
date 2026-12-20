// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import java.nio.charset.Charset
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponseMetadataTest {
    @Test fun declaredChineseEncodingIsDecodedForPlainTextAndHtml() {
        val phrase = "简体中文"
        val charset = Charset.forName("GB18030")
        assertEquals(phrase, ResponseMetadata.archiveText(phrase.toByteArray(charset),
            "TEXT/PLAIN; charset=GB18030", ""))
        val html = "<html><head><meta charset=GB18030></head><body>$phrase</body></html>"
        assertEquals(phrase, Jsoup.parse(ResponseMetadata.archiveText(html.toByteArray(charset), "text/html", "")).text())
    }

    @Test fun interpretsSafeFilenamesAndMediaTypes() {
        assertEquals("手册.pdf", ResponseMetadata.attachmentName(
            "attachment; filename=book.pdf; filename*=UTF-8''%E6%89%8B%E5%86%8C.pdf", "fetch"))
        assertEquals("report; final.txt", ResponseMetadata.attachmentName(
            "attachment; filename=\"report; final.txt\"", "fetch"))
        assertEquals("report.txt", ResponseMetadata.attachmentName("attachment; filename=docs/report.txt", "fetch"))
        assertEquals("image/jpeg", ResponseMetadata.mediaType("IMAGE/JPEG; version=1"))
    }

    @Test fun offlineReadingPreservesParagraphListAndTableBoundaries() {
        val html = "<p>First <em>paragraph</em>.</p><p>Second paragraph.</p>" +
            "<ul><li>One</li><li>Two</li></ul><table><tr><td>Left</td><td>Right</td></tr></table>"
        assertEquals("First paragraph.\nSecond paragraph.\nOne\nTwo\nLeft\tRight",
            ResponseMetadata.readingText(Jsoup.parse(html).body()))
    }

    @Test fun encryptedDownloadPreviewHonoursTheSavedCharsetAndBom() {
        val phrase = "简体中文"
        assertEquals(phrase, ResponseMetadata.decodedText(
            phrase.toByteArray(Charset.forName("GB18030")), "text/plain; charset=GB18030"))
        assertEquals(phrase, ResponseMetadata.decodedText(
            byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + phrase.toByteArray(Charsets.UTF_16LE), "text/plain"))
        for (name in listOf("UTF-32LE", "UTF-32BE")) {
            assertEquals(phrase, ResponseMetadata.decodedText(
                ("\uFEFF" + phrase).toByteArray(Charset.forName(name)), "text/plain; charset=UTF-8"))
        }
    }

    @Test fun downloadPreviewLimitsCanBeExplainedBeforeSaving() {
        assertTrue(ResponseMetadata.canPreview("text/plain; charset=GB18030", 1_000_000))
        assertFalse(ResponseMetadata.canPreview("text/plain", 1_000_001))
        assertTrue(ResponseMetadata.canPreview("image/jpeg", 8_000_000))
        assertFalse(ResponseMetadata.canPreview("image/jpeg", 8_000_001))
        assertFalse(ResponseMetadata.canPreview("application/pdf", 1))
    }

    @Test fun archiveExcerptKeepsUnicodeCharactersTogether() {
        assertEquals("abc", PrivateContent.limitReadingText("abc😀def", 4))
        assertEquals("abc😀", PrivateContent.limitReadingText("abc😀def", 5))
        assertEquals("full text", PrivateContent.limitReadingText("full text", 100))
    }

    @Test fun archiveIndexHasRoomForItsSupportedLongUrls() {
        val worstCaseSupportedAsciiUrls = 1000 * 4096
        val indexFieldsAndRecordEnvelope = 1000 * 1100
        assertTrue(PrivateContent.MAX_ARCHIVE_INDEX_BYTES > worstCaseSupportedAsciiUrls + indexFieldsAndRecordEnvelope)
    }

    @Test fun aFailedCrawlKeepsItsPendingPageUntilExplicitSkip() {
        assertTrue(listOf(408, 429, 500, 502, 503, 504).all(::retryableArchiveStatus))
        assertTrue(listOf(200, 301, 403, 404, 410, 501).none(::retryableArchiveStatus))
        val seed = "http://pg6mmjiyjmcrsslvykfwnntlaru7p5svn6y2ymmju6nubxndf4pscryd.onion/"
        val failed = CrawlState.start(seed, 50, "").copy(retryPending = true)
        assertEquals(seed, failed.queue.first().address)
        val skipped = failed.skipFailed()
        assertTrue(skipped.done())
        assertEquals(1, skipped.skipped)
        assertEquals(1, skipped.attempted)
        assertTrue(seed in skipped.visited)
    }

    @Test fun archiveCheckpointExhaustionUsesTheActualQueueAndPageLimit() {
        val seed = "http://pg6mmjiyjmcrsslvykfwnntlaru7p5svn6y2ymmju6nubxndf4pscryd.onion/"
        val state = CrawlState.start(seed, 50, "Test")
        assertEquals(listOf(CrawlLink(seed, 0)), state.queue)
        assertEquals(50, state.limit)
        assertTrue(state.copy(queue = emptyList()).done())
        assertTrue(state.copy(attempted = 50).done())
    }
}
