package com.jetsetslow.omniterm

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

/**
 * A test Main thread whose clock stands still until [advance] moves it, for limits of the ViewModel's
 * own that nobody should sit out. Work is run at once, on that thread; work on other dispatchers keeps
 * the real clock.
 */
@OptIn(ExperimentalCoroutinesApi::class, InternalCoroutinesApi::class)
internal class HandClockMainDispatcher private constructor(
    private val scheduler: TestCoroutineScheduler,
    private val clock: TestDispatcher,
) : CoroutineDispatcher(), Delay by clock, AutoCloseable {
    constructor(scheduler: TestCoroutineScheduler = TestCoroutineScheduler()) : this(scheduler, StandardTestDispatcher(scheduler))

    private val executor = Executors.newSingleThreadExecutor { Thread(it, "test-main") }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        clock.dispatch(context, block)
        executor.execute(scheduler::runCurrent)
    }

    fun advance(millis: Long) {
        executor.submit(
            Callable {
                scheduler.advanceTimeBy(millis)
                scheduler.runCurrent()
            },
        ).get()
    }

    override fun close() = executor.shutdown()
}
