package com.jetsetslow.omniterm

import android.content.Context
import android.os.Looper
import androidx.core.view.WindowCompat
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The status- and navigation-bar icons follow the theme chosen in OmniTerm, not the phone's. With a
 * dark app theme on a light phone the icons were dark on the dark bar (the clock and battery
 * vanished), and white on white the other way round.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class SystemBarsFollowAppThemeRobolectricTest {

    private lateinit var app: MainActivityHarness

    @Before
    fun setUp() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        app = MainActivityHarness()
        app.setting("app_lock_enabled", "false")
    }

    @After
    fun tearDown() {
        if (::app.isInitialized) app.cleanUp()
        RuntimeEnvironment.setQualifiers("notnight")
    }

    @Test
    fun darkAppThemeOnALightPhoneGetsLightIcons() {
        RuntimeEnvironment.setQualifiers("notnight")
        app.setting("dark_mode", "true")
        assertIconsAreDark(false, appDark = true, "a dark app theme on a light phone")
    }

    @Test
    fun lightAppThemeOnADarkPhoneGetsDarkIcons() {
        RuntimeEnvironment.setQualifiers("night")
        app.setting("dark_mode", "false")
        assertIconsAreDark(true, appDark = false, "a light app theme on a dark phone")
    }

    @Test
    fun followingThePhoneMatchesThePhone() {
        RuntimeEnvironment.setQualifiers("night")
        app.setting("dark_mode", "")
        assertIconsAreDark(false, appDark = null, "following a dark phone")
    }

    /**
     * A theme chosen while the app is open, or a saved one read after the first frame (a slow
     * start), moves the bars too: they are not set once from whatever the first frame knew.
     */
    @Test
    fun switchingToLightWhileOpenGivesDarkIcons() {
        RuntimeEnvironment.setQualifiers("night")
        app.setting("dark_mode", "")
        val screen = app.openScreen()
        app.idleUntil("the theme setting was read") { screen.model.isDarkModeEnabled == null }
        val window = screen.activity.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        assertEquals("light icons on a dark phone before the switch", false, bars.isAppearanceLightStatusBars)

        screen.model.saveDarkModeToggle(false) // Settings → App theme → Light
        app.idleUntil("the switch was read") { screen.model.isDarkModeEnabled == false }
        runFramesUntil { bars.isAppearanceLightStatusBars && bars.isAppearanceLightNavigationBars }
        assertEquals("status bar icons dark after switching to Light", true, bars.isAppearanceLightStatusBars)
        assertEquals("navigation bar icons dark after switching to Light", true, bars.isAppearanceLightNavigationBars)
    }

    /** Runs frames until [done] (or 20 s pass), rather than reading the bars at an arbitrary moment. */
    private fun runFramesUntil(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!done() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
    }

    /** Dark icons ("light appearance") belong on a light bar. */
    private fun assertIconsAreDark(expected: Boolean, appDark: Boolean?, case: String) {
        val screen = app.openScreen()
        // On the crash-report screen nothing sets the bars, so say that rather than "wrong icons".
        val crash = screen.activity.getSharedPreferences(MainActivity.crashPrefsName, Context.MODE_PRIVATE)
            .getString(MainActivity.crashKey, null)
        assertNull("the screen showed a crash report instead of the app:\n$crash", crash)
        app.idleUntil("the theme setting was read") { screen.model.isDarkModeEnabled == appDark }
        val window = screen.activity.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        // The setting can arrive after the first frame; the bars follow at the next one. Under the
        // gate's load a cold first screen took longer than the 5 s this used to allow.
        runFramesUntil { bars.isAppearanceLightStatusBars == expected && bars.isAppearanceLightNavigationBars == expected }
        val state = "app dark setting ${screen.model.isDarkModeEnabled}, phone night ${RuntimeEnvironment.getQualifiers().contains("night") && !RuntimeEnvironment.getQualifiers().contains("notnight")}"
        assertEquals("status bar icons dark for $case ($state)", expected, bars.isAppearanceLightStatusBars)
        assertEquals("navigation bar icons dark for $case ($state)", expected, bars.isAppearanceLightNavigationBars)
    }
}
