// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Process

class SessionRestartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val old = intent.getIntExtra(OLD_PROCESS, -1)
        if (old > 0 && old != Process.myPid()) Process.killProcess(old)
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    companion object {
        internal const val OLD_PROCESS = "uk.jj.onionzpro.restart.pid"
    }
}
