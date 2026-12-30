package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.AutomationGrantScopeSave
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.automationGrantScopeWidens
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * Widening an automation token's hosts needs re-authentication; narrowing, an equal host set
 * and a label-only change do not. The ViewModel stages a widening in
 * `pendingAutomationGrantScope` — the same staging the sudo check uses — and the Automation
 * screen's SensitiveActionDialog (App Lock, else the device credential gate, else a plain
 * question) is what confirms or cancels it; these tests drive the confirm/cancel the dialog
 * calls, so a staged pending is exactly "the gate was invoked". No fake device prompt exists
 * to reuse (DeviceCredentialGateRobolectricTest covers only its unavailable path), so staging
 * is the seam: a save that stages has asked, a save that applies with nothing staged never did
 * (nothing here confirms or cancels, so a staged widening would still be waiting).
 *
 * The widening judgement is made against the grant re-read inside the repository transaction
 * at save time, never a dialog's captured copy — the stale-dialog race test changes the stored
 * grant after the dialog's state was captured and expects the save to gate anyway.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AutomationGrantScopeReauthRobolectricTest {

    @get:Rule val keyStore = TestAndroidKeyStore()

    private lateinit var main: ExecutorCoroutineDispatcher

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    /** The three fixture hosts and the model/repository over a cleared database. */
    private data class Fixture(
        val model: AppViewModel,
        val repository: AppRepository,
        val a: Int,
        val b: Int,
        val c: Int,
    )

    private suspend fun Fixture.newGrant(storedIds: List<Int>, label: String = "Old name"): Int =
        repository.insertAutomationGrant(
            AutomationGrantEntity(
                scriptId = SCRIPT_ID, serverIds = Automation.joinServerIds(storedIds),
                tokenHash = "fixture-hash", label = label, createdAt = 5L,
            ),
        )

    private fun withFixture(block: suspend (Fixture) -> Unit) = runBlocking {
        val executor = Executors.newSingleThreadExecutor()
        main = executor.asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            TerminalSessionManager.clearAll()
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val a = repository.insertServer(ServerEntity(name = "host a", host = "a.invalid", username = "fixture")).toInt()
            val b = repository.insertServer(ServerEntity(name = "host b", host = "b.invalid", username = "fixture")).toInt()
            val c = repository.insertServer(ServerEntity(name = "host c", host = "c.invalid", username = "fixture")).toInt()
            lateinit var model: AppViewModel
            withContext(main) {
                model = AppViewModel(application)
                store.put("vm", model)
            }
            waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded }
            block(Fixture(model, repository, a, b, c))
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                executor.shutdown()
            }
        }
    }

    private suspend fun onMain(block: () -> Unit) = withContext(main) { block() }

    /** Waits until ViewModel state stops holding [condition] true, reading it on main. */
    private suspend fun awaitCleared(condition: () -> Boolean) = waitWhileOnMain(main, 10_000, condition)

    private suspend fun awaitStored(repository: AppRepository, grantId: Int, serverIds: String, label: String) {
        withTimeout(10_000) {
            var saved = repository.automationGrantById(grantId)
            while (saved?.serverIds != serverIds || saved.label != label) {
                delay(10)
                saved = repository.automationGrantById(grantId)
            }
        }
    }

    private fun appString(resId: Int): String =
        ApplicationProvider.getApplicationContext<Application>().getString(resId)

    @Test
    fun wideningIsOnlyAnAddedHost() {
        // The label is not part of the helper at all: subsets, equal sets (any order or
        // repeats) and even an empty new set add no host, so none of them widen.
        assertTrue(automationGrantScopeWidens(listOf(1), listOf(1, 2)))
        assertTrue("a disjoint set adds its hosts", automationGrantScopeWidens(listOf(1), listOf(2)))
        assertFalse(automationGrantScopeWidens(listOf(1, 2), listOf(1)))
        assertFalse(automationGrantScopeWidens(listOf(1, 2), listOf(2, 1, 2)))
        assertFalse(automationGrantScopeWidens(listOf(1, 2), emptyList()))
    }

    @Test
    fun wideningCancelledLeavesTheStoredScopeUntouchedAndSaysSo() = withFixture { f ->
        val grantId = f.newGrant(listOf(f.a))
        onMain { f.model.updateAutomationGrantScope(grantId, listOf(f.a, f.b), " Wider ") }
        awaitCleared { f.model.pendingAutomationGrantScope == null }
        val pending = checkNotNull(f.model.pendingAutomationGrantScope) { "a widening must stage the re-auth check" }
        assertEquals(grantId, pending.grantId)
        assertEquals(setOf(f.a, f.b), pending.serverIds.toSet())
        assertEquals(setOf(f.a), pending.storedServerIds.toSet())
        // Nothing is written while the check is only staged.
        repositoryStored(f, grantId, Automation.joinServerIds(listOf(f.a)), "Old name")

        onMain { f.model.cancelPendingAutomationGrantScope() }
        awaitCleared { f.model.pendingAutomationGrantScope != null }
        assertNull(f.model.pendingAutomationGrantScope)
        assertEquals(appString(R.string.automation_widen_cancelled), f.model.automationGrantScopeNotice)
        repositoryStored(f, grantId, Automation.joinServerIds(listOf(f.a)), "Old name")
    }

    @Test
    fun wideningAppliesOnceReauthenticated() = withFixture { f ->
        val grantId = f.newGrant(listOf(f.a))
        onMain { f.model.updateAutomationGrantScope(grantId, listOf(f.a, f.b), " Wider ") }
        awaitCleared { f.model.pendingAutomationGrantScope == null }
        assertNotNull(f.model.pendingAutomationGrantScope)

        onMain { f.model.confirmPendingAutomationGrantScope() }
        awaitStored(f.repository, grantId, Automation.joinServerIds(listOf(f.a, f.b)), "Wider")
        awaitCleared { f.model.pendingAutomationGrantScope != null }
        assertNull(f.model.pendingAutomationGrantScope)
        assertNull(f.model.automationGrantScopeNotice)
        val saved = checkNotNull(f.repository.automationGrantById(grantId))
        assertEquals("fixture-hash", saved.tokenHash)
        assertEquals(SCRIPT_ID, saved.scriptId)
        assertEquals(5L, saved.createdAt)
    }

    @Test
    fun narrowingAppliesWithNoReauthentication() = withFixture { f ->
        val grantId = f.newGrant(listOf(f.a, f.b))
        onMain { f.model.updateAutomationGrantScope(grantId, listOf(f.a), "Old name") }
        awaitStored(f.repository, grantId, Automation.joinServerIds(listOf(f.a)), "Old name")
        // Applied straight from the save: had the gate been invoked it would still be staged
        // here, because this test never confirms or cancels.
        awaitCleared { f.model.pendingAutomationGrantScope != null }
        assertNull("no re-authentication prompt for a narrowing", f.model.pendingAutomationGrantScope)
        assertNull(f.model.automationGrantScopeNotice)
    }

    @Test
    fun equalHostsWithOnlyALabelChangeAppliesWithNoReauthentication() = withFixture { f ->
        val grantId = f.newGrant(listOf(f.a))
        onMain { f.model.updateAutomationGrantScope(grantId, listOf(f.a), " Renamed fixture ") }
        awaitStored(f.repository, grantId, Automation.joinServerIds(listOf(f.a)), "Renamed fixture")
        awaitCleared { f.model.pendingAutomationGrantScope != null }
        assertNull("no re-authentication prompt for equal hosts / a label-only change", f.model.pendingAutomationGrantScope)
        assertNull(f.model.automationGrantScopeNotice)
    }

    /** The notification choice is saved with the hosts and the name, so it waits for the same check. */
    @Test
    fun theNotificationChoiceIsStoredWithTheRestOfTheEdit() = withFixture { f ->
        val grantId = f.newGrant(listOf(f.a))
        onMain { f.model.updateAutomationGrantScope(grantId, listOf(f.a), "Old fixture", RunNotify.OFF) }
        awaitNotify(f, grantId, RunNotify.OFF)

        onMain { f.model.updateAutomationGrantScope(grantId, listOf(f.a, f.b), "Old fixture", RunNotify.ALWAYS) }
        waitWhileOnMain(main, 10_000) { f.model.pendingAutomationGrantScope == null }
        assertEquals("not before the check", RunNotify.OFF, f.repository.automationGrantById(grantId)?.notify)
        onMain { f.model.confirmPendingAutomationGrantScope() }
        awaitNotify(f, grantId, RunNotify.ALWAYS)
    }

    private suspend fun awaitNotify(f: Fixture, grantId: Int, notify: String) = withTimeout(10_000) {
        while (f.repository.automationGrantById(grantId)?.notify != notify) delay(20)
    }

    @Test
    fun aStaleDialogCopyCannotSmuggleAWideningPastTheGate() = withFixture { f ->
        // The dialog captured {a, b}; the user edits down to {a}, a narrowing against that copy.
        val grantId = f.newGrant(listOf(f.a, f.b))
        // Another authorised path moves the stored grant to {b, c} before the save lands.
        assertEquals(
            AutomationGrantScopeSave.Applied,
            f.repository.saveAutomationGrantScope(
                grantId, listOf(f.b, f.c), "Concurrent name", listOf(f.a, f.b),
            ),
        )

        onMain { f.model.updateAutomationGrantScope(grantId, listOf(f.a), "Old name") }
        // Judged against the re-read stored grant, {a} now adds a host, so it must gate.
        awaitCleared { f.model.pendingAutomationGrantScope == null }
        val pending = checkNotNull(f.model.pendingAutomationGrantScope) { "the stale-copy save must gate, not apply" }
        assertEquals(setOf(f.b, f.c), pending.storedServerIds.toSet())
        repositoryStored(f, grantId, Automation.joinServerIds(listOf(f.b, f.c)), "Concurrent name")

        onMain { f.model.cancelPendingAutomationGrantScope() }
        repositoryStored(f, grantId, Automation.joinServerIds(listOf(f.b, f.c)), "Concurrent name")
    }

    @Test
    fun aScopeChangedDuringReauthenticationIsRefusedNotApplied() = withFixture { f ->
        val grantId = f.newGrant(listOf(f.a))
        onMain { f.model.updateAutomationGrantScope(grantId, listOf(f.a, f.b), "Wider") }
        awaitCleared { f.model.pendingAutomationGrantScope == null }
        assertNotNull(f.model.pendingAutomationGrantScope)

        // The stored hosts move while the prompt is up, so the authenticated widening no
        // longer matches what it was staged against.
        assertEquals(
            AutomationGrantScopeSave.Applied,
            f.repository.saveAutomationGrantScope(grantId, listOf(f.a, f.c), "Concurrent name", listOf(f.a)),
        )

        onMain { f.model.confirmPendingAutomationGrantScope() }
        awaitCleared { f.model.automationGrantScopeNotice == null }
        assertEquals(appString(R.string.automation_scope_changed), f.model.automationGrantScopeNotice)
        assertNull(f.model.pendingAutomationGrantScope)
        repositoryStored(f, grantId, Automation.joinServerIds(listOf(f.a, f.c)), "Concurrent name")
    }

    @Test
    fun aSecondWideningWhileOneIsPendingDoesNotOverwriteIt() = withFixture { f ->
        val grantId = f.newGrant(listOf(f.a))
        onMain { f.model.updateAutomationGrantScope(grantId, listOf(f.a, f.b), " Wider ") }
        awaitCleared { f.model.pendingAutomationGrantScope == null }
        val first = checkNotNull(f.model.pendingAutomationGrantScope) { "the first widening must stage" }

        // A second widening save lands while the first still waits on its prompt.
        onMain { f.model.updateAutomationGrantScope(grantId, listOf(f.a, f.c), "Second") }
        awaitCleared { f.model.automationGrantScopeNotice == null }

        // The refusal is said plainly, and the first staging is untouched: still the
        // same generation, hosts and label the prompt is asking about.
        assertEquals(appString(R.string.automation_scope_changed), f.model.automationGrantScopeNotice)
        val pending = checkNotNull(f.model.pendingAutomationGrantScope) { "the first staging must survive" }
        assertEquals(first.generation, pending.generation)
        assertEquals(setOf(f.a, f.b), pending.serverIds.toSet())
        assertEquals("Wider", pending.label)
        repositoryStored(f, grantId, Automation.joinServerIds(listOf(f.a)), "Old name")

        // And the first widening is still confirmable, exactly as staged.
        onMain { f.model.confirmPendingAutomationGrantScope() }
        awaitStored(f.repository, grantId, Automation.joinServerIds(listOf(f.a, f.b)), "Wider")
    }

    @Test
    fun aThrowingScopeSaveClearsSavingSurfacesTheErrorAndLeavesTheDialogClosable() = withFixture { f ->
        val grantId = f.newGrant(listOf(f.a))
        val grant = checkNotNull(f.repository.automationGrantById(grantId))
        val draft = f.model.openAutomationEditToken(grant)
        var outcome: AppViewModel.AutomationGrantScopeOutcome? = null
        onMain {
            f.model.updateAutomationGrantScope(
                grantId, listOf(f.a), "Renamed", onOutcome = { outcome = it },
                saveGrantScope = { _, _, _, _ -> throw IllegalStateException("db on fire") },
            )
        }
        awaitCleared { draft.saving }
        assertFalse("saving must clear on a throw, or the dialog traps the user", draft.saving)
        assertEquals(AppViewModel.AutomationGrantScopeOutcome.Failed, outcome)
        assertTrue(
            "error surfaced in the dialog: ${draft.errorText}",
            draft.errorText.orEmpty().contains("db on fire"),
        )
        assertTrue(
            "and on the screen notice: ${f.model.automationGrantScopeNotice}",
            f.model.automationGrantScopeNotice.orEmpty().contains("db on fire"),
        )
        // The draft is retained and closable (Back/Cancel work again).
        assertTrue(f.model.automationEditTokenDrafts.current === draft)
        onMain { f.model.closeAutomationEditToken(draft) }
        assertNull(f.model.automationEditTokenDrafts.current)
        repositoryStored(f, grantId, Automation.joinServerIds(listOf(f.a)), "Old name")
    }

    @Test
    fun aThrowingConfirmOfAStagedWideningSurfacesTheErrorAndClearsSaving() = withFixture { f ->
        val grantId = f.newGrant(listOf(f.a))
        onMain { f.model.updateAutomationGrantScope(grantId, listOf(f.a, f.b), "Wider") }
        awaitCleared { f.model.pendingAutomationGrantScope == null }
        assertNotNull(f.model.pendingAutomationGrantScope)
        val grant = checkNotNull(f.repository.automationGrantById(grantId))
        val draft = f.model.openAutomationEditToken(grant)
        onMain {
            f.model.confirmPendingAutomationGrantScope(
                saveGrantScope = { _, _, _, _ -> throw IllegalStateException("db on fire") },
            )
        }
        awaitCleared { f.model.automationGrantScopeNotice == null }
        assertTrue(
            "notice: ${f.model.automationGrantScopeNotice}",
            f.model.automationGrantScopeNotice.orEmpty().contains("db on fire"),
        )
        assertFalse(draft.saving)
        assertNull(f.model.pendingAutomationGrantScope)
        repositoryStored(f, grantId, Automation.joinServerIds(listOf(f.a)), "Old name")
    }

    @Test
    fun aThrowingTokenInsertRetainsTheNewTokenDraftWithItsError() = withFixture { f ->
        val draft = f.model.openAutomationNewToken()
        draft.label = "fixture token"
        var created: String? = null
        onMain {
            f.model.createAutomationGrant(
                SCRIPT_ID, listOf(f.a), "fixture token", onCreated = { created = it },
                insertGrant = { throw IllegalStateException("db on fire") },
            )
        }
        awaitCleared { draft.errorText == null }
        assertTrue(
            "draft retained with its error: ${draft.errorText}",
            draft.errorText.orEmpty().contains("db on fire"),
        )
        assertTrue(f.model.automationNewTokenDrafts.current === draft)
        assertNull("no token is shown for a grant that was never inserted", created)
        assertNull(f.model.automationShownOnceToken)
    }

    private suspend fun repositoryStored(f: Fixture, grantId: Int, serverIds: String, label: String) {
        val saved = checkNotNull(f.repository.automationGrantById(grantId))
        assertEquals(serverIds, saved.serverIds)
        assertEquals(label, saved.label)
    }

    private companion object {
        const val SCRIPT_ID = 9
    }
}
