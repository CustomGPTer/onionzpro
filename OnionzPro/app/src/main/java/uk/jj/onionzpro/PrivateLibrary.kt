// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Favourite(val id: String, val title: String, val address: String, val note: String)
class ExistingFavourite(val item: Favourite) : IllegalArgumentException("This address is already saved")

class PrivateLibrary(context: Context) {
    private val vault = (context.applicationContext as OnionzApplication).vault
    private val stored = AtomicFile(File(context.noBackupFilesDir, "favourites.v1"))

    @Synchronized
    fun read(): List<Favourite> {
        val encoded = try {
            stored.openRead().use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(bytes.size() + count <= MAX_FILE_SIZE) { "Private library exceeds its size limit" }
                    bytes.write(buffer, 0, count)
                }
                bytes.toByteArray()
            }
        } catch (error: FileNotFoundException) {
            if (stored.baseFile.exists()) throw error
            return emptyList()
        }
        check(encoded.size >= HEADER_SIZE + 16 && (encoded[0] == VERSION || encoded[0] == LEGACY_VERSION)) {
            "Unrecognised private library format"
        }
        val nonce = encoded.copyOfRange(1, HEADER_SIZE)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = if (encoded[0] == LEGACY_VERSION) legacyKey() else vault.key()
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
        cipher.updateAAD(FIELD_CONTEXT)
        val decoded = cipher.doFinal(encoded, HEADER_SIZE, encoded.size - HEADER_SIZE)
        return try {
            val records = JSONArray(String(decoded, Charsets.UTF_8))
            check(records.length() <= MAX_FAVOURITES)
            List(records.length()) { index ->
                records.getJSONObject(index).run {
                    Favourite(getString("id"), getString("title"), getString("address"), getString("note"))
                }
            }
        } finally {
            decoded.fill(0)
        }
    }

    @Synchronized
    fun find(address: String): Favourite? {
        val canonical = canonicalAddress(address) ?: return null
        return read().firstOrNull { canonicalAddress(it.address) == canonical }
    }

    @Synchronized
    fun save(id: String?, title: String, rawAddress: String, note: String) {
        val address = requireNotNull(canonicalAddress(rawAddress))
        val records = read().toMutableList()
        val previous = if (id == null) -1 else records.indexOfFirst { it.id == id }
        require(id == null || previous >= 0)
        val sameAddress = previous >= 0 && canonicalAddress(records[previous].address) == address
        if (!sameAddress) {
            records.firstOrNull { canonicalAddress(it.address) == address }?.let { throw ExistingFavourite(it) }
        }
        require(previous >= 0 || records.size < MAX_FAVOURITES)
        val item = Favourite(
            if (previous >= 0) records[previous].id else UUID.randomUUID().toString(),
            title.trim().take(140).ifBlank { java.net.URI(address).host },
            address,
            note.trim().take(1500)
        )
        if (previous >= 0) records[previous] = item else records.add(0, item)
        persist(records)
    }

    @Synchronized
    fun remove(id: String) = persist(read().filterNot { it.id == id })

    @Synchronized
    fun snapshot(): String = recordsJson(read()).toString()

    @Synchronized
    fun restore(snapshot: String) {
        val items = JSONArray(snapshot)
        require(items.length() <= MAX_FAVOURITES)
        val valid = (0 until items.length()).map { index ->
            items.getJSONObject(index).run {
                val url = requireNotNull(canonicalAddress(getString("address")))
                Favourite(UUID.randomUUID().toString(), getString("title").take(140), url, getString("note").take(1500))
            }
        }
        persist(valid)
    }

    private fun canonicalAddress(input: String): String? = DestinationPolicy.onion(input)?.toASCIIString()

    private fun recordsJson(records: List<Favourite>): JSONArray {
        val payload = JSONArray()
        records.forEach {
            payload.put(JSONObject().put("id", it.id).put("title", it.title)
                .put("address", it.address).put("note", it.note))
        }
        return payload
    }

    private fun persist(records: List<Favourite>) {
        val plain = recordsJson(records).toString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val sealed = try {
            cipher.init(Cipher.ENCRYPT_MODE, vault.key())
            cipher.updateAAD(FIELD_CONTEXT)
            cipher.doFinal(plain)
        } finally {
            plain.fill(0)
        }
        val nonce = cipher.iv
        check(nonce.size == HEADER_SIZE - 1 && sealed.size + HEADER_SIZE <= MAX_FILE_SIZE)
        val data = ByteBuffer.allocate(HEADER_SIZE + sealed.size).put(VERSION).put(nonce).put(sealed).array()
        val output = stored.startWrite()
        try {
            output.write(data)
            output.flush()
            output.fd.sync()
            stored.finishWrite(output)
        } catch (error: Exception) {
            stored.failWrite(output)
            throw error
        }
    }

    @Synchronized
    fun migrateLegacy() {
        val version = try {
            stored.openRead().use { it.read() }
        } catch (_: FileNotFoundException) { return }
        if (version == LEGACY_VERSION.toInt()) persist(read())
    }

    private fun legacyKey(): SecretKey {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return keys.getKey(KEY_ALIAS, null) as? SecretKey ?: error("Legacy library key unavailable")
    }

    internal companion object {
        const val KEY_ALIAS = "uk.jj.onionzpro.private-library.v1"
        const val LEGACY_VERSION: Byte = 1
        const val VERSION: Byte = 2
        const val HEADER_SIZE = 13
        const val MAX_FAVOURITES = 500
        internal const val MAX_FILE_SIZE = 4 * 1024 * 1024
        val FIELD_CONTEXT = "Onionz Pro private library v1".toByteArray(Charsets.UTF_8)
    }
}
