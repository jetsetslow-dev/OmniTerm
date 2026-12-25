package com.jetsetslow.omniterm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.data.ssh.HostKeyApprovalRequest
import com.jetsetslow.omniterm.ui.HostKeyApprovalDialog
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A question can leave by itself (its limit, its connection cancelled) just as the user is about to
 * trust it, and the next one takes the same place. A tap meant for the first must not trust the second.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HostKeyApprovalDialogRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private var shown by mutableStateOf<HostKeyApprovalRequest?>(question("first.invalid"))
    private val answers = mutableListOf<Pair<Boolean, String>>()
    private val trust get() = compose.onNodeWithText("Trust & Connect")

    private fun question(host: String) = HostKeyApprovalRequest(host, "ssh-ed25519", "SHA256:$host", CompletableDeferred())

    @Before fun showTheFirstQuestion() {
        compose.mainClock.autoAdvance = false
        compose.setContent { HostKeyApprovalDialog(shown) { approved, request -> answers += approved to request.host } }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun show(request: HostKeyApprovalRequest?, forMillis: Long = 100) {
        compose.runOnIdle { shown = request }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(forMillis)
        compose.waitForIdle()
    }

    @Test fun theFirstQuestionCanBeAnsweredAtOnce() {
        trust.assertIsEnabled().performClick()
        assertEquals(listOf(true to "first.invalid"), answers)
    }

    @Test fun aQuestionThatTakesAnothersPlaceIsNotTrustedByATapMeantForTheOther() {
        show(question("second.invalid"))
        trust.assertIsNotEnabled().performClick()
        assertEquals(emptyList<Any>(), answers)
        compose.mainClock.advanceTimeBy(1_000)
        trust.assertIsEnabled().performClick()
        assertEquals(listOf(true to "second.invalid"), answers)
    }

    @Test fun eachReplacementWaitsAgain() {
        show(question("second.invalid"), forMillis = 700)
        show(question("third.invalid"), forMillis = 700)
        trust.assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(400)
        trust.assertIsEnabled()
    }

    @Test fun rejectingNeverWaits() {
        show(question("second.invalid"))
        compose.onNodeWithText("Reject").assertIsEnabled().performClick()
        assertEquals(listOf(false to "second.invalid"), answers)
    }

    @Test fun aQuestionRightAfterAnotherLeftWaitsAndALaterOneDoesNot() {
        show(null, forMillis = 200)
        show(question("second.invalid"))
        trust.assertIsNotEnabled()

        show(null, forMillis = 1_100)
        show(question("third.invalid"))
        trust.assertIsEnabled()
    }
}
