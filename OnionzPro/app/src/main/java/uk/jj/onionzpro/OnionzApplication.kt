// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.app.Application
import uk.jj.onionzpro.engine.BrowserEngine

class OnionzApplication : Application() {
    val networkGuard by lazy { NetworkGuard(this) }
    internal val vault by lazy { PrivateVault(this) }
    internal val content by lazy { PrivateContent(this) }
    var browserStorageAvailable: Boolean = false
        private set

    override fun onCreate() {
        super.onCreate()
        if (getProcessName() != packageName) return
        CrashLog.install(this)
        browserStorageAvailable = runCatching {
            BrowserEngine.clearPreviousProfiles(this)
        }.isSuccess
    }
}
