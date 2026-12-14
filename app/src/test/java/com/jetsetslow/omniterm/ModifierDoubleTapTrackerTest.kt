package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.MODIFIER_DOUBLE_TAP_WINDOW_MS
import com.jetsetslow.omniterm.ui.ModifierDoubleTapTracker
import com.jetsetslow.omniterm.ui.ModifierTapAction
import com.jetsetslow.omniterm.ui.StickyModifier
import com.jetsetslow.omniterm.ui.StickyModifierState
import com.jetsetslow.omniterm.ui.TerminalKeyModifiers
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Manual double-tap detection for sticky-modifier caps (see ModifierDoubleTapTracker in
 * ShellScreen.kt): the first tap fires immediately as a single tap, and a second tap inside
 * [MODIFIER_DOUBLE_TAP_WINDOW_MS] resolves the pair to its net latched/off state. Ordinary JVM
 * logic; the clock and the modifier state are supplied by the caller.
 */
class ModifierDoubleTapTrackerTest {
    /**
     * Drives CTRL through a tracker plus [TerminalKeyModifiers] exactly as ModifierKeyCap and
     * the ViewModel do: SingleTap applies onTap, DoubleTap sets the target state.
     */
    private class Rig(start: StickyModifierState) {
        var mods = TerminalKeyModifiers(ctrl = start)
            private set
        private val tracker = ModifierDoubleTapTracker()

        fun tap(nowMs: Long): StickyModifierState {
            mods = when (val action = tracker.onTap(nowMs, mods.state(StickyModifier.CTRL))) {
                ModifierTapAction.SingleTap -> mods.onTap(StickyModifier.CTRL)
                is ModifierTapAction.DoubleTap -> mods.copy(ctrl = action.targetState)
            }
            return mods.state(StickyModifier.CTRL)
        }
    }

    @Test fun firstTapArmsImmediately() {
        val tracker = ModifierDoubleTapTracker()
        assertEquals(
            ModifierTapAction.SingleTap,
            tracker.onTap(nowMs = 1_000, stateBeforeTap = StickyModifierState.OFF),
        )
        assertEquals(StickyModifierState.ARMED, Rig(StickyModifierState.OFF).tap(nowMs = 1_000))
    }

    @Test fun secondTapWithinWindowLatchesFromOff() {
        val rig = Rig(StickyModifierState.OFF)
        assertEquals(StickyModifierState.ARMED, rig.tap(nowMs = 1_000))
        assertEquals(StickyModifierState.LATCHED, rig.tap(nowMs = 1_200))
    }

    @Test fun secondTapWithinWindowLatchesFromArmed() {
        val rig = Rig(StickyModifierState.ARMED)
        // The first tap disarms immediately; the pair still nets latched.
        assertEquals(StickyModifierState.OFF, rig.tap(nowMs = 1_000))
        assertEquals(StickyModifierState.LATCHED, rig.tap(nowMs = 1_200))
    }

    @Test fun doubleTapFromLatchedTurnsOff() {
        val rig = Rig(StickyModifierState.LATCHED)
        assertEquals(StickyModifierState.OFF, rig.tap(nowMs = 1_000))
        assertEquals(StickyModifierState.OFF, rig.tap(nowMs = 1_200))
    }

    @Test fun tapAtWindowEdgeStillCountsAsDoubleTap() {
        val rig = Rig(StickyModifierState.OFF)
        rig.tap(nowMs = 1_000)
        assertEquals(
            StickyModifierState.LATCHED,
            rig.tap(nowMs = 1_000 + MODIFIER_DOUBLE_TAP_WINDOW_MS),
        )
    }

    @Test fun tapAfterWindowBehavesAsTwoSingles() {
        val rig = Rig(StickyModifierState.OFF)
        assertEquals(StickyModifierState.ARMED, rig.tap(nowMs = 1_000))
        assertEquals(
            StickyModifierState.OFF,
            rig.tap(nowMs = 1_000 + MODIFIER_DOUBLE_TAP_WINDOW_MS + 1),
        )
    }

    @Test fun thirdTapStartsAFreshPair() {
        val rig = Rig(StickyModifierState.OFF)
        rig.tap(nowMs = 1_000)
        assertEquals(StickyModifierState.LATCHED, rig.tap(nowMs = 1_100))
        // A fresh single tap on the latched modifier turns it off.
        assertEquals(StickyModifierState.OFF, rig.tap(nowMs = 1_200))
    }

    @Test fun trackersAreIndependentPerCap() {
        val first = ModifierDoubleTapTracker()
        val second = ModifierDoubleTapTracker()
        first.onTap(nowMs = 1_000, stateBeforeTap = StickyModifierState.OFF)
        // Another cap's first tap is its own single tap, not the first cap's double tap.
        assertEquals(
            ModifierTapAction.SingleTap,
            second.onTap(nowMs = 1_010, stateBeforeTap = StickyModifierState.OFF),
        )
    }
}
