package com.jetsetslow.omniterm.data.ssh

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH

@OptIn(ExperimentalForeignApi::class)
internal actual fun sha256(data: ByteArray): ByteArray {
    val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
    if (data.isEmpty()) {
        digest.usePinned { digestPinned ->
            CC_SHA256(null, 0u, digestPinned.addressOf(0))
        }
    } else {
        val input = data.asUByteArray()
        input.usePinned { inputPinned ->
            digest.usePinned { digestPinned ->
                CC_SHA256(inputPinned.addressOf(0), data.size.convert(), digestPinned.addressOf(0))
            }
        }
    }
    return digest.asByteArray()
}
