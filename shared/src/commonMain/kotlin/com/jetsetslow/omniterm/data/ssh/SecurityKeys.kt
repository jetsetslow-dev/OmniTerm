package com.jetsetslow.omniterm.data.ssh

/** The two kinds of SSH key a FIDO security key holds; [coseAlgorithm] is what CTAP calls them. */
enum class SkKeyType(val sshName: String, val coseAlgorithm: Int, val label: String) {
    Ed25519("sk-ssh-ed25519@openssh.com", -8, "ED25519-SK"),
    EcdsaP256("sk-ecdsa-sha2-nistp256@openssh.com", -7, "ECDSA-SK"),
    ;

    companion object {
        fun of(sshName: String): SkKeyType? = entries.firstOrNull { it.sshName == sshName }
    }
}

/**
 * An SSH key that lives on a FIDO security key, as OpenSSH's `ssh-keygen -t ed25519-sk` makes it
 * (PROTOCOL.u2f). The private key never leaves the security key: OmniTerm keeps [keyHandle], which
 * the security key needs to find it, and has the key sign each sign-in.
 */
class SkKey(
    val type: SkKeyType,
    /** 32 bytes for Ed25519; an uncompressed P-256 point (65 bytes) for ECDSA. */
    val publicKey: ByteArray,
    /** The FIDO relying party the key was made for: "ssh:" unless the user chose another. */
    val application: String,
    val flags: Int,
    val keyHandle: ByteArray,
) {
    val requiresTouch: Boolean get() = flags and USER_PRESENCE_REQUIRED != 0
    val requiresPin: Boolean get() = flags and USER_VERIFICATION_REQUIRED != 0

    companion object {
        const val USER_PRESENCE_REQUIRED = 0x01
        const val USER_VERIFICATION_REQUIRED = 0x04
        const val DEFAULT_APPLICATION = "ssh:"
    }
}

/** What a security key signs to sign in: [key]'s handle and the hash of the SSH sign-in data. */
class SecurityKeySignRequest(
    /** Where the key signs in to, as `user@host`; for a [forwarded] request, the host that asks. */
    val destination: String,
    val key: SkKey,
    /** SHA-256 of the data SSH signs; CTAP's clientDataHash, as OpenSSH sends it. */
    val clientDataHash: ByteArray,
    /** A program on [destination] asks through agent forwarding, to sign in somewhere else. */
    val forwarded: Boolean = false,
    /** The user a [forwarded] request signs in as there, when the data it signs says so. */
    val forwardedUser: String? = null,
)

/** A security key's answer: CTAP authenticator data and the signature over it and the client data hash. */
class SecurityKeyAssertion(val authenticatorData: ByteArray, val signature: ByteArray)
