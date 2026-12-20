// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.text.Normalizer
import java.util.Locale

object ResponseMetadata {
    private val parameter = Regex(""";\s*([\w*-]+)\s*=\s*(?:"((?:\\.|[^"\\])*)"|([^;]*))""")

    private fun fields(value: String): Map<String, String> =
        parameter.findAll(value.take(4096)).associate { entry ->
            val quoted = entry.groups[2]?.value
            entry.groupValues[1].lowercase(Locale.ROOT) to
                (quoted?.replace(Regex("""\\(.)"""), "$1") ?: entry.groupValues[3].trim())
        }

    fun mediaType(value: String): String = value.substringBefore(';').trim().lowercase(Locale.ROOT)

    fun archiveText(bytes: ByteArray, contentType: String, address: String): String {
        return when (mediaType(contentType)) {
            "text/html", "application/xhtml+xml" ->
                Jsoup.parse(ByteArrayInputStream(bytes), declaredCharset(contentType)?.name(), address).outerHtml()
            else -> decodedText(bytes, contentType)
        }
    }

    fun decodedText(bytes: ByteArray, contentType: String): String {
        fun matches(vararg prefix: Int) = bytes.size >= prefix.size &&
            prefix.indices.all { bytes[it].toInt() and 0xff == prefix[it] }
        val charset = when {
            matches(0xff, 0xfe, 0, 0) -> Charset.forName("UTF-32LE")
            matches(0, 0, 0xfe, 0xff) -> Charset.forName("UTF-32BE")
            matches(0xff, 0xfe) -> Charsets.UTF_16LE
            matches(0xfe, 0xff) -> Charsets.UTF_16BE
            matches(0xef, 0xbb, 0xbf) -> Charsets.UTF_8
            else -> declaredCharset(contentType) ?: Charsets.UTF_8
        }
        return bytes.toString(charset).removePrefix("\uFEFF")
    }

    fun canPreview(contentType: String, bytes: Long): Boolean = when (mediaType(contentType)) {
        "text/plain", "text/csv", "application/json" -> bytes in 0..1_000_000
        "image/png", "image/jpeg", "image/webp", "image/gif" -> bytes in 0..8_000_000
        else -> false
    }

    private fun declaredCharset(contentType: String): Charset? =
        fields(contentType)["charset"]?.let { runCatching { Charset.forName(it) }.getOrNull() }

    internal fun readingText(body: Element): String = buildString {
        val structuralWhitespace = setOf("table", "thead", "tbody", "tfoot", "tr", "ol", "ul")
        fun separate(separator: Char) {
            while (lastOrNull() == ' ' || lastOrNull() == '\t') setLength(length - 1)
            if (isNotEmpty() && lastOrNull() != '\n') append(separator)
        }
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                when {
                    node is TextNode -> if (!node.isBlank || node.parent()?.nodeName() !in structuralWhitespace) {
                        append(node.wholeText)
                    }
                    node is Element -> when (node.normalName()) {
                        "td", "th" -> separate('\t')
                        "br" -> separate('\n')
                        else -> if (node.isBlock) separate('\n')
                    }
                }
            }

            override fun tail(node: Node, depth: Int) {
                if (node is Element) when (node.normalName()) {
                    "td", "th" -> Unit
                    else -> if (node.isBlock) separate('\n')
                }
            }
        }, body)
    }.trim()

    fun attachmentName(disposition: String, fallback: String): String {
        val parameters = fields(disposition)
        val extended = parameters["filename*"]?.split('\'', limit = 3)
        val decoded = if (extended?.size == 3 && extended[0].equals("UTF-8", true)) {
            decodeName(extended[2])
        } else null
        return listOfNotNull(decoded, parameters["filename"], fallback).firstNotNullOfOrNull { value ->
            Normalizer.normalize(value, Normalizer.Form.NFKC).substringAfterLast('/').substringAfterLast('\\')
                .filter { !it.isISOControl() && Character.getType(it) != Character.FORMAT.toInt() }
                .take(160).trim().takeIf { it.isNotBlank() && it != "." && it != ".." }
        }.orEmpty()
    }

    private fun decodeName(value: String): String? {
        val bytes = ByteArrayOutputStream(value.length)
        var index = 0
        while (index < value.length) {
            val char = value[index++]
            if (char == '%') {
                if (index + 2 > value.length) return null
                val byte = value.substring(index, index + 2).toIntOrNull(16) ?: return null
                bytes.write(byte)
                index += 2
            } else {
                if (char.code !in 33..126) return null
                bytes.write(char.code)
            }
        }
        return runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString() }
            .getOrNull()
    }
}
