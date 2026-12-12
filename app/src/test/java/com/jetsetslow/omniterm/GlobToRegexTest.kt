package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.globToRegex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one glob → Regex conversion shared by the SFTP name filter and share wildcard search. */
class GlobToRegexTest {

    @Test
    fun starAndQuestionAreWildcardsAndMatchingIgnoresCase() {
        assertTrue(globToRegex("*.TXT").matches("Report.txt"))
        assertTrue(globToRegex("a?c").matches("abc"))
        assertFalse(globToRegex("a?c").matches("ac"))
        assertFalse(globToRegex("a?c").matches("abbc"))
    }

    @Test
    fun everyOtherCharacterIsLiteral() {
        assertTrue(globToRegex("a.c").matches("a.c"))
        assertFalse(globToRegex("a.c").matches("abc"))
        assertTrue(globToRegex("a+b[1].txt").matches("a+b[1].txt"))
        assertFalse(globToRegex("a+b[1].txt").matches("aaab1.txt"))
        assertTrue(globToRegex("(x)|y^$.log").matches("(x)|y^$.log"))
    }

    @Test
    fun emptyGlobMatchesOnlyTheEmptyName() {
        assertTrue(globToRegex("").matches(""))
        assertFalse(globToRegex("").matches("a"))
    }

    @Test
    fun compilationIsDeterministicForTheSameQuery() {
        assertEquals(globToRegex("*.log").pattern, globToRegex("*.log").pattern)
    }
}
