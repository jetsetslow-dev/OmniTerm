package com.jetsetslow.omniterm.data.ssh

import com.jcraft.jsch.JSch
import org.junit.Assert.assertEquals
import org.junit.Test

/** The key-exchange list a built session negotiates with is the one this app sets, by the key JSch reads. */
class JschKexConfigTest {

    @Test
    fun aBuiltSessionUsesTheExplicitKexListNotTheLibraryDefault() {
        val original = JSch.getConfig("kex")
        try {
            // A different library default, as a future JSch or a system property could set:
            // the session must still offer this app's list, today's list unchanged.
            JSch.setConfig("kex", "junk-kex-for-test")
            val session = buildJschSession(
                SshCredentials(host = "fixture.invalid", port = 22, username = "fixture"),
                hostKeys = JSch().hostKeyRepository,
            )
            assertEquals(
                "mlkem768x25519-sha256,curve25519-sha256,curve25519-sha256@libssh.org," +
                    "ecdh-sha2-nistp256,ecdh-sha2-nistp384,ecdh-sha2-nistp521," +
                    "diffie-hellman-group-exchange-sha256,diffie-hellman-group16-sha512," +
                    "diffie-hellman-group18-sha512,diffie-hellman-group14-sha256",
                session.getConfig("kex"),
            )
        } finally {
            if (original != null) JSch.setConfig("kex", original)
        }
    }
}
