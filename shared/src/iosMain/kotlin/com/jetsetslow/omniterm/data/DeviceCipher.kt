package com.jetsetslow.omniterm.data

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.memcpy

/** [SecretCipher] as Swift implements it: Apple's AES-GCM (CryptoKit) can only be called from Swift. */
interface DeviceCipher {
    fun seal(plain: NSData): NSData?
    fun unseal(sealed: NSData): NSData?
}

/** The saved secrets of the iOS app, sealed by [cipher]. */
fun secretText(cipher: DeviceCipher): SecretText = SecretText(
    object : SecretCipher {
        override fun seal(plain: ByteArray) = cipher.seal(plain.toNSData())?.toByteArray()
        override fun unseal(sealed: ByteArray) = cipher.unseal(sealed.toNSData())?.toByteArray()
    },
)

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

@OptIn(ExperimentalForeignApi::class)
internal fun NSData.toByteArray(): ByteArray {
    val copy = ByteArray(length.toInt())
    if (copy.isNotEmpty()) copy.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return copy
}
