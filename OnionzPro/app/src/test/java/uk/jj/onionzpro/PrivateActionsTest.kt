// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import java.io.InterruptedIOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateActionsTest {
    @Test
    fun cancellationBeforeCommitCannotSave() {
        val commit = DownloadCommit()
        assertTrue(commit.active())
        assertTrue(commit.cancel())
        assertFalse(commit.active())
        assertThrows(InterruptedIOException::class.java, commit::beginSave)
    }

    @Test
    fun aStartedCommitCannotBeReportedAsCancelledOrRepeated() {
        val commit = DownloadCommit()
        commit.beginSave()
        assertFalse(commit.active())
        assertFalse(commit.cancel())
        assertThrows(InterruptedIOException::class.java, commit::beginSave)
    }

    @Test
    fun unicodeEntryAcceptsOnlyAnExplicitValidCodePoint() {
        assertEquals("😀", PrivateText.literalCodePoint("1F600"))
        assertEquals("中", PrivateText.literalCodePoint("4e2d"))
        for (value in listOf("", "U+4e2d", "110000", "d800", "202e", "0a", "任意")) {
            assertNull(value, PrivateText.literalCodePoint(value))
        }
        assertTrue(PrivateText.wellFormed("中文😀"))
        assertFalse(PrivateText.wellFormed(0xd800.toChar().toString()))
    }
}
