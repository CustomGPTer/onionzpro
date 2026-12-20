// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicReference

internal class DownloadCommit {
    private enum class State { ACTIVE, CANCELLED, SAVING }
    private val state = AtomicReference(State.ACTIVE)

    fun active(): Boolean = state.get() == State.ACTIVE

    fun cancel(): Boolean = state.compareAndSet(State.ACTIVE, State.CANCELLED) ||
        state.get() == State.CANCELLED

    fun beginSave() {
        if (!state.compareAndSet(State.ACTIVE, State.SAVING)) {
            throw InterruptedIOException("Private download cancelled")
        }
    }
}
