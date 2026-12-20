// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import org.jsoup.Jsoup
import uk.jj.onionzpro.engine.ArchiveFetcher
import java.io.IOException
import java.net.URI
import java.util.Locale

internal data class CrawlLink(val address: String, val depth: Int, val linksOnly: Boolean = false)
internal data class DiscoveredLink(val address: String, val label: String = "", val source: String = "")

internal fun crawlAddress(address: String, base: URI? = null): String? =
    DestinationPolicy.onion(address, base)?.toASCIIString()?.substringBefore('#')

internal const val DISCOVERY_QUEUE_LIMIT = 6000
internal const val DISCOVERY_DEPTH_LIMIT = 20
internal const val LEGACY_DISCOVERY_PAGE_LIMIT = 6000

internal fun retryableArchiveStatus(status: Int): Boolean = when (status) {
    408, 429, 500, 502, 503, 504 -> true
    else -> false
}

internal data class CrawlState(
    val seed: String,
    val limit: Int,
    val collection: String,
    val queue: List<CrawlLink>,
    val visited: Set<String> = emptySet(),
    val attempted: Int = 0,
    val saved: Int = 0,
    val skipped: Int = 0,
    val retryPending: Boolean = false,
    val oversized: Int = 0,
    val discovery: Boolean = false,
    val durable: Boolean = false,
    val pending: Int = queue.size
) {
    fun exhaustedBudget() = limit > 0 && attempted >= limit
    fun done() = if (discovery) pending == 0 else queue.isEmpty() || exhaustedBudget() || visited.size >= 400
    fun nextBatch(budget: Int) = copy(limit = budget, attempted = 0, saved = 0, skipped = 0, oversized = 0)

    fun skipFailed(): CrawlState {
        require(retryPending && queue.isNotEmpty())
        return copy(queue = queue.drop(1), visited = visited + queue.first().address,
            attempted = attempted + 1, skipped = skipped + 1, retryPending = false)
    }

    companion object {
        fun start(seed: String, limit: Int, collection: String): CrawlState {
            val address = requireNotNull(DestinationPolicy.onion(seed)).toASCIIString().substringBefore('#')
            return CrawlState(address, limit.coerceIn(1, 50), collection.trim().take(60), listOf(CrawlLink(address, 0)))
        }

        fun discover(sources: List<String>, limit: Int, collection: String, linksOnly: Set<String> = emptySet()): CrawlState {
            val addresses = sources.mapNotNull { crawlAddress(it) }.distinct()
            require(addresses.isNotEmpty() && addresses.size <= DISCOVERY_QUEUE_LIMIT)
            return CrawlState(addresses.first(), if (limit == 0) 0 else limit.coerceIn(10, 100_000),
                collection.trim().take(60), addresses.map { CrawlLink(it, 0, it in linksOnly) }, discovery = true)
        }
    }
}

internal class ArchiveCrawler(
    private val fetcher: ArchiveFetcher,
    private val storage: PrivateContent
) {
    fun capture(initial: CrawlState, publish: (CrawlState) -> Unit): CrawlState {
        var state = initial
        val seed = requireNotNull(DestinationPolicy.onion(initial.seed))
        val policyUrl = seed.resolve("/robots.txt").toASCIIString()
        val reply = fetcher.robots(policyUrl, 524_288)
        check(reply.status in 200..299 || reply.status in setOf(404, 410)) { "Robots policy unavailable" }
        val rules = RobotsRules(reply.text)
        var lastRequest = android.os.SystemClock.elapsedRealtime()
        while (!state.done() && fetcher.active()) {
            val item = state.queue.first()
            val address = requireNotNull(DestinationPolicy.onion(item.address))
            val remaining = state.queue.drop(1).toMutableList()
            val visited = state.visited + item.address
            if (!rules.permits(address)) {
                state = state.copy(queue = remaining, visited = visited, skipped = state.skipped + 1, retryPending = false)
                publish(state)
                continue
            }
            val readyAt = lastRequest + rules.delayMs
            while (fetcher.active() && android.os.SystemClock.elapsedRealtime() < readyAt) Thread.sleep(100)
            if (!fetcher.active()) break
            lastRequest = android.os.SystemClock.elapsedRealtime()
            val response = try {
                fetcher.page(item.address, 660_000).also {
                    if (retryableArchiveStatus(it.status)) throw IOException("Temporary archive HTTP failure")
                }
            } catch (_: ArchiveFetcher.ResponseTooLarge) {
                if (!fetcher.active()) return state
                state = state.copy(queue = remaining, visited = visited, attempted = state.attempted + 1,
                    skipped = state.skipped + 1, oversized = state.oversized + 1, retryPending = false)
                publish(state)
                continue
            } catch (error: Exception) {
                if (!fetcher.active()) return state
                if (state.limit == 1) throw error
                state = state.copy(retryPending = true)
                publish(state)
                return state
            }
            if (!fetcher.active()) break
            var capture: Pair<String, String>? = null
            if (response.status in 200..299 && response.text.isNotBlank() && !robotsDirective(response.robots, "noindex")) {
                val document = if (ResponseMetadata.mediaType(response.mediaType) == "text/plain") {
                    org.jsoup.nodes.Document(item.address).apply { body().text(response.text) }
                } else Jsoup.parse(response.text, item.address)
                val meta = document.select("meta[name=robots],meta[name=onionzprobot]").joinToString(",") { it.attr("content") }
                document.select("script,style,template,noscript,iframe,object,svg,form").remove()
                val plain = if (ResponseMetadata.mediaType(response.mediaType) == "text/plain") response.text
                else ResponseMetadata.readingText(document.body())
                if (!robotsDirective(meta, "noindex") && plain.isNotBlank()) {
                    if (!fetcher.active()) return state
                    capture = document.title() to plain
                }
                if (item.depth < 2 && !robotsDirective(meta, "nofollow") && !robotsDirective(response.robots, "nofollow")) {
                    val enqueued = remaining.mapTo(hashSetOf()) { it.address }
                    for (anchor in document.select("a[href]")) {
                        if (remaining.size >= 160) break
                        if (anchor.attr("rel").split(Regex("\\s+")).any { it.equals("nofollow", true) }) continue
                        val link = DestinationPolicy.onion(anchor.attr("href"), address) ?: continue
                        if (DestinationPolicy.origin(link) != DestinationPolicy.origin(seed)) continue
                        val clean = link.toASCIIString().substringBefore('#')
                        if (clean !in visited && enqueued.add(clean)) remaining.add(CrawlLink(clean, item.depth + 1))
                    }
                }
            }
            val next = state.copy(queue = remaining, visited = visited, attempted = state.attempted + 1,
                saved = state.saved + if (capture != null) 1 else 0, skipped = state.skipped + if (capture == null) 1 else 0,
                retryPending = false)
            if (capture != null) {
                if (!fetcher.active()) return state
                storage.savePage(item.address, capture.first, capture.second, state.collection,
                    state.takeIf { it.limit > 1 }, next.takeIf { it.limit > 1 })
            }
            state = next
            publish(state)
        }
        return state
    }

    private fun robotsDirective(value: String, directive: String): Boolean =
        value.lowercase(Locale.ROOT).split(Regex("[,\\s:]+")).any { it == directive || it == "none" }
}

internal class RobotsRules(raw: String) {
    private data class Rule(val allow: Boolean, val fragments: List<String>, val endAnchored: Boolean, val length: Int) {
        fun matches(path: String): Boolean {
            if (!path.startsWith(fragments.first())) return false
            if (fragments.size == 1) return !endAnchored || path.length == fragments.first().length
            val end = if (endAnchored) {
                if (!path.endsWith(fragments.last())) return false
                path.length - fragments.last().length
            } else path.length
            var position = fragments.first().length
            if (position > end) return false
            val endIndex = if (endAnchored) fragments.lastIndex else fragments.size
            for (index in 1 until endIndex) {
                val fragment = fragments[index]
                val found = path.indexOf(fragment, position)
                if (found < 0 || found + fragment.length > end) return false
                position = found + fragment.length
            }
            return true
        }
    }
    private val rules: List<Rule>
    val declaredDelayMs: Long?
    val delayMs: Long get() = maxOf(2000L, declaredDelayMs ?: 0L)

    init {
        val general = mutableListOf<Pair<String, String>>()
        val specific = mutableListOf<Pair<String, String>>()
        val labels = mutableListOf<String>()
        val directives = mutableListOf<Pair<String, String>>()
        var hasSpecific = false

        fun finish() {
            if (labels.any { it == "onionzprobot" }) {
                hasSpecific = true
                specific += directives
            }
            else if ("*" in labels) general += directives
            labels.clear()
            directives.clear()
        }

        for (input in raw.lineSequence()) {
            val line = input.substringBefore('#').trim()
            if (':' !in line) continue
            val name = line.substringBefore(':').trim().lowercase(Locale.ROOT)
            val value = line.substringAfter(':').trim()
            if (name == "user-agent") {
                if (directives.isNotEmpty()) finish()
                labels += value.lowercase(Locale.ROOT)
            } else if (labels.isNotEmpty() && name in setOf("allow", "disallow", "crawl-delay")) {
                directives += name to value
            }
        }
        finish()
        val selected = if (hasSpecific) specific else general
        declaredDelayMs = selected.filter { it.first == "crawl-delay" }.mapNotNull { it.second.toDoubleOrNull() }
            .filter { it.isFinite() && it >= 0 }.map { (it * 1000).toLong().coerceAtMost(Long.MAX_VALUE / 2) }
            .maxOrNull()
        rules = selected.filter { it.first != "crawl-delay" && it.second.startsWith('/') }
            .map { (kind, pattern) ->
                val last = pattern.endsWith('$')
                val body = if (last) pattern.dropLast(1) else pattern
                val segments = body.split('*').map(::normalise)
                val size = segments.sumOf { it.length - 2 * it.count { char -> char == '%' } }
                Rule(kind == "allow", segments, last, size)
            }
    }

    fun permits(url: URI): Boolean {
        val path = normalise(url.rawPath.ifBlank { "/" } + (url.rawQuery?.let { "?" + it } ?: ""))
        return rules.asSequence().filter { it.matches(path) }
            .maxWithOrNull(compareBy<Rule> { it.length }.thenBy { it.allow })?.allow ?: true
    }

    private fun normalise(value: String): String = buildString {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val hex = "0123456789ABCDEF"
        fun escaped(number: Int) {
            append('%')
            append(hex[number ushr 4])
            append(hex[number and 15])
        }
        var index = 0
        while (index < bytes.size) {
            val byte = bytes[index++].toInt() and 255
            if (byte == 37 && index + 1 < bytes.size) {
                val high = bytes[index].toInt().toChar().digitToIntOrNull(16)
                val low = bytes[index + 1].toInt().toChar().digitToIntOrNull(16)
                if (high != null && low != null) {
                    index += 2
                    val decoded = (high shl 4 or low).toChar()
                    if (decoded in 'A'..'Z' || decoded in 'a'..'z' || decoded in '0'..'9' || decoded in "-._~") {
                        append(decoded)
                    } else escaped(decoded.code)
                } else escaped(byte)
            } else if (byte in 33..126 && byte != 37) append(byte.toChar())
            else escaped(byte)
        }
    }
}
