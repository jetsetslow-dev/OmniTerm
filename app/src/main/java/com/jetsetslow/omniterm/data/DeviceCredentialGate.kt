package com.jetsetslow.omniterm.data

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * The phone's own lock (fingerprint, face, or its PIN, pattern or password) as the check before a
 * privileged action while App Lock is off. It unlocks no secret of its own. On Android 11 and later,
 * like [BiometricCryptoGate], it counts as passed only once a Keystore key bound to that one prompt
 * has been used.
 *
 * Android 7 to 10 cannot unlock a per-use key with the screen lock, and a key that stays open for a
 * while after any unlock is weaker than the check it would back. They show the system's "Confirm
 * your PIN" screen and go by its answer.
 */
object DeviceCredentialGate {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "omniterm_device_credential_gate_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private val challenge = byteArrayOf(0x4f, 0x6d, 0x6e, 0x69)
    private val requests = AtomicInteger()

    // Single-flight, mirroring [BiometricCryptoGate]: a dialog's Unlock button tapped twice (or the
    // auto-prompt plus the button) must not start a second prompt whose refusal would surface as a
    // spurious "unavailable" over the first prompt's answer. The second call is a silent no-op;
    // the first prompt's callbacks still arrive exactly once.
    //
    // The claim is token-checked: a late callback from prompt A (arriving after the host finished
    // and prompt B claimed the gate) must not clear B's claim — releasing is by the token captured
    // at authenticate(), and only the current holder's release clears.
    private val claimLock = Any()
    private var claimSequence = 0L
    @Volatile private var currentClaim = 0L

    val isAuthenticationInFlight: Boolean get() = currentClaim != 0L

    /**
     * Called when the hosting activity is destroyed while finishing: any system prompt bound to it
     * is gone for good and no further callback can arrive, so drop the in-flight claim rather than
     * leaving the gate dead until process restart. Configuration changes must NOT call this.
     */
    fun onHostActivityFinished() {
        synchronized(claimLock) { currentClaim = 0L }
    }

    /** Claims the single flight, returning its token, or null when a prompt is already showing. */
    private fun claimInFlight(): Long? = synchronized(claimLock) {
        if (currentClaim != 0L) {
            null
        } else {
            currentClaim = ++claimSequence
            currentClaim
        }
    }

    /** Releases the claim only when [token] still holds it (a late callback clears nothing). */
    private fun clearInFlight(token: Long) {
        synchronized(claimLock) {
            if (currentClaim == token) currentClaim = 0L
        }
    }

    /** True when the phone has a screen lock to ask for; fingerprints and faces need one too. */
    fun isAvailable(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /**
     * Shows the system prompt; [onAuthenticated] runs only when the person unlocks it. When the
     * prompt cannot be shown at all [onUnavailable] runs, and when it ends without unlocking (a
     * cancel, a cipher that does not open) [onError] runs with the system's message where there is
     * one — mirroring [BiometricCryptoGate], so a dialog button never looks dead.
     */
    fun authenticate(
        activity: AppCompatActivity,
        title: String,
        subtitle: String,
        onAuthenticated: () -> Unit,
        onUnavailable: () -> Unit = {},
        onError: (String?) -> Unit = {},
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            onUnavailable()
            return
        }
        val token = claimInFlight() ?: return
        // Every terminal callback releases the claim first (by token, so a stale prompt's late
        // callback cannot clear a newer prompt's claim), so a callback that asks again at once
        // (the dialog's Unlock button after an error) is not turned away by its own prompt.
        val releaseAuthenticated: () -> Unit = { clearInFlight(token); onAuthenticated() }
        val releaseUnavailable: () -> Unit = { clearInFlight(token); onUnavailable() }
        val releaseError: (String?) -> Unit = { clearInFlight(token); onError(it) }
        // The whole body is guarded: building the prompt info, constructing the prompt and (pre-R)
        // registering the result launcher each throw on some devices/runtimes, and a throw that
        // escaped here left the caller with no callback at all — a dead button.
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                promptWithBoundKey(activity, title, subtitle, releaseAuthenticated, releaseUnavailable, releaseError)
            } else {
                confirmCredential(activity, title, subtitle, token, releaseAuthenticated, releaseUnavailable, releaseError)
            }
        }.onFailure {
            clearInFlight(token)
            onUnavailable()
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun promptWithBoundKey(
        activity: AppCompatActivity,
        title: String,
        subtitle: String,
        onAuthenticated: () -> Unit,
        onUnavailable: () -> Unit,
        onError: (String?) -> Unit,
    ) {
        val cipher = cipherOrNull() ?: run {
            onUnavailable()
            return
        }
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (opens(result.cryptoObject?.cipher)) onAuthenticated() else onError(null)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onError(errString.toString())
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
            .build()
        // A prompt already showing refuses a second one; the dialog's Unlock button asks again.
        runCatching { prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher)) }
            .onFailure { onUnavailable() }
    }

    private fun confirmCredential(
        activity: AppCompatActivity,
        title: String,
        subtitle: String,
        token: Long,
        onAuthenticated: () -> Unit,
        onUnavailable: () -> Unit,
        onError: (String?) -> Unit,
    ) {
        val intent = activity.getSystemService(KeyguardManager::class.java)
            ?.createConfirmDeviceCredentialIntent(title, subtitle) ?: run {
            onUnavailable()
            return
        }
        var launcher: ActivityResultLauncher<Intent>? = null
        // The result may never come back (the activity is destroyed first): unregister on destroy
        // rather than leaking this registration in the activity's registry for the next screen.
        val destroyObserver = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                launcher?.unregister()
                launcher = null
                // The result will never come back for a destroyed host: free the single-flight
                // claim (this prompt's token only) instead of leaving every later prompt a
                // silent no-op.
                clearInFlight(token)
            }
        }
        activity.lifecycle.addObserver(destroyObserver)
        launcher = runCatching {
            activity.activityResultRegistry.register(
                "omniterm.deviceCredential.${requests.incrementAndGet()}",
                ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                activity.lifecycle.removeObserver(destroyObserver)
                launcher?.unregister()
                launcher = null
                if (result.resultCode == Activity.RESULT_OK) onAuthenticated() else onError(null)
            }
        }.getOrElse {
            activity.lifecycle.removeObserver(destroyObserver)
            onUnavailable()
            return
        }
        // No screen-lock screen to open (not seen on a phone): stay locked rather than end the app.
        runCatching { launcher?.launch(intent) }
            .onFailure {
                activity.lifecycle.removeObserver(destroyObserver)
                launcher?.unregister()
                launcher = null
                onUnavailable()
            }
    }

    /** True when [cipher] works, which the Keystore allows only after the unlock its key needs. */
    private fun opens(cipher: Cipher?): Boolean =
        runCatching { cipher?.doFinal(challenge)?.isNotEmpty() == true }.getOrDefault(false)

    /**
     * A cipher on the gate's key. A key the system has invalidated, because the screen lock or the
     * fingerprints changed, is replaced. Null when the Keystore refuses it.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun cipherOrNull(): Cipher? = runCatching { initCipher() }
        .recoverCatching {
            if (it !is KeyPermanentlyInvalidatedException) throw it
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(KEY_ALIAS)
            initCipher()
        }
        .getOrNull()

    @RequiresApi(Build.VERSION_CODES.R)
    private fun initCipher(): Cipher =
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, keyOrCreate()) }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun keyOrCreate(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply { init(spec) }
            .generateKey()
    }
}
