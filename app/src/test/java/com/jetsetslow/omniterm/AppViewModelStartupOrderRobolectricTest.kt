package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.FleetRunEntity
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Built here as MainActivity builds it: on the main thread, with the real Main dispatcher, where a
 * launch from the constructor runs inline (viewModelScope is Main.immediate). The work the
 * ViewModel runs off the main thread must still wait until construction is over, or it reaches
 * properties not yet initialised (the forwarding resume's delivery lock, the poll loop's check
 * rounds). A test that swaps Main for a plain executor cannot see this: there every launch queues.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppViewModelStartupOrderRobolectricTest {
    @Test
    fun theBackgroundWorkStartsOnlyOnceConstructionIsOver() {
        val store = ViewModelStore()
        try {
            val model = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
            store.put("startup", model)
            assertFalse("started while the constructor was still running", model.backgroundWorkStarted)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(model.backgroundWorkStarted)
        } finally {
            clearOnMain(store)
        }
    }

    /** What [block]'s coroutines let out on this thread, where the app's own handler would crash or record it. */
    private fun failuresOnThisThread(block: () -> Unit): List<Throwable> {
        val thread = Thread.currentThread()
        val before = thread.uncaughtExceptionHandler
        val failures = mutableListOf<Throwable>()
        thread.setUncaughtExceptionHandler { _, error -> failures += error }
        try {
            block()
        } finally {
            thread.uncaughtExceptionHandler = before
        }
        return failures
    }

    /** Clears [store] and runs main's queue until its ViewModels' work has ended: this thread is the main thread. */
    private fun clearOnMain(store: ViewModelStore) {
        val jobs = store.keys().mapNotNull { store[it]?.viewModelScope?.coroutineContext?.get(Job) }
        store.clear()
        idleMainUntil("the cleared ViewModel's work has ended") { jobs.all { it.isCompleted } }
    }

    /**
     * A Fleet run a closed app left unfinished is ended at the next start. With a database that
     * answers at once, that work went on inside the constructor and read the run list declared further
     * down, still null: a debug build crashed at every start, and a release build recorded the error
     * and left the run unfinished.
     */
    @Test
    fun anUnfinishedFleetRunIsEndedAtStartWhenTheDatabaseAnswersAtOnce() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val store = ViewModelStore()
        InstantDatabase(application).use {
            val repository = AppRepository(AppDatabase.getDatabase(application))
            fun host() = runBlocking { repository.fleetRunsForBackup() }.single().second.single()
            try {
                runBlocking {
                    repository.recordFleetRun(
                        FleetRunEntity(
                            runKey = "cut-off", startedAt = 1_000, finishedAt = 1_000,
                            command = "uptime", source = FleetRunHistory.SOURCE_FLEET,
                        ),
                        listOf(FleetRunHistory.host(902, "nas", BroadcastStatus.Running.name, null, "", truncated = false)),
                    )
                }
                val failures = failuresOnThisThread { store.put("startup", AppViewModel(application)) }
                assertEquals("work failed inside the constructor", emptyList<Throwable>(), failures)
                assertEquals("nothing may be ended inside the constructor", BroadcastStatus.Running.name, host().status)
                idleMainUntil("the unfinished run is ended") { host().status == BroadcastStatus.Failure.name }
            } finally {
                clearOnMain(store)
            }
        }
    }

    /**
     * The rule behind both tests above, for every launch: [ConstructorLaunches] says which count.
     * Which of them wins its race differs between phones and runs, so the source is checked.
     */
    @Test
    fun everyLaunchFromTheConstructorQueuesBehindIt() {
        val offenders = ConstructorLaunches(File(appSources(), "ui/AppViewModel.kt").readText()).notQueued()
        assertTrue(
            "Started while AppViewModel is still being built, without safeScope.launch(Dispatchers.Main): it runs " +
                "inline and can reach a property declared later, which is still null:\n" + offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    @Test
    fun theCheckFindsEachWayToLaunchFromTheConstructor() {
        fun lines(source: String) = ConstructorLaunches(source.trimIndent()).notQueued().map { it.substringBefore(':') }
        assertEquals(
            listOf("3", "4", "5", "8", "12", "14", "16"),
            lines(
                """
                class Model {
                    init {
                        safeScope.launch { selected = 1 }
                        safeScope.launch(Dispatchers.IO) { selected = 1 }
                        safeScope.launch(Dispatchers.Main.immediate) { selected = 1 }
                        load() // and what it calls
                    }
                    private fun load() = safeScope.launch {
                        selected = 1
                    }
                    private fun follow() {
                        names.onEach { selected = 1 }.launchIn(safeScope)
                    }
                    private val job = safeScope.async { 1 }
                    private val other = begin()
                    private fun begin(): Job = safeScope.launch { follow() }
                }
                """,
            ),
        )
        assertEquals(
            emptyList<String>(),
            lines(
                """
                class Model {
                    init {
                        // safeScope.launch { selected = 1 }
                        safeScope.launch(Dispatchers.Main) {
                            selected = 1
                            begin()
                        }
                        load()
                    }
                    private fun load() = safeScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                        begin()
                    }
                    private fun begin() { safeScope.launch { selected = 1 } }
                    private val later: (Int) -> Unit = { id -> safeScope.launch { selected = id } }
                    private val names = store.names.stateIn(safeScope, SharingStarted.Eagerly, "")
                }
                """,
            ),
        )
    }
}

/**
 * The coroutines a class starts on `safeScope` while it is being built: in an `init` block, in a
 * property's initialiser, and in every function of the class those call, however deep. One that
 * names `Dispatchers.Main` waits until the constructor is done, so what it runs is not followed.
 * Reads the members of a class indented by four spaces, as ktlint keeps them.
 */
private class ConstructorLaunches(source: String) {
    private class Member(val line: Int, val name: String, val text: String)

    private val text = stripComments(source)
    private val members: List<Member> = Regex(
        """^ {4}(?:@\S+ )*(?:[a-z]+ )*?(?:(init) \{|(fun|va[lr]|class|object|interface) (?:<[^>]*> )?([\w.]+)?)""",
        RegexOption.MULTILINE,
    ).findAll(text).toList().let { found ->
        found.mapIndexed { index, match ->
            val end = found.getOrNull(index + 1)?.range?.first ?: text.length
            val kind = match.groupValues[1] + match.groupValues[2]
            Member(
                line = text.substring(0, match.range.first).count { it == '\n' } + 1,
                name = "$kind ${match.groupValues[3]}",
                text = text.substring(match.range.first, end),
            )
        }
    }
    private val functions = members.filter { it.name.startsWith("fun ") }.groupBy { it.name.removePrefix("fun ") }

    fun notQueued(): List<String> {
        val open = ArrayDeque(members.filter { it.name == "init " || isStartedAtOnce(it) })
        val seen = mutableSetOf<Member>()
        val hits = sortedMapOf<Int, String>()
        while (open.isNotEmpty()) {
            val member = open.removeFirst()
            if (!seen.add(member)) continue
            val now = withoutQueued(member.text)
            LAUNCH.findAll(now).forEach { launch ->
                val line = member.line + now.substring(0, launch.range.first).count { it == '\n' }
                hits[line] = "$line: ${text.lineSequence().elementAt(line - 1).trim()}"
            }
            CALL.findAll(now).forEach { call -> functions[call.groupValues[1]]?.let(open::addAll) }
        }
        return hits.values.toList()
    }

    /** `val job = safeScope.launch {` or `val job = begin()`; a lambda or a getter runs later. */
    private fun isStartedAtOnce(member: Member): Boolean {
        if (!member.name.startsWith("va")) return false
        val value = Regex("""^[^\n=]*[^\n=!<>]=\s*(?!\{)([\w.]+)""").find(member.text)?.groupValues?.get(1) ?: return false
        return value.startsWith("safeScope.") && !value.startsWith("safeScope.coroutineContext") || value in functions
    }

    /** [body] with each launch that names Dispatchers.Main blanked, its line breaks kept. */
    private fun withoutQueued(body: String): String {
        val out = StringBuilder(body)
        QUEUED.findAll(body).forEach { launch ->
            var depth = 1
            var i = launch.range.last + 1
            while (i < body.length && depth > 0) {
                if (body[i] == '{') depth++ else if (body[i] == '}') depth--
                i++
            }
            for (at in launch.range.first until i) if (out[at] != '\n') out[at] = ' '
        }
        return out.toString()
    }

    private companion object {
        val LAUNCH = Regex("""\bsafeScope\s*\.\s*(?:launch|async)\b|\blaunchIn\(\s*safeScope\b""")
        val QUEUED = Regex("""\bsafeScope\.launch\((?:kotlinx\.coroutines\.)?Dispatchers\.Main\) \{""")
        val CALL = Regex("""(?<![.\w])(\w+)\(""")
    }
}
