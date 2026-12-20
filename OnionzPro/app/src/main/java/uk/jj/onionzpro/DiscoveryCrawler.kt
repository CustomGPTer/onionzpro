// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.os.SystemClock
import org.jsoup.Jsoup
import uk.jj.onionzpro.engine.ArchiveFetcher
import uk.jj.onionzpro.engine.BrowserEngine
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class DiscoveryCrawler(
    private val engine: BrowserEngine,
    private val content: PrivateContent,
    private val tuning: CrawlTuning
) : AutoCloseable {
    private data class Document(
        val links: List<DiscoveredLink> = emptyList(),
        val text: String = "",
        val title: String = "",
        val failure: String = "",
        val oversized: Boolean = false,
        val deferred: Boolean = false
    )

    private val requests = ConcurrentHashMap.newKeySet<ArchiveFetcher>()
    private val rules = ConcurrentHashMap<String, RobotsRules>()
    private val nextRequest = ConcurrentHashMap<String, Long>()
    private val parallelism = minOf(tuning.workers, (tuning.memoryMb / 4).coerceAtLeast(1))
    private val workers = Executors.newFixedThreadPool(parallelism)
    @Volatile private var closed = false

    override fun close() {
        closed = true
        requests.forEach(ArchiveFetcher::close)
        workers.shutdownNow()
    }

    fun crawl(initial: CrawlState, keepRunning: () -> Boolean = { true },
              publish: (CrawlState) -> Unit): CrawlState {
        var state = initial
        while (!state.done() && !state.exhaustedBudget() && !closed && engine.ready() && keepRunning()) {
            val batchSize = if (state.limit == 0) parallelism else minOf(parallelism, state.limit - state.attempted)
            val now = SystemClock.elapsedRealtime()
            val waiting = nextRequest.values.any { it > now }
            val candidates = content.orderDiscovery(if (waiting) maxOf(batchSize, 128) else batchSize, tuning.sitePages)
            if (candidates.isEmpty()) return state
            val batch = candidates.filter {
                (nextRequest[crawlService(it.link.address)] ?: 0L) <= now
            }.take(batchSize)
            if (batch.isEmpty()) {
                Thread.sleep(250)
                continue
            }
            val completed = ExecutorCompletionService<Pair<EncryptedArchiveIndex.Pending, Document>>(workers)
            batch.forEach { entry -> completed.submit { entry to fetch(entry.link) } }
            repeat(batch.size) {
                var future = completed.poll(200, TimeUnit.MILLISECONDS)
                while (future == null && !closed && engine.ready() && keepRunning()) {
                    future = completed.poll(200, TimeUnit.MILLISECONDS)
                }
                if (closed || !engine.ready() || !keepRunning() || future == null) return state
                val (entry, result) = future.get()
                if (result.deferred) return@repeat
                content.finishIfQueued(entry.key) {
                    val link = entry.link
                    val indexed = result.links.map { found ->
                        found.copy(address = found.address.substringBefore('?'))
                    }.distinctBy(DiscoveredLink::address)
                    val childQueue = if (link.depth < DISCOVERY_DEPTH_LIMIT) indexed.map {
                        CrawlLink(it.address, link.depth + 1, link.linksOnly)
                    } else emptyList()

                    content.rememberLinks(listOf(DiscoveredLink(link.address, result.title)) + indexed)
                    content.rememberFailure(link.address, result.failure)
                    val saveText = !link.linksOnly && result.text.isNotBlank()
                    if (saveText) content.savePage(link.address, result.title, result.text, state.collection)
                    val next = state.copy(attempted = state.attempted + 1,
                        saved = state.saved + if (saveText) 1 else 0,
                        skipped = state.skipped + if (result.failure.isNotEmpty() || result.oversized) 1 else 0,
                        oversized = state.oversized + if (result.oversized) 1 else 0,
                        retryPending = false)
                    state = content.finishDiscoveryEntry(next, entry.key, childQueue)
                    publish(state)
                }
            }
        }
        return state
    }

    private fun fetch(entry: CrawlLink): Document {
        val address = URI(entry.address)
        val origin = DestinationPolicy.origin(address)
        val host = crawlService(entry.address)
        val request = ArchiveFetcher(engine, entry.address)
        requests.add(request)
        return try {
            if (closed) return Document()

            val policy = rules[origin] ?: run {
                if (closed || !request.active()) return Document(deferred = true)
                val reply = request.robots(address.resolve("/robots.txt").toASCIIString(), 524_288)
                nextRequest[host] = SystemClock.elapsedRealtime() + tuning.delayMs
                if (reply.status !in 200..299 && reply.status != 404 && reply.status != 410) return Document(failure = "robots-http:${reply.status}")
                RobotsRules(if (reply.status in 200..299) reply.text else "").also {
                    rules[origin] = it
                    nextRequest[host] = SystemClock.elapsedRealtime() + maxOf(it.declaredDelayMs ?: 0L, tuning.delayMs)
                }
            }
            if (!policy.permits(address)) return Document(failure = "robots")
            if ((nextRequest[host] ?: 0L) > SystemClock.elapsedRealtime() || closed || !request.active())
                return Document(deferred = true)
            nextRequest[host] = SystemClock.elapsedRealtime() + maxOf(policy.declaredDelayMs ?: 0L, tuning.delayMs)
            val reply = request.page(entry.address, 660_000)
            if (reply.status !in 200..299) return Document(failure = "http:${reply.status}")
            if (reply.text.isBlank()) return Document()
            if (ResponseMetadata.mediaType(reply.mediaType) == "text/plain") {
                val links = if (directive(reply.robots, "nofollow")) emptyList() else textLinks(reply.text, entry.address).toList()
                return Document(links, reply.text.takeUnless { directive(reply.robots, "noindex") }.orEmpty())
            }
            val html = Jsoup.parse(reply.text, entry.address)
            html.select("script,style,template,noscript,iframe,object,svg,form").remove()
            val flags = listOf(reply.robots, html.select("meta[name=robots],meta[name=onionzprobot]")
                .joinToString(",") { it.attr("content") }).joinToString(",")
            val readable = ResponseMetadata.readingText(html.body())
            val links = if (directive(flags, "nofollow")) emptyList() else
                discoveredPageLinks(html, readable, entry.address)
            Document(links, readable.takeUnless { directive(flags, "noindex") }.orEmpty(), html.title())
        } catch (_: ArchiveFetcher.ResponseTooLarge) {
            Document(failure = "size", oversized = true)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            Document(deferred = true)
        } catch (_: Exception) {
            if (closed || !engine.ready()) Document(deferred = true) else Document(failure = "connection")
        } finally {
            request.close()
            requests.remove(request)
        }
    }

    private fun directive(value: String, name: String) =
        value.lowercase(Locale.ROOT).split(Regex("[,\\s:]+")).any { it == name || it == "none" }

}

internal fun discoveredPageLinks(document: org.jsoup.nodes.Document, readable: String,
                                 source: String): List<DiscoveredLink> {
    val base = URI(source)
    val seen = linkedMapOf<String, DiscoveredLink>()
    val excluded = hashSetOf<String>()
    for (anchor in document.select("a[href]")) {
        val target = crawlAddress(anchor.attr("href"), base) ?: continue
        if (anchor.attr("rel").split(Regex("""\s+""")).any { it.equals("nofollow", true) }) {
            excluded.add(target)
        } else {
            seen.putIfAbsent(target, DiscoveredLink(target, anchor.text().take(180), source))
        }
    }
    for (link in textLinks(readable, source)) {
        if (link.address !in excluded) seen.putIfAbsent(link.address, link)
    }
    return seen.values.toList()
}

private val onionText = Regex(
    """(?<![\w./@+-])(?:https?://)?(?:[a-z0-9-]+\.)*[a-z2-7]{56}\.onion(?![a-z0-9-]|\.[a-z0-9])(?:[:/?#][^\s<>"']*)?""",
    RegexOption.IGNORE_CASE
)

private fun textLinks(text: String, source: String): Sequence<DiscoveredLink> =
    onionText.findAll(text).mapNotNull { hit ->
        crawlAddress(hit.value.trimEnd('.', ',', ';', ')', ']', '}', '!', '?'))?.let {
            DiscoveredLink(it, source = source)
        }
    }.distinctBy(DiscoveredLink::address)
