package com.jetsetslow.omniterm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Unattended entry points and backup code must never acquire interactive terminal capabilities. */
class TerminalTypingBoundaryTest {
    private val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }

    @Test fun onlyTerminalUiMaySelectReceiversOrTypeInteractiveInput() {
        val permitted = setOf("AppViewModel.kt", "ShellScreen.kt", "TerminalTypingUi.kt")
        val calls = Regex("""\b(selectTerminalTyping|stopTerminalTyping|typeText|pasteText|sendKey|applyLineEdit)\s*\(""")
        val offenders = root.walkTopDown().filter { it.extension == "kt" && it.name !in permitted }
            .filter { calls.containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertTrue("Unattended code must use isolated command channels: $offenders", offenders.isEmpty())
    }

    @Test fun appCredentialAnswersNeverUseInteractiveInput() {
        val model = root.walkTopDown().first { it.name == "AppViewModel.kt" }.readText()
        for ((start, end) in listOf(
            "    fun answerInteractiveAuth(" to "    private val hostKeyApprovalQueue",
            "    private fun withSudoAuth(" to "    /** Reboot the selected host",
        )) {
            assertTrue("$start and what follows it are found", start in model && end in model.substringAfter(start))
            val body = model.substringAfter(start).substringBefore(end)
            assertFalse("Credential answers must stay per session",
                Regex("""\b(sendBytes|sendBytesTo|typeText|pasteText|sendKey)\s*\(""").containsMatchIn(body))
        }
    }

    @Test fun controlModePaneReadAndEnqueueShareOnePendingInputLock() {
        val model = root.walkTopDown().first { it.name == "AppViewModel.kt" }.readText()
        val body = model.substringAfter("private fun sendBytesTo(").substringBefore("\n    /** Printable text typed")
        val lockStart = body.indexOf("synchronized(s.pendingControlInput)")
        assertTrue("sendBytesTo must gate control input on the pending-input lock", lockStart >= 0)
        // The encode+enqueue for a ready pane happens inside that same locked block, so a pane
        // switch flipping controlReady under the same lock cannot interleave between the pane
        // read and the send-keys batch reaching the wire queue.
        val braceStart = body.indexOf('{', lockStart)
        var depth = 0
        var lockEnd = -1
        for (i in braceStart until body.length) {
            when (body[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) { lockEnd = i; break }
            }
        }
        assertTrue("pending-input lock block must close", lockEnd > braceStart)
        val locked = body.substring(braceStart, lockEnd)
        assertTrue(
            "ready-pane enqueue must stay inside the lock",
            locked.contains("enqueueControlCommandBatch(s, batch)"),
        )
    }

    @Test fun fullBufferCopyCapturesOffMainButVisibleScreenStaysSynchronous() {
        val model = root.walkTopDown().first { it.name == "AppViewModel.kt" }.readText()
        val suspendEntry = model.substringAfter("suspend fun terminalBufferTextFullAsync")
            .substringBefore("\n    fun terminalBufferCaptureFor(")
        assertTrue(
            "full-buffer capture must run on Dispatchers.Default",
            suspendEntry.contains("withContext(Dispatchers.Default)") &&
                suspendEntry.contains("full = true"),
        )
        val shell = root.walkTopDown().first { it.name == "ShellScreen.kt" }.readText()
        assertFalse(
            "ShellScreen must not capture the full buffer synchronously on Main",
            Regex("""terminalBufferTextFor\(currentSession,\s*full\s*=\s*true\)""").containsMatchIn(shell),
        )
        assertTrue("ShellScreen must use the off-Main full-buffer entry", shell.contains("terminalBufferTextFullAsync"))
    }

    @Test fun runtimeReceiverStateCannotEnterStorageOrUnattendedCode() {
        val permitted = setOf("AppViewModel.kt", "ShellScreen.kt", "TerminalSessionManager.kt", "TerminalTyping.kt", "TerminalTypingUi.kt")
        val offenders = root.walkTopDown().filter { it.extension == "kt" && it.name !in permitted }
            .filter { it.readText().contains("terminalTyping") || it.readText().contains("TerminalTyping(") }
            .map { it.name }.toList()
        assertTrue("Receiver state belongs only to the runtime terminal UI: $offenders", offenders.isEmpty())
        val model = root.walkTopDown().first { it.name == "AppViewModel.kt" }.readText()
        // Settings and backup writers use these APIs. Do not serialize typing state inline there.
        assertFalse(Regex("""(?i)(insertSetting|put|addProperty)\([^\n]*(terminalTyping|typing_receivers|typing_enabled)""").containsMatchIn(model))
    }
}
