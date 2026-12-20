// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import java.util.Locale

internal class ArchiveQuery(input: String) {
    private val words = mutableListOf<String>()
    private val excluded = mutableListOf<String>()
    val site: String?
    val hasContentTerms: Boolean get() = words.isNotEmpty() || excluded.isNotEmpty()

    init {
        var host: String? = null
        for (match in TOKEN.findAll(input.take(240)).take(24)) {
            val omit = match.groupValues[1].isNotEmpty()
            val value = (match.groups[2]?.value ?: match.groupValues[3]).lowercase(Locale.ROOT)
            if (!omit && match.groups[2] == null && value.startsWith("site:")) {
                host = value.removePrefix("site:").takeIf(String::isNotBlank)
            } else if (value.isNotBlank()) {
                (if (omit) excluded else words).add(value)
            }
        }
        site = host
    }

    fun hostMatches(host: String, siteFilter: String) =
        (site == null || host.equals(site, true)) && (siteFilter.isBlank() || host.equals(siteFilter.trim(), true))

    fun score(title: String, body: String): Int? {
        val heading = title.lowercase(Locale.ROOT)
        val text = body.lowercase(Locale.ROOT)
        if (excluded.any { it in heading || it in text }) return null
        var score = 0
        for (word in words) {
            val inTitle = word in heading
            val inBody = word in text
            if (!inTitle && !inBody) return null
            score += (if (inTitle) 5 else 0) + (if (inBody) 1 else 0)
        }
        return score
    }

    fun excerpt(body: String): String {
        val text = body.lowercase(Locale.ROOT)
        val position = words.map { text.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: 0
        val start = (position - 55).coerceAtLeast(0).coerceAtMost(body.length)
        val end = (start + 180).coerceAtMost(body.length)
        return (if (start > 0) "…" else "") + body.substring(start, end).replace(WHITESPACE, " ").trim() +
            if (end < body.length) "…" else ""
    }

    companion object {
        private val TOKEN = Regex("""(-?)(?:"([^"]+)"|([^\s"]+))""")
        private val WHITESPACE = Regex("\\s+")
    }
}
