// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class DiscoveryPolicyTest {
    private val first = "http://xao2lxsmia2edq2n5zxg6uahx6xox2t7bfjw6b5vdzsxi7ezmqob6qid.onion/"
    private val second = "http://sdolvtfhatvsysc6l34d65ymdwxcujausv7k5jk4cy5ttzhjoi6fzvyd.onion/"

    @Test fun discoveryCanQueueDifferentOnionServicesButExcludesOrdinaryWeb() {
        val state = CrawlState.discover(listOf(first, first + "#section", second, "https://example.com"),
            1000, "Sources")
        assertEquals(listOf(first, second), state.queue.map(CrawlLink::address))
        assertTrue(state.discovery)
        assertEquals(1000, state.limit)
        assertEquals(50, CrawlState.start(first, 1000, "").limit)
    }

    @Test fun linkAddressesAreCanonicalAndRetainQueriesOnly() {
        assertEquals(first + "contact?code=1", crawlAddress("/a/../contact?code=1#read", URI(first)))
        assertEquals(second + "example", crawlAddress(second + "example#part", URI(first)))
        assertNull(crawlAddress("mailto:test@example.com", URI(first)))
        assertNull(crawlAddress("https://example.com/", URI(first)))
        assertNull(crawlAddress(first.replace(".onion", ".onion.example"), URI(first)))
    }

    @Test fun directoryIndexesEveryEligibleLinkEvenWhenThePageContainsHundreds() {
        val html = buildString {
            for (i in 1..450) append("<a href='").append(second).append("entry/").append(i)
                .append("#top'>Entry ").append(i).append("</a>")
            append("<a href='").append(second).append("entry/10#other'>Repeated</a>")
            append("<a href='https://example.com/'>Ordinary website</a>")
            append("<a href='/blocked' rel='nofollow'>").append(first).append("blocked</a>")
        }
        val document = org.jsoup.Jsoup.parse(html, first)
        val links = discoveredPageLinks(document, document.text(), first)
        assertEquals(450, links.size)
        assertEquals(DiscoveredLink(second + "entry/450", "Entry 450", first), links.last())
    }

    @Test fun sliderScalesContainDefaultsAndChooseNearbyValues() {
        val scales = listOf(
            CrawlPreferences.pageScale to 2500,
            CrawlPreferences.siteScale to CrawlPreferences.defaultSitePages,
            CrawlPreferences.storageScale to CrawlPreferences.defaultStorageMb,
            CrawlPreferences.delayScale to CrawlPreferences.defaultDelayMs,
            CrawlPreferences.memoryScale to CrawlPreferences.defaultMemoryMb
        )
        for ((scale, default) in scales) {
            assertEquals(default, scale[nearestSliderIndex(scale, default)])
            assertTrue(scale.toList().zipWithNext().all { (lower, higher) -> lower < higher })
        }
        assertEquals(6000, CrawlPreferences.pageScale[nearestSliderIndex(CrawlPreferences.pageScale, 6100)])
        assertEquals(6, CrawlPreferences.defaultWorkers)
        assertEquals(12, CrawlPreferences.maxWorkers)
    }

    @Test fun batchLimitPreservesPendingQueueAndCanSwitchToUnlimited() {
        val state = CrawlState.discover(listOf(first, second), 2500, "").copy(attempted = 2500, saved = 2430)
        assertTrue(state.exhaustedBudget())
        assertFalse(state.done())
        val next = state.nextBatch(0)
        assertEquals(state.queue, next.queue)
        assertEquals(0, next.attempted)
        assertEquals(0, next.saved)
        assertFalse(next.copy(attempted = 120_000).exhaustedBudget())
        assertTrue(next.copy(pending = 0).done())
    }

    @Test fun explicitRobotsDelaysRemainAvailableToEnforceAlongsideSpeed() {
        assertNull(RobotsRules("User-agent: *").declaredDelayMs)
        assertEquals(500L, RobotsRules("User-agent: *\nCrawl-delay: 0.5").declaredDelayMs)
        assertEquals(140_000L, RobotsRules("User-agent: *\nCrawl-delay: 140").declaredDelayMs)
        assertNull(RobotsRules("User-agent: *\nCrawl-delay: -1").declaredDelayMs)
    }

    @Test fun lockSupportsPinAndPassphraseWithAdvisoryFeedback() {
        val passphrase = "larch frost rain upland"
        assertTrue(PrivateVault.accepted(passphrase.toCharArray(), password = true))
        assertFalse(PrivateVault.accepted(passphrase.toCharArray()))
        assertTrue(PrivateVault.accepted("123456".toCharArray()))
        assertFalse(PrivateVault.accepted("linebreak\nvalue".toCharArray(), password = true))
        assertFalse(PrivateVault.accepted("x".repeat(121).toCharArray(), password = true))
        assertEquals(LockStrength.INCOMPLETE, lockStrength("123", password = false))
        assertEquals(LockStrength.COMMON_PATTERN, lockStrength("123456", password = false))
        assertEquals(LockStrength.COMMON_PATTERN, lockStrength("password2026", password = true))
        assertEquals(LockStrength.FAIR, lockStrength("along pass", password = true))
        assertEquals(LockStrength.STRONG, lockStrength(passphrase, password = true))
    }

    @Test fun archiveSearchRequiresTermsHonoursExclusionsAndRanksTitleMatches() {
        val query = ArchiveQuery("""help "privacy tools" -tracking site:${URI(first).host}""")
        assertTrue(query.hostMatches(URI(first).host, ""))
        assertFalse(query.hostMatches(URI(second).host, ""))
        assertNull(query.score("Help", "Privacy tools for tracking"))
        assertNull(query.score("Help", "Personal privacy"))
        assertTrue(query.score("Privacy tools help", "")!! > query.score("", "help with privacy tools")!!)
        assertTrue(query.excerpt("text ".repeat(100) + "privacy tools").contains("privacy tools"))
    }
}
