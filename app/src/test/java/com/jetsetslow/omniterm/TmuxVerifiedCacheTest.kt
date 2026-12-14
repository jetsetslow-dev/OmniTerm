package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.TMUX_VERIFIED_TTL_MS
import com.jetsetslow.omniterm.ui.tmuxVerifiedIsFresh
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tmux-probe trust window: fresh inside the TTL, re-probe once it lapses. */
class TmuxVerifiedCacheTest {
    @Test fun neverVerifiedIsNotFresh() {
        assertFalse(tmuxVerifiedIsFresh(null, nowMs = 1_000L))
    }

    @Test fun freshAtVerificationAndInsideTheTtl() {
        assertTrue(tmuxVerifiedIsFresh(1_000L, nowMs = 1_000L))
        assertTrue(tmuxVerifiedIsFresh(1_000L, nowMs = 1_000L + TMUX_VERIFIED_TTL_MS - 1))
    }

    @Test fun staleOnceTheTtlLapses() {
        assertFalse(tmuxVerifiedIsFresh(1_000L, nowMs = 1_000L + TMUX_VERIFIED_TTL_MS))
        assertFalse(tmuxVerifiedIsFresh(1_000L, nowMs = 1_000L + TMUX_VERIFIED_TTL_MS * 4))
    }

    @Test fun clockSkewBackwardsStaysFresh() {
        // A wall-clock step backwards must not expire (and churn) a just-made probe.
        assertTrue(tmuxVerifiedIsFresh(2_000L, nowMs = 1_000L))
    }
}
