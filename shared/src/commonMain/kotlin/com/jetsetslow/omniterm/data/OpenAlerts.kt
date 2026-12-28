package com.jetsetslow.omniterm.data

/**
 * How an open alert stands now. Paused comes first: its host's auto refresh was turned off while
 * it was open (owner, 2026-11-30), and it stays paused until the first check after auto refresh is
 * back on opens it again or resolves it. A paused alert is listed, marked so, but sends nothing and
 * counts nowhere. Otherwise it is muted (until its time), acknowledged, or firing; only a firing
 * one is a problem in the badge, the counts and the MCP host status.
 */
object OpenAlerts {
    fun isPaused(alert: ActiveAlertEntity): Boolean = alert.pausedAt > alert.resumedAt

    fun isMuted(alert: ActiveAlertEntity, now: Long): Boolean = !isPaused(alert) && alert.mutedUntil >= now

    fun isAcknowledged(alert: ActiveAlertEntity, now: Long): Boolean =
        !isPaused(alert) && alert.acknowledged && alert.mutedUntil < now

    fun isFiring(alert: ActiveAlertEntity, now: Long): Boolean =
        !isPaused(alert) && !alert.acknowledged && alert.mutedUntil < now
}
