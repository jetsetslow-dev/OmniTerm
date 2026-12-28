package com.jetsetslow.omniterm.data.ssh

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** How closely the time used is known when a question interrupts it: each question can add up to this much. */
private const val LIMIT_STEP_MS = 500L

/**
 * When a connection waits for the user rather than for the host: a new host key to compare, a
 * sign-in code, a security key. The coroutine the connection runs for carries it (see
 * [withTimeOutsideQuestions]).
 */
class WaitingForUser : AbstractCoroutineContextElement(WaitingForUser) {
    companion object Key : CoroutineContext.Key<WaitingForUser>

    @PublishedApi
    internal val questions = MutableStateFlow(0)

    /** True while a question of this connection is open. */
    val waiting: Flow<Boolean> = questions.map { it > 0 }.distinctUntilChanged()

    /** True when the connection's last host-key question ended without the user trusting the key. */
    @Volatile var hostKeyNotConfirmed = false

    inline fun <T> during(question: () -> T): T {
        questions.update { it + 1 }
        try {
            return question()
        } finally {
            questions.update { it - 1 }
        }
    }
}

/**
 * What [connect] returns, or null when it is not done after [limitMs]. Time in which it waits for the
 * user does not count: nobody can compare a fingerprint in what is left of a connection's limit, and
 * each question has a limit of its own. Cancelling the caller cancels [connect] and its question.
 */
suspend fun <T : Any> withTimeOutsideQuestions(
    limitMs: Long,
    connect: suspend CoroutineScope.(WaitingForUser) -> T,
): T? = coroutineScope {
    val user = WaitingForUser()
    val work = async(user) { connect(user) }
    val limit = launch {
        var left = limitMs
        user.waiting.collectLatest { waiting ->
            // In steps, so what is left is known when a question interrupts the wait.
            while (!waiting && left > 0) {
                val step = minOf(left, LIMIT_STEP_MS)
                delay(step)
                left -= step
            }
            if (!waiting) work.cancel()
        }
    }
    try {
        work.await()
    } catch (_: CancellationException) {
        // The caller's own cancellation goes on; otherwise the time was up, here or inside connect.
        ensureActive()
        null
    } finally {
        limit.cancel()
    }
}

/** This one for the connection the calling coroutine makes; see [askingFor]. */
suspend fun InteractiveAuth.askingForCaller(): InteractiveAuth {
    val caller = currentCoroutineContext()
    return askingFor(caller[WaitingForUser] ?: WaitingForUser(), caller.job)
}

/**
 * This one for the connection [connection] makes: its questions are time spent on the [user], and
 * cancelling the connection takes them off the screen instead of leaving them there unanswered.
 * A forwarded security-key request is not one of them: it comes from a program on the host once the
 * connection is up and [connection] is done, and has a limit of its own.
 */
fun InteractiveAuth.askingFor(user: WaitingForUser, connection: Job): InteractiveAuth {
    val auth = this
    return object : InteractiveAuth {
        override suspend fun answer(request: InteractiveAuthRequest): List<String>? = ask { auth.answer(request) }

        override suspend fun signWithSecurityKey(request: SecurityKeySignRequest): SecurityKeyAssertion? =
            if (request.forwarded) auth.signWithSecurityKey(request) else ask { auth.signWithSecurityKey(request) }

        private suspend fun <T> ask(question: suspend () -> T?): T? = user.during {
            val answer = coroutineScope {
                // JSch asks on its own thread, in a coroutine the connection's cancelling does not reach. A
                // failure is this question's result; it must not cancel the connection as a failed child would.
                val asked = async(connection) { runCatching { question() } }
                try {
                    asked.await()
                } catch (cancelled: CancellationException) {
                    ensureActive()
                    Result.failure(cancelled)
                } finally {
                    withContext(NonCancellable) { asked.cancelAndJoin() }
                }
            }
            // A question that was withdrawn has no answer.
            answer.getOrElse { if (it is CancellationException) null else throw it }
        }
    }
}
