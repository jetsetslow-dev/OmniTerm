package com.jetsetslow.omniterm

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * An OSC 52 set from the host lands through the real application-context writer: the
 * clipboard holds the text and the "Copied" toast shows. The toast needs a Looper
 * thread, so the write itself must run where a Looper is prepared (Main).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Osc52ClipboardToastRobolectricTest {

    @Test
    fun osc52SetWritesClipboardAndToastsFromALooperThread() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        TerminalSessionManager.init(app)
        val previous = TerminalSessionManager.hostClipboardWriter
        val writerHadLooper = AtomicBoolean(false)
        val writerRan = CountDownLatch(1)
        TerminalSessionManager.hostClipboardWriter = { text ->
            writerHadLooper.set(Looper.myLooper() != null)
            previous(text).also { writerRan.countDown() }
        }
        try {
            val emulator = TerminalEmulator(80, 24)
            emulator.clipboardSetResponder = TerminalSessionManager.osc52Responder(enabled = true)
            val payload = Base64.getEncoder().encodeToString("hello-clip".toByteArray(Charsets.UTF_8))
            emulator.feed("\u001B]52;c;$payload\u0007".toByteArray(Charsets.UTF_8))

            val deadline = System.currentTimeMillis() + 10_000
            while (writerRan.count > 0 && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("the writer ran", 0L, writerRan.count)
            assertTrue("the writer ran on a Looper thread (Toast requires one)", writerHadLooper.get())
            val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertEquals(
                "hello-clip",
                clipboard.primaryClip?.getItemAt(0)?.coerceToText(app)?.toString(),
            )
            assertEquals(
                app.getString(R.string.copied_to_clipboard),
                ShadowToast.getTextOfLatestToast(),
            )
        } finally {
            TerminalSessionManager.hostClipboardWriter = previous
            val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.clearPrimaryClip()
        }
    }
}
