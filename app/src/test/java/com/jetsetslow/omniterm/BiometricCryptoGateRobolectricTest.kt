package com.jetsetslow.omniterm

import androidx.biometric.BiometricPrompt
import com.jetsetslow.omniterm.data.BiometricCryptoGate
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.Cipher

/**
 * Prompt construction refusing must surface as unavailable (the lock screen can say so) and
 * release the single-flight claim, mirroring DeviceCredentialGate's guarded body: a throw from
 * the prompt factory or from building the PromptInfo used to escape authenticate() with the
 * claim held, so every later prompt was a silent no-op — a dead button until process restart.
 * The seams stand in for the hardware and keystore Robolectric does not have.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BiometricCryptoGateRobolectricTest {

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @After
    fun resetGate() = BiometricCryptoGate.resetSeamsForTest()

    private fun reachingPromptFactory(): Boolean {
        BiometricCryptoGate.canAuthenticateOverride = { true }
        BiometricCryptoGate.cipherOverride = { Cipher.getInstance("AES/GCM/NoPadding") }
        return true
    }

    @Test
    fun aThrowingPromptFactoryReportsUnavailableAndReleasesTheClaim() {
        reachingPromptFactory()
        BiometricCryptoGate.promptFactoryOverride = { _, _, _, _ -> throw IllegalStateException("no prompt here") }
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        var authenticated = false
        var unavailable = false
        var errored = false
        BiometricCryptoGate.authenticate(
            activity, "Title", "Subtitle",
            onAuthenticated = { authenticated = true },
            onUnavailable = { unavailable = true },
            onError = { errored = true },
        )
        assertTrue("the refusal must surface, not dead-end", unavailable)
        assertFalse(authenticated)
        assertFalse(errored)
        assertFalse(
            "the single-flight claim is released (by token) on the failure",
            BiometricCryptoGate.isAuthenticationInFlight,
        )

        // And the gate is reusable at once: a second ask reports unavailable again instead of
        // being swallowed as a duplicate while the first claim somehow lingered.
        var unavailableAgain = false
        BiometricCryptoGate.authenticate(
            activity, "Title", "Subtitle",
            onAuthenticated = {},
            onUnavailable = { unavailableAgain = true },
            onError = {},
        )
        assertTrue(unavailableAgain)
        assertFalse(BiometricCryptoGate.isAuthenticationInFlight)
    }

    @Test
    fun aThrowingPromptInfoBuildReportsUnavailableShowsNothingAndReleasesTheClaim() {
        reachingPromptFactory()
        val prompt = mockk<BiometricPrompt>(relaxed = true)
        BiometricCryptoGate.promptFactoryOverride = { _, _, _, _ -> prompt }
        BiometricCryptoGate.promptInfoOverride = { _, _ -> throw IllegalStateException("bad info") }
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        var unavailable = false
        BiometricCryptoGate.authenticate(
            activity, "Title", "Subtitle",
            onAuthenticated = {},
            onUnavailable = { unavailable = true },
            onError = {},
        )
        assertTrue(unavailable)
        assertFalse(BiometricCryptoGate.isAuthenticationInFlight)
        verify(exactly = 0) { prompt.authenticate(any(), any()) }
    }

    @Test
    fun aThrowingAvailabilityCheckReportsUnavailableAndClaimsNothing() {
        BiometricCryptoGate.canAuthenticateOverride = { throw IllegalStateException("no manager") }
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        var unavailable = false
        BiometricCryptoGate.authenticate(
            activity, "Title", "Subtitle",
            onAuthenticated = {},
            onUnavailable = { unavailable = true },
            onError = {},
        )
        assertTrue(unavailable)
        assertFalse(BiometricCryptoGate.isAuthenticationInFlight)
    }
}
