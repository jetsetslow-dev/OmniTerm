package com.jetsetslow.omniterm.data

import com.jetsetslow.omniterm.data.ssh.SSH_CONNECTION_LOST
import com.jetsetslow.omniterm.data.ssh.sshCommandExit
import com.jetsetslow.omniterm.data.ssh.sshCommandOutput
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What became of a Reboot or Shut down command. */
sealed interface HostPowerOutcome {
    /** The host took the command. It says nothing about when, or whether, the machine is off. */
    data object Accepted : HostPowerOutcome

    /** The connection ended before the host answered: what a host going down does, but not proof of it. */
    data object Unconfirmed : HostPowerOutcome

    /** The host answered that it did not do it; [output] is what it said. */
    data class Refused(val output: String) : HostPowerOutcome

    /** The command never reached the host, for the reason in [error]. */
    data class NotSent(val error: String) : HostPowerOutcome
}

/** Transport errors that can also end a command already sent, so they never read as "not sent". */
private val LOST_WHILE_RUNNING = Regex(
    "^SSH Error: (command timed out|command failed \\(-|" + Regex.escape(SSH_CONNECTION_LOST) + ")|" +
        "session is down|connection reset|connection is closed|broken pipe|socket closed|end of io stream|channel is ",
    RegexOption.IGNORE_CASE,
)

/** A shell killed by a signal, as init does to every session on the way down, exits with 128 + the signal. */
private val KILLED_BY_SIGNAL = 129..159

/** Reads what [com.jetsetslow.omniterm.data.ssh.SshTransport.execStream] returned for a power command. */
fun hostPowerOutcome(result: String): HostPowerOutcome {
    val exit = sshCommandExit(result)
    return when {
        exit == 0 -> HostPowerOutcome.Accepted
        exit in KILLED_BY_SIGNAL -> HostPowerOutcome.Unconfirmed
        exit != null -> HostPowerOutcome.Refused(sshCommandOutput(result).trim())
        LOST_WHILE_RUNNING.containsMatchIn(result) -> HostPowerOutcome.Unconfirmed
        else -> HostPowerOutcome.NotSent(result)
    }
}

/** Why sudo did not run a command. */
enum class SudoFailure { WrongPassword, PasswordNeeded, NotAllowed }

/** What sudo (or sudo-rs) says in [output] stopped it, or null when it says nothing known. */
fun sudoFailure(output: String): SudoFailure? {
    val text = output.lowercase()
    return when {
        // First: after a wrong password sudo also says that it needs one.
        listOf("incorrect password", "incorrect authentication attempt", "sorry, try again", "authentication failed, try again")
            .any { it in text } -> SudoFailure.WrongPassword
        listOf("not in the sudoers", "is not allowed to execute", "may not run sudo", "i'm afraid i can't do that")
            .any { it in text } -> SudoFailure.NotAllowed
        // "is required", as sudo-rs says it: systemd's own refusal reads "Interactive authentication required".
        listOf("a password is required", "no password was provided", "interactive authentication is required")
            .any { it in text } -> SudoFailure.PasswordNeeded
        else -> null
    }
}

/**
 * The hosts shut down from OmniTerm and not seen back yet. Being offline is what the user asked
 * for, so it opens no Host Offline incident and their terminals do not try to reconnect. Kept
 * through [read] and [write], because the app is often restarted while a host is off.
 */
class ShutDownHosts(private val read: suspend () -> String?, private val write: suspend (String) -> Unit) {
    private data class Mark(val at: Long, val seenOffline: Boolean)

    private val mutex = Mutex()
    private var loaded: MutableMap<Int, Mark>? = null

    private suspend fun marks(): MutableMap<Int, Mark> = loaded ?: decode(read()).also { loaded = it }

    suspend fun add(hostId: Int, now: Long) = mutex.withLock {
        marks()[hostId] = Mark(now, seenOffline = false)
        save()
    }

    suspend fun remove(hostId: Int) = mutex.withLock { if (marks().remove(hostId) != null) save() }

    suspend fun contains(hostId: Int): Boolean = mutex.withLock { hostId in marks() }

    /**
     * Notes what a check of the host found, and returns whether it still counts as shut down here.
     * It no longer does once it is back after having been offline, or when it is still up long
     * after the command: it was never shut down.
     */
    suspend fun checked(hostId: Int, online: Boolean, now: Long): Boolean = mutex.withLock {
        val mark = marks()[hostId] ?: return@withLock false
        when {
            !online && !mark.seenOffline -> {
                marks()[hostId] = mark.copy(seenOffline = true)
                save()
            }
            online && (mark.seenOffline || now - mark.at !in 0..STILL_GOING_DOWN_MS) -> {
                marks().remove(hostId)
                save()
                return@withLock false
            }
        }
        true
    }

    private suspend fun save() = write(marks().entries.joinToString(",") { (id, mark) -> "$id:${mark.at}:${mark.seenOffline}" })

    private fun decode(stored: String?): MutableMap<Int, Mark> = stored.orEmpty().split(",").mapNotNull { entry ->
        val parts = entry.split(":")
        val id = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
        val at = parts.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
        id to Mark(at, parts.getOrNull(2) == "true")
    }.toMap().toMutableMap()

    companion object {
        /** The setting that keeps them, on this phone only. */
        const val SETTING = "hosts_shut_down_here"

        /** How long a host may still answer after its shutdown command, stopping its services. */
        const val STILL_GOING_DOWN_MS = 10 * 60_000L
    }
}
