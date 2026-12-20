// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

internal object PrivateText {
    fun wellFormed(value: CharSequence): Boolean {
        var index = 0
        while (index < value.length) {
            val char = value[index++]
            if (Character.isLowSurrogate(char)) return false
            if (Character.isHighSurrogate(char) &&
                (index == value.length || !Character.isLowSurrogate(value[index++]))) return false
        }
        return true
    }

    fun literalCodePoint(value: String): String? {
        val number = value.takeIf { it.length in 1..6 && it.all { key -> key in "0123456789abcdefABCDEF" } }
            ?.toIntOrNull(16) ?: return null
        if (!Character.isValidCodePoint(number) || number in 0xd800..0xdfff ||
            Character.isISOControl(number) || Character.getType(number) == Character.FORMAT.toInt()) return null
        return String(Character.toChars(number))
    }
}
