package com.jetsetslow.omniterm.billing

import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesResponseListener
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryPurchasesParams
import com.jetsetslow.omniterm.HostLimitFixture
import com.jetsetslow.omniterm.TestAndroidKeyStore
import com.jetsetslow.omniterm.withHostLimitFixture
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val UNLOCK = "omniterm_premium_unlock"
private const val NO_ADS = "omniterm_ad_removal"

/**
 * What the Play Store build makes of each answer Google Play can give, with a fake in its place, and
 * whether three saved hosts lead to "Choose host to keep". Only a clear "no purchase" may.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayStoreUnlockStateRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private fun result(code: Int): BillingResult = BillingResult.newBuilder().setResponseCode(code).setDebugMessage("fixture").build()

    private fun purchase(product: String, state: Int = Purchase.PurchaseState.PURCHASED): Purchase = mockk {
        every { products } returns listOf(product)
        every { purchaseState } returns state
        every { isAcknowledged } returns true
    }

    /** Google Play as the app sees it: nothing is answered until the test answers. */
    private inner class FakePlay(private val app: HostLimitFixture, online: Boolean) {
        private val network = MutableStateFlow(online)
        private var ready = false
        private var setup: BillingClientStateListener? = null
        private lateinit var updates: PurchasesUpdatedListener
        val asked = mutableListOf<PurchasesResponseListener>()
        private val client = mockk<BillingClient>(relaxed = true) {
            every { isReady } answers { ready }
            every { startConnection(any()) } answers { setup = firstArg() }
            every { queryPurchasesAsync(any<QueryPurchasesParams>(), any()) } answers { asked += secondArg<PurchasesResponseListener>() }
        }
        val controller = FlavorLicenseController(network) { listener -> updates = listener; client }

        /** One event, and everything the controller does about it before the next. */
        suspend fun step(event: () -> Unit) {
            app.onMain(event)
            // The controller hands each answer on to the main thread, at most a few times over.
            repeat(8) { app.onMain { } }
        }

        suspend fun online(on: Boolean) = step { network.value = on }

        suspend fun connect(code: Int = BillingResponseCode.OK) = step {
            ready = code == BillingResponseCode.OK
            checkNotNull(setup).onBillingSetupFinished(result(code))
        }

        suspend fun disconnect() = step {
            ready = false
            checkNotNull(setup).onBillingServiceDisconnected()
        }

        suspend fun answer(vararg owned: Purchase, code: Int = BillingResponseCode.OK, query: PurchasesResponseListener = asked.last()) =
            step { query.onQueryPurchasesResponse(result(code), owned.toList()) }

        suspend fun purchaseEvent(vararg bought: Purchase, code: Int = BillingResponseCode.OK) =
            step { updates.onPurchasesUpdated(result(code), bought.toMutableList()) }

        suspend fun close() = step { controller.close() }
    }

    private fun event(why: String, steps: suspend FakePlay.() -> Unit) = why to steps

    private suspend fun HostLimitFixture.play(online: Boolean = true, steps: suspend FakePlay.() -> Unit): FakePlay {
        val play = onMain { FakePlay(this, online) }
        play.step { play.controller.start() }
        play.steps()
        return play
    }

    /** Hands the controller's state to the view model, as the app's first screen does. */
    private suspend fun HostLimitFixture.assertAsks(why: String, expected: UnlockState, play: FakePlay) {
        val state = onMain { play.controller.state.value.also { model.updateLicenseEntitlement(it.enabled, it.unlock) } }
        assertEquals("$why: asks which host to keep", expected == UnlockState.CONFIRMED_NONE, promptShows())
        assertEquals(why, expected, state.unlock)
        assertEquals("$why: nothing is deleted by itself", listOf("Alpha", "Beta", "Gamma"), hostNames())
    }

    @Test
    fun coldStartWithThreeHostsAsksOnlyAfterAClearNo() = withHostLimitFixture {
        addHosts("Alpha", "Beta", "Gamma")
        val cases = listOf(
            Triple("still connecting", UnlockState.UNKNOWN, play { }),
            Triple("billing unavailable", UnlockState.UNKNOWN, play { connect(BillingResponseCode.BILLING_UNAVAILABLE) }),
            Triple("asked, no answer yet", UnlockState.UNKNOWN, play { connect() }),
            Triple("disconnected", UnlockState.UNKNOWN, play { connect(); disconnect() }),
            Triple("query error", UnlockState.UNKNOWN, play { connect(); answer(code = BillingResponseCode.ERROR) }),
            Triple("network error", UnlockState.UNKNOWN, play { connect(); answer(code = BillingResponseCode.NETWORK_ERROR) }),
            Triple("offline, empty answer", UnlockState.UNKNOWN, play(online = false) { connect(); answer() }),
            Triple("pending purchase", UnlockState.UNKNOWN, play { connect(); answer(purchase(UNLOCK, Purchase.PurchaseState.PENDING)) }),
            Triple("unspecified purchase", UnlockState.UNKNOWN, play { connect(); answer(purchase(UNLOCK, Purchase.PurchaseState.UNSPECIFIED_STATE)) }),
            Triple("purchased", UnlockState.PURCHASED, play { connect(); answer(purchase(UNLOCK)) }),
            Triple("purchased, offline", UnlockState.PURCHASED, play(online = false) { connect(); answer(purchase(UNLOCK)) }),
            Triple("no purchase", UnlockState.CONFIRMED_NONE, play { connect(); answer() }),
            Triple("only ads removed", UnlockState.CONFIRMED_NONE, play { connect(); answer(purchase(NO_ADS)) }),
        )
        // Red runs on the old code must show every wrong state, not only the first.
        val wrong = cases.mapNotNull { (why, expected, play) ->
            runCatching { assertAsks(why, expected, play) }.exceptionOrNull()?.message
        }
        assertEquals(emptyList<String>(), wrong)
        cases.forEach { it.third.close() }
    }

    @Test
    fun aConfirmedPurchaseSurvivesEveryError() = withHostLimitFixture {
        addHosts("Alpha", "Beta", "Gamma")
        val play = play { connect(); answer(purchase(UNLOCK)) }
        val troubles = listOf(
            event("asking again") { step { controller.onResume() } },
            event("query error") { answer(code = BillingResponseCode.SERVICE_UNAVAILABLE) },
            event("purchase flow error") { purchaseEvent(code = BillingResponseCode.ERROR) },
            event("restore") { step { controller.refresh() } },
            event("offline, empty answer") { online(false); answer() },
            event("disconnected") { disconnect() },
        )
        for ((why, trouble) in troubles) {
            play.trouble()
            assertAsks(why, UnlockState.PURCHASED, play)
        }
        // Google Play's own answer, online, that it is gone (a refund) is the one thing that ends it.
        play.online(true)
        play.connect()
        play.answer()
        assertAsks("refunded", UnlockState.CONFIRMED_NONE, play)
        play.close()
    }

    @Test
    fun aClearNoStopsCountingAsSoonAsGooglePlayIsInDoubt() = withHostLimitFixture {
        addHosts("Alpha", "Beta", "Gamma")
        val doubts = listOf(
            event("asking again") { step { controller.onResume() } },
            event("restore") { step { controller.refresh() } },
            event("offline") { online(false) },
            event("disconnected") { disconnect() },
            event("purchase flow error") { purchaseEvent(code = BillingResponseCode.ITEM_ALREADY_OWNED) },
            event("purchase pending") { purchaseEvent(purchase(UNLOCK, Purchase.PurchaseState.PENDING)) },
        )
        for ((why, doubt) in doubts) {
            val play = play { connect(); answer() }
            assertAsks("before $why", UnlockState.CONFIRMED_NONE, play)
            play.doubt()
            assertAsks(why, UnlockState.UNKNOWN, play)
            play.close()
        }
    }

    @Test
    fun aPurchaseOutranksAnAnswerAskedForBeforeIt() = withHostLimitFixture {
        addHosts("Alpha", "Beta", "Gamma")
        val play = play { connect() }
        val before = play.asked.last()
        play.purchaseEvent(purchase(UNLOCK))
        play.answer(query = before)
        assertAsks("older empty answer", UnlockState.PURCHASED, play)
        play.close()
    }

    /** Started offline, a paying user gets the unlock when the network comes, without reopening the app. */
    @Test
    fun comingOnlineAsksGooglePlayAgain() = withHostLimitFixture {
        addHosts("Alpha", "Beta", "Gamma")
        val play = play(online = false) { connect(); answer() }
        assertAsks("offline", UnlockState.UNKNOWN, play)
        val asked = play.asked.size
        play.online(true)
        assertEquals("asked again", asked + 1, play.asked.size)
        play.answer(purchase(UNLOCK))
        assertAsks("online", UnlockState.PURCHASED, play)
        assertTrue(onMain { play.controller.state.value.adsRemoved })
        play.close()
    }
}
