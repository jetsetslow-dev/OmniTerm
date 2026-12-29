package com.jetsetslow.omniterm.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AnsibleTask
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.FleetScheduleEntity
import com.jetsetslow.omniterm.data.FleetScheduleTiming
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.data.TfVariable
import com.jetsetslow.omniterm.data.parsePlaybookYaml
import com.jetsetslow.omniterm.data.parseVariablesTf

/**
 * The editors Automation, Terraform and Fleet schedules open, as ViewModel-held drafts:
 * the open editor and everything typed into it live here, not in the screens' plain
 * `remember`, so a rotation (no `configChanges` on the activity) rebuilds the screen
 * around the same draft instead of discarding it. Opening the same entity again reuses
 * its draft; opening another, saving, or dismissing clears it (see [KeyedEditorDraftSlot]).
 *
 * Process death still loses a draft — the slot is memory only, like the SFTP
 * [EditorDraftSlot] — and that is accepted: these drafts are never written to disk or
 * saved-instance state (a shown-once token in particular must never reach either).
 */

/**
 * One editor's draft slot: the draft currently open, keyed by its entity. [keyOf] reads a
 * draft's key; [open] keeps the draft already open for the key it is asked for (the
 * rotation case) and replaces it for any other, [close] drops it when its editor saves
 * or is dismissed.
 */
class KeyedEditorDraftSlot<D>(private val keyOf: (D) -> String) {
    var current by mutableStateOf<D?>(null)
        private set

    /** The draft for [key]: the one already open for it, or a new one from [create]. */
    fun open(key: String, create: () -> D): D {
        current?.takeIf { keyOf(it) == key }?.let { return it }
        return create().also { current = it }
    }

    /** Drops [draft] if it is still the open one (a save finishing after a re-open must not clear the new draft). */
    fun close(draft: D) {
        if (current === draft) current = null
    }

    /** Drops whatever draft is open. */
    fun close() {
        current = null
    }
}

/** The key an Ansible draft is held under: the playbook id, or the control host for a new one. */
internal fun ansiblePlaybookDraftKey(initial: AnsiblePlaybookEntity): String =
    if (initial.id > 0) "ansible:${initial.id}" else "ansible:new:${initial.controlHostId}"

/** The key a Terraform draft is held under: the config id, or the control host for a new one. */
internal fun terraformConfigDraftKey(initial: TerraformConfigEntity): String =
    if (initial.id > 0) "terraform:${initial.id}" else "terraform:new:${initial.controlHostId}"

/** The key a Fleet schedule draft is held under: the schedule id, or one slot for a new schedule. */
internal fun fleetScheduleDraftKey(initial: FleetScheduleEntity): String =
    if (initial.id > 0) "fleet-schedule:${initial.id}" else "fleet-schedule:new"

/**
 * One Ansible playbook editor's work: every field, mode, task and raw text as edited, its
 * save state, and the field values it opened from ([baselineFields], what the discard
 * question diffs against — held here so a rotation cannot re-baseline it to mid-edit).
 */
@Stable
class AnsiblePlaybookDraft(val initial: AnsiblePlaybookEntity?) {
    val entityId: Int = initial?.id ?: 0
    val key: String = ansiblePlaybookDraftKey(
        initial ?: AnsiblePlaybookEntity(name = "", controlHostId = 0, rawYaml = ""),
    )

    private val parsed = initial?.let { parsePlaybookYaml(it.rawYaml) }

    // Each field's state is exposed so the editor can delegate its local variables
    // straight to the draft (`var name by draft.nameState`): the screen's own code —
    // and every recomposition it writes — then reads and writes the draft itself.
    val nameState = mutableStateOf(initial?.name ?: parsed?.form?.name ?: "")
    var name by nameState
    val controlHostIdState = mutableStateOf<Int?>(initial?.controlHostId?.takeIf { it > 0 })
    var controlHostId by controlHostIdState
    val groupState = mutableStateOf(parsed?.form?.group ?: "")
    var group by groupState
    val becomeState = mutableStateOf(parsed?.form?.become ?: false)
    var become by becomeState
    val becomeUserState = mutableStateOf(parsed?.form?.becomeUser ?: "")
    var becomeUser by becomeUserState
    val tasks: SnapshotStateList<AnsibleTask> = mutableStateListOf<AnsibleTask>().apply {
        addAll(parsed?.form?.tasks.orEmpty())
    }
    val rawTextState = mutableStateOf(initial?.rawYaml ?: "")
    var rawText by rawTextState
    val rawModeState = mutableStateOf(entityId > 0 && parsed?.complete == false)
    var rawMode by rawModeState
    val parseNoteState = mutableStateOf(entityId > 0 && parsed?.complete == false)
    var parseNote by parseNoteState
    val savingState = mutableStateOf(false)
    var saving by savingState
    val errorTextState = mutableStateOf<String?>(null)
    var errorText by errorTextState
    val saveAttemptedState = mutableStateOf(false)
    var saveAttempted by saveAttemptedState
    val activeTabState = mutableStateOf(0)
    var activeTab by activeTabState
    val focusNewTaskIndexState = mutableStateOf(-1)
    var focusNewTaskIndex by focusNewTaskIndexState
    val rawFullscreenState = mutableStateOf(false)
    var rawFullscreen by rawFullscreenState
    // One expanded flag per task, moved with its task on reorder. Existing tasks start
    // collapsed, unless they already have problems; a task added here starts expanded.
    val expandedTasks: SnapshotStateList<Boolean> = mutableStateListOf<Boolean>().apply {
        addAll(ansibleTasksProblems(parsed?.form?.tasks.orEmpty()).map { it.isNotEmpty() })
    }

    /** The field values this draft opened from, for the unsaved-changes question. */
    val baselineFields: List<Any?> = listOf(
        name, controlHostId, group, become, becomeUser, tasks.toList(), rawText, rawMode,
    )

    /** Whether the draft as edited differs from [baselineFields]. */
    fun hasChanges(): Boolean = listOf(
        name, controlHostId, group, become, becomeUser, tasks.toList(), rawText, rawMode,
    ) != baselineFields
}

/** One Terraform config editor's work, as [AnsiblePlaybookDraft] is for playbooks. */
@Stable
class TerraformConfigDraft(val initial: TerraformConfigEntity?) {
    val entityId: Int = initial?.id ?: 0
    val key: String = terraformConfigDraftKey(
        initial ?: TerraformConfigEntity(name = "", controlHostId = 0, mainTf = ""),
    )

    val nameState = mutableStateOf(initial?.name ?: "")
    var name by nameState
    val controlHostIdState = mutableStateOf<Int?>(initial?.controlHostId?.takeIf { it > 0 })
    var controlHostId by controlHostIdState
    val mainTfState = mutableStateOf(initial?.mainTf ?: "")
    var mainTf by mainTfState
    val variables: SnapshotStateList<TfVariable> = mutableStateListOf<TfVariable>().apply {
        addAll(parseVariablesTf(initial?.variablesTf ?: ""))
    }
    val savingState = mutableStateOf(false)
    var saving by savingState
    val errorTextState = mutableStateOf<String?>(null)
    var errorText by errorTextState
    val saveAttemptedState = mutableStateOf(false)
    var saveAttempted by saveAttemptedState
    val activeTabState = mutableStateOf(0)
    var activeTab by activeTabState
    val mainTfFullscreenState = mutableStateOf(false)
    var mainTfFullscreen by mainTfFullscreenState

    /** The field values this draft opened from, for the unsaved-changes question. */
    val baselineFields: List<Any?> = listOf(name, controlHostId, mainTf, variables.toList())

    /** Whether the draft as edited differs from [baselineFields]. */
    fun hasChanges(): Boolean = listOf(name, controlHostId, mainTf, variables.toList()) != baselineFields
}

/**
 * One Fleet schedule editor's work, seeded from [initial] and, for a new schedule, the
 * Broadcast picks it opened from ([seedTargets], captured at open so rotation cannot
 * silently re-seed it from picks made since).
 */
@Stable
class FleetScheduleDraft(val initial: FleetScheduleEntity, val seedTargets: FleetTargets) {
    val entityId: Int = initial.id
    val key: String = fleetScheduleDraftKey(initial)

    val nameState = mutableStateOf(initial.name)
    var name by nameState
    val scriptIdState = mutableStateOf(initial.scriptId)
    var scriptId by scriptIdState
    val targetsState = mutableStateOf(seedTargets)
    var targets by targetsState
    val repeatState = mutableStateOf(initial.repeat)
    var repeat by repeatState
    val everyMinutesState = mutableStateOf(initial.everyMinutes)
    var everyMinutes by everyMinutesState
    val timeTextState = mutableStateOf(FleetScheduleTiming.formatTime(initial.minuteOfDay))
    var timeText by timeTextState
    val dayOfWeekState = mutableStateOf(initial.dayOfWeek)
    var dayOfWeek by dayOfWeekState
    val notifyState = mutableStateOf(RunNotify.of(initial.notify))
    var notify by notifyState
    val savingState = mutableStateOf(false)
    var saving by savingState
    val errorTextState = mutableStateOf<String?>(null)
    var errorText by errorTextState

    /** Whether the draft as edited differs from the schedule (and seed picks) it opened from. */
    fun isDirty(): Boolean = name != initial.name || scriptId != initial.scriptId ||
        targets != seedTargets || repeat != initial.repeat || everyMinutes != initial.everyMinutes ||
        timeText != FleetScheduleTiming.formatTime(initial.minuteOfDay) ||
        dayOfWeek != initial.dayOfWeek || notify != RunNotify.of(initial.notify)
}

/** The new-token dialog's picks, held across rotation until the token is made or it is dismissed. */
@Stable
class AutomationNewTokenDraft {
    val key: String = KEY

    companion object {
        const val KEY = "automation:new-token"
    }

    val labelState = mutableStateOf("")
    var label by labelState
    val scriptIdState = mutableStateOf<Int?>(null)
    var scriptId by scriptIdState
    val hostIds: SnapshotStateList<Int> = mutableStateListOf()
    val authenticatingState = mutableStateOf(false)
    var authenticating by authenticatingState
    /** Why making the token failed, shown in the dialog that stays open for a retry. */
    val errorTextState = mutableStateOf<String?>(null)
    var errorText by errorTextState
}

/**
 * The edit-token dialog's picks for [initialGrant]: its label and hosts as edited, what
 * it opened from, and whether its save is in flight — the save lives in the ViewModel,
 * so this state is what a rotation (or leaving and returning) finds still showing.
 */
@Stable
class AutomationEditTokenDraft(val initialGrant: AutomationGrantEntity) {
    val grantId: Int = initialGrant.id
    val key: String = "automation:edit-token:$grantId"
    val initialLabel: String = initialGrant.label
    val initialIds: List<Int> = Automation.parseServerIds(initialGrant.serverIds)

    val labelState = mutableStateOf(initialGrant.label)
    var label by labelState
    val hostIds: SnapshotStateList<Int> = mutableStateListOf<Int>().apply { addAll(initialIds) }
    val savingState = mutableStateOf(false)
    var saving by savingState
    val errorTextState = mutableStateOf<String?>(null)
    var errorText by errorTextState

    /** Whether runs with the token show a notification ([RunNotify]). */
    var notify by mutableStateOf(RunNotify.of(initialGrant.notify))

    /** Whether the label (trimmed), the host set or the notifications differ from what the dialog opened from. */
    val changed: Boolean
        get() = label.trim() != initialLabel || hostIds.toSet() != initialIds.toSet() ||
            notify != RunNotify.of(initialGrant.notify)
}
