package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.data.EndpointAddresses
import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.data.PingEngine
import com.jetsetslow.omniterm.data.PingEvent
import com.jetsetslow.omniterm.data.PingTally
import com.jetsetslow.omniterm.data.pingLine
import com.jetsetslow.omniterm.data.tunnel.CurrentWifi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why a ping ended before its count, or with none. */
enum class PingStop {
    /** The user tapped Stop. */
    User,

    /** The user left the screen the ping runs on (a rotation is not leaving). */
    LeftScreen,

    /** OmniTerm went to the background, or the screen turned off. */
    Background,

    /** The phone's network changed under the ping, so what it measured no longer applies. */
    NetworkChanged,
}

/** How a ping run ended. */
sealed interface PingEnd {
    /** Every request asked for was answered (a reply or a loss). */
    data object Done : PingEnd

    /** Stopped for [why] before that. */
    data class Stopped(val why: PingStop) : PingEnd

    /** The engine could not go on, or the ping was refused before it started. */
    data object Failed : PingEnd
}

/**
 * One screen's ping from the phone: its output lines, its tally while it runs and how it ended.
 * Tools' Ping tab and a host's Ping each have their own, so one never stops or overwrites the
 * other. A count of 0 pings until stopped; any ping stops when its screen goes, when OmniTerm goes
 * to the background and when the phone's network changes ([PingStop]).
 */
class PingRun(private val scope: CoroutineScope, private val engine: () -> PingEngine) {
    var running by mutableStateOf(false)
        private set
    var lines by mutableStateOf<List<String>>(emptyList())
        private set

    /** The current or last run's tally; null before the first. */
    var tally by mutableStateOf<PingTally?>(null)
        private set

    /** How the last run ended; null while one runs or before the first. */
    var end by mutableStateOf<PingEnd?>(null)
        private set

    private var job: Job? = null
    @Volatile private var stopping: PingStop? = null

    /**
     * Pings [host] [count] times (0: until stopped). [refusal] runs first, off the main thread, and
     * a reason from it is shown instead of pinging: the host is reached only through a tunnel, say.
     * Call on the main thread.
     */
    fun start(host: String, count: Int, refusal: suspend (target: String) -> String? = { null }) {
        if (running) return
        val target = EndpointAddresses.pingHost(host)
        if (target == null) {
            lines = listOf(INVALID_TARGET)
            tally = null
            end = PingEnd.Failed
            return
        }
        running = true
        lines = emptyList()
        tally = PingTally(count)
        end = null
        stopping = null
        job = scope.launch(Dispatchers.Main) {
            var ended: PingEnd = PingEnd.Done
            try {
                val refused = withContext(Dispatchers.IO) { refusal(target) }
                if (refused != null) {
                    lines = listOf(refused)
                    ended = PingEnd.Failed
                    return@launch
                }
                // What was measured stops applying when the network does: home Wi-Fi to mobile data
                // turns a tunnel host's direct ping into one it must never send.
                val network = CurrentWifi.state.value
                val watch = launch {
                    CurrentWifi.state.drop(1).first { it != network }
                    stop(PingStop.NetworkChanged)
                }
                try {
                    engine().echo(target, count, TIMEOUT_MS).collect { event ->
                        tally = tally?.with(event)
                        if (event is PingEvent.Failed) ended = PingEnd.Failed
                        pingLine(event)?.let { lines = (lines + it).takeLast(MAX_LINES) }
                    }
                } finally {
                    watch.cancel()
                }
                if (ended != PingEnd.Failed && count == 0) ended = PingEnd.Stopped(PingStop.User)
            } catch (e: CancellationException) {
                ended = PingEnd.Stopped(stopping ?: PingStop.User)
                throw e
            } catch (e: Exception) {
                lines = lines + "ping failed: ${e.message ?: e.javaClass.simpleName}"
                ended = PingEnd.Failed
            } finally {
                withContext(NonCancellable) {
                    end = ended
                    running = false
                    job = null
                }
            }
        }
    }

    /** Stops the running ping, for [why]. Nothing is left running on the phone once it returns. */
    fun stop(why: PingStop = PingStop.User) {
        val running = job ?: return
        if (stopping == null) stopping = why
        running.cancel()
    }

    /** Waits for a stopped ping to finish ending. */
    suspend fun join() {
        job?.join()
    }

    companion object {
        const val INVALID_TARGET = "Enter a valid hostname or IP address."

        /** Each request waits this long for its reply, as `ping -W 3` did. */
        const val TIMEOUT_MS = 3_000
        private const val MAX_LINES = 200
    }
}

/**
 * Stops a ping when its screen goes ([PingStop.LeftScreen]) or OmniTerm goes to the background
 * ([PingStop.Background]); a rotation, which rebuilds the screen, is neither. Put it on each
 * screen that runs one.
 */
@Composable
fun StopPingWhenLeft(onLeave: (PingStop) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val leave by rememberUpdatedState(onLeave)
    DisposableEffect(owner) {
        val rotating = { context.getActivity()?.isChangingConfigurations == true }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !rotating()) leave(PingStop.Background)
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            if (!rotating()) leave(PingStop.LeftScreen)
        }
    }
}

/** A ping's count: digits only, 0 for until stopped. Its error, or null, is [pingCountError]'s. */
@Composable
fun PingCountField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) =
    CountField(value, onValueChange, stringResource(R.string.tries_0_keep_pinging_until_stopped), pingCountError(value)?.resolve(), "ping.count", modifier)

/**
 * The app's field for a count of pings or tries: digits only, at most [maxDigits], with what is
 * wrong with it ([error]) or else its [hint] below. A Tools ping, a host's Ping, a ping check and
 * Host Scan's pings per address all use it.
 */
@Composable
fun CountField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    error: String?,
    tag: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    maxDigits: Int = 4,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(it.filter(Char::isDigit).take(maxDigits)) },
        label = { Text(label) },
        modifier = modifier.fillMaxWidth().testTag(tag),
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        isError = error != null,
        supportingText = (error ?: hint)?.let { { Text(it) } },
    )
}

/** Why [value] is not a ping count, or null: 0 (until stopped) to [MAX_INTERACTIVE_PING_COUNT]. */
fun pingCountError(value: String): UiText? = countError(value, min = 0, max = MAX_INTERACTIVE_PING_COUNT)

/** How [run]'s ping is going, or how it ended and why. Nothing before its first run. */
@Composable
fun PingProgressLine(run: PingRun, modifier: Modifier = Modifier) {
    val tally = run.tally ?: return
    val end = run.end
    val sent = tally.answered
    val text = when {
        run.running && tally.count > 0 -> stringResource(R.string.ping_progress, sent, tally.count, tally.lossPercent)
        run.running -> stringResource(R.string.ping_progress_until_stopped, sent, tally.lossPercent)
        end is PingEnd.Stopped -> stringResource(
            R.string.ping_stopped,
            stringResource(
                when (end.why) {
                    PingStop.User -> R.string.ping_stop_user
                    PingStop.LeftScreen -> R.string.ping_stop_left
                    PingStop.Background -> R.string.ping_stop_background
                    PingStop.NetworkChanged -> R.string.ping_stop_network
                },
            ),
            sent, tally.received, tally.lossPercent,
        )
        end == PingEnd.Done -> stringResource(R.string.ping_done, sent, tally.received, tally.lossPercent)
        else -> return
    } + (tally.avgMs?.takeIf { !run.running }?.let { " · " + stringResource(R.string.ping_average, "%.1f".format(it)) } ?: "")
    Text(
        text,
        fontSize = 12.sp,
        color = if (end is PingEnd.Stopped || (tally.lost > 0 && !run.running)) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.testTag("ping.progress"),
    )
}
