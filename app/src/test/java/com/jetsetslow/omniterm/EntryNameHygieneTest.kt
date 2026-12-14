package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.entryNameError
import com.jetsetslow.omniterm.ui.isValidEntryName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One name rule for both file browsers' rename and new-name dialogs: a single entry name never
 * carries a path separator ('/' or '\') and is never the dot segment "." or "..". The share
 * rename used to block only '/', so `..\evil` or `..` reached the protocol rename; the new-name
 * dialog likewise let a backslash and the dot segments through.
 */
class EntryNameHygieneTest {

    @Test
    fun `plain and dot-prefixed names are valid`() {
        for (name in listOf("notes.txt", "a+b", "100%.txt", ".hidden", "...", "café", " spaced name ")) {
            assertTrue(name, isValidEntryName(name))
            assertNull(name, entryNameError(name))
        }
    }

    @Test
    fun `separators and dot segments are rejected with the inline error`() {
        for (name in listOf("a/b", "a\\b", "..\\evil", "sub\\..\\x", ".", "..", " . ", " ..")) {
            assertFalse(name, isValidEntryName(name))
            assertNotNull(name, entryNameError(name))
        }
        assertEquals("Names can't contain '/' or '\\', and can't be '.' or '..'.", entryNameError("a/b"))
    }

    @Test
    fun `blank is invalid but shows no inline error`() {
        assertFalse(isValidEntryName(""))
        assertFalse(isValidEntryName("   "))
        assertNull(entryNameError(""))
        assertNull(entryNameError("   "))
    }

    @Test
    fun `names over 255 utf-8 bytes are refused with the byte count, counted in bytes not chars`() {
        // Exactly 255 bytes is the filesystem limit and stays valid.
        val atLimit = "a".repeat(255)
        assertTrue(isValidEntryName(atLimit))
        assertNull(entryNameError(atLimit))

        val overLimit = "a".repeat(256)
        assertFalse(isValidEntryName(overLimit))
        assertEquals(
            "Names can't be longer than 255 bytes (this one is 256 bytes).",
            entryNameError(overLimit),
        )

        // 128 CJK characters are 384 UTF-8 bytes: refused on bytes, with the byte count shown,
        // even though the character count looks short.
        val cjk = "你".repeat(128)
        assertFalse(isValidEntryName(cjk))
        assertEquals(
            "Names can't be longer than 255 bytes (this one is 384 bytes).",
            entryNameError(cjk),
        )
        // 85 CJK chars = 255 bytes exactly: valid.
        assertTrue(isValidEntryName("你".repeat(85)))
        assertNull(entryNameError("你".repeat(85)))
    }
}
