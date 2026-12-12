package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.DeviceCredentialGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Without an AndroidKeyStore the gate's bound cipher cannot be made, so the prompt cannot show:
 * that must surface as unavailable (the dialog can say so) rather than a dead button. No
 * TestAndroidKeyStore rule here on purpose — its absence is the condition under test. The prompt
 * and pre-R confirm paths themselves need a real lock screen and are device-only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeviceCredentialGateRobolectricTest {

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun authenticateReportsUnavailableWhenTheBoundCipherCannotBeMade() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        var authenticated = false
        var unavailable = false
        var errored = false
        DeviceCredentialGate.authenticate(
            activity, "Title", "Subtitle",
            onAuthenticated = { authenticated = true },
            onUnavailable = { unavailable = true },
            onError = { errored = true },
        )
        assertTrue("the refusal must surface, not dead-end", unavailable)
        assertFalse(authenticated)
        assertFalse(errored)
        assertFalse(
            "the single-flight claim is released on the terminal callback",
            DeviceCredentialGate.isAuthenticationInFlight,
        )

        // And the gate is reusable at once: a second ask reports unavailable again instead of
        // being swallowed as a duplicate while the first claim somehow lingered.
        var unavailableAgain = false
        DeviceCredentialGate.authenticate(
            activity, "Title", "Subtitle",
            onAuthenticated = {},
            onUnavailable = { unavailableAgain = true },
            onError = { errored = true },
        )
        assertTrue(unavailableAgain)
        assertFalse(DeviceCredentialGate.isAuthenticationInFlight)
    }

    @Test
    fun authenticateOnAFinishingActivityReportsUnavailableAndClaimsNothing() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.finish()
        var unavailable = false
        DeviceCredentialGate.authenticate(
            activity, "Title", "Subtitle",
            onAuthenticated = { },
            onUnavailable = { unavailable = true },
            onError = { },
        )
        assertTrue(unavailable)
        assertFalse(DeviceCredentialGate.isAuthenticationInFlight)
    }
}
