// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import java.net.URI
import javax.crypto.AEADBadTagException
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyPolicyTest {
    @Test fun argon2idPinIsSaltedAndReproducible() {
        val pin = "519823".toCharArray()
        val salt = ByteArray(24) { it.toByte() }
        val key = PrivateVault.derive(pin, salt)
        assertEquals(32, key.size)
        assertArrayEquals(key, PrivateVault.derive(pin, salt))
        salt[0] = 29
        assertNotEquals(key.toList(), PrivateVault.derive(pin, salt).toList())
        assertTrue(PrivateVault.accepted(pin))
        assertFalse(PrivateVault.accepted("五一九八二三".toCharArray()))
    }

    @Test fun sealedBytesRoundTripWithFreshNonces() {
        val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val data = "private".toByteArray()
        val context = "entry A".toByteArray()
        val first = PrivateVault.encrypt(data, key, context)
        val second = PrivateVault.encrypt(data, key, context)
        assertNotEquals(first.toList(), second.toList())
        assertArrayEquals(data, PrivateVault.decrypt(first, key, context))
    }

    @Test(expected = AEADBadTagException::class)
    fun sealedBytesCannotBeMovedToAnotherContext() {
        val key = SecretKeySpec(ByteArray(32), "AES")
        val sealed = PrivateVault.encrypt("download".toByteArray(), key, "entry A".toByteArray())
        PrivateVault.decrypt(sealed, key, "entry B".toByteArray())
    }

    @Test fun robotsUsesSpecificLongestRuleAndConservativePacing() {
        val host = "http://${"a".repeat(56)}.onion"
        val rules = RobotsRules("""
            User-agent: *
            Disallow: /
            User-agent: OnionzProBot
            Disallow: /private*
            Allow: /private/public$
            Crawl-delay: 7
        """.trimIndent())
        assertTrue(rules.permits(URI("$host/")))
        assertFalse(rules.permits(URI("$host/private/account")))
        assertTrue(rules.permits(URI("$host/private/public")))
        assertFalse(rules.permits(URI("$host/private/public?query=1")))
        assertEquals(7000, rules.delayMs)
    }

    @Test fun robotsHonoursLaterRulesAndNormalisesUnreservedOctets() {
        val host = "http://pg6mmjiyjmcrsslvykfwnntlaru7p5svn6y2ymmju6nubxndf4pscryd.onion"
        val rules = RobotsRules(buildString {
            appendLine("User-agent: OnionzProBot")
            repeat(2200) { appendLine("Disallow: /collection-$it") }
            appendLine("Disallow: /private/%61rticle")
            appendLine("Allow: /private/article*preview$")
        })
        assertFalse(rules.permits(URI("$host/collection-2199")))
        assertFalse(rules.permits(URI("$host/private/article")))
        assertTrue(rules.permits(URI("$host/private/article?preview")))
    }
}
