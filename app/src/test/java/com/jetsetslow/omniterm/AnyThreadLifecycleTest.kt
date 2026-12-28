package com.jetsetslow.omniterm

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [AnyThreadLifecycle] keeps each observer on the thread that added it. */
class AnyThreadLifecycleTest {

    private val upToResumed = listOf(Lifecycle.Event.ON_CREATE, Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME)

    /**
     * The UI thread adds a dialog's observer while Main is still adding its own. A LifecycleRegistry
     * leaves the dialog's to Main then. AlertsPopupRulesRobolectricTest lost this race on a
     * one-processor CI run: Main composed the dialog.
     */
    @Test
    fun anObserverIsOnlyToldByTheThreadThatAddedIt() {
        val lifecycle = AnyThreadLifecycle.lifecycle
        val mainStarted = CountDownLatch(1)
        val dialogStarted = CountDownLatch(1)
        val mainDone = CountDownLatch(1)
        val toldMain = CopyOnWriteArrayList<Pair<String, Lifecycle.Event>>()
        val toldDialog = CopyOnWriteArrayList<Pair<String, Lifecycle.Event>>()
        val mainObserver = LifecycleEventObserver { _, event ->
            toldMain += Thread.currentThread().name to event
            mainStarted.countDown()
            dialogStarted.await(10, TimeUnit.SECONDS)
        }
        val dialogObserver = LifecycleEventObserver { _, event ->
            toldDialog += Thread.currentThread().name to event
            dialogStarted.countDown()
            if (Thread.currentThread().name == "ui") mainDone.await(10, TimeUnit.SECONDS)
        }
        val main = thread(name = "main", isDaemon = true) {
            lifecycle.addObserver(mainObserver)
            mainDone.countDown()
        }
        val ui = thread(name = "ui", isDaemon = true) {
            mainStarted.await(10, TimeUnit.SECONDS)
            lifecycle.addObserver(dialogObserver)
            dialogStarted.countDown() // added without being told anything: Main goes on, and must not tell it either
        }
        try {
            listOf(main, ui).forEach { it.join(20_000) }
            assertEquals(upToResumed.map { "ui" to it }, toldDialog.toList())
            assertEquals(upToResumed.map { "main" to it }, toldMain.toList())
            listOf(main, ui).forEach { assertTrue("${it.name} still runs: ${it.stackTrace.joinToString("\n")}", !it.isAlive) }
        } finally {
            lifecycle.removeObserver(mainObserver)
            lifecycle.removeObserver(dialogObserver)
        }
    }

    @Test
    fun anObserverThatRemovesItselfHearsNoMore() {
        val lifecycle = AnyThreadLifecycle.lifecycle
        val told = mutableListOf<Lifecycle.Event>()
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                told += event
                lifecycle.removeObserver(this)
            }
        })
        assertEquals(listOf(Lifecycle.Event.ON_CREATE), told)
    }
}
