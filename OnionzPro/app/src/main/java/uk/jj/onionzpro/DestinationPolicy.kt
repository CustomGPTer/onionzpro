// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import org.bouncycastle.crypto.digests.SHA3Digest

enum class AboutPage(val url: String) {
    WEBSITE("https://torusapps.com/onionzpro/"),
    UPDATES("https://torusapps.com/onionzpro/"),
    MORE_APPS("https://torusapps.com/"),
    PRIVACY("https://torusapps.com/onionzpro/privacy/")
}

object DestinationPolicy {
    private val onionName = Regex("[a-z2-7]{56}")
    private val hostLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    private val schemePrefix = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val bareOnion = Regex("^(?:[a-z0-9-]+\\.)*[a-z2-7]{56}\\.onion(?=[:/?#]|$)", RegexOption.IGNORE_CASE)
    private const val alphabet = "abcdefghijklmnopqrstuvwxyz234567"

    fun onion(address: String, referringPage: URI? = null): URI? {
        val value = address.trim(' ')
        val relative = parse(if (referringPage == null && bareOnion.containsMatchIn(value)) "http://$value" else value)
            ?: return null
        val url = if (referringPage != null) {
            if (!isOnion(referringPage)) return null
            resolve(referringPage, relative)
        } else if (schemePrefix.containsMatchIn(value) && relative.host == null) {
            return null
        } else if (relative.isAbsolute) {
            relative
        } else {
            if (value.startsWith('/')) return null
            parse("http://$value") ?: return null
        }
        return url.takeIf(::isOnion)?.let(::canonical)?.takeIf { it.toASCIIString().length <= MAX_ADDRESS }
    }

    fun about(address: String, referringPage: URI? = null): URI? {
        val relative = parse(address) ?: return null
        if (referringPage != null && !isAbout(referringPage)) return null
        val url = referringPage?.let { resolve(it, relative) } ?: relative
        return url.takeIf(::isAbout)?.let(::canonical)?.takeIf { it.toASCIIString().length <= MAX_ADDRESS }
    }

    fun origin(uri: URI): String = uri.scheme.lowercase(Locale.ROOT) + "://" + uri.host.lowercase(Locale.ROOT)

    private fun canonical(uri: URI): URI {
        val parts = uri.rawPath.ifEmpty { "/" }.drop(1).split('/')
        val path = ArrayList<String>(parts.size)
        for ((index, segment) in parts.withIndex()) {
            when (segment.replace("%2e", ".", ignoreCase = true)) {
                "." -> if (index == parts.lastIndex) path.add("")
                ".." -> {
                    path.removeLastOrNull()
                    if (index == parts.lastIndex) path.add("")
                }
                else -> path.add(segment)
            }
        }
        val result = URI(origin(uri) + "/" + path.joinToString("/") +
            uri.rawQuery?.let { "?$it" }.orEmpty() + uri.rawFragment?.let { "#$it" }.orEmpty())
        return URI(result.toASCIIString())
    }

    private fun resolve(base: URI, child: URI): URI {
        if (child.isAbsolute) return child
        if (child.rawAuthority != null) return URI(base.scheme + ":" + child)
        val basePath = base.rawPath.ifEmpty { "/" }
        val childPath = child.rawPath
        val path = when {
            childPath.isEmpty() -> basePath
            childPath.startsWith('/') -> childPath
            else -> basePath.substringBeforeLast('/') + "/" + childPath
        }
        val query = child.rawQuery ?: base.rawQuery.takeIf { childPath.isEmpty() }
        return URI(origin(base) + path + query?.let { "?$it" }.orEmpty() +
            child.rawFragment?.let { "#$it" }.orEmpty())
    }

    private fun correctV3Name(label: String): Boolean {
        val decoded = ByteArray(35)
        var accumulator = 0
        var bits = 0
        var offset = 0
        for (letter in label) {
            accumulator = (accumulator shl 5) or alphabet.indexOf(letter)
            bits += 5
            if (bits >= 8) {
                bits -= 8
                decoded[offset++] = (accumulator ushr bits).toByte()
            }
        }
        if (decoded[34].toInt() != 3) return false
        val digest = SHA3Digest(256)
        val prefix = ".onion checksum".toByteArray(StandardCharsets.US_ASCII)
        digest.update(prefix, 0, prefix.size)
        digest.update(decoded, 0, 32)
        digest.update(decoded[34])
        val checksum = ByteArray(digest.digestSize)
        digest.doFinal(checksum, 0)
        return checksum[0] == decoded[32] && checksum[1] == decoded[33]
    }

    private fun parse(value: String): URI? {
        if (value.isEmpty() || value.length > MAX_ADDRESS) return null
        if (!PrivateText.wellFormed(value)) return null
        if (value.any { it.code < 33 || it.code == 127 || it == '\\' || it.isWhitespace() }) return null
        return try {
            URI(value)
        } catch (_: java.net.URISyntaxException) {
            null
        }
    }

    private const val MAX_ADDRESS = 4096

    private fun isAbout(uri: URI): Boolean =
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("torusapps.com", ignoreCase = true) &&
            uri.rawUserInfo == null &&
            (uri.port == -1 || uri.port == 443) &&
            (uri.rawAuthority.equals("torusapps.com", ignoreCase = true) ||
                uri.rawAuthority.equals("torusapps.com:443", ignoreCase = true))

    private fun isOnion(uri: URI): Boolean {
        if (uri.rawUserInfo != null || uri.isOpaque) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (host.length > 253) return false
        val labels = host.split('.')
        if (labels.size < 2 || labels.last() != "onion" ||
            !onionName.matches(labels[labels.lastIndex - 1]) ||
            labels.any { !hostLabel.matches(it) }
        ) return false
        val defaultPort = when (uri.scheme?.lowercase(Locale.ROOT)) {
            "http" -> 80
            "https" -> 443
            else -> return false
        }
        if (uri.port != -1 && uri.port != defaultPort) return false
        val expectedAuthority = if (uri.port == -1) host else "$host:${uri.port}"
        return uri.rawAuthority.equals(expectedAuthority, ignoreCase = true) && correctV3Name(labels[labels.lastIndex - 1])
    }
}
