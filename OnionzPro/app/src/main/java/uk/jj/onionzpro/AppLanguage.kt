// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList

/** The Language setting. A blank choice follows the phone, including Android's own App languages setting. */
internal object AppLanguage {
    private const val KEY = "appLanguage"

    /** Languages the app has text for, each named in its own language. Keep res/xml/locales.xml in step. */
    private val languages = linkedMapOf(
        "en" to "English", "zh-Hans" to "简体中文", "de" to "Deutsch", "es" to "Español", "fr" to "Français",
        "pt-BR" to "Português (Brasil)", "ru" to "Русский", "hi" to "हिन्दी"
    )
    val tags = languages.keys.toList()

    fun name(tag: String): String? = languages[tag]

    fun choice(context: Context): String = context.getSharedPreferences("interface", Context.MODE_PRIVATE)
        .getString(KEY, "").orEmpty().takeIf(languages::containsKey).orEmpty()

    fun choose(context: Context, tag: String) {
        context.getSharedPreferences("interface", Context.MODE_PRIVATE).edit().putString(KEY, tag).apply()
    }

    /** Resources in the chosen language, or null to use the phone's. Only the language is fixed, so rotation still works. */
    fun resources(base: Context): Resources? {
        val tag = choice(base)
        if (tag.isEmpty()) return null
        val fixed = Configuration().apply { setLocales(LocaleList.forLanguageTags(tag)) }
        return base.createConfigurationContext(fixed).resources
    }
}
