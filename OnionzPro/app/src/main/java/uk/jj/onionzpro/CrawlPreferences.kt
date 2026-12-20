// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.BatteryManager
import android.os.PowerManager

internal object CrawlPreferences {
    const val defaultPages = 2500
    const val defaultWorkers = 6
    const val maxWorkers = 12
    const val defaultSitePages = 100
    const val defaultStorageMb = 250
    const val defaultDelayMs = 1000
    const val defaultMemoryMb = 24
    val pageScale = intArrayOf(10, 25, 50, 100, 250, 500, 750, 1000, 1500, 2000, 2500, 3000,
        4000, 5000, 6000, 8000, 10_000, 15_000, 25_000, 50_000, 100_000)
    val storageScale = intArrayOf(200, 250, 350, 500, 750, 1000, 1500, 2000, 3000, 5000,
        7500, 10_000, 15_000, 25_000, 50_000, 100_000)
    val siteScale = intArrayOf(10, 25, 50, 75, 100, 150, 200, 250, 500, 750, 1000, 2000, 5000)
    val delayScale = intArrayOf(250, 500, 750, 1000, 1500, 2000, 3000, 5000, 7500, 10_000, 15_000, 30_000)
    val memoryScale = intArrayOf(8, 12, 16, 24, 32, 48, 64, 96, 128, 192, 256)

    fun pageBudget(prefs: SharedPreferences): Int =
        if (prefs.getBoolean("crawlUnlimited", false)) 0 else prefs.getInt("crawlLimit", defaultPages)

    fun backgroundPowerAllows(context: Context, options: SharedPreferences): Boolean {
        if (!options.getBoolean("crawlBattery", true)) return true
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        if (charging) return true
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val low = level >= 0 && scale > 0 && level.toLong() * 100 < scale.toLong() * 15
        return !low && !context.getSystemService(PowerManager::class.java).isPowerSaveMode
    }
}

internal data class CrawlTuning(val workers: Int, val delayMs: Long, val sitePages: Int, val memoryMb: Int) {
    companion object {
        fun from(prefs: SharedPreferences) = CrawlTuning(
            prefs.getInt("crawlWorkers", CrawlPreferences.defaultWorkers).coerceIn(1, CrawlPreferences.maxWorkers),
            prefs.getInt("crawlDelayMs", CrawlPreferences.defaultDelayMs).coerceIn(250, 30_000).toLong(),
            prefs.getInt("crawlSitePages", CrawlPreferences.defaultSitePages).coerceIn(10, 5000),
            prefs.getInt("crawlMemoryMb", CrawlPreferences.defaultMemoryMb).coerceIn(8, 256)
        )
    }
}

internal fun nearestSliderIndex(values: IntArray, value: Int): Int =
    values.indices.minBy { kotlin.math.abs(values[it].toLong() - value) }
