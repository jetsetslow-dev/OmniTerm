package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.serial.UsbPermissionRequests
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The replacement/expiry rules behind UsbPermissionReceiver, exercised on the pure registry the
 * receiver delegates to (the receiver itself needs Android's PendingIntent/Handler machinery).
 * Replacement answers the earlier wait with failure instead of dropping it; an answer, expiry
 * or cancel removes the wait so nothing can fire twice.
 */
class UsbPermissionRequestsTest {

    @Test
    fun askingAgainReturnsTheEarlierWaitInsteadOfDroppingIt() {
        val requests = UsbPermissionRequests()
        val answers = mutableListOf<Pair<String, Boolean>>()
        val first: (Boolean) -> Unit = { answers += "first" to it }
        val second: (Boolean) -> Unit = { answers += "second" to it }

        assertNull(requests.put("dev", first))
        val replaced = requests.put("dev", second)
        assertSame(first, replaced)
        replaced?.invoke(false)

        assertEquals(listOf("first" to false), answers)
        assertFalse(requests.isPending("dev", first))
        assertTrue(requests.isPending("dev", second))

        // The replacement is the one an answer now reaches, exactly once.
        assertSame(second, requests.remove("dev"))
        assertNull(requests.remove("dev"))
    }

    @Test
    fun anAnswerOrExpiryAfterRemovalFiresNothing() {
        val requests = UsbPermissionRequests()
        val callback: (Boolean) -> Unit = {}
        requests.put("dev", callback)

        // Expiry path: remove, then a late grant finds nothing pending.
        assertSame(callback, requests.remove("dev"))
        assertFalse(requests.isPending("dev", callback))
        assertNull(requests.remove("dev"))
    }

    @Test
    fun waitsArePerDevice() {
        val requests = UsbPermissionRequests()
        val a: (Boolean) -> Unit = {}
        val b: (Boolean) -> Unit = {}
        requests.put("dev-a", a)
        // Replacing dev-b must not disturb dev-a's wait.
        assertNull(requests.put("dev-b", b))
        assertTrue(requests.isPending("dev-a", a))
        assertSame(a, requests.remove("dev-a"))
        assertTrue(requests.isPending("dev-b", b))
    }
}
