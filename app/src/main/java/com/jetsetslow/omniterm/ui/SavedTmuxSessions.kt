package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteTmuxSession
import com.jetsetslow.omniterm.data.ServerEntity

/** What the Attach dialog found running on its host. */
data class HostTmuxListing(
    val loading: Boolean = true,
    /** The host's tmux sessions, oldest first; null when the host has no tmux. */
    val sessions: List<RemoteTmuxSession>? = emptyList(),
    val error: String? = null,
)

/**
 * A tmux session that lives on a saved host's server, open here or only saved for recovery.
 * Identified by host and name together: two hosts can each have a session called "main".
 */
internal data class HostTmuxSession(val serverId: Int, val tmuxName: String)

/**
 * Every tmux session on the servers of [serverIds]: the persistent sessions open here plus the
 * saved ones that are not. Deleting a host offers to end exactly these, because once the host is
 * gone nothing in the app points at them any more.
 */
internal fun hostTmuxSessions(
    serverIds: Set<Int>,
    openPersistent: List<HostTmuxSession>,
    saved: List<PersistentSessionEntity>,
): List<HostTmuxSession> =
    (openPersistent + saved.map { HostTmuxSession(it.serverId, it.tmuxName) })
        .filter { it.serverId in serverIds }
        .distinct()

/** How an attempt to end a tmux session on its server turned out. */
internal sealed interface TmuxEndResult {
    data object Ended : TmuxEndResult

    /** The server could not be reached (or refused the login); [reason] is the transport's reply. */
    data class Unreachable(val reason: String) : TmuxEndResult

    /** The server answered, but tmux did not confirm the session is gone. */
    data object NotConfirmed : TmuxEndResult
}

/**
 * Runs [kill], then asks tmux whether the session still exists. Only a confirmed absence counts
 * as ended: a kill that seemed to work but cannot be checked leaves the session saved, so nothing
 * still running on a server is ever forgotten by accident.
 */
/** How renaming a host tmux session turned out; the dialog maps each case to its own message. */
sealed interface TmuxRenameResult {
    /** Renamed on the host and re-keyed locally. */
    data object Renamed : TmuxRenameResult

    /** The new name is the session's current name: nothing was sent to the host. */
    data object AlreadyNamed : TmuxRenameResult

    /** The typed name was refused before anything ran ([RemoteCommands.validateTmuxSessionName]). */
    data class Invalid(val problem: RemoteCommands.TmuxSessionNameProblem) : TmuxRenameResult

    /** A session with the new name already runs on the host; nothing was renamed. */
    data object NameTaken : TmuxRenameResult

    /**
     * The host could not be asked, or tmux did not confirm the rename (for instance the session was
     * killed elsewhere first). Local state is untouched. [reason] is the transport's own words when
     * it has them.
     */
    data class NotConfirmed(val reason: String?) : TmuxRenameResult
}

/** Whether a typed name may be used for a NEW session on a host; see [TmuxRenameResult]. */
sealed interface TmuxNameAvailability {
    data object Available : TmuxNameAvailability
    data object Taken : TmuxNameAvailability
    data class Invalid(val problem: RemoteCommands.TmuxSessionNameProblem) : TmuxNameAvailability
    data class Unreachable(val reason: String?) : TmuxNameAvailability
}

internal suspend fun endRemoteTmux(
    kill: suspend () -> String,
    stillExists: suspend () -> Boolean?,
): TmuxEndResult {
    val reply = kill().trim()
    if (reply.startsWith("SSH Error")) return TmuxEndResult.Unreachable(reply)
    return if (stillExists() == false) TmuxEndResult.Ended else TmuxEndResult.NotConfirmed
}

/**
 * Whether a deleted host's trusted SSH keys must stay because another saved host uses the same
 * address. Keys are stored under the bare host name as well as host:port (JSch's form for port
 * 22), so removing one host's keys would also drop those of a second host on the same machine,
 * even on another port, and its next connection would ask to trust the machine again.
 */
internal fun keepTrustedHostKeys(deletedHost: String, remaining: List<ServerEntity>): Boolean =
    remaining.any { it.host == deletedHost }
