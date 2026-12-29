package com.jetsetslow.omniterm

import android.app.Application
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.automation.AutomationJobs
import com.jetsetslow.omniterm.automation.AutomationReplies
import com.jetsetslow.omniterm.automation.AutomationRequest
import com.jetsetslow.omniterm.automation.scheduleAutomationRequest
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.TaskerPlugin
import com.jetsetslow.omniterm.data.AutomationTokens
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.QuickScriptEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Automation's tokens, its result, and the Tasker/Locale protocol pieces it sends and reads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutomationRobolectricTest {

    @Test
    fun automationOffWithoutACompletionIntentIsAnsweredWithoutScheduling() = runBlocking {
        val application: Application = ApplicationProvider.getApplicationContext()
        val db = AppDatabase.getDatabase(application)
        val repository = AppRepository(db)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        try {
            repository.insertScript(QuickScriptEntity(emoji = "", name = "gated", command = "uptime", color = "cyan"))
            val scriptId = repository.getAllScripts().single().id
            val token = AutomationTokens.newToken()
            val grantId = repository.insertAutomationGrant(
                AutomationGrantEntity(scriptId = scriptId, serverIds = "1", tokenHash = AutomationTokens.hash(token), label = "test", createdAt = 1L),
            )
            val scheduler = application.getSystemService(JobScheduler::class.java)
            scheduler.cancelAll()
            val request = AutomationRequest(grantId, AutomationTokens.hash(token))

            // Off, and nobody to hear why on a completion intent: not scheduled, so the
            // synchronous answer is a failure (Tasker's RESULT_FAILED), never a false OK.
            repository.insertSetting(Automation.SETTING_ENABLED, "false")
            val (startedOff, refusal) = scheduleAutomationRequest(application, repository, request)
            assertFalse(startedOff)
            assertTrue(refusal.orEmpty(), refusal!!.contains("Automation is off"))
            assertTrue("nothing was scheduled", scheduler.allPendingJobs.isEmpty())

            // Off with a completion intent: scheduled as before, and the job refuses there.
            val (startedOffWithCompletion, _) = scheduleAutomationRequest(
                application, repository, request.copy(completionIntent = "intent:#Intent;end"),
            )
            assertTrue(startedOffWithCompletion)
            assertTrue(scheduler.allPendingJobs.isNotEmpty())
            scheduler.cancelAll()

            repository.insertSetting(Automation.SETTING_ENABLED, "true")
            val (startedOn, _) = scheduleAutomationRequest(application, repository, request)
            assertTrue(startedOn)
        } finally {
            application.getSystemService(JobScheduler::class.java).cancelAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
        }
    }

    @Test
    fun tokensAreRandomUrlSafeAndOnlyTheirHashIsKept() {
        val a = AutomationTokens.newToken()
        val b = AutomationTokens.newToken()
        assertNotEquals(a, b)
        assertTrue(a, Automation.looksLikeToken(a))
        assertTrue(a, a.startsWith("omt_") && a.length == 26)
        assertTrue(a, a.drop(4).all { it.isLetterOrDigit() || it == '-' || it == '_' })
        // SHA-256 of "abc", the standard test vector.
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", AutomationTokens.hash("abc"))
        assertEquals(64, AutomationTokens.hash(a).length)
    }

    @Test
    fun onlyATokensShapeIsLookedUp() {
        listOf(null, "", "omt_", "omt_short", "xyz_" + "a".repeat(22), "omt_" + "a".repeat(21) + "=", "omt_" + "é".repeat(22), "omt_" + "a".repeat(23))
            .forEach { assertFalse("$it", Automation.looksLikeToken(it)) }
        assertTrue(Automation.looksLikeToken("omt_" + "aZ09-_".repeat(4).take(22)))
    }

    @Test
    fun hostIdsRoundTripSortedWithoutRepeatsOrJunk() {
        assertEquals("2,5,9", Automation.joinServerIds(listOf(9, 2, 5, 2)))
        assertEquals(listOf(2, 5, 9), Automation.parseServerIds("2, 5,9,,x,-1,0,5"))
        assertEquals(emptyList<Int>(), Automation.parseServerIds(""))
    }

    @Test
    fun aHostIsSkippedOnlyWhenTheScriptNamesAnotherOs() {
        fun script(os: String) = QuickScriptEntity(emoji = "", name = "s", command = "true", color = "cyan", targetOs = os)
        assertFalse(Automation.skipsOs(script("Any"), "Windows"))
        assertFalse(Automation.skipsOs(script(""), "Linux"))
        assertFalse(Automation.skipsOs(script("Linux"), "linux"))
        assertTrue(Automation.skipsOs(script("Windows"), "Linux"))
        assertTrue(Automation.skipsOs(script("Darwin"), "FreeBSD"))
    }

    @Test
    fun aRunSucceedsOnlyWhenItRanAndEveryHostThatRanSucceeded() {
        val ok = Automation.HostResult(1, "nas", 0, "fine\n")
        val skipped = Automation.HostResult(2, "win", null, "", "Skipped, not Linux: win")
        val failed = Automation.HostResult(3, "pi", 3, "boom\n", "Exited with status 3.")

        Automation.RunResult(listOf(ok, skipped)).let {
            assertTrue(it.succeeded)
            assertEquals(0, it.exit)
            assertNull(it.errorMessage)
        }
        Automation.RunResult(listOf(ok, failed)).let {
            assertFalse(it.succeeded)
            assertEquals(3, it.exit)
            assertEquals("pi: Exited with status 3.", it.errorMessage)
            assertEquals(listOf("pi"), it.failed.map { h -> h.name })
        }
        Automation.RunResult(listOf(skipped)).let {
            assertFalse("nothing ran", it.succeeded)
            assertEquals(1, it.exit)
            assertEquals("win: Skipped, not Linux: win", it.errorMessage)
        }
        Automation.RunResult(emptyList(), "Automation is off").let {
            assertFalse(it.succeeded)
            assertEquals("Automation is off", it.errorMessage)
        }
    }

    @Test
    fun outputIsEachHostsUnderItsNameAndKeepsItsEnd() {
        assertEquals("fine", Automation.RunResult(listOf(Automation.HostResult(1, "nas", 0, "fine\n"))).combinedOutput())
        val two = Automation.RunResult(
            listOf(Automation.HostResult(1, "nas", 0, "fine\n"), Automation.HostResult(3, "pi", 255, "", "Auth fail")),
        )
        assertEquals("== nas ==\nfine\n\n== pi ==\nAuth fail", two.combinedOutput())
        val long = "x".repeat(Automation.REPLY_OUTPUT_CHARS) + "END"
        val kept = Automation.RunResult(listOf(Automation.HostResult(1, "nas", 0, long))).combinedOutput()
        assertEquals(Automation.REPLY_OUTPUT_CHARS, kept.length)
        assertTrue(kept.endsWith("END"))
    }

    @Test
    fun taskerGetsItsVariablesWithErrmsgOnlyOnFailure() {
        val ok = TaskerPlugin.variables(Automation.RunResult(listOf(Automation.HostResult(1, "nas", 0, "fine"))))
        assertEquals("fine", ok.getString("%output"))
        assertEquals("0", ok.getString("%exit"))
        assertEquals("", ok.getString("%failed_hosts"))
        assertFalse(ok.containsKey("%errmsg"))

        val bad = TaskerPlugin.variables(
            Automation.RunResult(listOf(Automation.HostResult(1, "nas", 0, ""), Automation.HostResult(3, "pi", 2, "", "Exited with status 2."))),
        )
        assertEquals("2", bad.getString("%exit"))
        assertEquals("pi", bad.getString("%failed_hosts"))
        assertEquals("pi: Exited with status 2.", bad.getString("%errmsg"))
    }

    @Test
    fun thePluginBundleCarriesOnlyOurTokenInPlatformTypes() {
        val token = AutomationTokens.newToken()
        val bundle = TaskerPlugin.bundleFor(token)
        assertEquals(token, TaskerPlugin.tokenFrom(bundle))
        assertEquals(setOf(TaskerPlugin.BUNDLE_TOKEN, TaskerPlugin.BUNDLE_VERSION), bundle.keySet())
        assertNull(TaskerPlugin.tokenFrom(null))
        assertNull(TaskerPlugin.tokenFrom(android.os.Bundle().apply { putString(TaskerPlugin.BUNDLE_TOKEN, "not a token") }))
    }

    @Test
    fun theCompletionIntentMustNameAnAppAndLosesWhatItCouldGrant() {
        val implicit = Intent("net.dinglisch.android.tasker.ACTION_PLUGIN_COMPLETE").toUri(Intent.URI_INTENT_SCHEME)
        assertNull("anything listening could read the output", AutomationReplies.completionIntent(implicit))
        assertNull(AutomationReplies.completionIntent("not a uri at all"))

        val sent = Intent("done")
            .setComponent(ComponentName("net.dinglisch.android.taskerm", "net.dinglisch.android.taskerm.Receiver"))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_RECEIVER_FOREGROUND)
            .apply { selector = Intent(Intent.ACTION_VIEW) }
            .toUri(Intent.URI_INTENT_SCHEME)
        val intent = AutomationReplies.completionIntent(sent)!!
        assertEquals("net.dinglisch.android.taskerm", intent.component?.packageName)
        assertEquals(0, intent.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
        assertEquals("other flags stay", Intent.FLAG_RECEIVER_FOREGROUND, intent.flags and Intent.FLAG_RECEIVER_FOREGROUND)
        assertNull(intent.selector)
    }

    @Test
    fun thePlainReplyGoesOnlyToTheNamedPackage() {
        val result = Automation.RunResult(listOf(Automation.HostResult(1, "nas", 0, "fine")))
        assertNull(AutomationReplies.replyIntent(AutomationRequest(1, "h"), result))
        assertNull(AutomationReplies.replyIntent(AutomationRequest(1, "h", replyPackage = "com.example"), result))
        val reply = AutomationReplies.replyIntent(
            AutomationRequest(1, "h", replyPackage = "com.example", replyAction = "com.example.DONE", requestId = "r1"),
            result,
        )!!
        assertEquals("com.example", reply.`package`)
        assertEquals("com.example.DONE", reply.action)
        assertEquals(0, reply.getIntExtra(Automation.EXTRA_EXIT, -9))
        assertEquals("fine", reply.getStringExtra(Automation.EXTRA_OUTPUT))
        assertEquals("r1", reply.getStringExtra(Automation.EXTRA_REQUEST_ID))
        assertFalse(reply.hasExtra(Automation.EXTRA_ERROR))
    }

    @Test
    fun aRequestSurvivesTheJobsExtrasWithoutItsToken() {
        val request = AutomationRequest(7, "abc123", completionIntent = "intent:#Intent;end", replyPackage = "p", replyAction = "a", requestId = "r")
        val extras = request.toExtras()
        assertEquals(request, AutomationRequest.from(extras))
        assertFalse("only the hash travels", extras.keySet().any { extras.getString(it)?.startsWith("omt_") == true })
        assertNull(AutomationRequest.from(android.os.PersistableBundle()))
    }

    @Test
    fun automationJobIdsCountDeterministicallyFromThePersistedCounter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("automation_jobs", Context.MODE_PRIVATE)
        // A fresh install starts at the base, and the counter advances before each id is
        // handed out: a later process continues it instead of redrawing a waiting job's id.
        prefs.edit().clear().commit()
        assertEquals(0x4F4D_0000, AutomationJobs.nextJobId(context))
        assertEquals(0x4F4D_0001, AutomationJobs.nextJobId(context))
        assertEquals(0x4F4D_0002, AutomationJobs.nextJobId(context))
        assertEquals(3, prefs.getInt("next_job_id", -1))
        // And it wraps within its own range rather than escaping into another job kind's.
        prefs.edit().putInt("next_job_id", 0xFFFF).commit()
        assertEquals(0x4F4D_FFFF, AutomationJobs.nextJobId(context))
        assertEquals(0x4F4D_0000, AutomationJobs.nextJobId(context))
        // The background checks' own job sits in the range and is never handed out.
        prefs.edit().putInt("next_job_id", 0x1000).commit()
        assertEquals(0x4F4D_1001, AutomationJobs.nextJobId(context))
        assertEquals(0x4F4D_1002, AutomationJobs.nextJobId(context))
    }
}
