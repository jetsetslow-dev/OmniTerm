package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.AlertForwarding
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AnsibleTask
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.FleetScheduleEntity
import com.jetsetslow.omniterm.data.PlaybookForm
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.data.TfVariable
import com.jetsetslow.omniterm.data.generatePlaybookYaml
import com.jetsetslow.omniterm.data.generateVariablesTf
import com.jetsetslow.omniterm.ui.AnsiblePlaybookDraft
import com.jetsetslow.omniterm.ui.AlertForwardingDraft
import com.jetsetslow.omniterm.ui.AutomationEditTokenDraft
import com.jetsetslow.omniterm.ui.AutomationNewTokenDraft
import com.jetsetslow.omniterm.ui.FleetScheduleDraft
import com.jetsetslow.omniterm.ui.FleetTargetMode
import com.jetsetslow.omniterm.ui.FleetTargets
import com.jetsetslow.omniterm.ui.KeyedEditorDraftSlot
import com.jetsetslow.omniterm.ui.TerraformConfigDraft
import com.jetsetslow.omniterm.ui.ansiblePlaybookDraftKey
import com.jetsetslow.omniterm.ui.fleetScheduleDraftKey
import com.jetsetslow.omniterm.ui.terraformConfigDraftKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The editors' ViewModel-held drafts: reopening the same entity (what a rotation
 * rebuilds the screen into) must hand back the edits already made, opening another
 * entity must start fresh, and closing must drop only its own draft. The drafts
 * themselves are plain state holders, so this runs on the JVM without a screen.
 */
class AutomationEditorDraftsTest {

    private fun playbook(id: Int = 0, controlHostId: Int = 3, name: String = "Saved"): AnsiblePlaybookEntity =
        AnsiblePlaybookEntity(
            id = id,
            name = name,
            controlHostId = controlHostId,
            rawYaml = generatePlaybookYaml(
                PlaybookForm(name = name, group = "web", tasks = listOf(AnsibleTask.Shell("one", "true"))),
            ),
        )

    @Test
    fun slot_keeps_the_draft_open_for_the_same_entity_and_replaces_it_for_another() {
        val slot = KeyedEditorDraftSlot<AnsiblePlaybookDraft> { it.key }
        val saved = playbook(id = 7)

        val first = slot.open(ansiblePlaybookDraftKey(saved)) { AnsiblePlaybookDraft(saved) }
        first.name = "Edited draft name"
        first.rawText = "- name: raw\n"

        // Reopening the same entity — the rotation case — returns the same draft,
        // edits and all; the factory does not run again.
        val reopened = slot.open(ansiblePlaybookDraftKey(saved)) { AnsiblePlaybookDraft(saved) }
        assertSame(first, reopened)
        assertEquals("Edited draft name", reopened.name)
        assertEquals("- name: raw\n", reopened.rawText)

        // A different entity gets a fresh draft seeded from that entity.
        val other = slot.open(ansiblePlaybookDraftKey(playbook(id = 8, name = "Other"))) {
            AnsiblePlaybookDraft(playbook(id = 8, name = "Other"))
        }
        assertEquals("Other", other.name)
        assertSame(other, slot.current)

        // Closing the stale draft must not clear the one now open; closing the open
        // one must.
        slot.close(first)
        assertSame(other, slot.current)
        slot.close(other)
        assertNull(slot.current)
    }

    @Test
    fun draft_keys_are_the_entity_id_or_the_host_for_a_new_one() {
        assertEquals("ansible:7", ansiblePlaybookDraftKey(playbook(id = 7)))
        assertEquals("ansible:new:3", ansiblePlaybookDraftKey(playbook(controlHostId = 3)))
        assertEquals(
            "ansible:new:9",
            ansiblePlaybookDraftKey(playbook(controlHostId = 9)),
        )
        assertEquals("terraform:5", terraformConfigDraftKey(TerraformConfigEntity(id = 5, name = "t", controlHostId = 1, mainTf = "")))
        assertEquals(
            "terraform:new:2",
            terraformConfigDraftKey(TerraformConfigEntity(name = "t", controlHostId = 2, mainTf = "")),
        )
        assertEquals("fleet-schedule:4", fleetScheduleDraftKey(FleetScheduleEntity(id = 4, name = "s", scriptId = 1, mode = "Servers")))
        assertEquals("fleet-schedule:new", fleetScheduleDraftKey(FleetScheduleEntity(name = "s", scriptId = 1, mode = "Servers")))
    }

    @Test
    fun alert_forwarding_draft_survives_reopen_without_showing_an_old_test_result() {
        val slot = KeyedEditorDraftSlot<AlertForwardingDraft> { it.key }
        val initial = AlertForwarding.Config(AlertForwarding.KIND_WEBHOOK, url = "https://first.example", token = "test")
        val first = slot.open(AlertForwardingDraft.KEY) { AlertForwardingDraft(initial) }
        val tested = first.config
        first.testing = true

        val reopened = slot.open(AlertForwardingDraft.KEY) { AlertForwardingDraft(initial) }
        assertSame(first, reopened)
        assertEquals("test", reopened.token)
        reopened.url = "https://second.example"
        reopened.finishTest(tested, AlertForwarding.Outcome(true, "sent"))

        assertNull(reopened.visibleTestResult)
        assertFalse(reopened.testing)
    }

    @Test
    fun playbook_draft_seeds_from_the_entity_and_tracks_changes_against_its_baseline() {
        val draft = AnsiblePlaybookDraft(playbook(id = 7))
        assertEquals("Saved", draft.name)
        assertEquals(3, draft.controlHostId)
        assertEquals("web", draft.group)
        assertEquals(listOf(AnsibleTask.Shell("one", "true")), draft.tasks.toList())
        assertFalse(draft.rawMode)
        assertFalse("a fresh draft has no unsaved changes", draft.hasChanges())

        draft.tasks[0] = AnsibleTask.Shell("one", "echo changed")
        assertTrue(draft.hasChanges())
        draft.tasks[0] = AnsibleTask.Shell("one", "true")
        assertFalse(draft.hasChanges())

        // An incomplete saved YAML opens in raw mode, as before the hoist.
        val raw = AnsiblePlaybookDraft(
            AnsiblePlaybookEntity(id = 2, name = "Raw", controlHostId = 1, rawYaml = "- hosts: all\n  tasks: []\n"),
        )
        assertTrue(raw.rawMode)
        assertTrue(raw.parseNote)
    }

    @Test
    fun terraform_draft_seeds_variables_and_tracks_changes() {
        val config = TerraformConfigEntity(
            id = 5, name = "Infra", controlHostId = 2, mainTf = "x = 1",
            variablesTf = generateVariablesTf(listOf(TfVariable("region", "eu"))),
        )
        val draft = TerraformConfigDraft(config)
        assertEquals(listOf(TfVariable("region", "eu")), draft.variables.toList())
        assertFalse(draft.hasChanges())

        draft.variables += TfVariable("zone", "a")
        assertTrue(draft.hasChanges())
        draft.variables.removeAt(1)
        assertFalse(draft.hasChanges())
    }

    @Test
    fun fleet_schedule_draft_seeds_targets_and_dirty_from_what_it_opened_from() {
        val schedule = FleetScheduleEntity(
            id = 4, name = "Nightly", scriptId = 9, mode = "Servers", serverIds = "[1, 2]",
        )
        val draft = FleetScheduleDraft(schedule, FleetTargets.of(schedule))
        assertEquals(FleetTargets(FleetTargetMode.Servers, serverIds = setOf(1, 2)), draft.targets)
        assertFalse(draft.isDirty())

        draft.name = "Nightly edited"
        assertTrue(draft.isDirty())
        draft.name = "Nightly"
        assertFalse(draft.isDirty())

        // A new schedule's seed is the Broadcast picks it opened from.
        val seed = FleetTargets(FleetTargetMode.Groups, groups = setOf("web"))
        val fresh = FleetScheduleDraft(
            FleetScheduleEntity(name = "", scriptId = 0, mode = "Groups"),
            seed,
        )
        assertEquals(seed, fresh.targets)
        assertFalse(fresh.isDirty())
    }

    @Test
    fun edit_token_draft_changed_ignores_label_padding_and_host_order() {
        val grant = AutomationGrantEntity(id = 11, scriptId = 9, serverIds = "1,2", tokenHash = "h", label = "Tasker", createdAt = 5L)
        val withId = AutomationEditTokenDraft(grant)
        assertFalse(withId.changed)

        withId.label = "  Tasker  "
        assertFalse("padding alone is not a change (the save trims it)", withId.changed)

        withId.hostIds.remove(2)
        withId.hostIds.add(2)
        assertFalse("host order alone is not a change", withId.changed)

        withId.hostIds.add(3)
        assertTrue(withId.changed)
        withId.hostIds.remove(3)
        assertFalse(withId.changed)

        withId.notify = RunNotify.ALWAYS
        assertTrue("another notification choice is a change", withId.changed)
    }

    @Test
    fun new_token_draft_starts_blank_for_its_one_slot() {
        val draft = AutomationNewTokenDraft()
        assertEquals("", draft.label)
        assertNull(draft.scriptId)
        assertTrue(draft.hostIds.isEmpty())
        assertFalse(draft.authenticating)
        assertEquals(AutomationNewTokenDraft.KEY, draft.key)
    }
}
