package com.jetsetslow.omniterm.data

import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** A self-signed certificate made with the JDK's keytool, as a Proxmox node makes its own, which no trust store holds. */
internal class SelfSignedCertificate {
    /** Its SHA-256 as the app shows it. */
    val fingerprint: String

    /** A TLS server side that presents it. */
    val serverContext: SSLContext

    init {
        val dir = Files.createTempDirectory("pve-cert").toFile()
        try {
            val store = File(dir, "pve.p12")
            val keytool = File(System.getProperty("java.home"), "bin/keytool").path
            val made = ProcessBuilder(
                keytool, "-genkeypair", "-alias", "pve", "-keyalg", "RSA", "-keysize", "2048", "-validity", "30",
                "-dname", "CN=pve1.omniterm.invalid", "-storetype", "PKCS12", "-keystore", store.path,
                "-storepass", STORE_PASSWORD, "-keypass", STORE_PASSWORD,
            ).redirectErrorStream(true).start()
            check(made.waitFor() == 0) { made.inputStream.readBytes().decodeToString() }
            val keys = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, STORE_PASSWORD.toCharArray()) } }
            fingerprint = CertificateTrust.fingerprint(keys.getCertificate("pve") as X509Certificate)
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, STORE_PASSWORD.toCharArray()) }
            serverContext = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        } finally {
            dir.deleteRecursively()
        }
    }

    private companion object {
        const val STORE_PASSWORD = "test-only"
    }
}
