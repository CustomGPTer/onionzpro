// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** SQLite stores encrypted records and keyed lookup tags. Page bodies remain encrypted files. */
internal class EncryptedArchiveIndex(file: File, private val vault: PrivateVault) {
    private val database = SQLiteDatabase.openOrCreateDatabase(file, null).apply {
        execSQL("CREATE TABLE IF NOT EXISTS entries (id INTEGER PRIMARY KEY, kind TEXT NOT NULL, tag TEXT NOT NULL, owner TEXT NOT NULL, bytes INTEGER NOT NULL, payload BLOB NOT NULL, UNIQUE(kind,tag))")
        execSQL("CREATE INDEX IF NOT EXISTS entries_kind_owner ON entries(kind,owner)")
        execSQL("CREATE TABLE IF NOT EXISTS migrations (name TEXT PRIMARY KEY)")
        execSQL("CREATE TABLE IF NOT EXISTS frontier (id INTEGER PRIMARY KEY, tag TEXT UNIQUE NOT NULL, site TEXT NOT NULL, status INTEGER NOT NULL DEFAULT 0, priority INTEGER NOT NULL DEFAULT 0, payload BLOB NOT NULL)")
        execSQL("CREATE INDEX IF NOT EXISTS frontier_pending ON frontier(status,priority,id)")
        execSQL("CREATE INDEX IF NOT EXISTS frontier_site ON frontier(site,status)")
        execSQL("CREATE INDEX IF NOT EXISTS frontier_site_order ON frontier(site,status,priority,id)")
        execSQL("PRAGMA recursive_triggers=ON")
        execSQL("CREATE TABLE IF NOT EXISTS archive_sizes (kind TEXT PRIMARY KEY, bytes INTEGER NOT NULL)")
        execSQL("INSERT OR IGNORE INTO archive_sizes(kind,bytes) SELECT kind,SUM(bytes) FROM entries GROUP BY kind")
        execSQL("""CREATE TRIGGER IF NOT EXISTS archive_size_add AFTER INSERT ON entries BEGIN
            INSERT OR IGNORE INTO archive_sizes(kind,bytes) VALUES (NEW.kind,0);
            UPDATE archive_sizes SET bytes=bytes+NEW.bytes WHERE kind=NEW.kind;
            END""")
        execSQL("""CREATE TRIGGER IF NOT EXISTS archive_size_remove AFTER DELETE ON entries BEGIN
            UPDATE archive_sizes SET bytes=bytes-OLD.bytes WHERE kind=OLD.kind;
            END""")
    }

    data class Entry(val tag: String, val bytes: Long, val body: JSONObject)
    data class Pending(val key: String, val link: CrawlLink, val paused: Boolean)
    fun tune(memoryMb: Int) { database.execSQL("PRAGMA cache_size=-${memoryMb.coerceIn(8, 256) * 1024}") }

    fun tag(domain: String, value: String): String {
        val material = vault.key().encoded
        try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(material, "HmacSHA256"))
            val digest = mac.doFinal(("archive-index-v2/$domain\u0000$value").toByteArray())
            return buildString(digest.size * 2) {
                for (byte in digest) {
                    val unsigned = byte.toInt() and 255
                    append("0123456789abcdef"[unsigned ushr 4])
                    append("0123456789abcdef"[unsigned and 15])
                }
            }
        } finally { material.fill(0) }
    }

    private fun encrypt(kind: String, tag: String, value: JSONObject): ByteArray {
        val bytes = value.toString().toByteArray()
        return try { PrivateVault.encrypt(bytes, vault.key(), "archive-v2/$kind/$tag".toByteArray()) }
        finally { bytes.fill(0) }
    }

    private fun decrypt(kind: String, tag: String, cipher: ByteArray): JSONObject {
        val clear = PrivateVault.decrypt(cipher, vault.key(), "archive-v2/$kind/$tag".toByteArray())
        return try { JSONObject(clear.toString(Charsets.UTF_8)) } finally { clear.fill(0) }
    }

    fun put(kind: String, tag: String, owner: String, size: Long, value: JSONObject) {
        val row = ContentValues().apply {
            put("kind", kind); put("tag", tag); put("owner", owner); put("bytes", size)
            put("payload", encrypt(kind, tag, value))
        }
        check(database.insertWithOnConflict("entries", null, row, SQLiteDatabase.CONFLICT_REPLACE) >= 0)
    }

    fun get(kind: String, tag: String): Entry? =
        database.rawQuery("SELECT bytes,payload FROM entries WHERE kind=? AND tag=?", arrayOf(kind, tag)).use {
            if (it.moveToFirst()) Entry(tag, it.getLong(0), decrypt(kind, tag, it.getBlob(1))) else null
        }

    fun byOwner(kind: String, owner: String): Entry? =
        database.rawQuery("SELECT tag,bytes,payload FROM entries WHERE kind=? AND owner=? LIMIT 1",
            arrayOf(kind, owner)).use {
            if (it.moveToFirst()) {
                val tag = it.getString(0)
                Entry(tag, it.getLong(1), decrypt(kind, tag, it.getBlob(2)))
            } else null
        }

    fun scan(kind: String, owner: String? = null, maximum: Int = Int.MAX_VALUE, visit: (Entry) -> Unit) {
        val restriction = if (owner == null) "" else " AND owner=?"
        val filters = if (owner == null) listOf(kind) else listOf(kind, owner)
        val args = (filters + maximum.toString()).toTypedArray()
        database.rawQuery("SELECT tag,bytes,payload FROM entries WHERE kind=?$restriction ORDER BY id LIMIT ?", args).use {
            while (it.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val tag = it.getString(0)
                visit(Entry(tag, it.getLong(1), decrypt(kind, tag, it.getBlob(2))))
            }
        }
    }

    fun count(kind: String): Int = number("SELECT COUNT(*) FROM entries WHERE kind=?", arrayOf(kind)).toInt()
    fun size(kind: String): Long = number("SELECT COALESCE((SELECT bytes FROM archive_sizes WHERE kind=?),0)", arrayOf(kind))
    fun delete(kind: String, tag: String) { database.delete("entries", "kind=? AND tag=?", arrayOf(kind, tag)) }
    fun clear(kind: String, owner: String? = null) {
        if (owner == null) database.delete("entries", "kind=?", arrayOf(kind))
        else database.delete("entries", "kind=? AND owner=?", arrayOf(kind, owner))
    }

    fun <T> transaction(action: () -> T): T {
        database.beginTransaction()
        return try { action().also { database.setTransactionSuccessful() } } finally { database.endTransaction() }
    }

    fun migrate(name: String, action: () -> Unit) {
        transaction {
            if (number("SELECT COUNT(*) FROM migrations WHERE name=?", arrayOf(name)) == 0L) {
                action()
                database.execSQL("INSERT INTO migrations(name) VALUES (?)", arrayOf(name))
            }
        }
    }

    private fun number(sql: String, args: Array<String> = emptyArray()): Long =
        database.rawQuery(sql, args).use { check(it.moveToFirst()); it.getLong(0) }

    fun add(link: CrawlLink, priority: Int = 0) {
        val key = tag("queue", link.address)
        val row = ContentValues().apply {
            put("tag", key)
            put("site", tag("queue-site", crawlService(link.address)))
            put("priority", priority)
            put("payload", encrypt("queue", key, JSONObject().put("url", link.address)
                .put("depth", link.depth).put("linksOnly", link.linksOnly)))
        }
        database.insertWithOnConflict("frontier", null, row, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun pending(limit: Int, includePaused: Boolean = false): List<Pending> =
        queryPending("SELECT tag,payload,status FROM frontier WHERE " +
            (if (includePaused) "status IN (0,2)" else "status=0") + " ORDER BY priority DESC,id LIMIT ?", arrayOf(limit.toString()))

    fun batch(limit: Int, siteLimit: Int): List<Pending> = queryPending(
        """SELECT f.tag,f.payload,f.status FROM frontier f
           INNER JOIN (SELECT site,COALESCE(MAX(CASE WHEN status=0 THEN priority END),0) AS p,
                             SUM(CASE WHEN status=1 THEN 1 ELSE 0 END) AS done
                       FROM frontier WHERE status IN (0,1)
                       GROUP BY site HAVING done < CAST(? AS INTEGER) AND SUM(CASE WHEN status=0 THEN 1 ELSE 0 END)>0) s
                       ON s.site=f.site AND f.priority=s.p
           WHERE f.status=0 AND f.id=(SELECT MIN(id) FROM frontier
                                      WHERE site=f.site AND status=0 AND priority=f.priority)
           ORDER BY f.priority DESC,f.id LIMIT ?""".trimIndent(), arrayOf(siteLimit.toString(), limit.toString()))

    private fun queryPending(query: String, args: Array<String>): List<Pending> =
        database.rawQuery(query, args).use {
            buildList {
                while (it.moveToNext()) {
                    val key = it.getString(0)
                    val body = decrypt("queue", key, it.getBlob(1))
                    add(Pending(key, CrawlLink(body.getString("url"), body.getInt("depth"), body.optBoolean("linksOnly")),
                        it.getInt(2) == 2))
                }
            }
        }

    fun pendingCount(): Int = number("SELECT COUNT(*) FROM frontier WHERE status IN (0,2)").toInt()

    fun isQueued(key: String): Boolean =
        number("SELECT COUNT(*) FROM frontier WHERE tag=? AND status=0", arrayOf(key)) > 0

    fun addAgain(link: CrawlLink) {
        database.delete("frontier", "tag=? AND status IN (1,3)", arrayOf(tag("queue", link.address)))
        add(link)
    }

    fun completed(key: String) {
        database.execSQL("UPDATE frontier SET status=1 WHERE tag=? AND status=0", arrayOf(key))
    }

    fun queueAction(key: String, action: QueueAction) {
        when (action) {
            QueueAction.PAUSE -> database.execSQL("UPDATE frontier SET status=2 WHERE tag=? AND status=0", arrayOf(key))
            QueueAction.RESUME -> database.execSQL("UPDATE frontier SET status=0 WHERE tag=? AND status=2", arrayOf(key))
            QueueAction.PRIORITISE -> database.execSQL(
                "UPDATE frontier SET priority=(SELECT COALESCE(MAX(priority),0)+1 FROM frontier) WHERE tag=? AND status IN (0,2)",
                arrayOf(key))
            QueueAction.REMOVE -> database.delete("frontier", "tag=? AND status IN (0,2)", arrayOf(key))
        }
    }

    fun moveBefore(moving: String, target: String) = transaction {
        if (moving == target) return@transaction
        val rows = pending(150, true).map(Pending::key).toMutableList()
        if (!rows.remove(moving) || target !in rows) return@transaction
        rows.add(rows.indexOf(target), moving)
        val highest = number("SELECT COALESCE(MAX(priority),0) FROM frontier")
        rows.forEachIndexed { position, key ->
            database.execSQL("UPDATE frontier SET priority=? WHERE tag=? AND status IN (0,2)",
                arrayOf<Any>(highest + rows.size - position, key))
        }
    }

    fun resetSiteBudget() { database.execSQL("UPDATE frontier SET status=3 WHERE status=1") }

    fun clearFrontier() { database.delete("frontier", null, null) }

    fun removeSiteFromFrontier(host: String) {
        database.delete("frontier", "site=? AND status IN (0,2)", arrayOf(tag("queue-site", crawlService("http://$host/"))))
    }
}

internal enum class QueueAction { PAUSE, RESUME, PRIORITISE, REMOVE }

internal fun crawlService(address: String): String =
    java.net.URI(address).host.split('.').takeLast(2).joinToString(".")
