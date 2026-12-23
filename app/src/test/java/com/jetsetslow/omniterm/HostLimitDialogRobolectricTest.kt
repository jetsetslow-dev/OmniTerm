package com.jetsetslow.omniterm

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.billing.UnlockState
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.ui.HostLimitReconciliationDialog
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The "Choose host to keep" dialog lists what goes and what stays before anything is deleted. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp")
@OptIn(ExperimentalTestApi::class)
class HostLimitDialogRobolectricTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun theDialogListsTheHostsAndTheirPlaybooksAndSaysWhatStays() = withDialog(fontScale = 1f) { beta ->
        // Beta is picked: Alpha and Gamma, with Gamma's playbook and config, are what goes.
        compose.onNode(hasText("Beta") and isSelectable()).performScrollTo().performClick()
        listed("• Alpha", "• Gamma", "• 1 Ansible playbook", "• 1 Terraform config", context.getString(R.string.host_limit_what_stays))
        // Checks change a host's row all the time: that must not put the choice back to the first host.
        runBlocking { repository.updateAutoRefresh(beta, false) }
        compose.waitForIdle()
        compose.onNode(hasText("Beta") and isSelectable() and isSelected()).assertExists()
        compose.onNodeWithText(context.getString(R.string.keep_selected)).assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(10_000) { runBlocking { hostNames() } == listOf("Beta") }
        assertEquals(emptyList<String>(), runBlocking { repository.getAllAnsiblePlaybooks() }.map { it.name })
    }

    /** Keeping one host forgets a pick of a host it removes, as the ordinary delete does. */
    @Test
    fun keepingOneHostForgetsAPickOfARemovedHost() {
        withHostLimitFixture {
            val (alpha, _, gamma) = addHosts("Alpha", "Beta", "Gamma")
            onMain { model.updateLicenseEntitlement(enabled = true, unlock = UnlockState.CONFIRMED_NONE) }
            until { model.hostLimitReconciliationRequired && model.servers.value.size == 3 }
            onMain { model.selectedServerId = gamma }
            assertEquals(gamma, onMain { model.userPickedServerId })

            keep(choose(alpha))

            until { runBlocking { hostNames() } == listOf("Alpha") }
            assertEquals("keeping one host selects the kept host", alpha, onMain { model.selectedServerId })
            assertNull("a pick of a removed host is forgotten there too", onMain { model.userPickedServerId })
        }
    }

    /** At the largest font on a small phone the list scrolls and the button stays on screen. */
    @Test
    fun theDialogIsUsableAtTheLargestFont() = withDialog(fontScale = 2f) {
        listed("• Beta", "• Gamma")
        compose.onNodeWithText(context.getString(R.string.keep_selected)).assertIsDisplayed().assertIsEnabled()
        compose.onNode(hasText("Gamma") and isSelectable()).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.keep_selected)).assertIsDisplayed()
    }

    private fun listed(vararg lines: String) {
        for (line in lines) compose.waitUntilAtLeastOneExists(hasText(line, substring = true), 10_000)
        compose.onNodeWithTag("host.limit.removal").assertExists()
    }

    private fun withDialog(fontScale: Float, body: HostLimitFixture.(beta: Int) -> Unit) {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        // The dialog has a window of its own, which reads the phone's setting and not the test's locals.
        RuntimeEnvironment.setFontScale(fontScale)
        withHostLimitFixture {
            val (_, beta, gamma) = addHosts("Alpha", "Beta", "Gamma")
            repository.insertAnsiblePlaybook(AnsiblePlaybookEntity(name = "site", controlHostId = gamma, rawYaml = "- hosts: all"))
            repository.insertTerraformConfig(TerraformConfigEntity(name = "net", controlHostId = gamma, mainTf = ""))
            onMain { model.updateLicenseEntitlement(enabled = true, unlock = UnlockState.CONFIRMED_NONE) }
            until { model.hostLimitReconciliationRequired && model.servers.value.size == 3 }
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    MyApplicationTheme { if (model.hostLimitReconciliationRequired) HostLimitReconciliationDialog(model) }
                }
            }
            body(beta)
        }
    }
}
