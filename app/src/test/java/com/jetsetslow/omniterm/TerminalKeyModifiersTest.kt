package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.StickyModifier
import com.jetsetslow.omniterm.ui.StickyModifierState
import com.jetsetslow.omniterm.ui.TerminalKeyModifiers
import org.junit.Assert.*
import org.junit.Test

/** Key-bar modifier tri-state (off / armed one-shot / latched) is ordinary JVM logic. */
class TerminalKeyModifiersTest {
    private fun modifiers(
        ctrl: StickyModifierState = StickyModifierState.OFF,
        alt: StickyModifierState = StickyModifierState.OFF,
        shift: StickyModifierState = StickyModifierState.OFF,
    ) = TerminalKeyModifiers(ctrl, alt, shift)

    private fun TerminalKeyModifiers.with(modifier: StickyModifier, state: StickyModifierState) = when (modifier) {
        StickyModifier.CTRL -> copy(ctrl = state)
        StickyModifier.ALT -> copy(alt = state)
        StickyModifier.SHIFT -> copy(shift = state)
    }

    @Test fun singleTapArmsThenDisarmsAndAlsoTurnsALatchOff() {
        for (modifier in StickyModifier.entries) {
            val off = TerminalKeyModifiers()
            assertEquals(modifier.name, StickyModifierState.ARMED, off.onTap(modifier).state(modifier))
            assertEquals(modifier.name, StickyModifierState.OFF, off.onTap(modifier).onTap(modifier).state(modifier))
            assertEquals(
                modifier.name,
                StickyModifierState.OFF,
                modifiers().with(modifier, StickyModifierState.LATCHED).onTap(modifier).state(modifier),
            )
        }
    }

    @Test fun doubleTapLatchesFromOffOrArmedAndTurnsALatchOff() {
        for (modifier in StickyModifier.entries) {
            val off = TerminalKeyModifiers()
            assertEquals(modifier.name, StickyModifierState.LATCHED, off.onDoubleTap(modifier).state(modifier))
            assertEquals(
                modifier.name,
                StickyModifierState.LATCHED,
                modifiers().with(modifier, StickyModifierState.ARMED).onDoubleTap(modifier).state(modifier),
            )
            assertEquals(
                modifier.name,
                StickyModifierState.OFF,
                modifiers().with(modifier, StickyModifierState.LATCHED).onDoubleTap(modifier).state(modifier),
            )
        }
    }

    @Test fun modifiersCycleIndependently() {
        val mods = TerminalKeyModifiers()
            .onDoubleTap(StickyModifier.CTRL)
            .onTap(StickyModifier.ALT)
        assertEquals(StickyModifierState.LATCHED, mods.state(StickyModifier.CTRL))
        assertEquals(StickyModifierState.ARMED, mods.state(StickyModifier.ALT))
        assertEquals(StickyModifierState.OFF, mods.state(StickyModifier.SHIFT))
        val untapped = mods.onTap(StickyModifier.CTRL)
        assertEquals(StickyModifierState.OFF, untapped.state(StickyModifier.CTRL))
        assertEquals(StickyModifierState.ARMED, untapped.state(StickyModifier.ALT))
        assertTrue(mods.isActive(StickyModifier.CTRL))
        assertTrue(mods.isLatched(StickyModifier.CTRL))
        assertFalse(mods.isLatched(StickyModifier.ALT))
        assertFalse(mods.isActive(StickyModifier.SHIFT))
    }

    @Test fun armedClearsAfterAChordWhileLatchedPersistsAcrossChords() {
        for (modifier in StickyModifier.entries) {
            val armed = modifiers().with(modifier, StickyModifierState.ARMED)
            assertEquals(modifier.name, StickyModifierState.OFF, armed.consumeChord().state(modifier))
            val latched = modifiers().with(modifier, StickyModifierState.LATCHED)
            assertEquals(modifier.name, StickyModifierState.LATCHED, latched.consumeChord().state(modifier))
            assertEquals(
                modifier.name,
                StickyModifierState.LATCHED,
                latched.consumeChord().consumeChord().state(modifier),
            )
        }
    }

    @Test fun chordConsumesEachModifierByItsOwnState() {
        val mods = TerminalKeyModifiers(
            ctrl = StickyModifierState.LATCHED,
            alt = StickyModifierState.ARMED,
            shift = StickyModifierState.ARMED,
        ).consumeChord()
        assertEquals(StickyModifierState.LATCHED, mods.state(StickyModifier.CTRL))
        assertEquals(StickyModifierState.OFF, mods.state(StickyModifier.ALT))
        assertEquals(StickyModifierState.OFF, mods.state(StickyModifier.SHIFT))
    }

    @Test fun clearAllTurnsArmedAndLatchedOff() {
        val mods = TerminalKeyModifiers(
            ctrl = StickyModifierState.LATCHED,
            alt = StickyModifierState.ARMED,
            shift = StickyModifierState.LATCHED,
        ).clearAll()
        assertEquals(TerminalKeyModifiers(), mods)
    }

    @Test fun booleanAssignmentArmsWithoutDowngradingALatchAndReleasingTurnsOff() {
        val off = TerminalKeyModifiers()
        assertEquals(StickyModifierState.ARMED, off.withPressed(StickyModifier.CTRL, true).state(StickyModifier.CTRL))
        assertEquals(StickyModifierState.OFF, off.withPressed(StickyModifier.CTRL, false).state(StickyModifier.CTRL))
        val latched = modifiers(ctrl = StickyModifierState.LATCHED)
        assertEquals(
            StickyModifierState.LATCHED,
            latched.withPressed(StickyModifier.CTRL, true).state(StickyModifier.CTRL),
        )
        assertEquals(
            StickyModifierState.OFF,
            latched.withPressed(StickyModifier.CTRL, false).state(StickyModifier.CTRL),
        )
    }

    @Test fun hardwareReleaseClearsAnArmButNotAKeyBarLatch() {
        val armed = modifiers(alt = StickyModifierState.ARMED)
        assertEquals(
            StickyModifierState.OFF,
            armed.withHardwarePressed(StickyModifier.ALT, false).state(StickyModifier.ALT),
        )
        assertEquals(
            StickyModifierState.ARMED,
            armed.withHardwarePressed(StickyModifier.ALT, true).state(StickyModifier.ALT),
        )
        val latched = modifiers(alt = StickyModifierState.LATCHED)
        assertEquals(
            StickyModifierState.LATCHED,
            latched.withHardwarePressed(StickyModifier.ALT, false).state(StickyModifier.ALT),
        )
        assertEquals(
            StickyModifierState.LATCHED,
            latched.withHardwarePressed(StickyModifier.ALT, true).state(StickyModifier.ALT),
        )
    }

    @Test fun modifierStateIsKeptPerSession() {
        val first = ShellSession(0, "first", TypingFixtureTransport(), TerminalEmulator())
        val second = ShellSession(0, "second", TypingFixtureTransport(), TerminalEmulator())
        assertEquals(TerminalKeyModifiers(), first.keyModifiers)
        assertEquals(TerminalKeyModifiers(), second.keyModifiers)

        first.keyModifiers = first.keyModifiers.onDoubleTap(StickyModifier.CTRL).onTap(StickyModifier.SHIFT)
        assertEquals(StickyModifierState.LATCHED, first.keyModifiers.state(StickyModifier.CTRL))
        assertEquals(StickyModifierState.ARMED, first.keyModifiers.state(StickyModifier.SHIFT))
        assertEquals("another terminal keeps its own (off) modifiers", TerminalKeyModifiers(), second.keyModifiers)

        first.keyModifiers = first.keyModifiers.consumeChord()
        assertEquals(StickyModifierState.LATCHED, first.keyModifiers.state(StickyModifier.CTRL))
        assertEquals(StickyModifierState.OFF, first.keyModifiers.state(StickyModifier.SHIFT))
        assertEquals(TerminalKeyModifiers(), second.keyModifiers)
    }
}
