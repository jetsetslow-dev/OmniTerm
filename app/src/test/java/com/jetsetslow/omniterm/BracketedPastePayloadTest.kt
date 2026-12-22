package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.bracketedPastePayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A trailing Enter must land OUTSIDE the bracketed-paste markers: inside them readline treats it
 * as a literal, so a pasted command was echoed at the prompt but never executed (field report:
 * "typing/pasting stops working once the session has been open a few seconds" — i.e. once the
 * prompt's DECSET 2004 had been processed).
 */
class BracketedPastePayloadTest {
    private val esc = "\u001B"

    @Test
    fun unbracketedPasteIsUntouched() {
        assertEquals("echo hi\r", bracketedPastePayload("echo hi\r", bracketed = false))
    }

    @Test
    fun trailingEnterMovesOutsideTheBracket() {
        assertEquals(
            "$esc[200~echo hi$esc[201~\r",
            bracketedPastePayload("echo hi\r", bracketed = true),
        )
    }

    @Test
    fun multipleTrailingEntersAllMoveOutside() {
        assertEquals(
            "$esc[200~echo hi$esc[201~\r\r",
            bracketedPastePayload("echo hi\r\r", bracketed = true),
        )
    }

    @Test
    fun interiorNewlinesStayLiteralInsideTheBracket() {
        assertEquals(
            "$esc[200~line1\rline2$esc[201~\r",
            bracketedPastePayload("line1\rline2\r", bracketed = true),
        )
    }

    @Test
    fun pasteWithoutTrailingEnterStaysFullyBracketed() {
        assertEquals(
            "$esc[200~partial line$esc[201~",
            bracketedPastePayload("partial line", bracketed = true),
        )
    }

    @Test
    fun embeddedBracketedPasteMarkersAreStrippedFromTheBody() {
        val payload = bracketedPastePayload("a${esc}[201~b${esc}[200~c", bracketed = true)
        assertEquals("$esc[200~abc$esc[201~", payload)
        // Exactly one end marker: the one that closes this paste.
        assertEquals(1, payload.split("$esc[201~").size - 1)
    }

    @Test
    fun embeddedEndMarkerDoesNotEatTheTrailingEnter() {
        assertEquals(
            "$esc[200~xy$esc[201~\r",
            bracketedPastePayload("x${esc}[201~y\r", bracketed = true),
        )
    }

    /**
     * Removing a marker once can splice its neighbours into a fresh one ("ESC[20" + "1~"), which
     * would still close the bracket early. Stripping repeats until no marker is left.
     */
    @Test
    fun nestedMarkersCannotReassembleAMarker() {
        for (inner in listOf("201~", "200~")) {
            // "ESC[20" + "ESC[201~" + "1~": one pass leaves "ESC[201~" (likewise for 200~).
            val outer = "$esc[20$esc[$inner${inner.substring(2)}"
            val payload = bracketedPastePayload("x${outer}rm y", bracketed = true)
            assertEquals(payload, 1, payload.split("$esc[201~").size - 1)
            assertEquals(payload, 1, payload.split("$esc[200~").size - 1)
            assertTrue(payload, payload.startsWith("$esc[200~") && payload.endsWith("$esc[201~"))
        }
    }

    @Test
    fun enterOnlyPasteBecomesARealEnter() {
        assertEquals("$esc[200~$esc[201~\r", bracketedPastePayload("\r", bracketed = true))
    }
}
