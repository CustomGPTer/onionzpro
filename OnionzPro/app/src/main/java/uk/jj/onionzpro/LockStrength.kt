// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

internal enum class LockStrength { INCOMPLETE, COMMON_PATTERN, FAIR, STRONG }

internal fun lockStrength(value: CharSequence, password: Boolean): LockStrength {
    if (value.length < if (password) 10 else 6) return LockStrength.INCOMPLETE
    val common = listOf("password", "qwerty", "letmein", "welcome", "admin", "onionz",
        "123456", "12345678", "111111", "000000", "654321")
    if (common.any { it.equals(value.toString(), ignoreCase = true) } ||
        value.all { it == value.first() } ||
        (1 until value.length).all { value[it].code - value[it - 1].code == 1 } ||
        (1 until value.length).all { value[it].code - value[it - 1].code == -1 } ||
        (2..minOf(4, value.length / 2)).any { span ->
            (span until value.length).all { value[it] == value[it % span] }
        }) return LockStrength.COMMON_PATTERN
    if (password && common.filter { it.first().isLetter() }.any {
        value.startsWith(it, ignoreCase = true) && value.drop(it.length).all { c -> !c.isLetter() }
    }) return LockStrength.COMMON_PATTERN
    return if (if (password) value.length >= 16 else value.length >= 10) LockStrength.STRONG else LockStrength.FAIR
}
