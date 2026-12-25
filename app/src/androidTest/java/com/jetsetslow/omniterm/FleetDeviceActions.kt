package com.jetsetslow.omniterm

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastResultItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse

/**
 * Answers yes to the question every Fleet run with sudo asks, before which nothing has started, and
 * waits for the run to end: [serverId]'s result.
 */
internal suspend fun AndroidComposeTestRule<*, *>.answerSudoBroadcast(vm: AppViewModel, serverId: Int): BroadcastResultItem {
    waitUntil(15_000) { showsNode(hasTestTag("sudo.confirm.continue")) }
    assertFalse("nothing runs before the answer", vm.isBroadcastExecuting)
    onNodeWithTag("sudo.confirm.continue").performClick()
    withTimeout(60_000) { while (!vm.isBroadcastExecuting) delay(20) }
    withTimeout(120_000) { while (vm.isBroadcastExecuting) delay(50) }
    return vm.broadcastResults.single { it.serverId == serverId }
}
