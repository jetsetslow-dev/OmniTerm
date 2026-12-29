package com.jetsetslow.omniterm.data.ssh

import java.math.BigInteger
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1Sequence

val SkKey.publicBlob: ByteArray
    get() = SshWriter().string(type.sshName).apply {
        if (type == SkKeyType.EcdsaP256) string("nistp256")
    }.bytes(publicKey).string(application).toByteArray()

/** This key as an `id_ed25519_sk` file: no secret in it, but useless without the security key. */
fun SkKey.keyFile(comment: String): String = OpenSshKeyFile.write(
    OpenSshKeyFile.Contents(publicBlob, type.sshName, privateFields(), comment),
)

private fun SkKey.privateFields(): ByteArray = SshWriter().apply {
    if (type == SkKeyType.EcdsaP256) string("nistp256")
}.bytes(publicKey).string(application).byte(flags).bytes(keyHandle).bytes(ByteArray(0)).toByteArray()

/** The security key in an OpenSSH key file's private fields ([OpenSshKeyFile.Contents]). */
internal fun SkKey.Companion.fromFile(contents: OpenSshKeyFile.Contents): SkKey {
    val type = SkKeyType.of(contents.keyType) ?: throw IllegalArgumentException("This is not a security key file.")
    val reader = SshReader(contents.keyFields)
    if (type == SkKeyType.EcdsaP256 && reader.string() != "nistp256") {
        throw IllegalArgumentException("This security key file names a curve OmniTerm does not know.")
    }
    return SkKey(type, reader.bytes(), reader.string(), reader.byte(), reader.bytes())
}

internal object SecurityKeySignatures {
    /** Bits of the authenticator data's flags byte (WebAuthn): the user touched the key, and the key checked who they are. */
    private const val USER_PRESENT = 0x01
    private const val USER_VERIFIED = 0x04

    /**
     * Why sshd would refuse [authenticatorData] for [key], or null: a key that requires a touch or
     * the PIN only accepts a signature whose flags say it had one.
     */
    fun missingConsent(key: SkKey, authenticatorData: ByteArray): String? {
        if (authenticatorData.size < 37) return "The security key's answer is too short."
        val flags = authenticatorData[32].toInt() and 0xff
        return when {
            key.requiresTouch && flags and USER_PRESENT == 0 ->
                "The security key signed without a touch, which this SSH key requires, so the server would refuse it. Try again."
            key.requiresPin && flags and USER_VERIFIED == 0 ->
                "The security key signed without checking your PIN, which this SSH key requires, so the server would refuse it. " +
                    "Try again, and if it happens again, set a PIN on the key with its maker's app."
            else -> null
        }
    }

    /**
     * [assertion] as the SSH signature blob for [type] (PROTOCOL.u2f): the algorithm, the raw
     * signature, then the flags and counter the security key signed over.
     */
    fun encode(type: SkKeyType, assertion: SecurityKeyAssertion): ByteArray {
        val data = assertion.authenticatorData
        if (data.size < 37) throw IllegalArgumentException("The security key's answer is too short.")
        val flags = data[32].toInt() and 0xff
        val counter = SshReader(data, 33).uint32()
        val signature = when (type) {
            SkKeyType.Ed25519 -> assertion.signature
            SkKeyType.EcdsaP256 -> {
                // CTAP returns DER; SSH wants the two integers as mpints.
                val sequence = ASN1Sequence.getInstance(assertion.signature)
                val r: BigInteger = ASN1Integer.getInstance(sequence.getObjectAt(0)).value
                val s: BigInteger = ASN1Integer.getInstance(sequence.getObjectAt(1)).value
                SshWriter().mpint(r.toByteArray()).mpint(s.toByteArray()).toByteArray()
            }
        }
        return SshWriter().string(type.sshName).bytes(signature).byte(flags).uint32(counter).toByteArray()
    }
}
