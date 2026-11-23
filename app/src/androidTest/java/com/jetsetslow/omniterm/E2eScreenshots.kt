package com.jetsetslow.omniterm

import android.graphics.Bitmap
import android.util.Log
import android.view.Choreographer
import android.view.WindowManager
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.ui.AppViewModel
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Saves [bitmap] as `<name>.png` in the app's external files folder, where `adb pull` reaches it
 * (`/sdcard/Android/data/<app>/files/`). Every device test that keeps a picture of what it saw
 * uses this one.
 */
internal fun saveE2eScreenshot(bitmap: Bitmap, name: String) {
    val dir = requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null))
    File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** The whole screen as the user sees it, pop-ups and system bars included, saved as [name]. */
internal fun saveE2eScreen(name: String) {
    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    saveE2eScreenshot(requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()), name)
}

/**
 * [saveE2eScreen] once the display shows what the test just did. A test's Compose clock draws, and
 * runs a pop-up's or menu's entry animation, only when the test waits for it; the screenshot is
 * what the display shows, which on the emulator can still be the screen before (2026-11-23: a host
 * list picture showed the VPN tunnels screen the test had just left).
 */
internal fun AndroidComposeTestRule<*, *>.saveScreen(name: String) {
    waitForIdle()
    awaitFrameOnDisplay()
    saveE2eScreen(name)
}

/**
 * Waits until the window has drawn a fresh frame, handed it to the display and the display has
 * refreshed once. Gives up after 5 seconds, as when the app is in the background and draws nothing.
 */
private fun AndroidComposeTestRule<*, *>.awaitFrameOnDisplay() {
    val shown = CountDownLatch(1)
    runOnUiThread {
        val decor = activity.window.decorView
        decor.viewTreeObserver.registerFrameCommitCallback {
            decor.post { Choreographer.getInstance().postFrameCallback { shown.countDown() } }
        }
        decor.invalidate()
    }
    if (!shown.await(5, TimeUnit.SECONDS)) Log.w("E2eScreenshots", "no new frame within 5 s; saving the screen as it is")
}

/**
 * OmniTerm blocks screenshots by default (FLAG_SECURE), and [saveE2eScreen] then saves a black
 * screen. A suite that keeps pictures turns the block off with this, before it opens anything, and
 * puts it back in its `finally` with [blockE2eScreenshots]. Returns whether it was on. Suites that
 * do so show fixture hosts only: nothing private is on screen.
 */
internal fun AndroidComposeTestRule<*, MainActivity>.allowE2eScreenshots(vm: AppViewModel): Boolean {
    val blocked = runOnIdle { vm.isFlagSecureEnabled }
    blockE2eScreenshots(vm, false)
    return blocked
}

/** Sets OmniTerm's screenshot block to [blocked], as its setting does, and waits for the window. */
internal fun AndroidComposeTestRule<*, MainActivity>.blockE2eScreenshots(vm: AppViewModel, blocked: Boolean) {
    runOnUiThread { vm.saveFlagSecureToggle(blocked) }
    waitUntil(5_000) { (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) == blocked }
}
