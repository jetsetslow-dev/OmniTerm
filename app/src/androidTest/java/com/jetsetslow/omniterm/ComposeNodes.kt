package com.jetsetslow.omniterm

import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso

/** A rule's on/off switch in the Alerts rule list, to find that list by. */
internal fun alertRuleSwitch() = SemanticsMatcher("an alert rule's switch") {
    it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("alertRule.enabled.") == true
}

/**
 * Whether a node matching [matcher] is on screen, for use inside `waitUntil`. While a link or a
 * share is handed over, the forwarding screen is in front and the main screen is paused, so there
 * is briefly no Compose screen to look in. That means "not yet", not a failure. A check that
 * something is absent must not use this: there, no screen is not proof.
 */
internal fun AndroidComposeTestRule<*, *>.showsNode(matcher: SemanticsMatcher): Boolean =
    try {
        onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    } catch (e: IllegalStateException) {
        if (e.message?.startsWith("No compose hierarchies found") == true) false else throw e
    }

/** Opens the terminal's options: a button in its header, or in the header's ⋮ where the button did not fit. */
internal fun AndroidComposeTestRule<*, *>.openTerminalOptions() {
    val options = hasContentDescription("Open terminal options")
    val more = hasContentDescription("Session actions")
    waitUntil(10_000) { showsNode(options) || showsNode(more) }
    waitForIdle()
    if (!showsNode(options)) {
        onNode(more).performClick()
        waitUntil(10_000) { showsNode(options) }
        waitForIdle()
    }
    onNode(options).performClick()
    waitForIdle()
}

/**
 * Waits until the window that shows [matcher] has the focus, before `Espresso.pressBack()`. When a
 * dialog closes, the one below gets the focus a moment later. Espresso looks once: in that moment it
 * picks the activity behind both dialogs, then waits 10 seconds for a focus that never comes.
 */
internal fun AndroidComposeTestRule<*, *>.awaitWindowFocus(matcher: SemanticsMatcher) =
    waitUntil(10_000) {
        onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().any { (it.root as? ViewRootForTest)?.view?.hasWindowFocus() == true }
    }

/**
 * Picks [option] in the menu the choice tagged [row] opens (a `ChoiceRow`), as a person does: scroll
 * to the choice, open it, scroll to the option, tap it. Fails unless the choice then shows [option].
 */
internal fun AndroidComposeTestRule<*, *>.pickChoice(row: String, option: String) {
    // In the open menu only: the same words can stand on a card behind it.
    val entry = hasText(option) and hasClickAction() and hasAnyAncestor(isPopup())
    onNodeWithTag(row).performScrollTo().performClick()
    waitUntil(10_000) { onAllNodes(entry).fetchSemanticsNodes().isNotEmpty() }
    onNode(entry).performScrollTo().performClick()
    waitUntil(10_000) {
        onAllNodes(entry).fetchSemanticsNodes().isEmpty() &&
            onAllNodes(hasTestTag(row) and hasText(option)).fetchSemanticsNodes().isNotEmpty()
    }
}

/** Picks what an alert rule watches, in the open rule editor. */
internal fun AndroidComposeTestRule<*, *>.pickAlertMetric(metric: String) = pickChoice("alertRule.metric", metric)

/**
 * Closes the keyboard over the window that shows [matcher] and waits until it is gone: Back would
 * close the keyboard and not the screen under it. Call it once that window has the focus. A field
 * with the cursor in it opens the keyboard a moment later, so with such a field a keyboard that is
 * not there yet is waited for: closed too early, it opens after this returned and takes the Back.
 */
internal fun AndroidComposeTestRule<*, *>.closeKeyboard(matcher: SemanticsMatcher) {
    var closed = false
    waitUntil(10_000) {
        fun views(of: SemanticsMatcher) =
            onAllNodes(of, useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { (it.root as? ViewRootForTest)?.view }
        val views = views(matcher)
        val coming = !closed && views(isFocused() and hasSetTextAction()).any { it in views }
        val open = runOnUiThread {
            views.any { ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        }
        if (open) {
            Espresso.closeSoftKeyboard()
            closed = true
        }
        views.isNotEmpty() && !open && !coming
    }
}
