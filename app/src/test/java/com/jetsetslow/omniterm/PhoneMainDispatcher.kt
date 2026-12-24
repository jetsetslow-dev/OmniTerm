package com.jetsetslow.omniterm

import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.Runnable

/**
 * A test's own Main thread that starts work the way a phone's does.
 *
 * On a phone `viewModelScope.launch { … }` called on the main thread runs at once, up to its first
 * wait: the scope uses `Dispatchers.Main.immediate`. A plain single-thread executor installed with
 * `Dispatchers.setMain` has no immediate mode, so the same launch joins the queue and work already
 * waiting there runs first. A settings list read before a tap could then undo what the tap had just
 * set, which cannot happen on a phone (SettingsPersistenceRobolectricTest failed that way on a
 * one-processor CI run). Use this in a test that saves a setting and then relies on it.
 */
internal class PhoneMainDispatcher : MainCoroutineDispatcher(), AutoCloseable {
    @Volatile private var thread: Thread? = null
    private val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "test-main").also { thread = it } }

    override fun dispatch(context: CoroutineContext, block: Runnable) = executor.execute(block)

    override val immediate: MainCoroutineDispatcher = object : MainCoroutineDispatcher() {
        override val immediate: MainCoroutineDispatcher get() = this
        override fun isDispatchNeeded(context: CoroutineContext) = Thread.currentThread() !== thread
        override fun dispatch(context: CoroutineContext, block: Runnable) = executor.execute(block)
    }

    override fun close() = executor.shutdown()
}
