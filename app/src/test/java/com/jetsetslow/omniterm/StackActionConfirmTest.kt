package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.STACK_ACTION_WITH_ITS_OWN_DIALOG
import com.jetsetslow.omniterm.ui.STACK_MUTATING_ACTIONS
import com.jetsetslow.omniterm.ui.STACK_READ_ONLY_ACTIONS
import com.jetsetslow.omniterm.ui.stackActionConfirm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Infra screen's stack buttons either change the host or they don't, and the ones that do must
 * say so first.
 *
 * Written because the rule had already drifted: `up` (UP -D) and `pull` sat in the mutating row
 * with every sibling confirming around them, and went straight to the daemon unwarned — while the
 * *same* UP -D offered on a downed stack did confirm. That drift was invisible because the decision
 * was a `when` inside a composable, where nothing could check it. Driving these off the same lists
 * the screen renders means a new button cannot be added without either giving it a warning or
 * deliberately exempting it here.
 */
class StackActionConfirmTest {
    private val stack = "fixture-stack"
    private val dir = "/srv/fixture-stack"

    @Test
    fun everyActionThatChangesTheHostWarnsFirst() {
        for ((action, labelRes) in STACK_MUTATING_ACTIONS) {
            if (action == STACK_ACTION_WITH_ITS_OWN_DIALOG) continue
            val warning = stackActionConfirm(action, stack, dir)
            assertNotNull("\"$action\" changes the host and must warn before it runs", warning)
            assertNotEquals("\"$action\" needs a title resource", 0, warning!!.titleRes)
            assertNotEquals("\"$action\" needs a message resource (title and stack are formatted in)", 0, warning.messageRes)
            assertNotEquals("\"$action\" needs a button label resource", 0, warning.confirmRes)
            assertNotEquals("\"$action\" needs a button label", 0, labelRes)
        }
    }

    @Test
    fun readOnlyActionsStayOneTap() {
        for ((action, labelRes) in STACK_READ_ONLY_ACTIONS) {
            assertNull("\"$action\" only reads; a confirmation would be noise", stackActionConfirm(action, stack, dir))
            assertNotEquals(0, labelRes)
        }
    }

    /**
     * DOWN is exempt because its dialog also carries the remove-orphans choice, so it cannot be
     * expressed as plain copy. Pinning it as the *only* exemption is the point: without this, a new
     * destructive action could be added with no warning and no test would notice.
     */
    @Test
    fun downIsTheOnlyActionAllowedToSkipTheSharedWarning() {
        val exempt = STACK_MUTATING_ACTIONS.filter { stackActionConfirm(it.first, stack, dir) == null }
        assertEquals(listOf(STACK_ACTION_WITH_ITS_OWN_DIALOG), exempt.map { it.first })
    }

    @Test
    fun theTwoRowsDoNotOverlap() {
        val readOnly = STACK_READ_ONLY_ACTIONS.map { it.first }.toSet()
        val mutating = STACK_MUTATING_ACTIONS.map { it.first }.toSet()
        assertEquals("an action cannot be both read-only and mutating", emptySet<String>(), readOnly intersect mutating)
    }

    /** UP -D is offered in two places; the warning must not depend on which one the user found. */
    @Test
    fun upWarnsAboutRecreatingContainersJustLikeTheDownedStackButton() {
        val warning = stackActionConfirm("up", stack, dir)
        assertNotNull(warning)
        assertEquals("the up warning's message names the directory it runs from, not the stack", R.string.stack_warn_up_message, warning!!.messageRes)
        assertTrue("the up warning is the one whose message takes the working directory", warning.messageUsesWorkingDir)
        assertEquals(R.string.stack_warn_up_title, warning.titleRes)
    }
}
