package com.jetsetslow.omniterm.ui

import androidx.annotation.StringRes
import com.jetsetslow.omniterm.R

/**
 * Which compose-stack actions the Infra screen offers, and what each one must warn before running.
 *
 * This lives apart from `InfraScreen` so the rule is a value rather than a shape buried in a
 * `when` inside a composable. The rule is: anything that changes the host asks first; read-only
 * actions stay one tap. Keeping the button lists and the warnings in one place is what makes that
 * checkable — the audit found `up` (UP -D) and `pull` had drifted out of it, dispatched straight to
 * the daemon with no warning, while every sibling in the same row confirmed and while the
 * *identical* UP -D on a downed stack did confirm.
 *
 * Labels and warning copy are string resources (resolved by the screen, which has them); the
 * action keys are the verbs [com.jetsetslow.omniterm.data.RemoteCommands.dockerComposeAction] takes.
 */

/** Actions that only read from the host. No confirmation — see [stackActionConfirm]. */
val STACK_READ_ONLY_ACTIONS: List<Pair<String, Int>> = listOf(
    "ps" to R.string.stack_action_ps,
    "logs" to R.string.logs,
    "followLogs" to R.string.stack_action_follow,
    "config" to R.string.stack_action_config,
)

/**
 * Verbs that act only on containers that already exist (`ps`, logs, follow, config, down,
 * restart, and their service-level forms). These — and only these — may carry every profile
 * the compose file declares, so a profiled service that is already running stays visible
 * and controllable. A verb that can start something (up, update, force-recreate, pull,
 * build, scale, remove-orphans, a Builder deploy) must never auto-enable a profile:
 * profiles are opt-in, and enabling all of them starts the `[gpu]` variant, the one-shot
 * `[tools]`/`[backup]` service and the `[debug]` admin panel the user meant to keep off.
 * No profile is chosen by default; an explicitly passed set is the user's choice.
 */
val STACK_ALL_PROFILES_ACTIONS: Set<String> = setOf(
    "ps", "logs", "followLogs", "config", "down", "restart",
    "serviceLogs", "serviceRestart", "serviceStop",
)

/** Whether [action] may carry every declared profile (see [STACK_ALL_PROFILES_ACTIONS]). */
fun stackActionEnablesAllProfiles(action: String): Boolean = action in STACK_ALL_PROFILES_ACTIONS

/** Actions that change the host. Every one of these must warn first. */
val STACK_MUTATING_ACTIONS: List<Pair<String, Int>> = listOf(
    "update" to R.string.stack_action_update,
    "build" to R.string.stack_action_build,
    "pull" to R.string.stack_action_pull,
    "up" to R.string.stack_action_up,
    "forceRecreate" to R.string.stack_action_force_recreate,
    "restart" to R.string.restart,
    "down" to R.string.down,
    "removeOrphans" to R.string.stack_action_remove_orphans,
)

/**
 * `down` is the one mutating action with no entry here, because its dialog is not just copy: it
 * carries a "remove orphans too" choice, so the screen routes it to a dedicated dialog instead.
 * It is deliberately the *only* exemption, and `StackActionConfirmTest` holds it to that, so a new
 * action cannot quietly join it.
 */
const val STACK_ACTION_WITH_ITS_OWN_DIALOG = "down"

/**
 * The warning [action] must show: [titleRes] and [messageRes] formatted with the stack name
 * (the up warning's message takes the working directory instead — see [messageArgs]), and the
 * confirm button's [confirmRes].
 */
data class StackActionConfirm(
    @StringRes val titleRes: Int,
    @StringRes val messageRes: Int,
    @StringRes val confirmRes: Int,
    /** The message's `%1$s`: the stack name, except `up`, whose message names the directory it runs from. */
    val messageUsesWorkingDir: Boolean = false,
)

/**
 * The warning [action] must show for [stackName], or null when it needs none.
 *
 * Returns null for read-only actions and for [STACK_ACTION_WITH_ITS_OWN_DIALOG].
 */
fun stackActionConfirm(action: String, stackName: String, workingDir: String): StackActionConfirm? =
    when (action) {
        "update" -> StackActionConfirm(
            R.string.stack_warn_update_title,
            R.string.stack_warn_update_message,
            R.string.stack_action_update,
        )
        "build" -> StackActionConfirm(
            R.string.stack_warn_build_title,
            R.string.stack_warn_build_message,
            R.string.stack_action_build,
        )
        // Same warning as the downed-stack UP -D, which already confirmed. This path is the more
        // disruptive of the two, because containers that are already running get recreated.
        "up" -> StackActionConfirm(
            R.string.stack_warn_up_title,
            R.string.stack_warn_up_message,
            R.string.stack_action_up,
            messageUsesWorkingDir = true,
        )
        // Build confirms for the same reason: it fetches rather than recreates, but it still spends
        // the host's disk and bandwidth.
        "pull" -> StackActionConfirm(
            R.string.stack_warn_pull_title,
            R.string.stack_warn_pull_message,
            R.string.stack_action_pull,
        )
        "forceRecreate" -> StackActionConfirm(
            R.string.stack_warn_force_recreate_title,
            R.string.stack_warn_force_recreate_message,
            R.string.stack_warn_recreate_label,
        )
        "restart" -> StackActionConfirm(
            R.string.stack_warn_restart_title,
            R.string.stack_warn_restart_message,
            R.string.restart,
        )
        // Named the stack like every other warning here. It was the one that did not, which matters
        // most on this screen: the list shows many stacks and the buttons repeat down the page.
        "removeOrphans" -> StackActionConfirm(
            R.string.stack_warn_remove_orphans_title,
            R.string.stack_warn_remove_orphans_message,
            R.string.stack_action_remove_orphans,
        )
        else -> null
    }
