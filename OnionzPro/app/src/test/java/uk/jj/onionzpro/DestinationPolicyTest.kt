// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DestinationPolicyTest {
    private val host = "pg6mmjiyjmcrsslvykfwnntlaru7p5svn6y2ymmju6nubxndf4pscryd.onion"

    @Test
    fun acceptsOnlyWebSchemesAndStandardOnionPorts() {
        for (input in listOf(host, "$host:80", "http://$host:80", "https://$host:443", "https://docs.$host/path?k=1#anchor")) {
            assertNotNull(input, DestinationPolicy.onion(input))
        }
        for (input in listOf("ftp://$host/", "https://$host:80/", "http://$host:443/", "http://$host:016/", "http://$host:/")) {
            assertNull(input, DestinationPolicy.onion(input))
        }
    }

    @Test
    fun usesBrowserOriginsAndKeepsThePathForQueryOnlyLinks() {
        val url = requireNotNull(DestinationPolicy.onion("http://${host.uppercase(java.util.Locale.ROOT)}:80/dir/file?old=1"))
        assertEquals("http://$host", DestinationPolicy.origin(url))
        assertEquals("http://$host/dir/file?page=2", DestinationPolicy.onion("?page=2", url).toString())
        assertNull(DestinationPolicy.onion("${"a".repeat(56)}.onion"))
        assertNull(DestinationPolicy.onion(host.replaceFirst('p', 'q')))
    }

    @Test
    fun rejectsAmbiguousAndExternalAddresses() {
        val rejected = listOf(
            "https://example.com", "https://$host.evil.example/", "https://$host@evil.example/",
            "https://evil.example@$host/", "https://$host./", "https://$host%2eevil.example/",
            "https://$host\\@elsewhere/", "https://$host/\npath", "http://abc.onion/",
            "http://user:pass@$host/", "file:///etc/passwd", "content://provider/item",
            "javascript:alert(1)", "https://${"a".repeat(57)}.onion/"
        )
        for (input in rejected) assertNull(input, DestinationPolicy.onion(input))
    }

    @Test
    fun checksEveryResolvedOnionDestination() {
        val current = URI("https://$host/path/start")
        assertEquals("https://$host/path/next", DestinationPolicy.onion("next", current).toString())
        assertNull(DestinationPolicy.onion("//torusapps.com/", current))
        assertNull(DestinationPolicy.onion("/local", URI("https://torusapps.com/")))
    }

    @Test
    fun validatesTheEncodedAddressBeforeAcceptingUnicodeInput() {
        val link = requireNotNull(DestinationPolicy.onion("https://$host/中文"))
        assertEquals(link.toASCIIString(), DestinationPolicy.onion(link.toASCIIString())?.toASCIIString())
        assertNull(DestinationPolicy.onion("https://$host/" + "简".repeat(600)))
        assertNull(DestinationPolicy.about("https://torusapps.com/" + "简".repeat(600)))
    }

    @Test
    fun canonicalizesDotSegmentsWithoutCollapsingOrdinarySlashes() {
        val base = URI("https://$host/directory//another/page")
        assertEquals("https://$host/guide", DestinationPolicy.onion("https://$host/folder/../guide").toString())
        assertEquals("https://$host/a//guide", DestinationPolicy.onion("https://$host/a//b/%2e%2E/guide").toString())
        assertEquals("https://$host/directory//guide", DestinationPolicy.onion("../guide", base).toString())
        assertEquals("https://$host/", DestinationPolicy.onion("https://$host/%2e%2e").toString())
        assertEquals("https://$host/a/%2e-guide", DestinationPolicy.onion("https://$host/a/%2e-guide").toString())
    }

    @Test
    fun refusesUnpairedSurrogatesAcrossAllDestinationModes() {
        val malformed = 0xd83d.toChar().toString()
        assertNull(DestinationPolicy.onion("https://$host/$malformed"))
        assertNull(DestinationPolicy.onion("https://$host/${0xde00.toChar()}"))
        assertNull(DestinationPolicy.about("https://torusapps.com/$malformed"))
        assertNotNull(DestinationPolicy.onion("https://$host/😀"))
    }

    @Test
    fun aboutAllowsOnlyExactTorusHttpsOrigin() {
        AboutPage.entries.forEach { assertNotNull(DestinationPolicy.about(it.url)) }
        val current = URI(AboutPage.WEBSITE.url)
        assertEquals(AboutPage.PRIVACY.url, DestinationPolicy.about("privacy/", current).toString())
        for (input in listOf(
            "http://torusapps.com/", "https://www.torusapps.com/", "https://torusapps.com:444/",
            "https://torusapps.com.evil.example/", "https://other@torusapps.com/",
            "//elsewhere.example/", "mailto:hello@torusapps.com", "https://$host/"
        )) {
            assertNull(input, DestinationPolicy.about(input, current))
        }
        assertNull(DestinationPolicy.about("/onionzpro/", URI("https://elsewhere.example/")))
        assertNull(DestinationPolicy.onion(AboutPage.WEBSITE.url))
    }
}
