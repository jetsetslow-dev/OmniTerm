package com.jetsetslow.omniterm.data

object AutomationDefaults {
    /** A run stops waiting for its hosts after this, so it ends inside Android's limit for a background job. */
    const val RUN_TIMEOUT_MS = 9 * 60_000L
    /** Uses kept per token, newest first. */
    const val KEEP_USES = 300
    const val DAILY = "daily"
}

/**
 * Whether a run another app or an AI assistant started shows a notification: chosen per automation
 * token, and once for the AI assistant (user, Nov 9). A tap on it opens the run in Fleet's history.
 */
object RunNotify {
    const val OFF = "off"
    /** Progress while it runs; gone when every host succeeds, kept naming the failed hosts when one fails. New tokens start here. */
    const val FAILURES = "failures"
    /** Progress while it runs, and the result kept however it ends. */
    const val ALWAYS = "always"

    val ALL = listOf(OFF, FAILURES, ALWAYS)

    /** [value] when it is one of [ALL]; anything else, a missing setting included, is [FAILURES]. */
    fun of(value: String?): String = value?.takeIf { it in ALL } ?: FAILURES

    fun showsProgress(policy: String): Boolean = of(policy) != OFF

    /** Whether the result stays on screen once the run is over. */
    fun keepsResult(policy: String, succeeded: Boolean): Boolean = when (of(policy)) {
        ALWAYS -> true
        FAILURES -> !succeeded
        else -> false
    }
}
