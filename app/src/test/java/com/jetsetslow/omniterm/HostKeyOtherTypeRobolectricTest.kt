package com.jetsetslow.omniterm

import android.app.Application
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.jcraft.jsch.HostKeyRepository
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A trusted host keeps its key: one of another type is a changed key, whether a server or a backup brings it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HostKeyOtherTypeRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private var asked = 0
    private val trusted = "$HOST|ssh-ed25519" to encoded(HostKeyFixture.ed25519())

    @Before
    fun trustNothingYet() {
        SshHostKeyTrust.init(ApplicationProvider.getApplicationContext<Application>())
        SshHostKeyTrust.replaceEntries(emptyMap())
        SshHostKeyTrust.registerApprovalHandler(this) { request ->
            asked++
            request.deferred.complete(true)
        }
    }

    @After
    fun forget() {
        SshHostKeyTrust.clearApprovalHandler(this)
        SshHostKeyTrust.replaceEntries(emptyMap())
    }

    private fun check(key: ByteArray, host: String = HOST): Int = SshHostKeyTrust.repository().check(host, key)

    @Test
    fun aKeyOfAnotherTypeOnATrustedHostIsAChangedKeyAndAsksNothing() {
        assertEquals(HostKeyRepository.OK, check(HostKeyFixture.ed25519()))
        assertEquals(1, asked)

        assertEquals(HostKeyRepository.CHANGED, check(HostKeyFixture.rsa()))
        assertEquals("no first-key question for a host already trusted", 1, asked)
        assertEquals("nothing new is trusted", mapOf(trusted), SshHostKeyTrust.exportEntries())
        assertEquals("the trusted key still connects", HostKeyRepository.OK, check(HostKeyFixture.ed25519()))
    }

    @Test
    fun anotherHostAndAForgottenHostAreAskedAboutAsBefore() {
        assertEquals(HostKeyRepository.OK, check(HostKeyFixture.ed25519()))
        assertEquals(HostKeyRepository.OK, check(HostKeyFixture.rsa(), "$HOST.example"))
        SshHostKeyTrust.removeHost(HOST, 22)
        assertEquals(HostKeyRepository.OK, check(HostKeyFixture.rsa()))
        assertEquals(3, asked)
    }

    @Test
    fun aHostTrustedWithTwoKeyTypesKeepsBoth() {
        SshHostKeyTrust.replaceEntries(mapOf(trusted, "$HOST|ssh-rsa" to encoded(HostKeyFixture.rsa())))
        assertEquals(HostKeyRepository.OK, check(HostKeyFixture.ed25519()))
        assertEquals(HostKeyRepository.OK, check(HostKeyFixture.rsa()))
        assertEquals(0, asked)
    }

    @Test
    fun aBackupAddsNoKeyToATrustedHostButBringsBackAnUnknownOnesKeys() {
        SshHostKeyTrust.replaceEntries(mapOf(trusted))
        val unknownHost = mapOf(
            "other.invalid|ssh-ed25519" to encoded(HostKeyFixture.ed25519(seed = 1)),
            "other.invalid|ssh-rsa" to encoded(HostKeyFixture.rsa()),
        )
        SshHostKeyTrust.importEntries(unknownHost + ("$HOST|ssh-rsa" to encoded(HostKeyFixture.rsa())))
        assertEquals(unknownHost + trusted, SshHostKeyTrust.exportEntries())
    }

    private companion object {
        const val HOST = "trusted.invalid"

        fun encoded(key: ByteArray): String = Base64.encodeToString(key, Base64.NO_WRAP)
    }
}
