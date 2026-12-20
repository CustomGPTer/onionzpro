// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.content.Context
import android.os.StatFs
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.InterruptedIOException
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher

data class SavedPage(val id: String, val address: String, val title: String, val saved: Long, val collection: String,
                     val truncated: Boolean = false, val starred: Boolean = false)
data class PrivateDownload(val id: String, val name: String, val type: String, val bytes: Long, val saved: Long)
class PrivateCleanupPending : java.io.IOException("Encrypted file cleanup is pending")
class PrivateStorageFull : java.io.IOException("Private storage limit reached")

class PrivateContent(private val context: Context) {
    private val vault = (context.applicationContext as OnionzApplication).vault
    private val dir = File(context.noBackupFilesDir, "private-content").apply {
        check(isDirectory || mkdirs())
    }
    private var reconciled = false
    private val stagingDownloads = mutableSetOf<String>()
    private val checkpoint = File(dir, "crawl-checkpoint")
    private val records by lazy { EncryptedArchiveIndex(File(dir, "archive-v2.sqlite"), vault) }
    private val prefs = context.getSharedPreferences("interface", Context.MODE_PRIVATE)
    private var archiveMigrated = false
    private var linksMigrated = false
    private var failuresMigrated = false
    @Volatile internal var archiveRevision = 0L
        private set

    internal data class PageMatch(val page: SavedPage, val score: Int, val excerpt: String)

    internal data class SearchSlice<T>(val offset: Int, val total: Int, val entries: List<T>)

    private class SearchWindow<T>(private val start: Int, private val order: Comparator<T>) {
        private val end = start.toLong() + ARCHIVE_PAGE_SIZE
        private val best = java.util.PriorityQueue(order.reversed())
        private var matches = 0

        fun add(value: T) {
            matches++
            if (best.size < end) best.add(value)
            else if (order.compare(value, best.peek()) < 0) {
                best.poll()
                best.add(value)
            }
        }

        fun page(): SearchSlice<T> {
            val offset = if (matches == 0) 0 else start.coerceAtMost(((matches - 1) / ARCHIVE_PAGE_SIZE) * ARCHIVE_PAGE_SIZE)
            return SearchSlice(offset, matches, best.sortedWith(order).drop(offset).take(ARCHIVE_PAGE_SIZE))
        }
    }

    internal fun searchPages(query: String, site: String, collection: String, sort: String,
                             savedOnly: Boolean, offset: Int): SearchSlice<PageMatch> {
        val request = ArchiveQuery(query)
        val table = synchronized(this) { reconcile(); pageRecords() }
        val newest = compareByDescending<PageMatch> { it.page.saved }.thenBy { it.page.id }
        val order = when (sort) {
            "newest" -> newest
            "title" -> compareBy<PageMatch> { it.page.title.lowercase(Locale.ROOT) }.then(newest)
            else -> compareByDescending<PageMatch> { it.score }.then(newest)
        }
        val window = SearchWindow(offset, order)
        table.scan("page") { row ->
            val entry = decodePage(row.body)
            if (!request.hostMatches(java.net.URI(entry.address).host, site) ||
                collection.isNotBlank() && !entry.collection.equals(collection.trim(), ignoreCase = true) ||
                savedOnly && !entry.starred) return@scan
            val body = try {
                if (request.hasContentTerms) readPage(entry.id) else ""
            } catch (_: FileNotFoundException) {
                // A newer capture or deletion may replace a body while a search is running.
                return@scan
            }
            val score = request.score(entry.title, body) ?: return@scan
            window.add(PageMatch(entry, score, request.excerpt(body)))
        }
        return window.page()
    }

    internal fun searchDiscovered(words: List<String>, offset: Int): SearchSlice<DiscoveredLink> {
        val table = synchronized(this) { linkRecords() }
        val window = SearchWindow(offset, compareBy(DiscoveredLink::address))
        table.scan("link") { row ->
            val entry = decodeLink(row.body)
            if (words.all { term ->
                entry.label.contains(term, true) || entry.address.contains(term, true) || entry.source.contains(term, true)
            }) window.add(entry)
        }
        return window.page()
    }

    @Synchronized
    internal fun markArchivedPage(id: String, starred: Boolean) {
        val index = pageRecords()
        val record = checkNotNull(index.byOwner("page", id)) { "Archive page no longer exists" }
        putPage(index, decodePage(record.body).copy(starred = starred), record.bytes)
        archiveRevision++
    }

    @Synchronized
    internal fun archiveSearchHistory(): List<String> {
        val list = index("archive-searches")
        return List(list.length()) { list.getString(it) }
    }

    @Synchronized
    internal fun storeArchiveSearch(query: String) {
        if (query.isBlank()) return
        val next = (listOf(query.take(240)) + archiveSearchHistory()).distinct().take(100)
        writeText(File(dir, "archive-searches"), JSONArray(next).toString())
    }

    @Synchronized
    internal fun forgetArchiveSearches() {
        AtomicFile(File(dir, "archive-searches")).delete()
    }

    @Synchronized
    internal fun savePage(
        url: String, title: String, text: String, collection: String,
        previous: CrawlState? = null, next: CrawlState? = null
    ): SavedPage {
        reconcile()
        val address = requireNotNull(DestinationPolicy.onion(url)).toASCIIString()
        val index = pageRecords()
        val tag = index.tag("page", address)
        val oldRecord = index.get("page", tag)
        val old = oldRecord?.body?.let(::decodePage)
        val excerpt = limitReadingText(text, MAX_READING_CHARS)
        val allocation = encryptedSize(excerpt)
        val retained = index.size("page") - (oldRecord?.bytes ?: 0L)
        val cap = if (prefs.getBoolean("archiveUnlimitedStorage", false)) Long.MAX_VALUE
            else prefs.getInt("archiveCapMb", CrawlPreferences.defaultStorageMb).coerceIn(200, 100_000) * 1_000_000L
        if (retained + allocation > cap || freeBeforeReserve() < allocation) {
            throw PrivateStorageFull()
        }
        val page = SavedPage(
            UUID.randomUUID().toString(), address,
            title.take(180).ifBlank { java.net.URI(address).host },
            System.currentTimeMillis(), collection.trim().take(60).ifBlank { old?.collection.orEmpty() },
            excerpt.length != text.length, old?.starred == true
        )
        val body = file("p-", page.id)
        writeText(body, excerpt, MAX_READING_BYTES)
        try {
            if (previous != null && next != null) {
                val transition = crawlRecord(previous).put("pageCommit", page.id).put("nextState", crawlRecord(next))
                writeText(checkpoint, transition.toString(), MAX_CHECKPOINT_BYTES)
            }
            putPage(index, page, allocation)
            archiveRevision++
        } catch (e: Exception) {
            body.delete()
            throw e
        }
        old?.let { if (!removeBody(file("p-", it.id))) reconciled = false }
        return page
    }

    @Synchronized
    fun readPage(id: String): String = readText(file("p-", id), max = MAX_READING_BYTES)

    @Synchronized
    fun movePage(id: String, collection: String) {
        val index = pageRecords()
        val record = checkNotNull(index.byOwner("page", id)) { "Archive page no longer exists" }
        putPage(index, decodePage(record.body).copy(collection = collection.trim().take(60)), record.bytes)
        archiveRevision++
    }

    @Synchronized
    fun deletePage(id: String) {
        val index = pageRecords()
        val record = index.byOwner("page", id) ?: return
        index.delete("page", record.tag)
        archiveRevision++
        purgeBody(file("p-", id))
    }

    private fun decodePage(row: JSONObject) = row.run {
        SavedPage(getString("id"), getString("address"), getString("title"), getLong("saved"),
            optString("collection"), optBoolean("truncated"), optBoolean("starred"))
    }

    private fun pageRecords(): EncryptedArchiveIndex {
        if (!archiveMigrated) {
            records.migrate("pages-v1") {
                val old = index("pages", MAX_ARCHIVE_INDEX_BYTES)
                for (i in 0 until old.length()) {
                    val page = decodePage(old.getJSONObject(i))
                    putPage(records, page, file("p-", page.id).length())
                }
            }
            AtomicFile(File(dir, "pages")).delete()
            archiveMigrated = true
        }
        return records
    }

    private fun pageIndex(): List<SavedPage> = buildList {
        pageRecords().scan("page") { add(decodePage(it.body)) }
    }

    private fun putPage(index: EncryptedArchiveIndex, page: SavedPage, allocation: Long) {
        index.put("page", index.tag("page", page.address), page.id, allocation,
            JSONObject().put("id", page.id).put("address", page.address).put("title", page.title)
                .put("saved", page.saved).put("collection", page.collection)
                .put("truncated", page.truncated).put("starred", page.starred))
    }

    @Synchronized
    fun downloads(): List<PrivateDownload> {
        reconcile()
        return downloadIndex()
    }

    private fun downloadIndex(): List<PrivateDownload> {
        val list = index("downloads")
        return List(list.length()) { i -> list.getJSONObject(i).run {
            PrivateDownload(getString("id"), getString("name"), getString("type"), getLong("bytes"), getLong("saved"))
        } }.sortedByDescending(PrivateDownload::saved)
    }

    @Synchronized
    fun availableDownloadBytes(): Long {
        val items = downloads()
        if (items.size >= MAX_DOWNLOAD_COUNT) return 0
        return minOf(MAX_DOWNLOAD, MAX_TOTAL - items.sumOf(PrivateDownload::bytes),
            freeBeforeReserve())
    }

    internal fun keepDownload(
        stream: InputStream, proposed: String, mime: String, length: Long, commit: DownloadCommit,
        active: () -> Boolean, progress: (Long) -> Unit
    ): PrivateDownload {
        val budget = availableDownloadBytes()
        if (budget == 0L || length > budget) throw PrivateStorageFull()
        val id = UUID.randomUUID().toString()
        val name = Normalizer.normalize(proposed, Normalizer.Form.NFKC).filter { !it.isISOControl() && it != '/' && it != '\\' }
            .take(160).trim().ifBlank { "download" }
        val path = file("d-", id)
        val temp = file("pending-", id)
        synchronized(this) { stagingDownloads.add(temp.name) }
        var count = 0L
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, vault.key())
            cipher.updateAAD(aad(path))
            check(cipher.iv.size == PrivateVault.IV_BYTES)
            stream.use { input ->
                temp.outputStream().use { output ->
                    output.write(cipher.iv)
                    val buffer = ByteArray(32768)
                    try {
                        while (true) {
                            if (!commit.active() || !active()) throw InterruptedIOException("Private session ended")
                            val size = input.read(buffer)
                            if (size < 0) break
                            count += size
                            if (count > budget || freeBeforeReserve() <= 0L) throw PrivateStorageFull()
                            cipher.update(buffer, 0, size)?.let(output::write)
                            progress(count)
                        }
                    } finally {
                        buffer.fill(0)
                    }
                    if (length > 0 && count != length) throw java.io.EOFException("Incomplete download")
                    if (!commit.active() || !active()) throw InterruptedIOException("Private session ended")
                    output.write(cipher.doFinal())
                    output.flush()
                    output.fd.sync()
                }
            }
            return synchronized(this) {
                val old = downloads()
                if (!active()) throw InterruptedIOException("Private session ended")
                if (old.size >= MAX_DOWNLOAD_COUNT || old.sumOf(PrivateDownload::bytes) + count > MAX_TOTAL) {
                    throw PrivateStorageFull()
                }
                commit.beginSave()
                check(temp.renameTo(path)) { "Could not commit encrypted download" }
                val item = PrivateDownload(id, name, mime.take(512), count,
                    System.currentTimeMillis())
                try {
                    writeDownloads(old + item)
                } catch (e: Exception) {
                    path.delete()
                    throw e
                }
                item
            }
        } finally {
            synchronized(this) {
                stagingDownloads.remove(temp.name)
                if (!removeBody(temp)) reconciled = false
            }
        }
    }

    @Synchronized
    fun downloadPreview(item: PrivateDownload): ByteArray {
        check(item.bytes <= 8_000_000)
        val path = file("d-", item.id)
        check(path.length() == item.bytes + PrivateVault.IV_BYTES + 16)
        return PrivateVault.decrypt(path.readBytes(), vault.key(), aad(path))
    }

    @Synchronized
    internal fun exportDownload(id: String, output: () -> java.io.OutputStream, active: () -> Boolean) {
        val item = downloadIndex().firstOrNull { it.id == id } ?: throw FileNotFoundException()
        val path = file("d-", id)
        check(path.length() == item.bytes + PrivateVault.IV_BYTES + 16)
        val key = vault.key().encoded
        try {
            fun readAuthenticated(destination: java.io.OutputStream?) {
                path.inputStream().buffered().use { input ->
                    val nonce = ByteArray(PrivateVault.IV_BYTES)
                    java.io.DataInputStream(input).readFully(nonce)
                    val gcm = org.bouncycastle.crypto.modes.GCMBlockCipher.newInstance(
                        org.bouncycastle.crypto.engines.AESEngine.newInstance())
                    gcm.init(false, org.bouncycastle.crypto.params.AEADParameters(
                        org.bouncycastle.crypto.params.KeyParameter(key), 128, nonce, aad(path)))
                    val buffer = ByteArray(32768)
                    val clear = ByteArray(buffer.size + 32)
                    try {
                        var written = 0L
                        while (true) {
                            if (!active()) throw InterruptedIOException("Export stopped")
                            val count = input.read(buffer)
                            if (count < 0) break
                            val ready = gcm.processBytes(buffer, 0, count, clear, 0)
                            destination?.write(clear, 0, ready)
                            written += ready
                        }
                        val tail = gcm.doFinal(clear, 0)
                        check(written + tail == item.bytes)
                        destination?.write(clear, 0, tail)
                    } finally {
                        clear.fill(0)
                    }
                }
            }
            // Authenticate all bytes before opening the user's chosen destination.
            readAuthenticated(null)
            check(active())
            output().use(::readAuthenticated)
        } finally {
            key.fill(0)
        }
    }

    @Synchronized
    fun deleteDownload(id: String) {
        writeDownloads(downloads().filterNot { it.id == id })
        purgeBody(file("d-", id))
    }

    private fun writeDownloads(downloads: List<PrivateDownload>) {
        val list = JSONArray()
        for (item in downloads) list.put(JSONObject().put("id", item.id).put("name", item.name)
            .put("type", item.type).put("bytes", item.bytes).put("saved", item.saved))
        writeText(File(dir, "downloads"), list.toString())
    }

    @Synchronized
    fun history(): List<Pair<String, String>> {
        val items = index("history")
        return List(items.length()) { i -> items.getJSONObject(i).run { getString("url") to getString("title") } }
    }

    @Synchronized
    fun visit(url: String, title: String) {
        val address = requireNotNull(DestinationPolicy.onion(url)).toASCIIString()
        val saved = (listOf(address to title.take(180)) + history().filterNot { it.first == address }).take(300)
        val items = JSONArray()
        for ((key, value) in saved) items.put(JSONObject().put("url", key).put("title", value))
        writeText(File(dir, "history"), items.toString())
    }

    @Synchronized
    fun clearHistory() = writeText(File(dir, "history"), "[]")

    @Synchronized
    fun backUp(snapshot: String) = writeText(File(dir, "favourites-backup"), snapshot, PrivateLibrary.MAX_FILE_SIZE)

    @Synchronized
    fun readBackup(): String = readText(File(dir, "favourites-backup"), PrivateLibrary.MAX_FILE_SIZE)

    @Synchronized
    internal fun readBridges(): Array<String> {
        val entries = index("bridge-settings")
        require(entries.length() <= 8)
        return Array(entries.length()) { entries.getString(it).also { line -> require(line.length in 1..320) } }
    }

    @Synchronized
    internal fun saveBridges(lines: Array<String>) {
        writeText(File(dir, "bridge-settings"), JSONArray(lines.toList()).toString())
    }

    @Synchronized
    internal fun saveCrawl(state: CrawlState) {
        if (state.durable) records.put("crawl", "active", "", 0L, crawlRecord(state))
        else writeText(checkpoint, crawlRecord(state).toString(), MAX_CHECKPOINT_BYTES)
    }

    @Synchronized
    internal fun prepareDiscovery(state: CrawlState, tuning: CrawlTuning): CrawlState {
        check(state.discovery)
        records.tune(tuning.memoryMb)
        if (state.durable) {
            saveCrawl(state)
            return state
        }
        val migrated = records.transaction {
            records.clearFrontier()
            state.queue.forEach { records.add(it) }
            for (address in state.visited) {
                records.add(CrawlLink(address, 0))
                records.completed(records.tag("queue", address))
            }
            state.copy(queue = emptyList(), visited = emptySet(), durable = true,
                pending = records.pendingCount()).also(::saveCrawl)
        }
        removeLegacyCheckpoint()
        return migrated
    }

    @Synchronized
    internal fun orderDiscovery(batch: Int, siteLimit: Int) = records.batch(batch, siteLimit)

    @Synchronized
    internal fun queuedDiscovery(limit: Int = 150) = records.pending(limit, true)

    @Synchronized
    internal fun hasQueuedDiscovery(key: String) =
        records.get("queued-manual", records.tag("queued-manual", key)) != null

    @Synchronized
    internal fun addDiscoverySource(link: CrawlLink, currentBatch: Int): CrawlState =
        addDiscoverySources(listOf(link), currentBatch, "", automatic = true)

    @Synchronized
    internal fun addDiscoverySources(
        links: List<CrawlLink>, currentBatch: Int, collection: String, automatic: Boolean = false, retry: Boolean = false
    ): CrawlState {
        require(links.isNotEmpty())
        val active = readCrawl()
        check(active == null || active.discovery) { "Finish the legacy crawl before adding new sources" }
        val initial = active ?: CrawlState.discover(links.map(CrawlLink::address), currentBatch, collection,
            links.filter(CrawlLink::linksOnly).mapTo(hashSetOf(), CrawlLink::address))
        val ready = if (initial.durable) initial else prepareDiscovery(initial, CrawlTuning.from(prefs))
        return records.transaction {
            for (link in links) {
                if (retry) records.addAgain(link) else records.add(link)
                if (automatic) records.put("queued-manual", records.tag("queued-manual", link.address), "", 0L, JSONObject())
            }
            ready.copy(pending = records.pendingCount()).also(::saveCrawl)
        }
    }

    @Synchronized
    internal fun finishIfQueued(key: String, action: () -> Unit) {
        if (records.isQueued(key)) action()
    }

    @Synchronized
    internal fun moveQueuedBefore(moving: String, target: String) {
        records.moveBefore(moving, target)
    }

    @Synchronized
    internal fun changeQueue(key: String, action: QueueAction) {
        val state = readCrawl()?.takeIf { it.durable } ?: return
        records.transaction {
            records.queueAction(key, action)
            saveCrawl(state.copy(pending = records.pendingCount()))
        }
    }

    @Synchronized
    internal fun finishDiscoveryEntry(state: CrawlState, key: String, links: List<CrawlLink>): CrawlState =
        records.transaction {
            records.completed(key)
            links.forEach { records.add(it) }
            state.copy(pending = records.pendingCount()).also(::saveCrawl)
        }

    private fun crawlRecord(state: CrawlState): JSONObject {
        val queue = JSONArray()
        for (link in state.queue) queue.put(JSONObject().put("address", link.address).put("depth", link.depth))
        return JSONObject().put("seed", state.seed).put("collection", state.collection)
            .put("limit", state.limit).put("queue", queue).put("visited", JSONArray(state.visited.toList()))
            .put("attempted", state.attempted).put("saved", state.saved).put("skipped", state.skipped)
            .put("retryPending", state.retryPending).put("oversized", state.oversized)
            .put("discovery", state.discovery)
    }

    @Synchronized
    internal fun readCrawl(): CrawlState? {
        val active = records.get("crawl", "active")?.body
        if (active != null) return CrawlState(active.getString("seed"), active.getInt("limit"),
            active.optString("collection"), emptyList(), attempted = active.getInt("attempted"),
            saved = active.getInt("saved"), skipped = active.getInt("skipped"),
            oversized = active.optInt("oversized"), discovery = true, durable = true, pending = records.pendingCount())
            .takeUnless(CrawlState::done)
        val persisted = try {
            JSONObject(readText(checkpoint, MAX_CHECKPOINT_BYTES))
        } catch (error: FileNotFoundException) {
            if (checkpoint.exists()) throw error
            return null
        }
        val committedPage = persisted.optString("pageCommit")
        val state = if (committedPage.isNotEmpty() && pageRecords().byOwner("page", committedPage) != null) {
            persisted.getJSONObject("nextState").also {
                writeText(checkpoint, it.toString(), MAX_CHECKPOINT_BYTES)
            }
        } else persisted
        val seed = requireNotNull(DestinationPolicy.onion(state.getString("seed")))
        val discovery = state.optBoolean("discovery")
        val origin = DestinationPolicy.origin(seed)
        fun address(raw: String): String {
            val item = requireNotNull(DestinationPolicy.onion(raw))
            require((discovery || DestinationPolicy.origin(item) == origin) && item.rawFragment == null)
            return item.toASCIIString()
        }
        val queue = state.getJSONArray("queue")
        require(queue.length() <= if (discovery) DISCOVERY_QUEUE_LIMIT else 160)
        val pending = List(queue.length()) { index -> queue.getJSONObject(index).run {
            CrawlLink(address(getString("address")), getInt("depth").also { require(it in 0..(if (discovery) DISCOVERY_DEPTH_LIMIT else 2)) })
        } }
        val visited = state.getJSONArray("visited")
        require(visited.length() <= if (discovery) DISCOVERY_QUEUE_LIMIT else 400)
        val limit = state.getInt("limit").also { require(it in 1..(if (discovery) LEGACY_DISCOVERY_PAGE_LIMIT else 50)) }
        val attempted = state.getInt("attempted").also { require(it in 0..limit) }
        val saved = state.getInt("saved").also { require(it in 0..attempted) }
        val skipped = state.getInt("skipped").also { require(it in 0..(if (discovery) DISCOVERY_QUEUE_LIMIT else 400)) }
        return CrawlState(seed.toASCIIString(), limit, state.getString("collection").take(60), pending,
            (0 until visited.length()).mapTo(hashSetOf()) { address(visited.getString(it)) },
            attempted, saved, skipped, state.optBoolean("retryPending"),
            state.optInt("oversized").coerceIn(0, skipped), discovery).takeUnless(CrawlState::done)
    }

    @Synchronized
    internal fun deleteCrawl() {
        records.transaction {
            records.delete("crawl", "active")
            records.clearFrontier()
        }
        removeLegacyCheckpoint()
    }

    private fun removeLegacyCheckpoint() {
        AtomicFile(checkpoint).delete()
        check(!checkpoint.exists() && !File(checkpoint.path + ".bak").exists() &&
            !File(checkpoint.path + ".new").exists())
    }

    @Synchronized
    internal fun scriptSites(): Set<String> {
        val rows = index("script-sites")
        return (0 until rows.length()).mapTo(linkedSetOf()) { rows.getString(it) }
    }

    @Synchronized
    internal fun changeScriptSites(origin: String?, allow: Boolean): Set<String> {
        val sites = scriptSites().toMutableSet()
        if (origin == null) sites.clear()
        else {
            val validated = requireNotNull(DestinationPolicy.onion(origin))
            check(DestinationPolicy.origin(validated) == origin)
            if (allow) sites.add(origin) else sites.remove(origin)
        }
        check(sites.size <= 64)
        writeText(File(dir, "script-sites"), JSONArray(sites.toList()).toString())
        return sites
    }

    internal data class CrawlSource(val address: String, val enabled: Boolean, val linksOnly: Boolean)

    @Synchronized
    internal fun sourceSettings(): List<CrawlSource> {
        val list = index("crawl-sources")
        return (0 until list.length()).map { i ->
            val row = list.optJSONObject(i)
            CrawlSource(row?.getString("url") ?: list.getString(i), row?.optBoolean("enabled", true) ?: true,
                row?.optBoolean("linksOnly", false) ?: false)
        }
    }

    @Synchronized
    internal fun sources(): List<String> = sourceSettings().map(CrawlSource::address)

    @Synchronized
    internal fun enabledSources(): List<String> = sourceSettings().filter(CrawlSource::enabled).map(CrawlSource::address)

    @Synchronized
    internal fun linkOnlySources(): Set<String> = sourceSettings().filter(CrawlSource::linksOnly)
        .mapTo(hashSetOf(), CrawlSource::address)

    @Synchronized
    internal fun setSources(addresses: List<String>) {
        val old = sourceSettings().associateBy(CrawlSource::address)
        val normal = addresses.mapNotNull { crawlAddress(it) }.distinct()
        saveSourceSettings(normal.map { old[it] ?: CrawlSource(it, true, false) })
    }

    @Synchronized
    internal fun saveSourceSettings(sources: List<CrawlSource>) {
        require(sources.size <= 500 && sources.map(CrawlSource::address).distinct().size == sources.size)
        val data = JSONArray()
        for (source in sources) {
            require(crawlAddress(source.address) == source.address)
            data.put(JSONObject().put("url", source.address).put("enabled", source.enabled)
                .put("linksOnly", source.linksOnly))
        }
        writeText(File(dir, "crawl-sources"), data.toString(), 4_000_000)
    }

    @Synchronized
    internal fun continueDiscovery(state: CrawlState, limit: Int): CrawlState = records.transaction {
        val current = readCrawl()?.takeIf { it.durable } ?: state
        if (current.durable) records.resetSiteBudget()
        current.nextBatch(limit).also(::saveCrawl)
    }

    @Synchronized
    internal fun clearPageText() {
        val index = pageRecords()
        val ids = buildList { index.scan("page") { add(decodePage(it.body).id) } }
        index.clear("page")
        archiveRevision++
        for (id in ids) if (!removeBody(file("p-", id))) reconciled = false
    }

    private fun linkRecords(): EncryptedArchiveIndex {
        if (!linksMigrated) {
            records.migrate("links-v1") {
                for (bucket in 0 until LINK_BUCKETS) {
                    val rows = index("links-$bucket", MAX_LINK_BUCKET_BYTES)
                    for (i in 0 until rows.length()) {
                        val row = rows.getJSONArray(i)
                        putLink(records, DiscoveredLink(row.getString(0), row.getString(1), row.getString(2)))
                    }
                }
            }
            for (bucket in 0 until LINK_BUCKETS) AtomicFile(File(dir, "links-$bucket")).delete()
            linksMigrated = true
        }
        return records
    }

    private fun decodeLink(body: JSONObject) =
        DiscoveredLink(body.getString("address"), body.optString("label"), body.optString("source"))

    private fun putLink(index: EncryptedArchiveIndex, entry: DiscoveredLink) {
        val key = index.tag("link", entry.address)
        val previous = index.get("link", key)?.body?.let(::decodeLink)
        val label = previous?.label.orEmpty().ifBlank { entry.label }.take(180)
        val source = previous?.source.orEmpty().ifBlank { entry.source }
        if (previous != null && previous.label == label && previous.source == source) return
        index.put("link", key, index.tag("host", java.net.URI(entry.address).host), 0,
            JSONObject().put("address", entry.address).put("label", label).put("source", source))
    }

    @Synchronized
    internal fun rememberLinks(links: Collection<DiscoveredLink>) {
        val index = linkRecords()
        if (freeBeforeReserve() <= 0L) throw PrivateStorageFull()
        index.transaction { links.forEach { putLink(index, it) } }
    }

    @Synchronized
    internal fun discoveredLinks(maximum: Int = Int.MAX_VALUE): List<DiscoveredLink> {
        val index = linkRecords()
        return buildList {
            index.scan("link", maximum = maximum) { add(decodeLink(it.body)) }
        }
    }

    @Synchronized
    internal fun archiveStats(): Triple<Int, Int, Long> =
        Triple(linkRecords().count("link"), pageRecords().count("page"), pageRecords().size("page"))

    private fun failureRecords(): EncryptedArchiveIndex {
        if (!failuresMigrated) {
            records.migrate("failures-v1") {
                val legacy = index("crawl-failures")
                for (i in 0 until legacy.length()) putFailure(legacy.getString(i), "unknown")
            }
            AtomicFile(File(dir, "crawl-failures")).delete()
            failuresMigrated = true
        }
        return records
    }

    @Synchronized
    internal fun failedLinks(): List<Pair<String, String>> = buildList {
        failureRecords().scan("failure", maximum = 500) {
            add(it.body.getString("address") to it.body.getString("reason"))
        }
    }

    private fun putFailure(address: String, reason: String) {
        records.put("failure", records.tag("failure", address),
            records.tag("host", java.net.URI(address).host), 0,
            JSONObject().put("address", address).put("reason", reason))
    }

    @Synchronized
    internal fun rememberFailure(address: String, reason: String) {
        val index = failureRecords()
        if (reason.isEmpty()) index.delete("failure", index.tag("failure", address))
        else putFailure(address, reason)
    }

    @Synchronized
    internal fun indexSites(): List<Pair<String, Int>> =
        (pageIndex().map(SavedPage::address) + discoveredLinks().map(DiscoveredLink::address))
            .distinct().groupingBy { java.net.URI(it).host }.eachCount().toList()
            .sortedByDescending { it.second }

    @Synchronized
    internal fun checkIndex() {
        for (page in pageIndex()) {
            check(DestinationPolicy.onion(page.address) != null)
            readPage(page.id)
        }
        for (link in discoveredLinks()) check(DestinationPolicy.onion(link.address) != null)
        readCrawl()
    }

    @Synchronized
    internal fun removeIndexedSite(host: String?) {
        val pages = pageIndex()
        val remove = pages.filter { host == null || java.net.URI(it.address).host == host }
        for (page in remove) deletePage(page.id)
        val links = linkRecords()
        links.clear("link", host?.let { links.tag("host", it) })
        if (host != null) records.removeSiteFromFrontier(host)
        failureRecords().clear("failure", host?.let { records.tag("host", it) })
        val pending = readCrawl()
        if (host == null || (pending != null && !pending.durable && java.net.URI(pending.seed).host == host)) deleteCrawl()
        else if (pending != null && pending.discovery && !pending.durable) saveCrawl(pending.copy(
            queue = pending.queue.filterNot { java.net.URI(it.address).host == host }))
        if (host == null) {
            records.clear("queued-manual")
            AtomicFile(File(dir, "archive-searches")).delete()
        }
    }

    private fun reconcile() {
        if (reconciled) return
        val pages = pageIndex().mapTo(hashSetOf()) { "p-" + it.id }
        val downloads = downloadIndex().mapTo(hashSetOf()) { "d-" + it.id }
        val pattern = Regex("(?:p-|d-|pending-)[a-f0-9-]{36}")
        for (entry in checkNotNull(dir.listFiles())) {
            val name = entry.name.removeSuffix(".bak").removeSuffix(".new")
            if (pattern.matches(name) && name !in pages && name !in downloads && name !in stagingDownloads) {
                check(entry.delete() || !entry.exists()) { "Could not clean private storage" }
            }
        }
        reconciled = true
    }

    private fun removeBody(file: File): Boolean = file.delete() || !file.exists()

    // Observe available disk space without asking Android to remove cached data.
    private fun freeBeforeReserve() = (StatFs(dir.path).availableBytes - DISK_RESERVE).coerceAtLeast(0)

    private fun purgeBody(file: File) {
        if (!removeBody(file)) {
            reconciled = false
            throw PrivateCleanupPending()
        }
    }

    private fun index(name: String, max: Int = 4_000_000): JSONArray {
        val file = File(dir, name)
        return try {
            JSONArray(readText(file, max))
        } catch (e: FileNotFoundException) {
            if (file.exists()) throw e
            JSONArray()
        }
    }

    private fun writeText(file: File, text: String, max: Int = Int.MAX_VALUE) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        try {
            check(bytes.size <= max - PrivateVault.IV_BYTES - 16) { "Private content exceeds its storage limit" }
            PrivateVault.writeAtomic(AtomicFile(file), PrivateVault.encrypt(bytes, vault.key(), aad(file)))
        } finally {
            bytes.fill(0)
        }
    }

    private fun encryptedSize(text: String): Long {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return try { bytes.size.toLong() + PrivateVault.IV_BYTES + 16 } finally { bytes.fill(0) }
    }

    private fun readText(file: File, max: Int): String {
        val bytes = AtomicFile(file).openRead().use {
            check(it.channel.size() <= max) { "Private content exceeds its storage limit" }
            it.readBytes()
        }
        val clear = PrivateVault.decrypt(bytes, vault.key(), aad(file))
        return try { clear.toString(Charsets.UTF_8) } finally { clear.fill(0) }
    }

    private fun file(prefix: String, id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(dir, prefix + id)
    }

    private fun aad(file: File) = ("Onionz Pro private content v1 " + file.name).toByteArray()

    companion object {
        const val ARCHIVE_PAGE_SIZE = 30
        private const val LINK_BUCKETS = 64
        private const val MAX_LINK_BUCKET_BYTES = 8_000_000
        internal const val MAX_ARCHIVE_INDEX_BYTES = 12_000_000
        internal const val MAX_READING_CHARS = 660_000
        private const val MAX_READING_BYTES = 2_650_000
        private const val MAX_CHECKPOINT_BYTES = 8_000_000
        private const val DISK_RESERVE = 32L * 1024 * 1024
        private const val MAX_DOWNLOAD_COUNT = 200
        internal fun limitReadingText(text: String, limit: Int): String {
            if (text.length <= limit) return text
            val end = if (limit > 0 && Character.isHighSurrogate(text[limit - 1]) &&
                Character.isLowSurrogate(text[limit])) limit - 1 else limit
            return text.substring(0, end)
        }
        const val MAX_DOWNLOAD: Long = 200_000_000
        const val MAX_TOTAL: Long = 1_000_000_000
    }
}
