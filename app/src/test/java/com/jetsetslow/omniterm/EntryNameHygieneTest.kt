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
}
