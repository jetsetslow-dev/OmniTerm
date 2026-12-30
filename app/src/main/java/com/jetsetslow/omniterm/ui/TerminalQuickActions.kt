package com.jetsetslow.omniterm.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Splitscreen
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.ViewModule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.OpenAlerts
import com.jetsetslow.omniterm.data.wallClockMs
import com.jetsetslow.omniterm.ui.theme.OmniSpace

/**
 * The terminal header's actions on [session], most used first: as many buttons as the width has room
 * for, and the ⋮ only for the rest. Disconnect is always a button and comes last, behind a divider.
 */
@Composable
internal fun TerminalQuickActions(
    viewModel: AppViewModel,
    session: ShellSession?,
    onLeave: (ShellSession) -> Unit,
    onScripts: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val connected = session?.isConnected == true
    val persistent = session?.persistent == true
    val sideBySide = viewModel.multiSshLayout == MultiSshLayout.SideBySide
    val readOnly = viewModel.terminalReadOnly
    val keepOn = viewModel.isKeepScreenOnEnabled
    val alerts by viewModel.activeAlerts.collectAsStateWithLifecycle()
    val now = wallClockMs()
    val alertCount = if (viewModel.alertsEnabled) alerts.count { OpenAlerts.isFiring(it, now) } else 0

    val actions = buildList {
        add(
            MenuAction(
                stringResource(if (persistent) R.string.leave_tmux_session_resumable else R.string.send_current_session_to_background),
                "term.quick.leave",
                enabled = session != null && (persistent || connected),
                icon = Icons.Filled.Archive,
            ) { session?.let(onLeave) },
        )
        if (viewModel.isMultiSsh) {
            add(
                MenuAction(
                    stringResource(if (sideBySide) R.string.stack_split_panes else R.string.show_split_panes_side_by_side),
                    "term.quick.split",
                    icon = if (sideBySide) Icons.Filled.ViewColumn else Icons.Filled.ViewModule,
                ) { viewModel.multiSshLayout = if (sideBySide) MultiSshLayout.Stacked else MultiSshLayout.SideBySide },
            )
        } else {
            add(
                MenuAction(
                    stringResource(R.string.open_split_terminal),
                    "term.quick.split",
                    enabled = !viewModel.isTerminalConnecting,
                    icon = Icons.Filled.Splitscreen,
                ) { viewModel.enterMultiSsh() },
            )
        }
        // A dropped session that isn't already retrying gets a manual reconnect here, so a
        // stuck/exhausted auto-reconnect can be re-kicked without leaving the terminal view. Not
        // when its tmux session is gone.
        if (session != null && !connected && !session.reconnecting && session.endedExitStatus == null && !session.tmuxSessionMissing) {
            add(
                MenuAction(stringResource(R.string.reconnect_current_session), "term.quick.reconnect", icon = Icons.Filled.Refresh) {
                    viewModel.retrySession(session.id)
                },
            )
        }
        add(
            MenuAction(
                stringResource(if (readOnly) R.string.disable_read_only_terminal_mode else R.string.enable_read_only_terminal_mode),
                "term.quick.readonly",
                icon = if (readOnly) Icons.Filled.Lock else Icons.Filled.LockOpen,
            ) {
                viewModel.updateTerminalReadOnly(!readOnly)
                if (!readOnly) {
                    keyboard?.hide()
                    focusManager.clearFocus(force = true)
                }
            },
        )
        if (viewModel.isMultiSsh) {
            add(
                MenuAction(
                    stringResource(R.string.term_menu_single),
                    "term.quick.single",
                    icon = Icons.Filled.CropSquare,
                    description = stringResource(R.string.return_to_single_terminal),
                ) { viewModel.exitMultiSsh() },
            )
        }
        add(
            MenuAction(
                stringResource(R.string.term_menu_options),
                "term.quick.options",
                enabled = session != null,
                icon = Icons.Filled.Tune,
                description = stringResource(R.string.open_terminal_options),
            ) { session?.let { it.terminalOptionsRequestGeneration++ } },
        )
        add(
            MenuAction(stringResource(R.string.find_in_terminal), "term.quick.find", enabled = session != null, icon = Icons.Filled.Search) {
                session?.let { it.findQuery = it.findQuery ?: "" }
            },
        )
        add(
            MenuAction(
                stringResource(if (keepOn) R.string.term_menu_keep_on else R.string.term_menu_keep_off),
                "term.quick.keepOn",
                icon = Icons.Filled.Lightbulb,
                active = keepOn,
                description = stringResource(if (keepOn) R.string.disable_keep_screen_on else R.string.enable_keep_screen_on),
            ) { viewModel.requestKeepScreenOnToggle() },
        )
        val hostId = session?.serverId?.takeIf { it > 0 }
        add(
            MenuAction(
                stringResource(R.string.alerts),
                "term.quick.alerts",
                icon = Icons.Filled.Notifications,
                description = if (alertCount > 0) stringResource(R.string.open_alerts_popup_active, alertCount) else stringResource(R.string.open_alerts_popup),
            ) { viewModel.openAlertsPopup(hostId) },
        )
        if (hostId != null) {
            add(
                MenuAction(stringResource(R.string.scripts), "term.quick.scripts", icon = Icons.Filled.Code) {
                    onScripts(hostId)
                },
            )
            add(
                MenuAction(stringResource(R.string.port_forwards), "term.quick.portForwards", icon = Icons.Filled.SwapHoriz) {
                    viewModel.portForwardsPopupServerId = hostId
                },
            )
        }
    }
    ShortcutRow(
        listOf(MenuGroup(null, actions)),
        moreTag = "term.quick.more",
        modifier = modifier,
        description = stringResource(R.string.session_actions),
        buttonSize = OmniSpace.compactControl,
        // Available whenever a session exists, also mid-reconnect: it cancels the reconnect and
        // tears the session down.
        last = MenuAction(
            stringResource(R.string.disconnect_current_session),
            "term.disconnect.quick",
            enabled = session != null,
            destructive = true,
            icon = Icons.AutoMirrored.Filled.ExitToApp,
        ) { session?.let { viewModel.requestDisconnectSession(it.id) } },
        dividerTag = "term.quick.divider",
    )
}
