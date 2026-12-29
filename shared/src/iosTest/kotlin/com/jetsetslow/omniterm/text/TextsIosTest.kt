package com.jetsetslow.omniterm.text

import kotlin.test.Test
import kotlin.test.assertEquals

/** The iOS ids point at their own texts; that every text equals Android's is BundledTextsRobolectricTest. */
class TextsIosTest {
    @Test
    fun anIdGivesItsOwnText() {
        assertEquals("OmniTerm", textOf(R.string.app_name))
        assertEquals("Cancel", textOf(R.string.cancel))
    }
}
