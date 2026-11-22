package com.jetsetslow.omniterm

import android.os.Looper
import androidx.core.view.WindowCompat
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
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

    /** Dark icons ("light appearance") belong on a light bar. */
    private fun assertIconsAreDark(expected: Boolean, appDark: Boolean?, case: String) {
        val screen = app.openScreen()
        app.idleUntil("the theme setting was read") { screen.model.isDarkModeEnabled == appDark }
        val window = screen.activity.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        // The setting can arrive after the first frame; the bars follow at the next one. Run frames
        // until they match (or 5 s pass), rather than reading them at an arbitrary moment.
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline &&
            (bars.isAppearanceLightStatusBars != expected || bars.isAppearanceLightNavigationBars != expected)
        ) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        val state = "app dark setting ${screen.model.isDarkModeEnabled}, phone night ${RuntimeEnvironment.getQualifiers().contains("night") && !RuntimeEnvironment.getQualifiers().contains("notnight")}"
        assertEquals("status bar icons dark for $case ($state)", expected, bars.isAppearanceLightStatusBars)
        assertEquals("navigation bar icons dark for $case ($state)", expected, bars.isAppearanceLightNavigationBars)
    }
}
