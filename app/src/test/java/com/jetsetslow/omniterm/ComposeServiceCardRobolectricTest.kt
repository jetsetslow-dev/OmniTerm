package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.jetsetslow.omniterm.ui.ConfirmHost
import com.jetsetslow.omniterm.ui.ComposeServiceDraft
import com.jetsetslow.omniterm.ui.ComposeStackDraft
import com.jetsetslow.omniterm.ui.VisualEditor
import com.jetsetslow.omniterm.ui.rememberConfirm
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Compose service card after the button audit (BT-39, BT-40): its five list editors are
 * accordions that start closed and show their entry count, an invalid row marks its closed
 * section, and deleting the service sits in the overflow menu and waits for the confirmation.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ComposeServiceCardRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    private lateinit var latest: ComposeStackDraft

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private fun show(draft: ComposeStackDraft) {
        composeTestRule.setContent {
            MyApplicationTheme {
                val confirm = rememberConfirm()
                ConfirmHost(confirm)
                var current by remember { mutableStateOf(draft) }
                latest = current
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    VisualEditor(current, confirm) { current = it }
                }
            }
        }
    }

    private fun showService(
        ports: MutableList<String> = mutableListOf(),
        environment: MutableList<String> = mutableListOf(),
    ) = show(
        ComposeStackDraft(
            services = mutableListOf(
                ComposeServiceDraft(
                    serviceName = "web",
                    image = "nginx",
                    isExpanded = true,
                    ports = ports,
                    environment = environment,
                ),
            ),
        ),
    )

    @Test
    fun listSectionsStartClosedAndTheHeaderShowsTheEntryCount() {
        showService(ports = mutableListOf("8080:80", "9090:90"))

        composeTestRule.onNodeWithContentDescription("Add Ports (host:container)").assertDoesNotExist()
        composeTestRule.onNodeWithTag("compose-list-Ports (host:container)-item-0").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("Remove").assertDoesNotExist()
        composeTestRule.onNodeWithTag("compose-list-Ports (host:container)-header")
            .performScrollTo()
            .assertTextContains("2")
    }

    @Test
    fun openingOneSectionShowsOnlyThatSectionsRowsAndAdd() {
        showService(ports = mutableListOf("8080:80"))

        composeTestRule.onNodeWithTag("compose-list-Ports (host:container)-header").performScrollTo().performClick()

        composeTestRule.onNodeWithContentDescription("Add Ports (host:container)").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("compose-list-Ports (host:container)-item-0").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Remove").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Add Environment (KEY=VALUE)").assertDoesNotExist()
    }

    @Test
    fun aClosedSectionWithAnInvalidRowIsMarkedUntilTheRowIsFixed() {
        showService(ports = mutableListOf("not-a-port"))

        composeTestRule.onNodeWithContentDescription("This section has errors").assertExists()

        composeTestRule.onNodeWithTag("compose-list-Ports (host:container)-header").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("compose-list-Ports (host:container)-item-0").performTextClearance()
        composeTestRule.onNodeWithTag("compose-list-Ports (host:container)-item-0").performTextInput("8080:80")

        composeTestRule.onNodeWithContentDescription("This section has errors").assertDoesNotExist()
    }

    @Test
    fun aRowJustAddedIsNoErrorUntilTheSectionIsClosedWithItBlank() {
        showService(ports = mutableListOf("8080:80"))
        val header = composeTestRule.onNodeWithTag("compose-list-Ports (host:container)-header")

        header.performScrollTo().performClick()
        composeTestRule.onNodeWithContentDescription("Add Ports (host:container)").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("compose-list-Ports (host:container)-item-1").assertExists()
        composeTestRule.onNodeWithContentDescription("This section has errors").assertDoesNotExist()

        header.performScrollTo().performClick()
        composeTestRule.onNodeWithContentDescription("This section has errors").assertExists()
    }

    @Test
    fun deletingAServiceIsInTheOverflowAndAsksFirst() {
        val svc = ComposeServiceDraft(serviceName = "web", image = "nginx", isExpanded = true)
        show(ComposeStackDraft(services = mutableListOf(svc)))

        composeTestRule.onNodeWithTag("compose-service-${svc.id}-more").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("compose-service-${svc.id}-delete").performClick()
        composeTestRule.onNodeWithTag("confirm.ok").assertExists()
        composeTestRule.runOnIdle { assertEquals(1, latest.services.size) }

        composeTestRule.onNodeWithTag("confirm.cancel").performClick()
        composeTestRule.runOnIdle { assertEquals(1, latest.services.size) }

        composeTestRule.onNodeWithTag("compose-service-${svc.id}-more").performClick()
        composeTestRule.onNodeWithTag("compose-service-${svc.id}-delete").performClick()
        composeTestRule.onNodeWithTag("confirm.ok").performClick()
        composeTestRule.runOnIdle { assertEquals(0, latest.services.size) }
    }
}
