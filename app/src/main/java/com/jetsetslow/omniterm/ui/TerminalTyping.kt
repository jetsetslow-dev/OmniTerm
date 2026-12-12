package com.jetsetslow.omniterm.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A fixed, runtime-only selection. All open is a snapshot, never a subscription. */
internal class TerminalTyping {
    var selectedIds by mutableStateOf(emptySet<String>())
        private set
    var revision by mutableStateOf(0L)
        private set
    val enabled get() = selectedIds.isNotEmpty()

    fun select(ids: Set<String>, sessions: List<ShellSession>) {
        selectedIds = sessions.filter { it.id in ids && !it.userClosed }.map { it.id }.toSet()
        revision++
    }

    fun stop() {
        selectedIds = emptySet()
        revision++
    }

    fun remove(id: String) {
        if (id in selectedIds) {
            selectedIds = selectedIds - id
            revision++
        }
    }

    fun exclusion(session: ShellSession): String? = when {
        session.inputLocked -> "input locked"
        session.reconnecting -> "reconnecting"
        !session.isConnected || session.userClosed || session.session.closed.value -> "disconnected"
        else -> null
    }

    fun receivers(focused: ShellSession?, sessions: List<ShellSession>): List<ShellSession> {
        if (focused == null || exclusion(focused) != null) return emptyList()
        return if (enabled) sessions.filter { it.id in selectedIds && exclusion(it) == null }
        else listOf(focused)
    }
}

/** A sticky key-bar modifier. Each one cycles independently: OFF → ARMED → LATCHED → OFF. */
enum class StickyModifier { CTRL, ALT, SHIFT }

/**
 * One modifier's key-bar state: [OFF], one-shot [ARMED] (applies to the next chorded keypress,
 * then clears), or [LATCHED] (stays applied across keypresses until the user turns it off).
 */
enum class StickyModifierState { OFF, ARMED, LATCHED }

/**
 * The three key-bar modifiers of one terminal, as pure immutable state (see [ShellSession]).
 * Transitions:
 *  - single tap: OFF→ARMED, ARMED→OFF, LATCHED→OFF
 *  - double tap: OFF→LATCHED, ARMED→LATCHED, LATCHED→OFF
 *  - [consumeChord] (a chorded keypress was sent): ARMED→OFF, LATCHED stays LATCHED
 */
data class TerminalKeyModifiers(
    val ctrl: StickyModifierState = StickyModifierState.OFF,
    val alt: StickyModifierState = StickyModifierState.OFF,
    val shift: StickyModifierState = StickyModifierState.OFF,
) {
    fun state(modifier: StickyModifier): StickyModifierState = when (modifier) {
        StickyModifier.CTRL -> ctrl
        StickyModifier.ALT -> alt
        StickyModifier.SHIFT -> shift
    }

    /** Whether [modifier] currently applies to typed keys (armed or latched). */
    fun isActive(modifier: StickyModifier): Boolean = state(modifier) != StickyModifierState.OFF

    fun isLatched(modifier: StickyModifier): Boolean = state(modifier) == StickyModifierState.LATCHED

    private fun replacing(modifier: StickyModifier, value: StickyModifierState): TerminalKeyModifiers = when (modifier) {
        StickyModifier.CTRL -> copy(ctrl = value)
        StickyModifier.ALT -> copy(alt = value)
        StickyModifier.SHIFT -> copy(shift = value)
    }

    /** Single tap: arm a one-shot modifier, or turn an armed/latched one off. */
    fun onTap(modifier: StickyModifier): TerminalKeyModifiers = replacing(
        modifier,
        when (state(modifier)) {
            StickyModifierState.OFF -> StickyModifierState.ARMED
            StickyModifierState.ARMED, StickyModifierState.LATCHED -> StickyModifierState.OFF
        },
    )

    /** Double tap: latch a modifier so it survives keypresses, or turn a latched one off. */
    fun onDoubleTap(modifier: StickyModifier): TerminalKeyModifiers = replacing(
        modifier,
        when (state(modifier)) {
            StickyModifierState.OFF, StickyModifierState.ARMED -> StickyModifierState.LATCHED
            StickyModifierState.LATCHED -> StickyModifierState.OFF
        },
    )

    /** A chorded keypress was sent: one-shot modifiers clear, latched ones persist. */
    fun consumeChord(): TerminalKeyModifiers = TerminalKeyModifiers(
        ctrl = consumed(ctrl),
        alt = consumed(alt),
        shift = consumed(shift),
    )

    private fun consumed(state: StickyModifierState): StickyModifierState =
        if (state == StickyModifierState.ARMED) StickyModifierState.OFF else state

    /** Every modifier off, armed and latched alike (e.g. the terminal went read-only). */
    fun clearAll(): TerminalKeyModifiers = TerminalKeyModifiers()

    /**
     * Legacy boolean assignment (`isCtrlPressed = …`): pressing arms a one-shot modifier without
     * downgrading a latch; releasing turns it fully off.
     */
    fun withPressed(modifier: StickyModifier, pressed: Boolean): TerminalKeyModifiers = replacing(
        modifier,
        when {
            pressed && state(modifier) != StickyModifierState.LATCHED -> StickyModifierState.ARMED
            pressed -> StickyModifierState.LATCHED
            else -> StickyModifierState.OFF
        },
    )

    /**
     * A physical keyboard's modifier state for one chord: held arms a one-shot modifier (without
     * downgrading a key-bar latch), released only clears a one-shot arm — a latch the user set on
     * the key bar stays until they tap it off.
     */
    fun withHardwarePressed(modifier: StickyModifier, pressed: Boolean): TerminalKeyModifiers =
        if (pressed || !isLatched(modifier)) withPressed(modifier, pressed) else this
}
