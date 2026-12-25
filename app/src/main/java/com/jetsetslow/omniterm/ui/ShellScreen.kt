package com.jetsetslow.omniterm.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.IconButton
import androidx.compose.ui.graphics.vector.ImageVector
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Splitscreen
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardDoubleArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.ViewModule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.activity.compose.BackHandler
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint as ComposePaint
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import com.jetsetslow.omniterm.data.ssh.HostKeyApprovalRequest
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.compose.runtime.rememberUpdatedState
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.OpenAlerts
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.jumpHostFields
import com.jetsetslow.omniterm.data.term.TermRow
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.data.term.TerminalSnapshot
import com.jetsetslow.omniterm.ui.theme.OmniShapes
import com.jetsetslow.omniterm.ui.theme.OmniSpace
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.ceil
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.TerminalPalette
import com.jetsetslow.omniterm.ui.theme.terminalPalette

/**
 * The sessions open in the background and the saved tmux sessions to resume: every host's, or
 * [srv]'s alone ([TermSessionScope], picked at the top), with a new-session button below that
 * opens the host picker: the header dropdown scopes this list, but never defaults a new
 * session's host.
 */
@Composable
private fun SessionPicker(viewModel: AppViewModel, srv: ServerEntity) {
    val chrome = shellChromePalette()
    val scope = viewModel.termSessionScope
    val sessions = viewModel.activeSessions.inTermScope(scope, srv.id) { it.serverId }
        .sortedByDescending { it.backgroundedAtMs ?: it.startedAtMs }
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val restorableSessions = viewModel.resumableSavedSessions.inTermScope(scope, srv.id) { it.serverId }
        .sortedByDescending { it.backgroundedAt }
    val ageNowMs = rememberSessionAgeClock(active = true)
    var showHostPicker by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(stringResource(R.string.active_sessions), color = chrome.text, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.ui, fontSize = 20.sp)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.tap_a_session_to_resume_or), color = chrome.mutedText, fontSize = 12.sp)
        TermSessionScopeChips(viewModel)
        Spacer(Modifier.height(8.dp))

        if (sessions.isEmpty() && restorableSessions.isEmpty()) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                // This host with none of its own (the list is still the same list, owner 2026-12-08).
                Text(
                    if (scope == TermSessionScope.ThisHost) stringResource(R.string.term_no_sessions_on_host, srv.name) else stringResource(R.string.no_active_sessions),
                    color = chrome.disabledText,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("term.sessions.empty"),
                )
            }
        } else {
            OverflowLazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                items(sessions) { s ->
                    OmniCard(
                        modifier = Modifier.fillMaxWidth().clickable {
                            viewModel.attachSession(s.id)
                        },
                        ) {
                        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(s.serverName, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono)
                                    // This terminal's own way: it keeps the route it was opened with.
                                    TunnelRouteBadge(s.serverId, modifier = Modifier.padding(start = 6.dp), compact = true, use = LiveRoutes.terminal(s.id))
                                }
                                if (s.persistent) {
                                    Text(
                                        displayTmuxSessionName(s.tmuxName),
                                        fontSize = 12.sp,
                                        color = chrome.mutedText,
                                        fontFamily = OmniFonts.mono,
                                    )
                                }
                                SessionAgeLine(s.startedAtMs, s.backgroundedAtMs, ageNowMs, fontSize = 12.sp, color = chrome.mutedText)
                                val ended = s.endedExitStatus
                                Text(
                                    when {
                                        s.isConnected -> stringResource(R.string.session_connected)
                                        s.reconnecting -> stringResource(R.string.session_reconnecting)
                                        ended != null -> stringResource(R.string.session_ended_exit, ended)
                                        else -> s.disconnectError?.let { stringResource(R.string.session_disconnected_because, it) } ?: stringResource(R.string.session_disconnected)
                                    },
                                    fontSize = 12.sp,
                                    color = when {
                                        s.isConnected -> OmniTheme.status.ok
                                        s.reconnecting -> OmniTheme.status.warn
                                        else -> OmniTheme.status.muted
                                    }
                                )
                            }
                            // Manual reconnect for a dropped session whose auto-retry gave up. Not
                            // for one whose tmux session is confirmed gone: there is nothing to
                            // reattach, and the reconnect would return without a word.
                            if (!s.isConnected && !s.reconnecting && s.endedExitStatus == null && !s.tmuxSessionMissing) {
                                IconButton(onClick = { viewModel.retrySession(s.id) }) {
                                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.reconnect), tint = OmniTheme.status.info)
                                }
                            }
                            IconButton(onClick = { viewModel.requestDisconnectSession(s.id) }) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close), tint = OmniTheme.status.error)
                            }
                        }
                    }
                }
                if (restorableSessions.isNotEmpty()) {
                    item {
                        Text(stringResource(R.string.saved_persistent_sessions),
                            color = chrome.mutedText,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = if (sessions.isEmpty()) 0.dp else 8.dp)
                        )
                    }
                    uniqueItems(restorableSessions, key = { "${it.serverId}/${it.tmuxName}" }) { s ->
                        OmniCard(
                            modifier = Modifier.fillMaxWidth().clickable {
                                viewModel.resumePersistentSession(s.serverId, s.tmuxName)
                            },
                            ) {
                            Row(
                                Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(s.serverName, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono)
                                    Text(
                                        displayTmuxSessionName(s.tmuxName),
                                        fontSize = 12.sp,
                                        color = chrome.mutedText,
                                        fontFamily = OmniFonts.mono,
                                    )
                                    SessionAgeLine(s.createdAt, s.backgroundedAt, ageNowMs, fontSize = 12.sp, color = chrome.mutedText)
                                    Text(stringResource(R.string.tap_to_reattach_tmux_session), fontSize = 12.sp, color = OmniTheme.status.warn)
                                }
                                IconButton(
                                    onClick = { viewModel.requestRemoveSavedSession(s.serverId, s.tmuxName) },
                                    modifier = Modifier.size(48.dp).testTag("term.savedSession.remove.${s.serverId}.${s.tmuxName}"),
                                ) {
                                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.remove_saved_session), tint = OmniTheme.status.error, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { showHostPicker = true },
            modifier = Modifier.fillMaxWidth(),
            colors = statusButtonColors(OmniTheme.status.info)
        ) {
            Text(stringResource(R.string.new_session_choose_host), fontWeight = FontWeight.Bold)
        }
    }
    if (showHostPicker) NewSessionHostPicker(viewModel) { showHostPicker = false }
}

/** A quiet action with its icon, for a list of them in a dialog. */
@Composable
private fun IconTextButton(icon: ImageVector, label: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 8.dp),
        modifier = Modifier.heightIn(min = 48.dp).testTag(tag),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

/** Term's choice of whose sessions its list shows: All hosts or This host ([TermSessionScope]). */
@Composable
private fun TermSessionScopeChips(viewModel: AppViewModel, modifier: Modifier = Modifier) {
    val scope = viewModel.termSessionScope
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier) {
        for ((choice, label) in listOf(TermSessionScope.All to R.string.term_sessions_all_hosts, TermSessionScope.ThisHost to R.string.term_sessions_this_host)) {
            FilterChip(
                selected = scope == choice,
                onClick = { viewModel.updateTermSessionScope(choice) },
                label = { Text(stringResource(label), fontSize = 12.sp) },
                modifier = Modifier.testTag("term.scope.${choice.settingValue}"),
            )
        }
    }
}

private val TerminalTextStyle = TextStyle(
    fontFamily = OmniFonts.mono,
    fontSize = 14.sp,
    lineHeight = 16.sp,
    letterSpacing = 0.sp,
)

private data class ShellChromePalette(
    val background: Color,
    val bar: Color,
    val paneBackground: Color,
    val paneHeader: Color,
    val paneHeaderFocused: Color,
    val keyBackground: Color,
    val keyCap: Color,
    val keyText: Color,
    val text: Color,
    val mutedText: Color,
    val disabledText: Color,
    val border: Color,
    val keyEdge: Color,
    val latched: Color,
    val onLatched: Color,
    val latchedEdge: Color,
    /** Stronger fill for a modifier latched (double-tapped) on, vs merely armed for one key. */
    val latchedStrong: Color,
    val onLatchedStrong: Color,
    val actionBackground: Color,
)

@Composable
private fun shellChromePalette(): ShellChromePalette {
    val scheme = MaterialTheme.colorScheme
    // Console: the session bar and the key row sit on the page (bars = background); keys are one
    // tone up with a hairline, quiet, and a latched modifier takes the accent's container.
    return ShellChromePalette(
        background = scheme.background,
        bar = scheme.surface,
        paneBackground = scheme.background,
        paneHeader = scheme.surfaceContainer,
        paneHeaderFocused = scheme.surfaceContainerHigh,
        keyBackground = scheme.surface,
        keyCap = scheme.surfaceContainerHigh,
        keyText = scheme.onSurface,
        text = scheme.onSurface,
        mutedText = scheme.onSurfaceVariant,
        disabledText = scheme.onSurfaceVariant.copy(alpha = 0.58f),
        border = scheme.outline,
        keyEdge = scheme.outlineVariant,
        latched = scheme.primaryContainer,
        onLatched = scheme.onPrimaryContainer,
        latchedEdge = scheme.primary,
        latchedStrong = scheme.primary,
        onLatchedStrong = scheme.onPrimary,
        actionBackground = scheme.surfaceContainerHighest,
    )
}

/**
 * Recover the ANSI-16 index from a cell's resolved ARGB, or -1 if the colour didn't come from the
 * base palette (cube/truecolour). Cells store resolved ints, so this value scan is how the renderer
 * re-themes the base colours. 16-entry linear scan: allocation-free for the per-span hot path.
 */
private fun ansi16Index(argb: Int): Int {
    for (i in 0..15) if (TerminalEmulator.PALETTE_256[i] == argb) return i
    return -1
}

@Composable
private fun currentTerminalPalette(key: String): TerminalPalette =
    terminalPalette(key, OmniTheme.kind, MaterialTheme.colorScheme)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShellScreen(viewModel: AppViewModel) {
    TerminalTypingPicker(viewModel)
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    val chrome = shellChromePalette()
    val scheme = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val currentSession = viewModel.currentSession
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    // OSC 10/11 color queries (TerminalEmulator.colorQueryResponder): every active session's
    // emulator answers with the colors this theme actually draws, so a background session (not
    // just the visible pane) replies correctly. Keyed on the palette's resolved background /
    // foreground colors and the active session ids — currentTerminalPalette rebuilds the
    // palette object per recomposition, so keying on it would re-arm on every recomposition —
    // which covers both a theme switch and a newly opened session. The responder captures only
    // those two ints: when a session leaves the list, its emulator (and the lambda it holds) is
    // dropped with it, so no clearing on dispose is needed to avoid retaining a dead session.
    val colorQueryPalette = currentTerminalPalette(viewModel.terminalTheme)
    val colorQueryBgArgb = colorQueryPalette.background.toArgb()
    val colorQueryFgArgb = colorQueryPalette.foreground.toArgb()
    val sessionsForColorQueries = viewModel.activeSessions.toList()
    // OSC 52 clipboard sets (TerminalEmulator.clipboardSetResponder): installed in the same
    // session-id-keyed effect below, for every active session alike — plain SSH shells,
    // QuickConnect and multi-pane sessions sit in activeSessions next to persistent tmux
    // ones, and nothing here gates on session type. OSC 52 queries are never answered, so
    // the remote cannot read the phone clipboard back. Two properties matter here:
    // (1) the gate — the responder is installed only when clipboardSyncFromHost is on,
    // and the setting is an effect key, so turning it off clears every responder to null
    // (sets then drop whole in the emulator) and turning it on reinstalls them; the
    // ViewModel applies the same gate on save/load for sessions existing while this
    // screen is not composed.
    // (2) the writer is process-scoped (TerminalSessionManager.osc52Responder: its own
    // scope + application-context ClipboardManager, toast only after the write lands),
    // NOT this composition's copy helper — a responder capturing a composition scope
    // vanishes with the screen, which used to swallow background-session sets silently
    // while the user was on another tab.
    val clipboardSyncFromHost = viewModel.clipboardSyncFromHost
    // Until the startup settings read lands, clipboardSyncFromHost is still its
    // default (on) on a recreated ViewModel: applying the gate then would briefly
    // re-enable sync the user turned off. The read applies the stored value itself.
    val securitySettingsLoaded = viewModel.securitySettingsLoaded
    SafeLaunchedEffect(
        colorQueryBgArgb,
        colorQueryFgArgb,
        sessionsForColorQueries.map { it.id },
        clipboardSyncFromHost,
        securitySettingsLoaded,
    ) {
        sessionsForColorQueries.forEach { session ->
            session.emulator.colorQueryResponder = { background ->
                if (background) colorQueryBgArgb else colorQueryFgArgb
            }
        }
        if (securitySettingsLoaded) TerminalSessionManager.applyClipboardSyncGate(clipboardSyncFromHost)
    }
    // The header identifies exactly the focused terminal. Do not fall back to the other split pane
    // when the focused pane is empty; that made the top host name actively misleading.
    val headerSession = if (viewModel.isMultiSsh) {
        viewModel.multiSshPaneSession(viewModel.multiSshFocusedPane)
    } else {
        currentSession
    }
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val onlineServers = servers.filter { viewModel.isPickableHost(it) }
    // Offline hosts are hidden here like on the other live tabs, except the one the user picked
    // themselves: it keeps its connect card, whose Connect offers "Connect anyway", and the host
    // bar marks it offline. Forcing SSH to any other offline host is done from the Hosts tab's
    // connect button, which warns first. A host with an active/connecting session stays visible
    // even if its probe drops to offline (reconnect UX), and existing sessions keep the screen
    // alive so the session picker stays reachable when every host is offline at once.
    // A Quick connect, Telnet or serial session is no saved host; it stands for itself, and keeps
    // the session picker reachable when no saved host is online (or none exists).
    // The host shown stays when it goes offline: Connect must never quietly point at another host.
    var shownHostId by rememberSaveable { mutableStateOf<Int?>(null) }
    // The user's pick outlives the app's fallbacks on other screens (Monitor, Files), so coming back
    // here shows it again rather than whichever host those screens moved to.
    val picked = servers.find { it.id == viewModel.userPickedServerId }
    val srv = headerSession?.let { s -> servers.find { it.id == s.serverId } ?: s.unsavedHost }
        // A failed connect shows on its own host's card, offline as such a host often is, not on
        // the first online host's view in its place.
        ?: viewModel.selectedServer?.takeIf { viewModel.hasOwnConnectError(it.id) }
        ?: picked
        ?: servers.find { it.id == viewModel.selectedServerId && (viewModel.isPickableHost(it) || it.id == shownHostId) }
        ?: onlineServers.firstOrNull()
        ?: viewModel.selectedServer.takeIf {
            viewModel.activeSessions.isNotEmpty() ||
                viewModel.restorablePersistentSessions.isNotEmpty() ||
                viewModel.isTerminalConnecting ||
                viewModel.terminalConnectError != null
        }
        ?: viewModel.activeSessions.firstNotNullOfOrNull { it.unsavedHost }
    // Quick connect is hosted here rather than inside a branch below, so it stays mounted whether
    // the screen is showing a host, the session picker, or the no-hosts empty state. The
    // entitlement is re-checked at render time, not just at the entry points, so an unlock that
    // lapses while the sheet is open takes the sheet away with it.
    if (viewModel.quickConnectSheetOpen && viewModel.isQuickConnectAvailable) QuickConnectSheet(viewModel)
    if (viewModel.telnetSheetOpen && viewModel.isQuickConnectAvailable) TelnetConnectDialog(viewModel)
    if (viewModel.serialSheetOpen && viewModel.isQuickConnectAvailable) SerialConnectDialog(viewModel)
    // Held up here, not in the header: the header leaves the screen while typing in landscape, and
    // the popup and its typed command must not go with it. Looked up by id so the status stays live.
    var scriptsPopupHostId by rememberSaveable { mutableStateOf<Int?>(null) }
    servers.find { it.id == scriptsPopupHostId }?.let { host ->
        ToolPopup(stringResource(R.string.scripts), "term.scriptsPopup", onDismiss = { scriptsPopupHostId = null }) {
            Box(Modifier.fillMaxWidth().fillMaxHeight()) { QuickScriptsMonitorTab(viewModel, host) }
        }
    }

    if (srv == null) {
        Box(Modifier.fillMaxSize().background(chrome.background), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                Text(
                    if (servers.isEmpty()) {
                        stringResource(R.string.add_a_server_first)
                    } else {
                        stringResource(R.string.no_online_hosts_offline_connect_via_hosts)
                    },
                    color = chrome.mutedText,
                    fontFamily = OmniFonts.mono,
                    textAlign = TextAlign.Center,
                )
                // With no saved hosts at all this is the only way out of this screen, so it must be
                // offered here and not only from the header chips that need a selected host. Absent
                // on the free build, where every host must go through the saved list.
                if (viewModel.isQuickConnectAvailable) {
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(onClick = { viewModel.quickConnectSheetOpen = true }) {
                        Icon(Icons.Filled.FlashOn, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.quick_connect_don_t_save))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { viewModel.telnetSheetOpen = true }) { Text(stringResource(R.string.telnet_menu)) }
                        TextButton(onClick = { viewModel.openSerialSheet() }) { Text(stringResource(R.string.usb_serial_menu)) }
                    }
                }
            }
        }
        return
    }
    // Keep the VM selection on the host shown here so Connect / NEW / split-pane actions target
    // exactly what's displayed (the displayed host can differ when the selected one went offline).
    SafeLaunchedEffect(srv.id, headerSession?.id) {
        shownHostId = srv.id
        if (headerSession == null && !viewModel.isTerminalConnecting && srv.id > 0 && viewModel.selectedServerId != srv.id) {
            viewModel.selectServerAutomatically(srv.id)
        }
    }

    val body = when {
        // Split view takes priority: it manages its own connecting/empty panes, so it stays
        // mounted even while one pane is mid-connect.
        viewModel.isMultiSsh -> TermBody.Split
        viewModel.isTerminalConnecting -> TermBody.Connecting
        currentSession != null -> TermBody.Terminal
        // Every host's sessions by default (owner, 2026-12-01); with This host picked, the same list
        // with the shown host's own, even none (owner, 2026-12-08: "should be replicated when
        // selecting this host"). The connect card is for when no host has a session.
        termHasSessions(viewModel) -> TermBody.Sessions
        else -> TermBody.ConnectCard
    }

    // A keyboard on a low screen leaves the terminal no room for a line of output: the host bar
    // steps aside as it already does in landscape while typing.
    val compactIme = typingInLandscape() || (WindowInsets.isImeVisible && screenIsLow())
    Column(
        Modifier
            .fillMaxSize()
            .background(chrome.background)
            // Status bar is handled by the app bar above; only lift the key bar above the keyboard.
            .imePadding(),
    ) {
        if (TerminalSessionManager.keepAliveServiceFailed) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.keep_alive_service_failed),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { TerminalSessionManager.dismissKeepAliveServiceFailure() }) {
                    Text(stringResource(R.string.dismiss), fontSize = 11.sp)
                }
            }
        }
        if (viewModel.isTerminalConnecting && viewModel.isMultiSsh) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(viewModel.terminalConnectionPhase), Modifier.weight(1f), color = OmniTheme.status.info)
                TextButton(onClick = { viewModel.cancelConnect() }) { Text(stringResource(R.string.cancel)) }
            }
        }
        // The connect card shows a failed connect itself, with its own Retry and Dismiss; this row is
        // for the views without one (a session list, a live terminal, split view).
        if (!viewModel.isTerminalConnecting && body != TermBody.ConnectCard) {
            viewModel.terminalConnectError?.let { error ->
                Column(Modifier.fillMaxWidth().padding(8.dp)) {
                    Text(error, Modifier.fillMaxWidth().heightIn(max = 90.dp).verticalScrollWithIndicators(rememberScrollState()), color = OmniTheme.status.error)
                    Row {
                        TextButton(onClick = { viewModel.retryTerminalConnectError() }) { Text(stringResource(R.string.retry)) }
                        TextButton(onClick = { viewModel.dismissTerminalConnectError() }) { Text(stringResource(R.string.dismiss)) }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            Box(Modifier.fillMaxSize()) {
                // The overlaid header is now two rows (host info + action chips), so its height is
                // measured rather than hardcoded — the terminal starts exactly below it.
                val density = LocalDensity.current
                var headerHeight by remember(compactIme) { mutableStateOf(if (compactIme) 0.dp else 64.dp) }
                Box(Modifier.fillMaxSize().padding(top = headerHeight)) {
                    when (body) {
                        TermBody.Split -> MultiSshTerminalView(viewModel, confirm)
                        TermBody.Connecting -> ConnectingView(viewModel.terminalConnectionPhase) { viewModel.cancelConnect() }
                        TermBody.Terminal -> ActiveTerminal(viewModel, confirm)
                        TermBody.Sessions -> SessionPicker(viewModel, srv)
                        TermBody.ConnectCard -> ConnectPrompt(srv, viewModel)
                    }
                }
                if (!compactIme) ServerSelectorBar(
                    viewModel = viewModel,
                    // Offline hosts are hidden from the picker, except the one shown here, marked
                    // offline: force-connect is otherwise on the Hosts tab.
                    onlineOnly = true,
                    alsoOffer = { it.id == srv.id },
                    overrideServer = headerSession?.let { s -> servers.find { it.id == s.serverId } ?: s.unsavedHost } ?: srv,
                    subtitle = headerSession?.let { unsavedSessionSubtitle(it, profiles) },
                    // The shown terminal's own way, not the host's other connections'.
                    routeUse = headerSession?.let { LiveRoutes.terminal(it.id) },
                    onServerChange = {
                        val newServerId = viewModel.selectedServerId
                        if (headerSession != null && headerSession.serverId != newServerId) {
                            val persistent = headerSession.persistent
                            confirm.ask(
                                title = if (persistent) confirm.str(R.string.leave_session_resumable) else confirm.str(R.string.send_session_to_background),
                                message = if (persistent) {
                                    "OmniTerm will detach from this terminal while its tmux session keeps running on the host."
                                } else {
                                    "OmniTerm will keep the SSH session active while you switch hosts. This may increase battery consumption."
                                },
                                confirmLabel = if (persistent) confirm.str(R.string.leave_resumable) else confirm.str(R.string.send_to_background),
                                destructive = false,
                            ) {
                                viewModel.leaveOrBackgroundSession(headerSession.id)
                                val existingSession = viewModel.activeSessions.find { it.serverId == newServerId && it.isConnected }
                                if (existingSession != null) {
                                    if (viewModel.isMultiSsh) {
                                        viewModel.assignMultiSshPane(viewModel.multiSshFocusedPane, existingSession.id)
                                    } else {
                                        viewModel.attachSession(existingSession.id)
                                    }
                                } else {
                                    viewModel.connectTerminal()
                                }
                            }
                        } else if (headerSession == null && viewModel.isTerminalConnecting) {
                            // No session yet: the bar stays live during the connect, so follow the
                            // pick instead of letting the header name one host while the connect
                            // keeps its original one (its failure would be kept under that host).
                            viewModel.cancelConnect()
                            viewModel.connectTerminal()
                        }
                    },
                    allowSplitSelection = viewModel.isMultiSsh,
                    onOpenSplit = viewModel::openMultiSshForServers,
                    // TERM · CURRENT (P1 · FOCUSED in split view) goes on the detail line, so the
                    // host's name has the first line to itself, chevron aside.
                    detailContent = {
                        Text(
                            (if (viewModel.isMultiSsh) "P${viewModel.multiSshFocusedPane}" else stringResource(R.string.term)) +
                                " · " +
                                (if (viewModel.isMultiSsh) stringResource(R.string.focused) else stringResource(R.string.current)),
                            color = chrome.text,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = OmniFonts.mono,
                            maxLines = 1,
                        )
                    },
                    trailingContent = {
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.switch_host), tint = chrome.mutedText)
                    },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .zIndex(1f)
                        .background(chrome.bar)
                        .onGloballyPositioned { headerHeight = with(density) { it.size.height.toDp() } },
                    // Second row: the action chips previously sat inline and squeezed the
                    // name/user@host/latency text into ellipsis on narrow screens.
                    secondRowContent = {
                        // Direction A: one session bar — the picker stays visible. Quick
                        // actions are the single home for Disconnect, Leave/Background,
                        // Split, Read-only and Reconnect (owner, 2026-12-12, no
                        // duplication), carrying the exact content descriptions the old
                        // menu items had (tests drive those descriptions). The ⋮ menu
                        // keeps only Terminal options, Keep screen on, Scripts and Alerts
                        // (plus Return to single terminal in split view). The quick row
                        // scrolls horizontally rather than squeezing the host line, which
                        // is a separate row in ServerSelectorBar and unaffected.
                        // In split view every session action must target the *focused pane's*
                        // session — currentSession can be the other pane (or a background session),
                        // and Disconnect/Background/Reconnect acting on it silently hit the wrong terminal.
                        val actionSession =
                            if (viewModel.isMultiSsh) viewModel.multiSshPaneSession(viewModel.multiSshFocusedPane)
                            else currentSession
                        val connected = actionSession?.isConnected == true
                        val reconnecting = actionSession?.reconnecting == true
                        val persistent = actionSession?.persistent == true
                        var showSessionMenu by remember { mutableStateOf(false) }
                        val keepScreenOnDescription = stringResource(
                            if (viewModel.isKeepScreenOnEnabled) R.string.disable_keep_screen_on else R.string.enable_keep_screen_on,
                        )
                        TerminalOpenPicker(viewModel, actionSession, modifier = Modifier.widthIn(min = 56.dp, max = 120.dp))
                        Row(
                            modifier = Modifier.weight(1f).horizontalScrollWithIndicators(rememberScrollState(), arrowStrip = true),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CompactIconButton(
                                onClick = { actionSession?.let { confirm.askLeaveOrBackgroundSession(viewModel, it) } },
                                modifier = Modifier.testTag("term.quick.leave"),
                                enabled = actionSession != null && (persistent || connected),
                            ) {
                                Icon(
                                    Icons.Filled.Archive,
                                    contentDescription = if (persistent) {
                                        stringResource(R.string.leave_tmux_session_resumable)
                                    } else {
                                        stringResource(R.string.send_current_session_to_background)
                                    },
                                )
                            }
                            if (viewModel.isMultiSsh) {
                                CompactIconButton(
                                    onClick = {
                                        viewModel.multiSshLayout =
                                            if (viewModel.multiSshLayout == MultiSshLayout.SideBySide) MultiSshLayout.Stacked
                                            else MultiSshLayout.SideBySide
                                    },
                                    modifier = Modifier.testTag("term.quick.split"),
                                ) {
                                    Icon(
                                        if (viewModel.multiSshLayout == MultiSshLayout.SideBySide) Icons.Filled.ViewColumn else Icons.Filled.ViewModule,
                                        contentDescription = if (viewModel.multiSshLayout == MultiSshLayout.SideBySide) {
                                            stringResource(R.string.stack_split_panes)
                                        } else {
                                            stringResource(R.string.show_split_panes_side_by_side)
                                        },
                                    )
                                }
                            } else {
                                CompactIconButton(
                                    onClick = { viewModel.enterMultiSsh() },
                                    modifier = Modifier.testTag("term.quick.split"),
                                    enabled = !viewModel.isTerminalConnecting,
                                ) {
                                    Icon(
                                        Icons.Filled.Splitscreen,
                                        contentDescription = stringResource(R.string.open_split_terminal),
                                    )
                                }
                            }
                            CompactIconButton(
                                onClick = {
                                    val newReadOnly = !viewModel.terminalReadOnly
                                    viewModel.updateTerminalReadOnly(newReadOnly)
                                    if (newReadOnly) {
                                        keyboard?.hide()
                                        focusManager.clearFocus(force = true)
                                    }
                                },
                                modifier = Modifier.testTag("term.quick.readonly"),
                            ) {
                                Icon(
                                    if (viewModel.terminalReadOnly) Icons.Filled.Lock else Icons.Filled.LockOpen,
                                    contentDescription = if (viewModel.terminalReadOnly) {
                                        stringResource(R.string.disable_read_only_terminal_mode)
                                    } else {
                                        stringResource(R.string.enable_read_only_terminal_mode)
                                    },
                                )
                            }
                            // A dropped session that isn't already retrying gets a manual reconnect
                            // here, so a stuck/exhausted auto-reconnect can be re-kicked without
                            // leaving the terminal view. Not when its tmux session is gone.
                            if (actionSession != null && !connected && !reconnecting && actionSession.endedExitStatus == null && !actionSession.tmuxSessionMissing) {
                                CompactIconButton(
                                    onClick = { viewModel.retrySession(actionSession.id) },
                                    modifier = Modifier.testTag("term.quick.reconnect"),
                                ) {
                                    Icon(
                                        Icons.Filled.Refresh,
                                        contentDescription = stringResource(R.string.reconnect_current_session),
                                    )
                                }
                            }
                            VerticalDivider(
                                modifier = Modifier.padding(horizontal = 6.dp).height(20.dp).testTag("term.quick.divider"),
                                color = chrome.border,
                            )
                            // Disconnect is ALWAYS available whenever a session exists — including
                            // mid-reconnect (it cancels any in-flight reconnect and tears the
                            // session down). It comes last, after the harmless actions.
                            CompactIconButton(
                                onClick = { actionSession?.let { viewModel.requestDisconnectSession(it.id) } },
                                modifier = Modifier.testTag("term.disconnect.quick"),
                                enabled = actionSession != null,
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ExitToApp,
                                    contentDescription = stringResource(R.string.disconnect_current_session),
                                    tint = OmniTheme.status.error,
                                )
                            }
                        }
                        Box {
                            CompactIconButton(onClick = { showSessionMenu = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.session_actions))
                            }
                            OverflowDropdownMenu(
                                expanded = showSessionMenu,
                                onDismissRequest = { showSessionMenu = false },
                            ) {
                                fun dismiss() {
                                    showSessionMenu = false
                                }
                                // Collected here so alert emissions only recompose the open
                                // menu, not the whole header, and the count is fresh on open.
                                val alerts by viewModel.activeAlerts.collectAsStateWithLifecycle()
                                val visibleAlertCount = if (viewModel.alertsEnabled) {
                                    val nowMs = System.currentTimeMillis()
                                    alerts.count { OpenAlerts.isFiring(it, nowMs) }
                                } else {
                                    0
                                }
                                if (viewModel.isMultiSsh) {
                                    val singleDesc = stringResource(R.string.return_to_single_terminal)
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.term_menu_single)) },
                                        onClick = {
                                            dismiss()
                                            viewModel.exitMultiSsh()
                                        },
                                        modifier = Modifier.semantics { contentDescription = singleDesc },
                                    )
                                }
                                val openOptionsDesc = stringResource(R.string.open_terminal_options)
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.term_menu_options)) },
                                    enabled = actionSession != null,
                                    onClick = {
                                        dismiss()
                                        actionSession?.terminalOptionsRequestGeneration++
                                    },
                                    modifier = Modifier.semantics { contentDescription = openOptionsDesc },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (viewModel.isKeepScreenOnEnabled) R.string.term_menu_keep_on else R.string.term_menu_keep_off)) },
                                    onClick = {
                                        dismiss()
                                        viewModel.requestKeepScreenOnToggle()
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription = keepScreenOnDescription
                                    },
                                )
                                // Scripts run on a saved host: an ad-hoc session (negative id) has
                                // no saved host behind it.
                                if (srv.id > 0) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.scripts)) },
                                        onClick = {
                                            dismiss()
                                            scriptsPopupHostId = srv.id
                                        },
                                    )
                                }
                                // Forwards belong to a saved host: an ad-hoc session (negative id) has none.
                                if (srv.id > 0) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.port_forwards)) },
                                        onClick = {
                                            dismiss()
                                            viewModel.portForwardsPopupServerId = srv.id
                                        },
                                    )
                                }
                                if (srv.id > 0) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.alerts)) },
                                        onClick = {
                                            dismiss()
                                            viewModel.openAlertsPopup(srv.id)
                                        },
                                        modifier = Modifier.semantics {
                                            contentDescription = if (visibleAlertCount > 0) "Open alerts popup, $visibleAlertCount active" else "Open alerts popup"
                                        },
                                    )
                                }
                            }
                        }
                    }
                )
            }
        }

        // The JuiceSSH-style special-key accessory bar sits directly above the keyboard. In split
        // view it targets the focused pane (input routing already follows the focused session).
        val keyBarSession = if (viewModel.isMultiSsh) viewModel.multiSshPaneSession(viewModel.multiSshFocusedPane) else currentSession
        // Measured also without keys, as 0: the floating alerts button keeps clear of them.
        Box(Modifier.fillMaxWidth().onSizeChanged { viewModel.terminalKeysHeightPx = it.height }) {
            if (keyBarSession?.isConnected == true) {
                if (viewModel.terminalReadOnly) TerminalReadOnlyNavigationBar(viewModel)
                else TerminalKeyBar(viewModel, compact = compactIme)
            }
        }
    }

    viewModel.hostKeyChangedServer?.let { changedSrv ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissHostKeyChangedDialog() },
            title = { Text(stringResource(R.string.host_key_changed), color = MaterialTheme.colorScheme.error) },
            text = {
                Text(
                    stringResource(R.string.the_ssh_host_key_for_has, HostDisplay.host(changedSrv)),
                    modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.removeTrustedKeyAndRetry(changedSrv) }) {
                    Text(stringResource(R.string.remove_reconnect), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissHostKeyChangedDialog() }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    // The first-connect "Trust This Server?" dialog is rendered globally by MainAppScreen (see
    // HostKeyApprovalDialog below) so approvals triggered from Test Connection, telemetry probes,
    // or any other tab are visible no matter which screen is on top.
}

/** How long a question that took another's place on screen cannot be agreed to. */
private const val REPLACED_QUESTION_MS = 1_000L

/**
 * False for a moment when [question] appears where another was less than that moment ago: a tap on its
 * way to the one that left (its time was up, its connection was cancelled) must not agree to this one.
 * Call it also while there is no question.
 */
@Composable
private fun canAnswer(question: Any?): Boolean {
    var nothingBefore by remember { mutableStateOf(true) }
    var settled by remember { mutableStateOf<Any?>(null) }
    SafeLaunchedEffect(question) {
        if (question == null || !nothingBefore) delay(REPLACED_QUESTION_MS)
        settled = question
        nothingBefore = question == null
    }
    return nothingBefore || settled === question
}

/**
 * First-connect SSH host key approval. Hosted by MainAppScreen so it appears over every screen
 * and dialog — a connection blocked on approval would otherwise spin forever whenever the user
 * isn't on the terminal tab (e.g. Test Connection inside the Add Server sheet).
 */
@Composable
fun HostKeyApprovalDialog(viewModel: AppViewModel) =
    HostKeyApprovalDialog(viewModel.pendingHostKeyApproval) { approved, request -> viewModel.approveHostKey(approved, request) }

@Composable
internal fun HostKeyApprovalDialog(request: HostKeyApprovalRequest?, onAnswer: (Boolean, HostKeyApprovalRequest) -> Unit) {
    val canTrust = canAnswer(request)
    val req = request ?: return
    AlertDialog(
        onDismissRequest = { onAnswer(false, req) },
        title = { Text(stringResource(R.string.trust_this_server)) },
        text = {
            OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.a_new_ssh_host_key_was))
                // Deliberately NOT routed through HostDisplay: the user is authenticating this
                // specific host against its fingerprint, so masking the identity would defeat the
                // security decision being asked of them. Selectable, as in Flutter, so the host,
                // fingerprint and command can be copied to compare them elsewhere.
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(req.host, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                }
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.key_type, req.keyType), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(
                        req.fingerprint,
                        fontSize = 11.sp,
                        fontFamily = OmniFonts.mono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.verify_this_fingerprint_matches_the_server),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Concrete verification path for users who don't already know how: print the
                // same SHA256 fingerprint on the server's own console and compare.
                val keyFile = when {
                    req.keyType.contains("ed25519", ignoreCase = true) -> "ssh_host_ed25519_key.pub"
                    req.keyType.contains("ecdsa", ignoreCase = true) -> "ssh_host_ecdsa_key.pub"
                    req.keyType.contains("rsa", ignoreCase = true) -> "ssh_host_rsa_key.pub"
                    else -> "ssh_host_*_key.pub"
                }
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(
                        stringResource(R.string.how_to_verify_on_the_server, keyFile),
                        fontSize = 11.sp,
                        fontFamily = OmniFonts.mono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(true, req) }, enabled = canTrust) {
                Text(stringResource(R.string.trust_connect))
            }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(false, req) }) {
                Text(stringResource(R.string.reject))
            }
        },
    )
}


/**
 * A host's sign-in questions beyond the saved password: a one-time code, a new password. Hosted by
 * MainAppScreen with the host key dialog, since Test connection and Files ask them too.
 */
@Composable
fun InteractiveAuthDialog(viewModel: AppViewModel) {
    val pending = viewModel.pendingInteractiveAuth ?: return
    val prompts = pending.request.prompts
    val answers = remember(pending) { prompts.map { mutableStateOf("") } }
    val firstField = remember(pending) { FocusRequester() }
    val submit = { viewModel.answerInteractiveAuth(answers.map { it.value }) }
    SafeLaunchedEffect(pending) { runCatching { firstField.requestFocus() } }
    AlertDialog(
        onDismissRequest = { viewModel.answerInteractiveAuth(null) },
        title = { Text(stringResource(R.string.sign_in_to, pending.hostName)) },
        text = {
            OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                pending.request.name.takeIf { it.isNotBlank() }?.let { Text(it, fontWeight = FontWeight.Bold) }
                pending.request.instruction.takeIf { it.isNotBlank() }?.let {
                    Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                prompts.forEachIndexed { i, prompt ->
                    val last = i == prompts.lastIndex
                    val answerModifier = Modifier
                        .fillMaxWidth()
                        .testTag("interactiveAuth.answer.$i")
                        .let { if (i == 0) it.focusRequester(firstField) else it }
                    if (prompt.echo) {
                        OutlinedTextField(
                            value = answers[i].value,
                            onValueChange = { answers[i].value = it },
                            label = { Text(prompt.text.trim().removeSuffix(":")) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Text,
                                imeAction = if (last) ImeAction.Done else ImeAction.Next,
                            ),
                            keyboardActions = KeyboardActions(onDone = { submit() }),
                            modifier = answerModifier,
                        )
                    } else {
                        // Done submits; Next moves on, as the keyboard does by itself.
                        OmniSecretField(
                            value = answers[i].value,
                            onValueChange = { answers[i].value = it },
                            label = { Text(prompt.text.trim().removeSuffix(":")) },
                            imeAction = if (last) ImeAction.Done else ImeAction.Next,
                            onImeAction = if (last) submit else null,
                            modifier = answerModifier,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = submit, modifier = Modifier.testTag("interactiveAuth.signIn")) {
                Text(stringResource(R.string.sign_in))
            }
        },
        dismissButton = {
            TextButton(onClick = { viewModel.answerInteractiveAuth(null) }, modifier = Modifier.testTag("interactiveAuth.cancel")) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}


/** The header's leave/background confirmation, shared by the main header and each split pane's chip. */
private fun ConfirmController.askLeaveOrBackgroundSession(viewModel: AppViewModel, session: ShellSession) {
    val persistent = session.persistent
    ask(
        title = if (persistent) str(R.string.leave_session_resumable) else str(R.string.send_session_to_background),
        message = if (persistent) {
            "OmniTerm will detach and close this local SSH connection. The tmux session and anything running inside it stay available to resume."
        } else {
            "OmniTerm will keep the SSH session active in the background. This may increase battery consumption."
        },
        confirmLabel = if (persistent) str(R.string.leave_resumable) else str(R.string.send_to_background),
        destructive = false,
    ) {
        viewModel.leaveOrBackgroundSession(session.id)
    }
}

/**
 * A clock that re-reads the current time once a minute while [active], for session ages. Session
 * ages have minute resolution, so ticking faster would only cost recompositions; when the menu is
 * closed the clock stops entirely.
 */
/** What the Term screen shows below its header. */
private enum class TermBody { Split, Connecting, Terminal, Sessions, ConnectCard }

/** Whether any host has a session for Term's list, which then shows under either [TermSessionScope]. */
private fun termHasSessions(viewModel: AppViewModel): Boolean =
    viewModel.activeSessions.isNotEmpty() || viewModel.resumableSavedSessions.isNotEmpty()

@Composable
private fun rememberSessionAgeClock(active: Boolean): Long =
    produceState(initialValue = System.currentTimeMillis(), active) {
        while (active) {
            value = System.currentTimeMillis()
            delay(60_000L)
        }
    }.value

/**
 * Top-level session switcher. It replaces the ambiguous NEW-only action with one place to attach a
 * background session, resume a saved tmux session, or deliberately create a fresh terminal.
 */
@Composable
internal fun TerminalOpenPicker(
    viewModel: AppViewModel,
    currentSession: ShellSession?,
    modifier: Modifier = Modifier,
) {
    val chrome = shellChromePalette()
    val scheme = MaterialTheme.colorScheme
    val focusedPane = viewModel.multiSshFocusedPane
    val otherPaneSessionId = if (!viewModel.isMultiSsh) null else {
        if (focusedPane == 1) viewModel.multiSshSessionId2 else viewModel.multiSshSessionId1
    }
    val backgroundSessions = viewModel.activeSessions.filter {
        it.id != currentSession?.id && it.id != otherPaneSessionId
    }
    val resumableSessions = viewModel.resumableSavedSessions
    var expanded by remember { mutableStateOf(false) }
    var showHostPicker by remember { mutableStateOf(false) }
    // Session ages are minute-resolution, so re-read the clock once a minute while the menu is
    // open rather than recomposing the whole switcher on every frame.
    val ageNowMs = rememberSessionAgeClock(expanded)
    val openSessionCd = stringResource(R.string.open_or_switch_terminal_session)

    Box(modifier) {
        Text(stringResource(R.string.open),
            color = if (viewModel.isTerminalConnecting) chrome.disabledText else scheme.onPrimaryContainer,
            fontSize = 10.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable(enabled = !viewModel.isTerminalConnecting) { expanded = true }
                .background(scheme.primaryContainer, RoundedCornerShape(6.dp))
                // Drawn as tall as an extra key (34 dp at 100% text), the label centred by equal
                // padding. Its touch target is still 48 dp: Compose extends a smaller clickable
                // without layout space. A 48 dp layout floor here (8d64caca) made the header's
                // quick row 56 dp tall.
                .padding(horizontal = 7.dp, vertical = 10.dp)
                .semantics { contentDescription = openSessionCd },
        )
        OverflowDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 260.dp, max = 340.dp).heightIn(max = 440.dp),
        ) {
            currentSession?.let { session ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                if (viewModel.isMultiSsh) stringResource(R.string.pane, focusedPane, session.serverName) else stringResource(R.string.current_2, session.serverName),
                                fontFamily = OmniFonts.mono,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            if (session.persistent) {
                                Text(displayTmuxSessionName(session.tmuxName), fontSize = 10.sp, color = scheme.onSurfaceVariant)
                            }
                            Text(
                                ageText(R.string.started_ago, R.string.started_just_now, session.startedAtMs, ageNowMs),
                                fontSize = 10.sp,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    },
                    leadingIcon = { Icon(Icons.Filled.Check, contentDescription = null) },
                    enabled = false,
                    onClick = {},
                )
                HorizontalDivider()
            }
            if (backgroundSessions.isNotEmpty()) {
                SessionMenuHeader(R.string.background_sessions)
                backgroundSessions.forEach { session ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(session.serverName, fontFamily = OmniFonts.mono, fontSize = 12.sp)
                                Text(
                                    if (session.persistent) displayTmuxSessionName(session.tmuxName) else stringResource(R.string.live_transport_session, session.transport.label),
                                    fontSize = 10.sp,
                                    color = scheme.onSurfaceVariant,
                                )
                                SessionAgeLine(session.startedAtMs, session.backgroundedAtMs, ageNowMs)
                            }
                        },
                        onClick = {
                            if (viewModel.isMultiSsh) viewModel.assignMultiSshPane(focusedPane, session.id)
                            else viewModel.attachSession(session.id)
                            expanded = false
                        },
                    )
                }
            }
            if (resumableSessions.isNotEmpty()) {
                if (backgroundSessions.isNotEmpty()) HorizontalDivider()
                SessionMenuHeader(R.string.resumable_tmux)
                resumableSessions.forEach { saved ->
                    SavedSessionMenuItem(
                        saved,
                        ageNowMs,
                        onResume = {
                            if (viewModel.isMultiSsh) viewModel.setMultiSshFocus(focusedPane)
                            viewModel.resumePersistentSession(saved.serverId, saved.tmuxName)
                            expanded = false
                        },
                        onRemove = {
                            expanded = false
                            viewModel.requestRemoveSavedSession(saved.serverId, saved.tmuxName)
                        },
                    )
                }
            }
            if (backgroundSessions.isNotEmpty() || resumableSessions.isNotEmpty() || currentSession != null) HorizontalDivider()
            DropdownMenuItem(
                text = {
                    Text(
                        stringResource(R.string.new_session_choose_host),
                        fontFamily = OmniFonts.mono,
                    )
                },
                leadingIcon = { Text("+", fontSize = 20.sp, color = scheme.onSurface) },
                enabled = !viewModel.isTerminalConnecting,
                onClick = {
                    expanded = false
                    showHostPicker = true
                },
            )
            // Opening a session to somewhere that isn't in the hosts list belongs in the same menu
            // as every other "open a session" action, rather than as another chip in a row that
            // already divides its width five ways. Unlock-only: the free build has to save a host
            // first, so the entry point is absent rather than shown-and-refused.
            if (viewModel.isQuickConnectAvailable) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.quick_connect_don_t_save_2), fontFamily = OmniFonts.mono) },
                    leadingIcon = { Icon(Icons.Filled.FlashOn, contentDescription = null) },
                    enabled = !viewModel.isTerminalConnecting,
                    onClick = {
                        viewModel.quickConnectSheetOpen = true
                        expanded = false
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.telnet_menu), fontFamily = OmniFonts.mono) },
                    leadingIcon = { Icon(Icons.Filled.SettingsEthernet, contentDescription = null) },
                    enabled = !viewModel.isTerminalConnecting,
                    onClick = {
                        viewModel.telnetSheetOpen = true
                        expanded = false
                    },
                    modifier = Modifier.testTag("terminal.open.telnet"),
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.usb_serial_menu), fontFamily = OmniFonts.mono) },
                    leadingIcon = { Icon(Icons.Filled.Usb, contentDescription = null) },
                    enabled = !viewModel.isTerminalConnecting,
                    onClick = {
                        viewModel.openSerialSheet()
                        expanded = false
                    },
                    modifier = Modifier.testTag("terminal.open.serial"),
                )
            } else {
                // No purchase flow is reachable from this menu, so the free build gets one
                // plain disabled line saying why quick connect is absent, not a dead button.
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.quick_connect_needs_unlock), fontFamily = OmniFonts.mono, fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Filled.FlashOn, contentDescription = null) },
                    enabled = false,
                    onClick = {},
                    modifier = Modifier.testTag("terminal.open.quickConnectLocked"),
                )
            }
        }
        if (showHostPicker) NewSessionHostPicker(viewModel) {
            viewModel.cancelTmuxNameCheck()
            showHostPicker = false
        }
    }
}

/**
 * Pick the host a new terminal session opens on. The header dropdown scopes which host's
 * sessions are listed; it never defaults this choice, so a new session cannot silently land
 * on whichever host the dropdown happens to show. Offline hosts stay listed: the usual
 * probed-offline confirmation in `connectTerminalTo` still gates them. A persistent host's
 * trailing menu offers a one-off new session in the other tmux control mode.
 */
@Composable
private fun NewSessionHostPicker(viewModel: AppViewModel, onDismiss: () -> Unit) {
    val chrome = shellChromePalette()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val hosts = servers.filter { it.id > 0 }
    // An optional typed tmux name for the new session: blank keeps today's automatic name.
    // Rotation-safe (not a secret); a refused name is explained here and nothing is created.
    var sessionName by rememberSaveable { mutableStateOf("") }
    var nameError by rememberSaveable { mutableStateOf<String?>(null) }
    var attachOfferHostId by rememberSaveable { mutableStateOf<Int?>(null) }
    var actionsHostId by rememberSaveable { mutableStateOf<Int?>(null) }
    var checkingHostName by rememberSaveable { mutableStateOf<String?>(null) }
    val blankProblemText = tmuxNameProblemText(RemoteCommands.TmuxSessionNameProblem.Blank)
    val dashProblemText = tmuxNameProblemText(RemoteCommands.TmuxSessionNameProblem.LeadingDash)
    val charsProblemText = tmuxNameProblemText(RemoteCommands.TmuxSessionNameProblem.InvalidCharacter)
    val reservedProblemText = tmuxNameProblemText(RemoteCommands.TmuxSessionNameProblem.Reserved)
    fun problemText(problem: RemoteCommands.TmuxSessionNameProblem): String = when (problem) {
        RemoteCommands.TmuxSessionNameProblem.Blank -> blankProblemText
        RemoteCommands.TmuxSessionNameProblem.LeadingDash -> dashProblemText
        RemoteCommands.TmuxSessionNameProblem.InvalidCharacter -> charsProblemText
        RemoteCommands.TmuxSessionNameProblem.Reserved -> reservedProblemText
    }
    val notPersistentText = stringResource(R.string.tmux_name_host_not_persistent)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.new_session_choose_host)) },
        text = {
            if (hosts.isEmpty()) {
                Text(stringResource(R.string.new_session_no_hosts), color = chrome.mutedText)
            } else {
                Column(
                    Modifier.heightIn(max = 420.dp)
                        .verticalScrollWithIndicators(rememberScrollState()),
                ) {
                    OutlinedTextField(
                        value = sessionName,
                        onValueChange = {
                            sessionName = it
                            nameError = null
                            attachOfferHostId = null
                            actionsHostId = null
                        },
                        label = { Text(stringResource(R.string.new_session_name_optional)) },
                        singleLine = true,
                        enabled = !viewModel.tmuxNameCheckBusy,
                        isError = nameError != null,
                        supportingText = {
                            Text(nameError ?: stringResource(R.string.new_session_name_blank_hint))
                        },
                        modifier = Modifier.fillMaxWidth().testTag("term.newSession.nameField"),
                    )
                    if (viewModel.tmuxNameCheckBusy) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                stringResource(R.string.tmux_name_checking, checkingHostName.orEmpty()),
                                fontSize = 12.sp,
                                color = chrome.mutedText,
                            )
                        }
                    }
                    hosts.firstOrNull { it.id == attachOfferHostId }?.let { offerHost ->
                        TextButton(
                            onClick = {
                                onDismiss()
                                viewModel.openAttachTmux(offerHost)
                            },
                            modifier = Modifier.testTag("term.newSession.attachExisting"),
                        ) { Text(stringResource(R.string.attach_existing_tmux)) }
                    }
                    hosts.forEach { srv ->
                        val takenText = stringResource(R.string.tmux_name_taken, sessionName.trim(), srv.name)
                        val checkFailedText = stringResource(R.string.tmux_name_check_failed, srv.name)
                        fun startSession(controlModeOverride: Boolean?) {
                            if (sessionName.isBlank()) {
                                onDismiss()
                                viewModel.connectTerminalTo(srv.id, controlModeOverride = controlModeOverride)
                            } else when (val v = RemoteCommands.validateTmuxSessionName(sessionName)) {
                                is RemoteCommands.TmuxSessionNameValidation.Invalid -> {
                                    nameError = problemText(v.problem)
                                    attachOfferHostId = null
                                }
                                is RemoteCommands.TmuxSessionNameValidation.Valid -> {
                                    if (!srv.persistentSession) {
                                        nameError = notPersistentText
                                        attachOfferHostId = null
                                    } else {
                                        checkingHostName = srv.name
                                        viewModel.checkTmuxNameAvailable(srv, v.name) { availability ->
                                            when (availability) {
                                                TmuxNameAvailability.Available -> {
                                                    onDismiss()
                                                    viewModel.connectTerminalTo(srv.id, v.name, controlModeOverride = controlModeOverride)
                                                }
                                                TmuxNameAvailability.Taken -> {
                                                    nameError = takenText
                                                    attachOfferHostId = srv.id
                                                }
                                                is TmuxNameAvailability.Invalid ->
                                                    nameError = problemText(availability.problem)
                                                is TmuxNameAvailability.Unreachable ->
                                                    nameError = checkFailedText
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !viewModel.isTerminalConnecting && !viewModel.tmuxNameCheckBusy) {
                                    startSession(null)
                                }
                                .testTag("term.newSession.host.${srv.id}")
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            HostStatusMark(
                                identity = getServerColor(srv),
                                state = if (viewModel.isPickableHost(srv)) DotState.Online else DotState.Offline,
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(srv.name, fontFamily = OmniFonts.mono, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    HostDisplay.userAtHost(srv, profiles),
                                    fontSize = 11.sp,
                                    color = chrome.mutedText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (srv.persistentSession) {
                                Box {
                                    IconButton(
                                        onClick = { actionsHostId = srv.id },
                                        enabled = !viewModel.isTerminalConnecting && !viewModel.tmuxNameCheckBusy,
                                        modifier = Modifier.testTag("term.newSession.hostActions.${srv.id}"),
                                    ) {
                                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.actions))
                                    }
                                    OverflowDropdownMenu(
                                        expanded = actionsHostId == srv.id,
                                        onDismissRequest = { actionsHostId = null },
                                    ) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stringResource(
                                                        if (viewModel.tmuxControlModeFor(srv)) {
                                                            R.string.new_session_in_normal_mode
                                                        } else {
                                                            R.string.new_session_in_control_mode
                                                        },
                                                    ),
                                                )
                                            },
                                            enabled = !viewModel.isTerminalConnecting && !viewModel.tmuxNameCheckBusy,
                                            onClick = {
                                                actionsHostId = null
                                                startSession(!viewModel.tmuxControlModeFor(srv))
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/**
 * The header's second line for a session that is no saved host: what it runs over and where.
 * Null for a saved host, whose header shows its user, address and latency.
 */
@Composable
private fun unsavedSessionSubtitle(session: ShellSession, profiles: List<CredentialProfileEntity>): String? {
    val shown = session.unsavedHost ?: return null
    return when (session.transport) {
        TerminalTransport.Ssh -> "${HostDisplay.userAtHost(shown, profiles)} · ${stringResource(R.string.not_saved)}"
        TerminalTransport.Telnet, TerminalTransport.Kubernetes -> "${session.transport.label} · ${HostDisplay.sensitive("${shown.host}:${shown.port}")}"
        // A serial session's "host" is its line settings.
        TerminalTransport.Serial -> "${session.transport.label} · ${shown.host}"
    }
}

@Composable
private fun ConnectPrompt(srv: ServerEntity, viewModel: AppViewModel) {
    val chrome = shellChromePalette()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .padding(24.dp)
                .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(12.dp))
                .border(1.dp, chrome.border, RoundedCornerShape(12.dp))
                .verticalScrollWithIndicators(rememberScrollState()) // Large text on a small phone: Connect stays within reach.
                .padding(28.dp),
        ) {
            Text(">_", color = OmniTheme.status.info, fontSize = 34.sp, fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(14.dp))
            Text(srv.name, color = chrome.text, fontWeight = FontWeight.Bold, fontSize = 18.sp, fontFamily = OmniFonts.mono)
            Text(
                "${HostDisplay.userAtHost(srv, profiles)}:${srv.port}",
                color = chrome.mutedText,
                fontSize = 14.sp,
                modifier = Modifier.padding(vertical = 4.dp),
            )
            if (srv.id > 0 && viewModel.probedServerIds[srv.id] == true && srv.status == "offline") {
                Text(
                    viewModel.offlineLabel(srv.id),
                    color = chrome.mutedText,
                    fontSize = 12.sp,
                    fontFamily = OmniFonts.mono,
                )
            }
            (viewModel.terminalConnectError ?: viewModel.terminalDisconnectError)?.let {
                Spacer(Modifier.height(12.dp))
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .background(OmniTheme.status.error.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                        .border(1.dp, OmniTheme.status.error.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(stringResource(R.string.connection_failed),
                        color = OmniTheme.status.error,
                        fontSize = 11.sp,
                        fontFamily = OmniFonts.mono,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        it,
                        color = chrome.mutedText,
                        fontSize = 12.sp,
                        fontFamily = OmniFonts.mono,
                        textAlign = TextAlign.Center,
                    )
                    if (viewModel.terminalConnectError != null) {
                        TextButton(onClick = { viewModel.dismissTerminalConnectError() }) {
                            Text(stringResource(R.string.dismiss), fontSize = 12.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            OmniActionButton(
                label = stringResource(
                    if (viewModel.terminalConnectError == null) R.string.connect else R.string.retry,
                ),
                onClick = {
                    if (viewModel.terminalConnectError != null) {
                        viewModel.retryTerminalConnectError()
                    } else {
                        // The card names the host: select it first, as the Hosts tab does, so Connect
                        // cannot reach another one the app's fallback moved the selection to.
                        if (srv.id > 0) viewModel.selectedServerId = srv.id
                        viewModel.connectTerminal()
                    }
                },
                modifier = Modifier.testTag("terminal.connectCard.connect"),
            )
            if (viewModel.isQuickConnectAvailable) {
                Spacer(Modifier.height(10.dp))
                TextButton(onClick = { viewModel.quickConnectSheetOpen = true }) {
                    Text(stringResource(R.string.quick_connect_to_another_host), fontSize = 12.sp, color = OmniTheme.status.info)
                }
            } else {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.quick_connect_needs_unlock),
                    fontSize = 12.sp,
                    color = chrome.mutedText,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("terminal.connectCard.quickConnectLocked"),
                )
            }
        }
    }
}

/**
 * One-off SSH to a host that is not in the saved list. Deliberately built from the same pieces as
 * the Add-host form — the same auth types, the same saved keys and credential profiles, the same
 * proxy/jump-host options — so a connection that works here works there and vice versa; it simply
 * writes nothing to the database.
 *
 * The one gate that is NOT reproduced as a form step is Add-host's "Test Connection first". There it
 * exists so a host cannot be *saved* in a state that never connects, and it works by making the user
 * perform the real connection (and its host-key trust prompt) before the row is written. Here the
 * connection IS the action, so it runs through the identical connect path: an unknown or changed
 * host key raises the same approval/refusal dialogs, because that trust store is keyed by host and
 * port and knows nothing about whether a host was saved.
 */
@Composable
private fun QuickConnectSheet(viewModel: AppViewModel) {
    val savedKeys by viewModel.keys.collectAsStateWithLifecycle()
    val savedProfiles by viewModel.profiles.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()

    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("22") }
    var user by rememberSaveable { mutableStateOf("") }
    var authType by rememberSaveable { mutableStateOf("password") }
    var password by remember { mutableStateOf("") }
    var selectedKey by rememberSaveable { mutableStateOf("") }
    var selectedProfileId by rememberSaveable { mutableStateOf<Int?>(null) }

    var proxyType by rememberSaveable { mutableStateOf("none") }
    var proxyHost by rememberSaveable { mutableStateOf("") }
    var proxyPort by rememberSaveable { mutableStateOf("") }
    var proxyUser by rememberSaveable { mutableStateOf("") }
    var proxyPassword by remember { mutableStateOf("") }
    var proxyKeyAlias by rememberSaveable { mutableStateOf("") }
    var proxyExpanded by rememberSaveable { mutableStateOf(false) }
    // The saved host this connection jumps through, picked from the list; null = the typed fields.
    var jumpHostId by rememberSaveable { mutableStateOf<Int?>(null) }

    var errorText by remember { mutableStateOf<String?>(null) }

    val portIssue = portError(port)?.resolve()
    val proxyPortIssue = if (proxyType != "none") portError(proxyPort)?.resolve() else null

    fun dismiss() {
        viewModel.quickConnectSheetOpen = false
    }

    // Saved hosts offered as jump hosts. Only meaningful for an SSH jump (an HTTP/SOCKS proxy is not
    // a shell host); the jump signs in as that saved host does. The typed target itself is never
    // offered: a host cannot jump to itself.
    val jumpCandidates = servers.filterNot { candidate ->
        candidate.host.equals(host.trim(), ignoreCase = true) && candidate.port == port.trim().toIntOrNull()
    }
    val linkedJump = jumpHostId?.takeIf { proxyType == "ssh" }

    AlertDialog(
        onDismissRequest = { dismiss() },
        title = { Text(stringResource(R.string.quick_connect)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.connects_without_saving_nothing_here_is),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text(stringResource(R.string.hostname_or_ip)) },
                        modifier = Modifier.weight(2f),
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = port,
                        onValueChange = { port = it },
                        label = { Text(stringResource(R.string.port)) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        isError = portIssue != null,
                        supportingText = portIssue?.let { msg -> { Text(msg, fontSize = 10.sp) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }

                OutlinedTextField(
                    value = user,
                    onValueChange = { user = it },
                    label = { Text(stringResource(R.string.ssh_username_2)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = authType != "profile",
                    supportingText = if (authType == "profile") {
                        { Text(stringResource(R.string.taken_from_the_credential_profile), fontSize = 10.sp) }
                    } else {
                        null
                    },
                )

                Text(stringResource(R.string.authentication), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("password" to R.string.password, "key" to R.string.ssh_key, "profile" to R.string.profile)
                        .forEach { (key, labelRes) ->
                            FilterChip(
                                selected = authType == key,
                                onClick = { authType = key },
                                label = { Text(stringResource(labelRes), fontSize = 11.sp, softWrap = false) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).wrapContentWidth(unbounded = true),
                            )
                        }
                }

                when (authType) {
                    "password" -> OmniSecretField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(stringResource(R.string.password)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    "key" -> if (savedKeys.isEmpty()) {
                        Text(stringResource(R.string.no_saved_ssh_keys_add_one), fontSize = 11.sp, color = OmniTheme.status.error)
                    } else {
                        OverflowLazyColumn(modifier = Modifier.heightIn(max = 120.dp)) {
                            items(savedKeys) { key ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .selectable(selected = selectedKey == key.alias, role = Role.RadioButton) { selectedKey = key.alias }
                                        .defaultMinSize(minHeight = 48.dp)
                                        .padding(vertical = 4.dp),
                                ) {
                                    RadioButton(
                                        selected = selectedKey == key.alias,
                                        onClick = null,
                                        modifier = Modifier.clearAndSetSemantics {},
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(key.alias, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                    else -> if (savedProfiles.isEmpty()) {
                        Text(stringResource(R.string.no_credential_profiles_saved), fontSize = 11.sp, color = OmniTheme.status.error)
                    } else {
                        OverflowLazyColumn(modifier = Modifier.heightIn(max = 120.dp)) {
                            items(savedProfiles) { profile ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .selectable(selected = selectedProfileId == profile.id, role = Role.RadioButton) { selectedProfileId = profile.id }
                                        .defaultMinSize(minHeight = 48.dp)
                                        .padding(vertical = 4.dp),
                                ) {
                                    RadioButton(
                                        selected = selectedProfileId == profile.id,
                                        onClick = null,
                                        modifier = Modifier.clearAndSetSemantics {},
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column {
                                        Text(profile.profileName, fontSize = 13.sp)
                                        Text(
                                            stringResource(R.string.user_2, profile.username),
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()
                val proxyTypeLabelRes = when (proxyType) {
                    "ssh" -> R.string.proxy_type_ssh_jump
                    "http" -> R.string.proxy_type_http
                    "socks5" -> R.string.proxy_type_socks5
                    else -> R.string.proxy_type_none
                }
                OutlinedButton(
                    onClick = { proxyExpanded = !proxyExpanded },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("quickConnect.proxy.toggle")
                        .opensAndCloses(proxyExpanded) { proxyExpanded = !proxyExpanded },
                ) {
                    Text(
                        stringResource(R.string.proxy_jump_host_value, stringResource(proxyTypeLabelRes)),
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                    )
                    Icon(if (proxyExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null)
                }
                if (proxyExpanded) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        "none" to R.string.proxy_type_none,
                        "ssh" to R.string.proxy_type_ssh_jump,
                        "http" to R.string.proxy_type_http,
                        "socks5" to R.string.proxy_type_socks5,
                    )
                        .forEach { (key, labelRes) ->
                            FilterChip(
                                selected = proxyType == key,
                                onClick = { proxyType = key },
                                label = { Text(stringResource(labelRes), fontSize = 11.sp, softWrap = false) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).wrapContentWidth(unbounded = true),
                            )
                        }
                }

                if (proxyType == "ssh") {
                    SavedJumpHostPicker(
                        servers = servers,
                        candidates = jumpCandidates,
                        profiles = savedProfiles,
                        linkedId = linkedJump,
                        onPick = { candidate ->
                            // The jump signs in as the saved host does, read when connecting; no
                            // stored password is ever copied into a form field.
                            jumpHostId = candidate.id
                            proxyPassword = ""
                        },
                        onUnlink = { jumpHostId = null },
                        tagPrefix = "quickConnect",
                    )
                }
                if (proxyType != "none" && linkedJump == null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = proxyHost,
                            onValueChange = { proxyHost = it },
                            label = { Text(stringResource(R.string.proxy_host)) },
                            modifier = Modifier.weight(2f),
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = proxyPort,
                            onValueChange = { proxyPort = it },
                            label = { Text(stringResource(R.string.port)) },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            isError = proxyPortIssue != null,
                            supportingText = proxyPortIssue?.let { msg -> { Text(msg, fontSize = 10.sp) } },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                    OutlinedTextField(
                        value = proxyUser,
                        onValueChange = { proxyUser = it },
                        label = { Text(if (proxyType == "ssh") stringResource(R.string.jump_user_optional) else stringResource(R.string.proxy_user_optional)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    OmniSecretField(
                        value = proxyPassword,
                        onValueChange = { proxyPassword = it },
                        label = { Text(if (proxyType == "ssh") stringResource(R.string.jump_password_optional) else stringResource(R.string.proxy_password_optional)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (proxyType == "ssh" && savedKeys.isNotEmpty()) {
                        Text(stringResource(R.string.jump_host_key_optional_2), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OverflowLazyColumn(modifier = Modifier.heightIn(max = 100.dp)) {
                            items(savedKeys) { key ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        // Tap again to deselect — key auth on the jump host is
                                        // optional, so the row toggles: Checkbox, not radio.
                                        .toggleable(value = proxyKeyAlias == key.alias, role = Role.Checkbox) {
                                            proxyKeyAlias = if (proxyKeyAlias == key.alias) "" else key.alias
                                        }
                                        .defaultMinSize(minHeight = 48.dp)
                                        .padding(vertical = 4.dp),
                                ) {
                                    Checkbox(
                                        checked = proxyKeyAlias == key.alias,
                                        onCheckedChange = null,
                                        modifier = Modifier.clearAndSetSemantics {},
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(key.alias, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
                }

                errorText?.let {
                    Text(it, color = OmniTheme.status.error, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                enabled = !viewModel.isTerminalConnecting,
                onClick = {
                    errorText = null
                    // Field-level checks first so the message points at the offending field; the VM
                    // repeats them because it is also the entry point for any non-UI caller.
                    portIssue?.let { errorText = "SSH port: $it"; return@Button }
                    if (linkedJump == null) proxyPortIssue?.let { proxyExpanded = true; errorText = "Proxy port: $it"; return@Button }
                    viewModel.quickConnect(
                        host = host,
                        port = port.trim().toIntOrNull() ?: 22,
                        username = user.trim(),
                        authType = authType,
                        password = password.takeIf { authType == "password" && it.isNotBlank() },
                        keyAlias = selectedKey.takeIf { authType == "key" && it.isNotBlank() },
                        profileId = selectedProfileId.takeIf { authType == "profile" },
                        proxyType = proxyType,
                        proxyHost = proxyHost,
                        proxyPort = proxyPort.trim().toIntOrNull() ?: 0,
                        proxyUser = proxyUser,
                        proxyPassword = proxyPassword,
                        proxyKeyAlias = proxyKeyAlias.takeIf { it.isNotBlank() && proxyType == "ssh" },
                        jumpHostId = linkedJump,
                    ) { validationError ->
                        // Rejected input only: the sheet stays open showing why. An accepted
                        // connection closes the sheet and reports its own outcome in the terminal.
                        errorText = validationError
                    }
                },
            ) { Text(stringResource(R.string.connect)) }
        },
        dismissButton = { TextButton(onClick = { dismiss() }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ConnectingView(@StringRes phase: Int, onCancel: () -> Unit) {
    val chrome = shellChromePalette()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = OmniTheme.status.info, strokeWidth = 2.dp)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(phase), color = chrome.mutedText, fontFamily = OmniFonts.mono, fontSize = 14.sp)
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.cancel), color = OmniTheme.status.error)
            }
        }
    }
}

@Composable
private fun ActiveTerminal(viewModel: AppViewModel, confirm: ConfirmController) {
    val currentSession = viewModel.currentSession ?: return
    PaneTerminal(
        viewModel = viewModel,
        session = currentSession,
        confirm = confirm,
        isFocused = true,
        onRequestFocus = {},
    )
}

/**
 * MultiSSH split view: two terminal panes, arranged side-by-side or stacked. Each pane renders its
 * own session (or a connect/pick prompt when empty), resizes its own PTY, and scrolls independently.
 * Exactly one pane is focused at a time; the focused pane owns the keyboard and the special-key bar.
 * Tapping the unfocused pane moves focus to it. A thin accent border marks the focused pane.
 */
@Composable
private fun MultiSshTerminalView(viewModel: AppViewModel, confirm: ConfirmController) {
    val stacked = viewModel.multiSshLayout == MultiSshLayout.Stacked
    val pane1 = viewModel.multiSshSession1
    val pane2 = viewModel.multiSshSession2
    val focused = viewModel.multiSshFocusedPane

    @Composable
    fun paneContent(paneIndex: Int, session: ShellSession?, modifier: Modifier) {
        val isFocused = focused == paneIndex
        val accessibilityLabel = session?.serverName ?: stringResource(R.string.empty_pane)
        TerminalPaneFrame(
            paneIndex = paneIndex,
            label = accessibilityLabel,
            isFocused = isFocused,
            onRequestFocus = { viewModel.setMultiSshFocus(paneIndex) },
            modifier = modifier,
        ) {
            Column(Modifier.fillMaxSize()) {
                MultiSshPaneHeader(viewModel, confirm, paneIndex, session, isFocused)
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    if (session != null) {
                        PaneTerminal(
                            viewModel = viewModel,
                            session = session,
                            confirm = confirm,
                            isFocused = isFocused,
                            onRequestFocus = { viewModel.setMultiSshFocus(paneIndex) },
                        )
                    } else {
                        MultiSshEmptyPane(viewModel, paneIndex)
                    }
                }
            }
        }
    }

    // In-session split ratio (pane 1's share). Defaults to 50/50 and is NOT persisted — a fresh
    // launch always starts balanced. Reset when the orientation flips so a lopsided horizontal
    // split doesn't carry into a vertical one. Clamp is generous so a pane can be made small but
    // never collapse to nothing.
    var fraction by remember(stacked) { mutableStateOf(0.5f) }
    // Track the container's main-axis size so a pixel drag maps to a fraction delta.
    var axisPx by remember { mutableStateOf(0f) }

    if (stacked) {
        Column(
            Modifier.fillMaxSize().padding(4.dp)
                .onSizeChanged { axisPx = it.height.toFloat() },
        ) {
            paneContent(1, pane1, Modifier.fillMaxWidth().weight(fraction))
            SplitHandle(stacked = true, onReset = { fraction = 0.5f }) { deltaPx ->
                if (axisPx > 0f) fraction = (fraction + deltaPx / axisPx).coerceIn(0.15f, 0.85f)
            }
            paneContent(2, pane2, Modifier.fillMaxWidth().weight(1f - fraction))
        }
    } else {
        Row(
            Modifier.fillMaxSize().padding(4.dp)
                .onSizeChanged { axisPx = it.width.toFloat() },
        ) {
            paneContent(1, pane1, Modifier.fillMaxHeight().weight(fraction))
            SplitHandle(stacked = false, onReset = { fraction = 0.5f }) { deltaPx ->
                if (axisPx > 0f) fraction = (fraction + deltaPx / axisPx).coerceIn(0.15f, 0.85f)
            }
            paneContent(2, pane2, Modifier.fillMaxHeight().weight(1f - fraction))
        }
    }
}

/**
 * Shared split-pane frame and accessibility contract. Kept independent from [AppViewModel] so
 * focus semantics can be verified deterministically without opening real SSH connections.
 */
@Composable
fun TerminalPaneFrame(
    paneIndex: Int,
    label: String,
    isFocused: Boolean,
    onRequestFocus: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val chrome = shellChromePalette()
    val paneCd = stringResource(R.string.terminal_pane_cd, paneIndex, label)
    val paneStateCd = stringResource(if (isFocused) R.string.active_terminal_pane else R.string.inactive_terminal_pane)
    val focusPaneCd = stringResource(R.string.focus_terminal_pane_cd, paneIndex)
    Box(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .border(
                width = if (isFocused) 2.dp else 1.dp,
                color = if (isFocused) OmniTheme.status.info else chrome.border,
                shape = RoundedCornerShape(6.dp),
            )
            .background(chrome.paneBackground)
            .semantics(mergeDescendants = false) {
                contentDescription = paneCd
                selected = isFocused
                stateDescription = paneStateCd
                onClick(label = focusPaneCd) {
                    onRequestFocus()
                    true
                }
            },
        content = content,
    )
}

/**
 * A draggable divider between two split panes. Dragging along the split axis reports the raw pixel
 * delta to [onDrag], which the caller converts to a fraction change — free movement, no snapping.
 * Double-tap resets to a balanced 50/50. A grip bar makes the hit target obvious and easy to grab.
 */
@Composable
private fun SplitHandle(stacked: Boolean, modifier: Modifier = Modifier, onReset: (() -> Unit)? = null, onDrag: (Float) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val chrome = shellChromePalette()
    val density = LocalDensity.current
    val stepPx = with(density) { 24.dp.toPx() }
    val resizeLabel = stringResource(R.string.split_resize_cd)
    val growLabel = stringResource(R.string.split_grow_first)
    val shrinkLabel = stringResource(R.string.split_shrink_first)
    val resetLabel = stringResource(R.string.split_reset_even)
    // A 48.dp touch strip wrapping a thin visible grip (F11: was 32.dp, under the floor).
    val strip = if (stacked) {
        modifier.fillMaxWidth().height(48.dp)
    } else {
        modifier.fillMaxHeight().width(48.dp)
    }
    Box(
        strip
            .semantics {
                contentDescription = resizeLabel
                customActions = listOfNotNull(
                    CustomAccessibilityAction(growLabel) { onDrag(stepPx); true },
                    CustomAccessibilityAction(shrinkLabel) { onDrag(-stepPx); true },
                    onReset?.let { reset -> CustomAccessibilityAction(resetLabel) { reset(); true } },
                )
            }
            .pointerInput(stacked) {
                if (stacked) {
                    detectVerticalDragGestures(
                        onDragStart = { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                    ) { _, dy -> onDrag(dy) }
                } else {
                    detectHorizontalDragGestures(
                        onDragStart = { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                    ) { _, dx -> onDrag(dx) }
                }
            }
            .pointerInput(Unit) {
                if (onReset != null) detectTapGestures(onDoubleTap = { onReset() })
            },
        contentAlignment = Alignment.Center,
    ) {
        // Visible grip: a short bar oriented across the drag axis.
        Box(
            Modifier
                .then(if (stacked) Modifier.width(40.dp).height(4.dp) else Modifier.height(40.dp).width(4.dp))
                .clip(RoundedCornerShape(2.dp))
                .background(chrome.border),
        )
    }
}

/** Compact per-pane header: focus/server label, focus tap target, and a disconnect action. */
@Composable
private fun MultiSshPaneHeader(viewModel: AppViewModel, confirm: ConfirmController, paneIndex: Int, session: ShellSession?, isFocused: Boolean) {
    val chrome = shellChromePalette()
    val scheme = MaterialTheme.colorScheme
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val hostLabel = session?.let { s -> servers.find { it.id == s.serverId }?.name ?: s.serverName }
    val label = when {
        session == null -> stringResource(R.string.empty_pane)
        session.persistent -> "${hostLabel.orEmpty()} · ${displayTmuxSessionName(session.tmuxName)}"
        else -> hostLabel.orEmpty()
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 28.dp)
            .background(if (isFocused) chrome.paneHeaderFocused else chrome.paneHeader)
            .clickable { viewModel.setMultiSshFocus(paneIndex) }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(
                when {
                    session?.isConnected == true -> OmniTheme.status.ok
                    session?.reconnecting == true -> OmniTheme.status.warn
                    session != null -> OmniTheme.status.error
                    else -> OmniTheme.status.muted
                }
            )
        )
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            color = if (isFocused) chrome.text else chrome.mutedText,
            fontSize = 11.sp,
            fontFamily = OmniFonts.mono,
            fontWeight = if (isFocused) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (session != null) {
            TunnelRouteBadge(session.serverId, modifier = Modifier.padding(start = 4.dp), compact = true, use = LiveRoutes.terminal(session.id))
        }
        Spacer(Modifier.weight(1f))
        MultiSshPanePicker(viewModel, paneIndex, session, compact = true)
        if (session != null) {
            Spacer(Modifier.width(2.dp))
            // Resolved here: the semantics block below is not composable.
            val leaveDescription = if (session.persistent) {
                stringResource(R.string.leave_resumable_2, label)
            } else {
                stringResource(R.string.send_to_background_2, label)
            }
            // Same gate as the header's chip: a dead non-persistent session cannot be kept
            // in the background, so its confirmation would promise something untrue.
            val canLeave = session.persistent || session.isConnected
            Text(
                if (session.persistent) stringResource(R.string.leave) else stringResource(R.string.bg),
                color = if (canLeave) chrome.mutedText else chrome.disabledText,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(enabled = canLeave) {
                        confirm.askLeaveOrBackgroundSession(viewModel, session)
                    }
                    .heightIn(min = 28.dp)
                    .wrapContentHeight(Alignment.CenterVertically)
                    .padding(horizontal = 7.dp, vertical = 3.dp)
                    .semantics {
                        contentDescription = leaveDescription
                    },
            )
            VerticalDivider(
                modifier = Modifier.padding(horizontal = 4.dp).height(16.dp).testTag("term.paneHeader.divider"),
                color = chrome.border,
            )
            // Solid chip, not a bare glyph: the close affordance must read on every terminal
            // palette and stay a comfortable tap target.
            val disconnectCd = stringResource(R.string.disconnect_cd, label)
            Text(
                "✕",
                color = scheme.onErrorContainer,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(scheme.errorContainer)
                    .border(1.dp, scheme.error.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                    .clickable { viewModel.requestDisconnectSession(session.id) }
                    .heightIn(min = 28.dp)
                    .wrapContentHeight(Alignment.CenterVertically)
                    .padding(horizontal = 8.dp, vertical = 2.dp)
                    .semantics { contentDescription = disconnectCd },
            )
        }
    }
}

/** One compact menu for either assigning a background session or opening a new host in a pane. */
@Composable
private fun MultiSshPanePicker(
    viewModel: AppViewModel,
    paneIndex: Int,
    currentSession: ShellSession?,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val scheme = MaterialTheme.colorScheme
    val onlineServers = servers.filter { it.status == "online" }
    val otherSessionId = if (paneIndex == 1) viewModel.multiSshSessionId2 else viewModel.multiSshSessionId1
    val selectableSessions = viewModel.activeSessions.filter {
        it.id != otherSessionId && it.id != currentSession?.id
    }
    val resumableSessions = viewModel.resumableSavedSessions
    var expanded by remember { mutableStateOf(false) }
    val ageNowMs = rememberSessionAgeClock(expanded)
    val chooseForPaneCd = stringResource(R.string.choose_session_host_for_pane_cd, paneIndex)

    Box(modifier) {
        if (compact) {
            Text(stringResource(R.string.pick),
                color = scheme.onPrimaryContainer,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { expanded = true }
                    .background(scheme.primaryContainer, RoundedCornerShape(4.dp))
                    .heightIn(min = 28.dp)
                    .wrapContentHeight(Alignment.CenterVertically)
                    .padding(horizontal = 6.dp, vertical = 3.dp)
                    .semantics { contentDescription = chooseForPaneCd },
            )
        } else {
            OutlinedButton(onClick = { expanded = true }) {
                Text(stringResource(R.string.choose_session_or_host), fontSize = 12.sp)
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }

        OverflowDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 240.dp, max = 340.dp).heightIn(max = 420.dp),
        ) {
            if (selectableSessions.isNotEmpty()) {
                SessionMenuHeader(R.string.background_sessions)
                selectableSessions.forEach { candidate ->
                    val candidateLabel = servers.find { it.id == candidate.serverId }?.name ?: candidate.serverName
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(candidateLabel, fontFamily = OmniFonts.mono, fontSize = 12.sp)
                                Text(
                                    if (candidate.isConnected) stringResource(R.string.connected) else stringResource(R.string.disconnected),
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                SessionAgeLine(candidate.startedAtMs, candidate.backgroundedAtMs, ageNowMs)
                            }
                        },
                        onClick = {
                            viewModel.assignMultiSshPane(paneIndex, candidate.id)
                            expanded = false
                        },
                    )
                }
            }
            if (resumableSessions.isNotEmpty()) {
                if (selectableSessions.isNotEmpty()) HorizontalDivider()
                SessionMenuHeader(R.string.resumable_tmux)
                resumableSessions.forEach { saved ->
                    SavedSessionMenuItem(
                        saved,
                        ageNowMs,
                        enabled = !viewModel.isTerminalConnecting,
                        onResume = {
                            currentSession?.let { viewModel.leaveOrBackgroundSession(it.id) }
                            viewModel.setMultiSshFocus(paneIndex)
                            viewModel.resumePersistentSession(saved.serverId, saved.tmuxName)
                            expanded = false
                        },
                        onRemove = {
                            expanded = false
                            viewModel.requestRemoveSavedSession(saved.serverId, saved.tmuxName)
                        },
                    )
                }
            }
            if ((selectableSessions.isNotEmpty() || resumableSessions.isNotEmpty()) && onlineServers.isNotEmpty()) HorizontalDivider()
            if (onlineServers.isNotEmpty()) {
                SessionMenuHeader(R.string.new_session)
                onlineServers.forEach { server ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(server.name, fontFamily = OmniFonts.mono, fontSize = 12.sp)
                                Text(
                                    HostDisplay.userAtHost(server, profiles),
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        leadingIcon = { HostStatusMark(identity = getServerColor(server), state = DotState.Online) },
                        enabled = !viewModel.isTerminalConnecting,
                        onClick = {
                            currentSession?.let { viewModel.leaveOrBackgroundSession(it.id) }
                            viewModel.setMultiSshFocus(paneIndex)
                            viewModel.selectedServerId = server.id
                            viewModel.connectTerminal()
                            expanded = false
                        },
                    )
                }
            }
            if (selectableSessions.isEmpty() && resumableSessions.isEmpty() && onlineServers.isEmpty()) {
                DropdownMenuItem(text = { Text(stringResource(R.string.no_sessions_or_online_hosts)) }, enabled = false, onClick = {})
            }
        }
    }
}

/**
 * Empty-pane placeholder. Everything needed to fill the pane lives right here: assign an existing
 * background session, or tap any online host to open a new connection into this pane — no
 * round-trip through the top server dropdown to pick the second host of a split. While a connect
 * targeting this pane is in flight, the pane shows its own progress (the split view stays mounted
 * during connects, so without this the pane would sit silently "empty").
 */
@Composable
private fun MultiSshEmptyPane(viewModel: AppViewModel, paneIndex: Int) {
    val chrome = shellChromePalette()
    if (viewModel.isTerminalConnecting && viewModel.multiSshConnectingPane == paneIndex) {
        Column(
            Modifier.fillMaxSize().padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            CircularProgressIndicator(color = OmniTheme.status.info, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
            Spacer(Modifier.height(10.dp))
            Text(stringResource(viewModel.terminalConnectionPhase), color = chrome.mutedText, fontFamily = OmniFonts.mono, fontSize = 12.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { viewModel.cancelConnect() }) {
                Text(stringResource(R.string.cancel), color = OmniTheme.status.error, fontSize = 12.sp)
            }
        }
        return
    }
    Column(
        Modifier
            .fillMaxSize()
            .clickable { viewModel.setMultiSshFocus(paneIndex) }
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(stringResource(R.string.empty_pane), color = chrome.mutedText, fontFamily = OmniFonts.mono, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        // A failed connect into this pane must not vanish with the connecting state — the single
        // view surfaces it on ConnectPrompt; this is the split-view equivalent. The pane that
        // started the connect keeps it even when focus is on the other one.
        if ((viewModel.multiSshConnectingPane ?: viewModel.multiSshFocusedPane) == paneIndex) {
            viewModel.terminalConnectError?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = OmniTheme.status.error, fontSize = 11.sp, fontFamily = OmniFonts.mono, textAlign = TextAlign.Center)
            }
        }
        Spacer(Modifier.height(10.dp))
        MultiSshPanePicker(viewModel, paneIndex, currentSession = null, compact = false)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.the_other_pane_stays_connected), color = chrome.disabledText, fontSize = 10.sp)
    }
}

/**
 * Renders one SSH session as an interactive terminal pane. Used both for the full-screen single
 * session (via [ActiveTerminal]) and for each pane of the MultiSSH split view. All viewport/scroll/
 * resize state is read from and written to [session] specifically (not the global currentSession),
 * so two panes drive their two remotes independently. Keyboard + special-key input still flow
 * through the ViewModel's focused-session routing, so the hidden input field is only mounted when
 * [isFocused] is true — the unfocused pane is display + gesture only, and tapping it calls
 * [onRequestFocus] to hand it the keyboard.
 */
@Composable
private fun PaneTerminal(
    viewModel: AppViewModel,
    session: ShellSession,
    confirm: ConfirmController,
    isFocused: Boolean,
    onRequestFocus: () -> Unit,
) {
    // Session-owned dialogs and gesture state must not retain another host's captured text.
    key(session.id) {
        Column(Modifier.fillMaxSize()) {
            TerminalTypingBanner(viewModel, session)
            Box(Modifier.weight(1f)) {
                PaneTerminalContent(viewModel, session, confirm, isFocused, onRequestFocus)
            }
        }
    }
}

/**
 * How many characters of a copy dialog's text are rendered in its selectable view. The full
 * text is always in memory for Copy all (which writes it to the clipboard directly); only the
 * on-screen rendering is capped, so a huge scrollback does not make one TextView lay out
 * megabytes on the UI thread.
 */
private const val COPY_RENDER_CAP_CHARS = 200_000

@Composable
private fun PaneTerminalContent(
    viewModel: AppViewModel,
    session: ShellSession,
    confirm: ConfirmController,
    isFocused: Boolean,
    onRequestFocus: () -> Unit,
) {
    val currentSession = session
    val sessionId = currentSession.id
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val snapshot = currentSession.terminalScreen
    val palette = currentTerminalPalette(viewModel.terminalTheme)
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val linkContext = LocalContext.current
    val linkResources = LocalResources.current
    val linkToolbarColor = MaterialTheme.colorScheme.surface.toArgb()
    val measurer = rememberTextMeasurer()
    // Copy-dialog state lives on the session (see ShellSession.copyOptionsOpen): rotation must
    // not vanish a dialog/copy the user is in the middle of.
    // At pane level, not inside the copy dialog: the clipboard write runs in this scope, and
    // dismissing the dialog must not cancel it before it lands.
    val copyWithConfirmation = rememberCopyWithConfirmation()
    // Identity holder for the copy view's last rendered text (see the AndroidView update below).
    val renderedCopyHolder = remember { object { var lastText: String? = null } }

    @Composable
    fun CopyCaptureBusyIndicator() {
        if (currentSession.copyCaptureBusy) {
            CircularProgressIndicator(Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
        }
    }

    // Full-buffer capture snapshots and joins the whole scrollback, so it runs off Main (the
    // ViewModel suspend entry switches dispatchers) and only publishes the dialog state on
    // return. A capture the user dismissed their way out of is dropped, not shown late.
    fun captureFullBufferText(fromOptions: Boolean, kindBefore: CopyDialogKind?) {
        if (currentSession.copyCaptureBusy) return
        currentSession.copyCaptureBusy = true
        currentSession.copyCaptureError = null
        // Round-2 N11: the job lives on the session in the process scope, not in this pane's
        // composition scope — rotation recreating the pane must not cancel a capture the user
        // asked for and then silently leave the dialog showing stale text.
        val captureJob = TerminalSessionManager.scope.launch(start = CoroutineStart.LAZY) {
            try {
                val capture = viewModel.terminalBufferTextFullAsync(currentSession)
                withContext(Dispatchers.Main) {
                    val stillWanted = if (fromOptions) currentSession.copyOptionsOpen else currentSession.copyDialogKind == kindBefore
                    if (stillWanted) {
                        currentSession.copyDialogKind = CopyDialogKind.Full
                        currentSession.copyDialogText = capture.text
                        currentSession.copyOptionsOpen = false
                        if (capture.truncated) {
                            // Round-2 N5: a capped capture says so where it was asked for.
                            currentSession.copyCaptureError =
                                "Full buffer is too large to copy in one piece: showing the first " +
                                    "${capture.capturedRows} of ${capture.totalRows} rows " +
                                    "(${capture.capturedBytes} bytes). Copy a smaller range for the rest."
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (!currentSession.userClosed) {
                    currentSession.copyCaptureError = "Full buffer capture was interrupted. Try again."
                }
                throw e
            } catch (e: Exception) {
                // A failed capture used to vanish into the scope's handler with the button
                // simply stopping its spinner; say so where the capture was asked for.
                withContext(Dispatchers.Main) {
                    currentSession.copyCaptureError =
                        "Could not read the full buffer: ${e.message ?: "unknown error"}"
                }
            } finally {
                // NonCancellable: a cancelled capture must still clear its busy flag.
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    currentSession.copyCaptureBusy = false
                    val owner = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
                    if (currentSession.copyCaptureJob === owner) currentSession.copyCaptureJob = null
                }
            }
        }
        currentSession.copyCaptureJob = captureJob
        captureJob.start()
    }

    /** The capture failure, where a capture can be asked for; empty when there is none. */
    @Composable
    fun CopyCaptureErrorText() {
        currentSession.copyCaptureError?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        }
    }
    var hidePasteFeedback by remember(currentSession.pasteFeedback) { mutableStateOf(false) }
    val viewport = remember(sessionId) {
        TerminalViewportState().apply { restore(currentSession.viewportFirstRow, currentSession.followTail) }
    }
    var visibleRowCount by remember(sessionId) { mutableStateOf(1) }

    SafeLaunchedEffect(currentSession.terminalOptionsRequestGeneration) {
        if (currentSession.terminalOptionsRequestGeneration > 0L) {
            currentSession.copyOptionsOpen = true
            currentSession.terminalOptionsRequestGeneration = 0L
        }
    }

    // Cursor blink - disabled for performance
    val cursorOn = true

    // Follow the tail only while the user is already near it; scrolling up pauses auto-follow.
    SafeLaunchedEffect(snapshot.totalRows, visibleRowCount) {
        viewport.onContentChanged(snapshot.totalRows, visibleRowCount)
    }

    // While scrolled up, streaming output that hits the scrollback cap trims rows off the head:
    // every absolute row index then points one row later in the content, so a fixed anchor makes
    // the view slide toward the tail ("can't scroll up while output floods"). Shift the anchor by
    // the trim delta so the rows under the user's finger stay stationary.
    var lastTrimmedRows by remember(sessionId) { mutableStateOf(snapshot.trimmedRows) }
    SafeLaunchedEffect(snapshot.trimmedRows) {
        val drift = (snapshot.trimmedRows - lastTrimmedRows).toInt()
        lastTrimmedRows = snapshot.trimmedRows
        if (drift > 0 && viewport.scrolledUp) {
            viewport.applyRowDelta(-drift)
            viewModel.updateTerminalViewportFor(currentSession, viewport.firstVisibleRow, visibleRowCount, viewport.followTail)
        }
    }

    SafeLaunchedEffect(viewport.firstVisibleRow, visibleRowCount, viewport.followTail) {
        viewModel.updateTerminalViewportFor(currentSession, viewport.firstVisibleRow, visibleRowCount, viewport.followTail)
    }

    // Reverse direction of the publish above: when the ViewModel moves this pane's viewport
    // (typing re-attaches the tail; regular-tmux PageUp/PageDown page locally), restore the
    // Compose viewport state from the published session viewport so the two never fight — the
    // pane's next content change must not overwrite the ViewModel's move.
    var lastViewportSyncGeneration by remember(sessionId) { mutableStateOf(0L) }
    val viewportSyncTick = viewModel.terminalViewportSyncGeneration
    SafeLaunchedEffect(viewportSyncTick, sessionId) {
        val generation = viewModel.viewportSyncGenerationFor(currentSession)
        if (generation > lastViewportSyncGeneration) {
            lastViewportSyncGeneration = generation
            viewport.restore(currentSession.viewportFirstRow, currentSession.followTail)
        }
    }

    // A pending paste confirmation is hosted only by its target pane; if focus or session moves
    // away, cancel it (with feedback) instead of leaving an orphan that silently swallows
    // typing and keys in whatever pane is shown next.
    SafeLaunchedEffect(isFocused, sessionId) {
        val pending = viewModel.pendingTerminalPaste ?: return@SafeLaunchedEffect
        if (!isFocused || pending.target.shell !== currentSession) {
            viewModel.pendingTerminalPaste = null
            viewModel.cancelTerminalPaste(pending.target)
        }
    }

    // Focus the hidden input immediately so the keyboard is available — but only for the focused
    // pane. In split view the unfocused pane must not grab the keyboard.
    SafeLaunchedEffect(sessionId, isFocused, viewModel.terminalReadOnly) {
        if (isFocused && !viewModel.terminalReadOnly) {
            focusRequester.requestFocus()
            keyboard?.show()
        } else if (viewModel.terminalReadOnly) {
            runCatching { focusRequester.freeFocus() }
            keyboard?.hide()
        }
    }

    // A fresh session starts at its live tail; clear any stale tmux copy-mode scroll flag. Keyed
    // on the session alone: focus/read-only toggles must not clear it, or a pane the user
    // scrolled into tmux copy-mode would lose its jump-to-bottom state on every toggle.
    SafeLaunchedEffect(sessionId) {
        currentSession.tmuxScrolledBack = false
    }

    // Release the hidden input's focus when the app is backgrounded (e.g. tapping a notification),
    // and re-acquire it on return. Backgrounding tears down the IME text-input session; if the
    // field is still focused when the app resumes and re-positions, Compose's legacy cursor-anchor
    // path (LegacyCursorAnchorInfoController via onGloballyPositioned) dereferences the now-null
    // session and crashes at draw time. Dropping focus on STOP removes that stale session.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, sessionId, isFocused) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    runCatching { focusRequester.freeFocus() }
                    keyboard?.hide()
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (isFocused && !viewModel.terminalReadOnly) {
                        runCatching { focusRequester.requestFocus() }
                        keyboard?.show()
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Font size is user-adjustable (UI buttons + volume keys); re-measure when it changes.
    val density = LocalDensity.current
    val fontSizePx = with(density) { viewModel.terminalFontSize.sp.toPx() }
    val cellMetrics = remember(fontSizePx) {
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = fontSizePx
        }
        val fm = p.fontMetrics
        Pair(p.measureText("M"), fm.descent - fm.ascent)
    }

    Box(Modifier.fillMaxSize().background(palette.background)) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 4.dp)) {
            val cellWidth = cellMetrics.first.coerceAtLeast(1f)
            val cellHeight = cellMetrics.second.coerceAtLeast(1f)
            val cols = ((constraints.maxWidth * 0.96f) / cellWidth).toInt().coerceIn(1, 500)
            val rows = (constraints.maxHeight / cellHeight).toInt().coerceIn(1, 300)
            // Debounced: dragging the split handle (or an IME/layout bounce) re-measures every
            // frame, and each resize is a full scrollback reflow + a remote resize. The effect
            // restarts on every size change, so only the settled size actually lands.
            SafeLaunchedEffect(cols, rows) {
                if (currentSession.termCols != cols || currentSession.termRows != rows) delay(120)
                viewModel.resizeTerminalFor(currentSession, cols, rows)
            }
            SafeLaunchedEffect(rows) { visibleRowCount = rows.coerceAtLeast(1) }
            // The scroll closure outlives any single recomposition, so reading snapshot.totalRows
            // captured at creation time would clamp against a stale row count while output streams in
            // (the screen shifts under the user). rememberUpdatedState keeps these pointing at the
            // latest values without re-creating the scrollable state.
            val latestTotalRows by rememberUpdatedState(snapshot.totalRows)
            val latestVisibleRows by rememberUpdatedState(visibleRowCount)
            val latestCols by rememberUpdatedState(snapshot.cols)
            val scrolledUp = viewport.scrolledUp
            val historySyncScope = rememberSafeCoroutineScope("ShellScreen")
            // Leaving the tail on a tmux session re-syncs local scrollback from the pane's real
            // history: tmux collapses output nobody viewed into a repaint, so rows that were never
            // on this screen are otherwise missing/blank in back-scroll. The returned row delta
            // re-anchors the viewport so the content in view doesn't jump when the swap lands.
            SafeLaunchedEffect(scrolledUp, snapshot.cols, visibleRowCount) {
                if (scrolledUp && currentSession.persistent) {
                    viewport.applyRowDelta(viewModel.resyncTmuxScrollbackFor(currentSession))
                }
            }
            // Scrollable (rather than a raw drag detector) so swipes get standard fling momentum —
            // row-stepping without it made deep scrollback a slog of repeated full-screen drags.
            // The drag/boundary/tail-follow rules live in TerminalViewportState (unit-tested).
            //
            // Full-screen TUIs (pagers, editors, interactive CLIs — anything on the pane's
            // alternate screen) have no terminal-side history to scroll, so gestures that start
            // at the live tail are routed by TuiScrollRouter: TUIs get PageUp/PageDown presses
            // (the paging keys virtually every TUI understands), plain shells keep the local
            // scroll. Routing may need a side-channel `#{alternate_on}` query; the first deltas
            // buffer until it resolves (or a short timeout falls back to local scrolling).
            val tuiRouter = remember(currentSession.id) { TuiScrollRouter() }
            val tuiRouterScope = rememberSafeCoroutineScope("ShellScreen")
            var tuiRouterIdleGeneration by remember(currentSession.id) { mutableStateOf(0) }
            // Last pointer position (Initial pass; see the tracker on the canvas modifier) gives
            // mouse-reporting gestures their real cell coordinates — the scrollable callback
            // itself only receives a pixel delta.
            var lastPointerPosition by remember(currentSession.id) { mutableStateOf(Offset.Zero) }
            // What made that last pointer event: only a real mouse's buttons and motion go to an
            // app that tracks the mouse (see [forwardsPointerToMouseApp]); a finger never does.
            var lastPointerType by remember(currentSession.id) { mutableStateOf(PointerType.Touch) }
            // Drag state (button held, its identity, dedup) lives on the session, owned by the
            // ViewModel's mouse dispatch (round-2 N6–N8) — not here — so lock/reconnect/cleanup
            // can release and reset it even with no gesture in flight.
            // Sub-tick pixel remainder for mouse-reporting drags: one wheel tick per row dragged.
            var mouseWheelRemainderPx by remember(currentSession.id) { mutableStateOf(0f) }
            // Bumped on every local scroll; after a short quiet gap (fling ended) the fractional
            // drag offset snaps to the nearest row and publishes.
            var viewportSnapGeneration by remember(currentSession.id) { mutableStateOf(0) }
            SafeLaunchedEffect(viewportSnapGeneration, currentSession.id) {
                if (viewportSnapGeneration > 0) {
                    delay(250)
                    val first = viewport.snapScrollOffset(latestTotalRows, latestVisibleRows, cellHeight)
                    viewModel.updateTerminalViewportFor(currentSession, first, visibleRowCount, viewport.followTail)
                }
            }
            val overscrollEffect = rememberOverscrollEffect()
            // Ordinary local-buffer scroll: honest boundary consumption plus the scrolled-up
            // history resync retries. Used directly when no TUI gesture is in flight, and for
            // replaying buffered deltas when a gesture resolves to the local route.
            fun localScroll(deltaPx: Float): Float {
                viewportSnapGeneration++
                return viewport.consumeScroll(deltaPx, cellHeight, latestTotalRows, latestVisibleRows) {
                    viewModel.updateTerminalViewportFor(currentSession, viewport.firstVisibleRow, visibleRowCount, viewport.followTail)
                    // Dirty history can re-arm while we remain scrolled up (new output or a resize),
                    // so every actual user row movement is another safe retry opportunity. The
                    // per-session Mutex coalesces overlapping captures.
                    if (viewport.scrolledUp && currentSession.persistent) {
                        historySyncScope.launch {
                            viewport.applyRowDelta(viewModel.resyncTmuxScrollbackFor(currentSession))
                        }
                    }
                }
            }
            fun applyTuiAction(action: TuiScrollRouter.Action) {
                when (action) {
                    is TuiScrollRouter.Action.Pages ->
                        viewModel.terminalSendPageKeysFor(currentSession, action.up, action.count, fromDrag = true)
                    is TuiScrollRouter.Action.Local -> localScroll(action.deltaPx)
                    TuiScrollRouter.Action.Buffered -> Unit
                }
            }
            // Gesture end (quiet gap after the last delta — a fling keeps bumping the generation,
            // so this never fires mid-fling): flush the router's accumulated sub-page remainder
            // as a final page press instead of dropping it with a reset.
            SafeLaunchedEffect(tuiRouterIdleGeneration, currentSession.id) {
                if (tuiRouterIdleGeneration > 0) {
                    delay(900)
                    val finishPagePx = (latestVisibleRows * cellHeight * 0.5f).coerceAtLeast(1f)
                    val finishFirstPagePx = (2f * cellHeight).coerceIn(1f, finishPagePx)
                    applyTuiAction(tuiRouter.finish(finishPagePx, finishFirstPagePx))
                }
            }
            val terminalScrollState = rememberScrollableState { deltaPx ->
                val pagePx = (latestVisibleRows * cellHeight * 0.5f).coerceAtLeast(1f)
                val firstPagePx = (2f * cellHeight).coerceIn(1f, pagePx)
                // Apps that enabled mouse reporting (?1000/?1002/?1003) or alternate scroll
                // (?1007) own the gesture outright: drags and hardware-wheel deltas become mouse
                // sequences at the gesture's real cell (from the Initial-pass position tracker),
                // one tick per row dragged, instead of local scrolling or router Page keys.
                // Pane-local lock (N13): this pane's gestures answer to this pane's lock, not
                // whichever pane happens to hold keyboard focus.
                val remoteOwnsGesture = !currentSession.inputLocked &&
                    viewModel.terminalScrollForwardsToRemoteFor(currentSession)
                if (remoteOwnsGesture && viewModel.terminalMouseButtonTrackingFor(currentSession) &&
                    currentSession.mouseButtonDown
                ) {
                    // ?1002/?1003 with a mouse button held: the drag is button-motion events,
                    // sent by the Initial-pass tracker — converting them to wheel ticks here
                    // would double-report. A finger never holds a button there (touch is not
                    // forwarded), so a touch drag scrolls as wheel ticks below, never selects.
                    deltaPx
                } else if (remoteOwnsGesture) {
                    mouseWheelRemainderPx += deltaPx
                    val ticks = (mouseWheelRemainderPx / cellHeight.coerceAtLeast(1f)).toInt()
                    if (ticks != 0) {
                        mouseWheelRemainderPx -= ticks * cellHeight
                        val col = ((lastPointerPosition.x / cellWidth).toInt() + 1)
                            .coerceIn(1, latestCols.coerceAtLeast(1))
                        val row = ((lastPointerPosition.y / cellHeight).toInt() + 1)
                            .coerceIn(1, latestVisibleRows.coerceAtLeast(1))
                        viewModel.terminalMouseWheelFor(
                            currentSession,
                            wheelUp = ticks > 0,
                            ticks = kotlin.math.abs(ticks),
                            col = col,
                            row = row,
                        )
                    }
                    deltaPx
                } else {
                    val routerOwnsGesture = tuiRouter.routedToTui || tuiRouter.awaitingResolution ||
                        (tuiRouter.isIdle && viewport.followTail)
                    if (routerOwnsGesture) {
                        val startedPending = tuiRouter.isIdle
                        val action = tuiRouter.onDelta(deltaPx, pagePx, firstPagePx)
                        if (startedPending && tuiRouter.awaitingResolution) {
                            tuiRouterScope.launch {
                                val answer = async {
                                    viewModel.isPaneTuiActiveFor(
                                        currentSession,
                                        maxAgeMs = PANE_ALT_GESTURE_CACHE_MS,
                                    )
                                }
                                val early = withTimeoutOrNull(120) { answer.await() }
                                if (early != null) {
                                    applyTuiAction(tuiRouter.resolve(early, pagePx, firstPagePx))
                                } else {
                                    // No answer within the slop window: replay the buffered
                                    // deltas locally right away instead of freezing the gesture,
                                    // then let the late answer switch the route mid-gesture if
                                    // it turns out a TUI owns the pane (router.resolve handles
                                    // the optimistic-local route).
                                    applyTuiAction(tuiRouter.replayBufferedLocally())
                                    val late = runCatching { answer.await() }.getOrNull()
                                    if (late != null) {
                                        applyTuiAction(tuiRouter.resolve(late, pagePx, firstPagePx))
                                    }
                                }
                            }
                        }
                        applyTuiAction(action)
                        tuiRouterIdleGeneration++
                        // Consume the full delta while the router owns the gesture so flings decay
                        // against it, not the (motionless) local viewport.
                        deltaPx
                    } else {
                        // Router resolved LOCAL (or the viewport is already off the tail): plain
                        // local scrolling with its original honest boundary behavior.
                        localScroll(deltaPx)
                    }
                }
            }

            val visibleFindMatches = remember(currentSession.find.matches, snapshot.firstRow, snapshot.rows.size, snapshot.rowAbove != null) {
                // From the row above the window too: a drag toward older rows draws it.
                val top = snapshot.firstRow - (if (snapshot.rowAbove != null) 1 else 0)
                val last = snapshot.firstRow + snapshot.rows.size
                currentSession.find.matches.filter { it.endRow >= top && it.row < last }
            }
            // Memoized on the snapshot's row list: recompositions that keep the same published
            // snapshot (focus, font, cursor) skip the join; a new published snapshot rebuilds it,
            // as its text may have changed anywhere.
            val terminalOutputPrefix = stringResource(R.string.terminal_output_prefix)
            val terminalContentDescription = remember(snapshot.rows, snapshot.cols, terminalOutputPrefix) {
                terminalContentDescriptionText(snapshot.rows, snapshot.cols, terminalOutputPrefix)
            }
            // The canvas's reading/counting description is deliberately short; copying is
            // its reading path. But the long-press copy dialog is suppressed under
            // mouse-tracking apps, leaving TalkBack with no path at all — so the same two
            // copy options ride here as custom actions, mouse-tracking or not.
            val copyVisibleActionLabel = stringResource(R.string.copy_visible_screen_action)
            val copyFullActionLabel = stringResource(R.string.copy_full_buffer_action)
            TerminalCanvas(
                snapshot = snapshot,
                palette = palette,
                cursorOn = cursorOn,
                cellWidthPx = cellWidth,
                cellHeightPx = cellHeight,
                fontSizePx = fontSizePx,
                findMatches = visibleFindMatches,
                currentFindMatch = currentSession.find.currentMatch,
                scrollOffsetPx = viewport.scrollOffsetPx,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("terminal.canvas.${currentSession.id}")
                    .semantics {
                        contentDescription = terminalContentDescription
                        customActions = listOf(
                            CustomAccessibilityAction(copyVisibleActionLabel) {
                                currentSession.copyCaptureError = null
                                val liveSnapshot = currentSession.terminalScreen
                                val start = viewport.firstVisibleRow.coerceIn(0, liveSnapshot.totalRows)
                                currentSession.copyDialogKind = CopyDialogKind.Visible
                                currentSession.copyDialogText = viewModel.terminalBufferTextFor(
                                    currentSession,
                                    full = false,
                                    firstRow = start,
                                    rowCount = visibleRowCount,
                                )
                                true
                            },
                            CustomAccessibilityAction(copyFullActionLabel) {
                                currentSession.copyOptionsOpen = true
                                captureFullBufferText(fromOptions = true, kindBefore = null)
                                true
                            },
                        )
                    }
                    .pointerInput(currentSession.id, isFocused, cellWidth, cellHeight) {
                        // Initial-pass tracker: records the pointer's current position before
                        // the scrollable consumes the event in the Main pass, so wheel sequences
                        // can report the gesture's real cell coordinates — and forwards mouse
                        // press/release (+ drag motion under ?1002/?1003) to an app that tracks
                        // the mouse, at the gesture's cell. Routing (reporting modes, pane
                        // lock) is the ViewModel's decision; local taps are untouched here.
                        // Drag state lives on the session (see ShellSession.mouseButtonDown):
                        // the ViewModel dispatches and tracks it, so a lock, a cancelled loop or
                        // a reconnect can release/reset it (round-2 N6).
                        awaitPointerEventScope {
                            try {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull() ?: continue
                                    lastPointerPosition = change.position
                                    lastPointerType = change.type
                                    val col = ((change.position.x / cellWidth).toInt() + 1)
                                        .coerceIn(1, latestCols.coerceAtLeast(1))
                                    val row = (((change.position.y + viewport.scrollOffsetPx) / cellHeight).toInt() + 1)
                                        .coerceIn(1, latestVisibleRows.coerceAtLeast(1))
                                    if (currentSession.inputLocked) {
                                        // N6: release the held button at this cell before
                                        // standing down — clearing the flag alone strands it.
                                        if (currentSession.mouseButtonDown) {
                                            viewModel.terminalMouseButtonFor(
                                                currentSession, pressed = false, col, row,
                                                button = currentSession.mouseHeldButton, forceRelease = true,
                                            )
                                        }
                                        continue
                                    }
                                    // Touch keeps the phone's own gestures, whatever the app
                                    // tracks: a tap shows the keyboard, a drag scrolls, a long
                                    // press copies (owner, 2026-12-14: a tap that moved the cursor
                                    // "defeats the purpose of a terminal", a drag selected text).
                                    // Only a real mouse's press, drag and hover reach the app;
                                    // a tap can opt in as a click (onTap below).
                                    if (!forwardsPointerToMouseApp(change.type)) continue
                                    // Real button identity (N7): this Compose version carries
                                    // the held-button set on the event (no per-change button);
                                    // a press event's set already names its button (right =
                                    // secondary, middle = tertiary), motion follows the held
                                    // set, falling back to the captured press for touch pointers
                                    // (whose events carry no button bits).
                                    val heldButton = heldMouseButtonCode(
                                        primaryHeld = event.buttons.isPrimaryPressed,
                                        secondaryHeld = event.buttons.isSecondaryPressed,
                                        tertiaryHeld = event.buttons.isTertiaryPressed,
                                        fallback = if (change.pressed && !change.previousPressed) 0 else currentSession.mouseHeldButton,
                                    )
                                    when {
                                        change.pressed && !change.previousPressed -> {
                                            if (!isFocused) {
                                                // N7 focus-first: an unfocused pane takes focus
                                                // instead of forwarding this press — the app
                                                // never sees a press the user meant as a focus tap.
                                                onRequestFocus()
                                                continue
                                            }
                                            viewModel.terminalMouseButtonFor(currentSession, pressed = true, col, row, button = heldButton)
                                        }
                                        change.pressed && change.previousPressed -> {
                                            if (currentSession.mouseButtonDown) {
                                                viewModel.terminalMouseMotionFor(currentSession, pressed = true, col, row, button = heldButton)
                                            }
                                        }
                                        !change.pressed && change.previousPressed -> {
                                            if (currentSession.mouseButtonDown) {
                                                viewModel.terminalMouseButtonFor(
                                                    currentSession, pressed = false, col, row,
                                                    button = currentSession.mouseHeldButton,
                                                )
                                            }
                                        }
                                        !change.pressed && !change.previousPressed && change.type == PointerType.Mouse -> {
                                            // N7 ?1003 hover: unpressed motion, focused panes only.
                                            if (isFocused) {
                                                viewModel.terminalMouseMotionFor(currentSession, pressed = false, col, row, button = 3)
                                            }
                                        }
                                    }
                                }
                            } finally {
                                // Loop cancelled (dispose/restart) mid-drag: release at the
                                // last known cell so the remote button is never left held.
                                viewModel.terminalMouseReleaseForcedFor(currentSession)
                            }
                        }
                    }
                    .overscroll(overscrollEffect)
                    .scrollable(
                        state = terminalScrollState,
                        orientation = Orientation.Vertical,
                        overscrollEffect = overscrollEffect,
                    )
                    .pointerInput(isFocused, cellWidth, cellHeight) {
                        detectTapGestures(
                            onTap = { offset ->
                                val mouseApp = viewModel.terminalMouseReportsFor(currentSession)
                                // A real mouse's click on an app that tracks the mouse already
                                // went out from the Initial-pass tracker: it must not also open
                                // a link or summon the keyboard here.
                                if (mouseApp && forwardsPointerToMouseApp(lastPointerType)) {
                                    if (!isFocused) onRequestFocus()
                                    return@detectTapGestures
                                }
                                // A finger's tap reaches such an app only when the user opted in
                                // (Settings, off by default), as one click at the tapped cell —
                                // and it still brings up the keyboard: a tap never takes it away.
                                if (mouseApp && viewModel.terminalTouchSendsMouseClicks && isFocused && !currentSession.inputLocked) {
                                    val clickCol = ((offset.x / cellWidth).toInt() + 1).coerceIn(1, latestCols.coerceAtLeast(1))
                                    val clickRow = (((offset.y + viewport.scrollOffsetPx) / cellHeight).toInt() + 1)
                                        .coerceIn(1, latestVisibleRows.coerceAtLeast(1))
                                    if (viewModel.terminalMouseButtonFor(currentSession, pressed = true, clickCol, clickRow)) {
                                        viewModel.terminalMouseButtonFor(currentSession, pressed = false, clickCol, clickRow)
                                    }
                                    focusRequester.requestFocus()
                                    keyboard?.show()
                                    return@detectTapGestures
                                }
                                // A tap on a URL opens it; anywhere else keeps the old behavior
                                // (summon keyboard / focus the pane). Read the session's snapshot
                                // fresh — this closure outlives the composition it captured.
                                // An OSC 8 link on the tapped cell wins over text matching. The
                                // logical line is rebuilt across soft-wrapped rows and across a
                                // hard-wrapped full row so a URL that wrapped at the right edge
                                // still matches end to end.
                                val snap = currentSession.terminalScreen
                                // Content is drawn translated by the fractional drag offset, so
                                // the tapped row shifts back by the same amount.
                                val rowIdx = ((offset.y + viewport.scrollOffsetPx) / cellHeight)
                                    .toInt().coerceAtLeast(0)
                                val col = (offset.x / cellWidth).toInt()
                                val url = if (viewModel.terminalLinkDetection) {
                                    snap.rows.getOrNull(rowIdx)?.let { terminalOsc8LinkAt(it, col) }
                                        ?: logicalLineAt(snap.rows, rowIdx, cols = snap.cols)?.let { (line, colOffset) ->
                                            terminalLinkAt(
                                                line,
                                                colOffset + terminalColumnToTextIndex(snap.rows[rowIdx], col),
                                            )
                                        }
                                } else null
                                if (url != null) {
                                    if (!openLink(linkContext, url, viewModel.linkOpenInApp, linkToolbarColor)) {
                                        android.widget.Toast.makeText(
                                            linkContext, linkResources.getString(R.string.no_app_on_this_device_can), android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                } else if (isFocused && !currentSession.inputLocked) {
                                    focusRequester.requestFocus()
                                    keyboard?.show()
                                } else {
                                    // Read-only taps may focus a split pane for scrolling but never
                                    // summon its keyboard.
                                    if (!isFocused) onRequestFocus()
                                }
                            },
                            onLongPress = {
                                if (!isFocused) onRequestFocus()
                                // A mouse-tracking app owns a real mouse's long press (its
                                // press is already down); a finger's long press always copies.
                                if (forwardsPointerToMouseApp(lastPointerType) &&
                                    viewModel.terminalMouseReportsFor(currentSession)
                                ) return@detectTapGestures
                                val liveSnapshot = currentSession.terminalScreen
                                val start = viewport.firstVisibleRow.coerceIn(0, liveSnapshot.totalRows)
                                currentSession.copyCaptureError = null
                                currentSession.copyDialogKind = CopyDialogKind.Visible
                                currentSession.copyDialogText = viewModel.terminalBufferTextFor(
                                    currentSession,
                                    full = false,
                                    firstRow = start,
                                    rowCount = visibleRowCount,
                                )
                            }
                        )
                    },
            )

            // Position thumb while scrolled up: height ∝ visible/total rows, offset ∝ how far
            // the viewport start sits in its [0, total-visible] range. Stateless — everything
            // here derives from the already-published snapshot/viewport.
            if (scrolledUp && snapshot.totalRows > latestVisibleRows) {
                val maxFirst = (snapshot.totalRows - latestVisibleRows).coerceAtLeast(1)
                val heightFraction = (latestVisibleRows.toFloat() / snapshot.totalRows)
                    .coerceIn(0.02f, 1f)
                val positionFraction = (snapshot.firstRow.toFloat() / maxFirst).coerceIn(0f, 1f)
                val viewportHeightPx = constraints.maxHeight.toFloat()
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(
                            top = with(density) {
                                (viewportHeightPx * positionFraction * (1f - heightFraction)).toDp()
                            },
                            end = 2.dp,
                        )
                        .width(3.dp)
                        .height(
                            with(density) {
                                (viewportHeightPx * heightFraction).toDp().coerceAtLeast(24.dp)
                            },
                        )
                        .background(
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                            RoundedCornerShape(2.dp),
                        ),
                )
            }

            // Jump-to-bottom control. Shown once the user scrolls up off the tail (local
            // viewport). A tap always jumps the local viewport to the tail, and when the pane
            // is also suspected in tmux copy-mode (tmuxScrolledBack) it exits copy-mode too —
            // the flagged remote state is never left diverged from the local jump.
            if (scrolledUp) {
                val jumpScope = rememberSafeCoroutineScope("ShellScreen")
                IconButton(
                    onClick = {
                        // Kill any in-flight fling first — its remaining deltas would otherwise
                        // land after the jump and drag the viewport straight back off the tail.
                        jumpScope.launch {
                            terminalScrollState.stopScroll()
                            // Behind the same flag that tracked the remote scroll: also leave
                            // tmux copy-mode so the pane itself returns to its live tail.
                            if (currentSession.tmuxScrolledBack) {
                                viewModel.terminalJumpToLiveTailFor(currentSession)
                            }
                            val bottom = viewport.jumpToTail(currentSession.terminalScreen.totalRows, visibleRowCount)
                            viewModel.updateTerminalViewportFor(currentSession, bottom, visibleRowCount, followTail = true)
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .size(48.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.30f))
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                            RoundedCornerShape(24.dp),
                        ),
                ) {
                    Icon(
                        Icons.Filled.KeyboardDoubleArrowDown,
                        contentDescription = stringResource(R.string.jump_to_bottom),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            // Find in terminal. The search runs again as output arrives while the bar is open, but
            // debounced: a changed published snapshot must stay put for a quiet period before its
            // (full-scrollback) re-search runs, so an output burst costs one search, not one per
            // poll tick. The published snapshot is only the visible range, so it cannot be searched
            // instead without changing the match set — the search still takes the full buffer.
            val findQuery = currentSession.findQuery
            val find = currentSession.find
            val findScope = rememberSafeCoroutineScope("ShellScreen")
            val findBarRows = with(density) { ceil(56.dp.toPx() / cellHeight).toInt() }
            fun revealFindMatch(match: TerminalMatch?) {
                match ?: return
                findScope.launch {
                    terminalScrollState.stopScroll()
                    val first = viewport.reveal(match.row, currentSession.terminalScreen.totalRows, visibleRowCount, findBarRows)
                    viewModel.updateTerminalViewportFor(currentSession, first, visibleRowCount, viewport.followTail)
                }
            }
            SafeLaunchedEffect(findQuery) {
                if (findQuery == null) {
                    find.clear()
                    return@SafeLaunchedEffect
                }
                find.beginSearch()
                delay(150)
                var searched = currentSession.terminalScreen
                find.showResults(
                    withContext(Dispatchers.Default) { viewModel.terminalMatchesFor(currentSession, findQuery) },
                    bottomRow = viewport.firstVisibleRow + visibleRowCount - 1,
                )
                revealFindMatch(find.currentMatch)
                while (true) {
                    delay(500)
                    var now = currentSession.terminalScreen
                    if (now === searched) continue
                    // Quiet period: keep waiting while snapshots keep changing (300ms polls,
                    // capped at ~1.2s so a continuously streaming pane still refreshes).
                    var waitedMs = 0
                    while (waitedMs < 1_200) {
                        delay(300)
                        waitedMs += 300
                        val latest = currentSession.terminalScreen
                        if (latest === now) break
                        now = latest
                    }
                    if (now === searched) continue
                    val trimmed = (now.trimmedRows - searched.trimmedRows).toInt()
                    val previousTotal = searched.totalRows
                    // Delta rescan: matches in rows that cannot have changed (above the live
                    // screen window, less the trim) are kept, shifted by the trim; only the
                    // tail window that may have been rewritten is re-searched. A generation
                    // change (scrollback adopted/cleared, resize reflowed) or a shrink beyond
                    // the trim falls back to a full rescan.
                    val needsFullRescan = findDeltaNeedsFullRescan(searched, now)
                    searched = now
                    if (needsFullRescan) {
                        find.beginSearch()
                        find.refresh(
                            withContext(Dispatchers.Default) { viewModel.terminalMatchesFor(currentSession, findQuery) },
                            trimmed.coerceAtLeast(0),
                        )
                    } else {
                        // Round-2 N9: back the split row up to its logical line's first row
                        // BEFORE splitting kept/fresh — a window starting mid-wrap cannot
                        // find a straddling match (kept excludes it, fresh starts too late),
                        // and backing up can overlap the kept set, which the merge dedups.
                        val requestedFromRow = (previousTotal - trimmed - visibleRowCount - 2).coerceAtLeast(0)
                        val fromRow = viewModel.terminalLogicalLineStartRowFor(currentSession, requestedFromRow)
                        val kept = find.matches
                            .filter { it.row - trimmed >= 0 && it.endRow - trimmed < fromRow }
                            .map { it.copy(row = it.row - trimmed, endRow = it.endRow - trimmed) }
                        find.beginSearch()
                        val fresh = withContext(Dispatchers.Default) {
                            viewModel.terminalMatchesFor(currentSession, findQuery, fromRow)
                        }
                        find.refresh(mergeDeltaFindMatches(kept, fresh), trimmed)
                    }
                }
            }
            if (findQuery != null) {
                fun closeFind() {
                    currentSession.findQuery = null
                    if (isFocused && !viewModel.terminalReadOnly) {
                        focusRequester.requestFocus()
                        keyboard?.show()
                    }
                }
                BackHandler { closeFind() }
                TerminalFindBar(
                    query = findQuery,
                    onQuery = { currentSession.findQuery = it },
                    find = find,
                    onOlder = { revealFindMatch(find.older()) },
                    onNewer = { revealFindMatch(find.newer()) },
                    onClose = { closeFind() },
                    modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(4.dp),
                )
            }

            val endedExitStatus = currentSession.endedExitStatus
            if (currentSession.reconnecting || currentSession.disconnectError != null || endedExitStatus != null) {
                val reconnecting = currentSession.reconnecting
                val message = if (reconnecting) {
                    if (currentSession.persistent) {
                        "Connection lost. Reconnecting to tmux session…"
                    } else {
                        "Connection lost. Reconnecting…"
                    }
                } else if (endedExitStatus != null) {
                    currentSession.endedBecause?.let { "$it. Scrollback kept." }
                        ?: stringResource(R.string.session_ended_exit, endedExitStatus)
                } else {
                    currentSession.disconnectError ?: "Server disconnected."
                }
                // A clean exit is not a failure, so it is not shown in the error colours.
                val statusContainer = when {
                    reconnecting -> MaterialTheme.colorScheme.tertiaryContainer
                    endedExitStatus != null -> MaterialTheme.colorScheme.surfaceContainerHighest
                    else -> MaterialTheme.colorScheme.errorContainer
                }
                val statusContent = when {
                    reconnecting -> MaterialTheme.colorScheme.onTertiaryContainer
                    endedExitStatus != null -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onErrorContainer
                }
                val statusBorder = when {
                    reconnecting -> MaterialTheme.colorScheme.tertiary
                    endedExitStatus != null -> MaterialTheme.colorScheme.outline
                    else -> MaterialTheme.colorScheme.error
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(statusContainer)
                        .border(1.dp, statusBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (reconnecting) {
                        CircularProgressIndicator(
                            color = statusBorder,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        message,
                        color = statusContent,
                        fontSize = 12.sp,
                        fontFamily = OmniFonts.mono,
                        // A message longer than the row wraps rather than pushing Retry off screen.
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (endedExitStatus != null || (currentSession.tmuxSessionMissing && !reconnecting)) {
                        // The shell exited on the server, or its tmux session is gone, so there is
                        // nothing to retry; the scrollback stays until this dismisses it.
                        TextButton(
                            onClick = { viewModel.requestDisconnectSession(currentSession.id) },
                            modifier = Modifier.testTag("shell.dismiss"),
                        ) {
                            Text(stringResource(R.string.dismiss), color = OmniTheme.status.info, fontSize = 11.sp)
                        }
                    } else if (!reconnecting && !currentSession.isConnected) {
                        TextButton(onClick = { viewModel.retrySession(currentSession.id) }) {
                            Text(stringResource(R.string.retry), color = OmniTheme.status.info, fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // Invisible input sink: captures soft-keyboard text + hardware special keys. Only the
        // focused pane mounts it — in split view the unfocused pane is display + gesture only, so
        // there's a single keyboard target and no ambiguity about which remote receives typing.
        // The gate is this pane's own lock: the focused pane is this pane, and its lock is the
        // read-only state (a locked source fans out nowhere — receivers are filtered per pane).
        if (isFocused && !currentSession.inputLocked) {
        val inputFieldState = remember(sessionId) { mutableStateOf(TextFieldValue("")) }
        var inputField by inputFieldState
        // Every edit is diffed against what the field's own buffer held, not against inputField: keys
        // that land before the field takes inputField back would otherwise be sent twice.
        val fieldBuffer = rememberTerminalInputBuffer(sessionId, inputFieldState)
        val smartSwipe = viewModel.smartSwipeInput
        // A typed line whose Enter came in the same commit, waiting one frame in case it is the first
        // piece of a paste (see HeldTypedLine).
        val heldLineState = remember(sessionId) { mutableStateOf<HeldTypedLine?>(null) }
        var heldLine by heldLineState

        // Swipe-typing mode keeps the keyboard's text in the field and mirrors edits to the remote by
        // diffing, exactly like a plain text editor: when the field changes we drop the part that no
        // longer matches (remote BACKSPACEs) and type the new tail. Autocorrect and swipe-revision are
        // just field edits, so they reach the shell correctly. Once a shell-owned key (Enter/Tab/arrows/
        // Ctrl) acts on the line, the shell owns it and our local copy is stale, so we resync to empty.
        val resyncSwipeField = { inputField = TextFieldValue("") }
        DisposableEffect(sessionId, smartSwipe) {
            val ownedCallback = if (smartSwipe) resyncSwipeField else null
            viewModel.pendingSwipeFlush = ownedCallback
            onDispose {
                if (viewModel.pendingSwipeFlush === ownedCallback) viewModel.pendingSwipeFlush = null
            }
        }

        // Submits a typed line up to the Enter committed with it.
        val submitLine: (HeldTypedLine) -> Unit = { (prevText, newText) ->
            if (smartSwipe) {
                val newline = newText.indexOfFirst { it == '\n' || it == '\r' }
                diffToRemote(prevText, newText.substring(0, newline), viewModel)
                viewModel.sendKey(TermKey.ENTER)
                val newlineLength = if (newText.startsWith("\r\n", newline)) 2 else 1
                val remainder = newText.substring(newline + newlineLength)
                if (remainder.isNotEmpty()) viewModel.pasteText(remainder)
            } else {
                // Preserve the entire clipboard/IME block, including every newline. The old
                // path submitted only the first line and silently discarded the remainder.
                // A software keyboard's Enter is different: it arrives as one newline, but
                // an interactive PTY expects the terminal Enter key (CR). Sending the raw LF
                // only moved the cursor and left the command pending until another Enter.
                val typed = newText.removePrefix(prevText)
                if (isSingleTerminalEnter(typed)) viewModel.sendKey(TermKey.ENTER)
                else viewModel.pasteText(typed)
            }
        }
        // Sends the held line now: its frame is over, or a key that is not part of a paste follows it.
        val sendHeldLine = {
            heldLine?.let { line ->
                heldLine = null
                submitLine(line)
            }
        }
        SendHeldLineNextFrame(heldLineState) { sendHeldLine() }

        BasicTextField(
            value = inputField,
            onValueChange = { tfv ->
                val newText = tfv.text
                // Detect a genuine clipboard paste, not a long-but-incremental swipe line. A paste
                // drops a big chunk in one change; fast swipe-typing instead grows the field a word
                // (or a re-revised composing region) at a time. Gate on the size of the *inserted
                // delta* over the previous field, not the field's absolute length — otherwise a long
                // command typed by swipe (or a momentary multi-word composing region the IME hands us
                // mid-gesture) was being misread as a paste and popped the confirm dialog.
                val prevText = fieldBuffer.onEdit(newText)
                // While a paste waits for the user's answer nothing typed is sent. The field keeps
                // the pasted text until its next frame, so a keyboard's follow-up edit in that frame
                // (finishing its composing text, moving the selection) was diffed against the paste
                // and sent the lines after the first one while the dialog was open. Text a keyboard
                // adds after the paste (one that commits a paste in pieces) joins the paste; every
                // other edit is dropped.
                viewModel.pendingTerminalPaste?.let { pending ->
                    // A tmux-buffer preview is not text being composed: keyboard pieces joining
                    // it would make the preview lie about what paste-buffer will insert.
                    if (!pending.tmuxBufferPaste && newText.length > prevText.length && newText.startsWith(prevText)) {
                        viewModel.pendingTerminalPaste = pending.copy(text = pending.text + newText.substring(prevText.length))
                    }
                    inputField = TextFieldValue("")
                    return@BasicTextField
                }
                heldLine?.let { line ->
                    // More text in the frame of a typed line is a paste committed in pieces: the
                    // whole of it asks first, the held line included.
                    if (newText.length > prevText.length && newText.startsWith(prevText)) {
                        heldLine = null
                        viewModel.pendingTerminalPaste = PendingTerminalPaste(
                            line.inserted + newText.substring(prevText.length),
                            viewModel.captureTerminalPasteTarget(currentSession),
                        )
                    }
                    if (newText.startsWith(prevText)) {
                        inputField = TextFieldValue("")
                        return@BasicTextField
                    }
                    sendHeldLine()
                }
                val inserted = insertedCodePoints(prevText, newText)
                if (terminalImeCommitNeedsConfirmation(inserted)) {
                    // A paste that asks first (typed text with only its trailing Enter does not):
                    // hand it to the paste dialog and clear the field. The text before it has
                    // already been sent.
                    viewModel.pendingTerminalPaste = PendingTerminalPaste(
                        inserted,
                        viewModel.captureTerminalPasteTarget(currentSession),
                    )
                    inputField = TextFieldValue("")
                    return@BasicTextField
                }
                // A sticky Ctrl/Alt/Shift modifier (armed from the key bar) transforms the next
                // typed character (control/meta byte, or uppercase). That can't be expressed as an
                // editor-style line diff, so when one is armed we route the freshly-inserted text
                // straight through typeText() — which applies and then clears the modifier — and
                // keep the hidden field empty. This is the only path that honors CTRL/ALT/SHFT for
                // soft-keyboard and swipe input; without it the modifier was silently dropped
                // (issue: Ctrl/Shift had no effect in the mini keyboard).
                if (viewModel.isCtrlPressed || viewModel.isAltPressed || viewModel.isShiftPressed) {
                    if (newText.length > prevText.length) {
                        val p = commonCodePointPrefixIndex(prevText, newText)
                        var end = (p + (newText.length - prevText.length)).coerceAtMost(newText.length)
                        if (end in 1 until newText.length &&
                            Character.isHighSurrogate(newText[end - 1]) && Character.isLowSurrogate(newText[end])
                        ) end++
                        val inserted = newText.substring(p, end)
                        if (inserted.isNotEmpty()) viewModel.typeText(inserted)
                        inputField = TextFieldValue("")
                    } else if (newText != prevText) {
                        // A mid-line deletion (swipe revision, autocorrect) while a modifier is
                        // armed: the old code dropped it on the floor — the field cleared and no
                        // BACKSPACEs ever reached the shell. Route it as a plain line diff,
                        // which does not touch the armed chord, and keep the field mirroring
                        // the remote line the diff produced.
                        diffToRemote(prevText, newText, viewModel)
                        inputField = TextFieldValue(
                            text = newText,
                            selection = androidx.compose.ui.text.TextRange(newText.length),
                        )
                    } else {
                        inputField = TextFieldValue("")
                    }
                    return@BasicTextField
                }
                // Enter committed as text (rare for soft keyboards): submit the line up to it.
                if (newText.any { it == '\n' || it == '\r' }) {
                    val line = HeldTypedLine(prevText, newText, inserted)
                    if (isTypedTextWithTerminalEnter(inserted) && !isSingleTerminalEnter(inserted)) heldLine = line
                    else submitLine(line)
                    inputField = TextFieldValue("")
                    return@BasicTextField
                }

                if (smartSwipe) {
                    // Editor-style: send the delta between the old field and the new field.
                    diffToRemote(prevText, newText, viewModel)
                    inputField = TextFieldValue(
                        text = newText,
                        selection = androidx.compose.ui.text.TextRange(newText.length),
                    )
                } else {
                    // Stream mode: field stays empty, each commit goes straight through (max fidelity).
                    // Stream-mode IME commits are typing, not necessarily clipboard pastes; never
                    // invent a trailing space or wrap them in bracketed-paste markers.
                    if (newText.startsWith(prevText)) viewModel.typeText(newText.substring(prevText.length))
                    else diffToRemote(prevText, newText, viewModel)
                    inputField = TextFieldValue("")
                }
            },
            cursorBrush = SolidColor(Color.Transparent),
            textStyle = TerminalTextStyle.copy(color = Color.Transparent),
            keyboardOptions = KeyboardOptions(
                // A terminal needs literal keystrokes: no autocorrect, no auto-capitalization.
                // Sentence-casing would uppercase the first letter of every command (and after each
                // period), which is wrong for shell input.
                autoCorrectEnabled = false,
                capitalization = KeyboardCapitalization.None,
                // Swipe mode: Ascii keyboard so gesture keyboards offer swipe-typing and suggestions.
                // Stream mode: Password type, which makes IMEs disable swipe/suggestions/autocorrect so
                // every key arrives verbatim (max terminal fidelity).
                keyboardType = if (smartSwipe) KeyboardType.Ascii else KeyboardType.Password,
                imeAction = ImeAction.None,
            ),
            modifier = Modifier
                .align(Alignment.TopStart)
                .testTag("terminal.input.$sessionId")
                .size(2.dp)
                .alpha(0.01f)
                .focusRequester(focusRequester)
                .onFocusChanged { focus ->
                    // Tapping away / backgrounding ends the line; drop the local copy so a stale field
                    // can't re-diff against whatever the user does next.
                    if (smartSwipe && !focus.isFocused) inputField = TextFieldValue("")
                }
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    // Nothing typed is sent while a paste waits for the user's answer.
                    if (viewModel.pendingTerminalPaste != null) return@onPreviewKeyEvent true
                    sendHeldLine()
                    fun physicalKey(key: TermKey): Boolean {
                        // Hardware modifiers arm this chord only; they never clear a key-bar latch.
                        viewModel.setHardwareKeyModifier(StickyModifier.CTRL, e.isCtrlPressed)
                        viewModel.setHardwareKeyModifier(StickyModifier.ALT, e.isAltPressed)
                        viewModel.setHardwareKeyModifier(StickyModifier.SHIFT, e.isShiftPressed)
                        viewModel.sendKey(key)
                        return true
                    }
                    // A special key acts on the real shell line. In swipe mode our field copy is now
                    // stale (the shell will redraw the line), so resync it to empty after the key.
                    val handled = when (e.key) {
                        Key.Backspace -> physicalKey(TermKey.BACKSPACE)
                        Key.Enter, Key.NumPadEnter -> physicalKey(TermKey.ENTER)
                        Key.Tab -> physicalKey(TermKey.TAB)
                        Key.Escape -> physicalKey(TermKey.ESC)
                        Key.DirectionUp -> physicalKey(TermKey.UP)
                        Key.DirectionDown -> physicalKey(TermKey.DOWN)
                        Key.DirectionLeft -> physicalKey(TermKey.LEFT)
                        Key.DirectionRight -> physicalKey(TermKey.RIGHT)
                        Key.MoveHome -> physicalKey(TermKey.HOME)
                        Key.MoveEnd -> physicalKey(TermKey.END)
                        Key.Insert -> physicalKey(TermKey.INSERT)
                        Key.Delete -> physicalKey(TermKey.DELETE)
                        Key.PageUp -> physicalKey(TermKey.PAGE_UP)
                        Key.PageDown -> physicalKey(TermKey.PAGE_DOWN)
                        Key.F1 -> physicalKey(TermKey.F1)
                        Key.F2 -> physicalKey(TermKey.F2)
                        Key.F3 -> physicalKey(TermKey.F3)
                        Key.F4 -> physicalKey(TermKey.F4)
                        Key.F5 -> physicalKey(TermKey.F5)
                        Key.F6 -> physicalKey(TermKey.F6)
                        Key.F7 -> physicalKey(TermKey.F7)
                        Key.F8 -> physicalKey(TermKey.F8)
                        Key.F9 -> physicalKey(TermKey.F9)
                        Key.F10 -> physicalKey(TermKey.F10)
                        Key.F11 -> physicalKey(TermKey.F11)
                        Key.F12 -> physicalKey(TermKey.F12)
                        else -> {
                            // Android's text field handles unmodified printable keys. Ctrl/Alt
                            // combinations often never reach onValueChange, so translate them here.
                            // Android reports AltGr as Ctrl+Alt. Leave that combination to the
                            // text input path so international layouts are not intercepted.
                            val isAltGr = e.isCtrlPressed && e.isAltPressed
                            if ((e.isCtrlPressed || e.isAltPressed) && !isAltGr) {
                                val unicode = e.utf16CodePoint
                                if (unicode > 0 && !Character.isISOControl(unicode)) {
                                    viewModel.setHardwareKeyModifier(StickyModifier.CTRL, e.isCtrlPressed)
                                    viewModel.setHardwareKeyModifier(StickyModifier.ALT, e.isAltPressed)
                                    viewModel.setHardwareKeyModifier(StickyModifier.SHIFT, e.isShiftPressed)
                                    viewModel.typeText(String(Character.toChars(unicode)))
                                    true
                                } else false
                            } else false
                        }
                    }
                    // sendKey() already triggers pendingSwipeFlush (resync); this covers the few keys
                    // above that we handle without going through sendKey — none today, but keep it safe.
                    handled
                },
        )
        } // end if (isFocused) — hidden input sink

        if (currentSession.copyOptionsOpen) {
            // The window covers text and buttons; the keyboard would lie over them both.
            SafeLaunchedEffect(Unit) { keyboard?.hide() }
            val wideLayout = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
            fun openSelectableText(kind: CopyDialogKind, text: String) {
                currentSession.copyCaptureError = null
                currentSession.copyDialogKind = kind
                currentSession.copyDialogText = text
                currentSession.copyOptionsOpen = false
            }

            Dialog(
                onDismissRequest = {
                    currentSession.copyOptionsOpen = false
                    currentSession.copyCaptureError = null
                    currentSession.remoteClipboardError = null
                },
                properties = DialogProperties(usePlatformDefaultWidth = false),
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        // The full-screen scrim Box was swallowing outside taps, so the dialog never
                        // dismissed on click-outside. Make the scrim itself dismiss (no ripple), and
                        // let the Surface below consume taps so taps on the card don't bubble up.
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClickLabel = stringResource(R.string.dismiss),
                        ) { currentSession.copyOptionsOpen = false }
                        .padding(horizontal = 18.dp, vertical = if (wideLayout) 8.dp else 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            // No fixed height cap: the card may use the whole padded window so every
                            // option fits without scrolling on ordinary phones; the middle group
                            // still scrolls when large text or landscape leaves too little room.
                            // Swallow taps on the card so the scrim doesn't dismiss it,
                            // without a clickable (that announced a button doing nothing).
                            .pointerInput(Unit) { detectTapGestures { } },
                        shape = RoundedCornerShape(8.dp),
                        tonalElevation = 6.dp,
                    ) {
                        /** The phone clipboard's text, read here because the UI layer owns it. */
                        fun phoneClipboardText(): String? {
                            val clipboard = linkContext.getSystemService(android.content.ClipboardManager::class.java)
                            val clip = clipboard?.primaryClip
                            return if (clip != null && clip.itemCount > 0) {
                                clip.getItemAt(0).coerceToText(linkContext)?.toString()
                            } else null
                        }
                        @Composable
                        fun PasteAction() {
                            Text(stringResource(R.string.terminal_input), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Button(
                                onClick = {
                                    val pasteTarget = viewModel.captureTerminalPasteTarget(currentSession)
                                    val text = phoneClipboardText()
                                    // Round-2 N12: this pane's own lock, not the focused pane's —
                                    // the options menu belongs to the pane it was opened on.
                                    when (terminalClipboardPasteAction(text, currentSession.inputLocked)) {
                                        TerminalClipboardPasteAction.EMPTY -> android.widget.Toast.makeText(
                                            linkContext,
                                            linkResources.getString(R.string.clipboard_has_no_text_to_paste),
                                            android.widget.Toast.LENGTH_SHORT,
                                        ).show()
                                        TerminalClipboardPasteAction.BLOCKED_READ_ONLY -> android.widget.Toast.makeText(
                                            linkContext,
                                            linkResources.getString(R.string.disable_read_only_mode_before_pasting),
                                            android.widget.Toast.LENGTH_SHORT,
                                        ).show()
                                        TerminalClipboardPasteAction.CONFIRM -> {
                                            currentSession.copyOptionsOpen = false
                                            viewModel.pendingTerminalPaste = PendingTerminalPaste(text.orEmpty(), pasteTarget)
                                        }
                                        TerminalClipboardPasteAction.SEND -> {
                                            currentSession.copyOptionsOpen = false
                                            viewModel.pasteText(text.orEmpty(), pasteTarget)
                                        }
                                    }
                                },
                                enabled = !currentSession.inputLocked && currentSession.pasteFeedback?.busy != true,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Filled.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (currentSession.inputLocked) stringResource(R.string.paste_unavailable_in_read_only_mode) else stringResource(R.string.paste_from_clipboard))
                            }
                        }
                        /**
                         * The host-side copy, beside the phone-clipboard paste above. The dialog
                         * stays open while it runs (busy disables it and the failure shows inline);
                         * success closes it through the awaited copy helper.
                         */
                        @Composable
                        fun CopyHostAction() {
                            val busy = currentSession.remoteClipboardBusy
                            val persistent = currentSession.persistent
                            OutlinedButton(
                                onClick = {
                                    viewModel.copyRemoteClipboardToPhone(currentSession) { text ->
                                        currentSession.copyOptionsOpen = false
                                        copyWithConfirmation(text)
                                    }
                                },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("terminal.clipboard.copyHost"),
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(if (persistent) R.string.copy_tmux_buffer else R.string.copy_host_clipboard))
                            }
                            if (busy) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.remote_clipboard_working), fontSize = 12.sp)
                                }
                            }
                            currentSession.remoteClipboardError?.let { message ->
                                Text(message, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                            }
                        }
                        /** What else the host's clipboard can do: in the scrolled part, so it never squeezes the copy actions. */
                        @Composable
                        fun MoreHostClipboardActions() {
                            val busy = currentSession.remoteClipboardBusy
                            val persistent = currentSession.persistent
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                IconTextButton(
                                    Icons.Filled.ContentPaste,
                                    when {
                                        currentSession.inputLocked -> stringResource(R.string.paste_unavailable_in_read_only_mode)
                                        persistent -> stringResource(R.string.paste_tmux_buffer)
                                        else -> stringResource(R.string.paste_host_clipboard)
                                    },
                                    "terminal.clipboard.pasteHost",
                                    enabled = !busy && !currentSession.inputLocked && currentSession.pasteFeedback?.busy != true,
                                ) {
                                    viewModel.pasteRemoteClipboardIntoSession(currentSession) {
                                        currentSession.copyOptionsOpen = false
                                        if (persistent) {
                                            android.widget.Toast.makeText(
                                                linkContext,
                                                linkResources.getString(R.string.tmux_buffer_pasted),
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    }
                                }
                                if (persistent) {
                                    IconTextButton(
                                        Icons.AutoMirrored.Filled.Send,
                                        stringResource(R.string.send_clipboard_to_tmux_buffer),
                                        "terminal.clipboard.sendToTmux",
                                        enabled = !busy,
                                    ) {
                                        val text = phoneClipboardText()
                                        if (text.isNullOrEmpty()) {
                                            android.widget.Toast.makeText(
                                                linkContext,
                                                linkResources.getString(R.string.clipboard_has_no_text_to_paste),
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                        } else {
                                            viewModel.sendPhoneClipboardToTmuxBuffer(currentSession, text) {
                                                currentSession.copyOptionsOpen = false
                                                android.widget.Toast.makeText(
                                                    linkContext,
                                                    linkResources.getString(R.string.clipboard_sent_to_tmux_buffer),
                                                    android.widget.Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        @Composable
                        fun SessionOptions(modifier: Modifier) {
                            Column(
                                modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    stringResource(R.string.use_this_when_an_incognito_keyboard),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                MoreHostClipboardActions()
                                HorizontalDivider()
                                // ── Session-scoped options (runtime only, not saved to settings) ──
                                // Rendered as Switch rows: the switch shows current state at a glance, and
                                // flipping it acts immediately. Unlike the copy actions, these stay on the
                                // menu after toggling so the user can adjust both without re-opening it.
                                Text(stringResource(R.string.this_session), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                                IconTextButton(Icons.Filled.Keyboard, stringResource(R.string.type_to_terminals), "terminal.typing.options") {
                                    currentSession.copyOptionsOpen = false
                                    viewModel.showTerminalTypingPicker = true
                                }
                                TerminalToggleRow(
                                    title = stringResource(R.string.swipe_typing),
                                    subtitle = if (viewModel.smartSwipeInput) "On — text streams as you swipe/autocorrect"
                                        else "Off — each keystroke is sent immediately",
                                    checked = viewModel.smartSwipeInput,
                                    onCheckedChange = { viewModel.toggleSmartSwipeRuntime() },
                                )
                                TerminalToggleRow(
                                    title = stringResource(R.string.keep_screen_on_2),
                                    subtitle = if (viewModel.isKeepScreenOnEnabled) "On — screen stays awake in this session"
                                        else "Off — screen may sleep normally",
                                    checked = viewModel.isKeepScreenOnEnabled,
                                    // Toggle directly: the long-press menu is already an explicit opt-in, so
                                    // skip the battery-warning follow-up dialog.
                                    onCheckedChange = { viewModel.toggleKeepScreenOnDirect() },
                                )
                                val host = servers.find { it.id == currentSession.serverId }
                                if (currentSession.persistent && host != null) {
                                    HostTmuxControlModeRow(
                                        value = host.tmuxControlMode,
                                        default = viewModel.tmuxControlMode,
                                        onCheckedChange = { viewModel.saveHostTmuxControlMode(host.id, it) },
                                        modifier = Modifier.fillMaxWidth(),
                                        tag = "terminal.tmuxControlMode",
                                    )
                                }
                            }
                        }
                        @Composable
                        fun RangeActions() = FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = {
                                    val start = viewport.firstVisibleRow.coerceIn(0, snapshot.totalRows)
                                    openSelectableText(CopyDialogKind.Visible, viewModel.terminalBufferTextFor(currentSession, full = false, firstRow = start, rowCount = visibleRowCount))
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.visible_screen))
                            }
                            OutlinedButton(
                                onClick = {
                                    captureFullBufferText(fromOptions = true, kindBefore = currentSession.copyDialogKind)
                                },
                                enabled = !currentSession.copyCaptureBusy,
                                modifier = Modifier.weight(1f).testTag("terminal.clipboard.fullBuffer"),
                            ) {
                                CopyCaptureBusyIndicator()
                                Text(stringResource(R.string.full_buffer))
                            }
                        }
                        @Composable
                        fun RowScope.ClosingActions() {
                            OutlinedButton(
                                onClick = {
                                    currentSession.copyOptionsOpen = false
                                    confirm.ask(
                                        confirm.str(R.string.clear_scrollback_2),
                                        confirm.str(R.string.clear_the_current_terminal_scrollback_buffer),
                                        confirmLabel = confirm.str(R.string.clear),
                                    ) {
                                        viewModel.clearTerminalScrollbackFor(currentSession)
                                    }
                                },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("terminal.clipboard.clearScrollback"),
                                // Narrow sides, so the longest word stays whole beside Cancel with large text.
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            ) {
                                Text(stringResource(R.string.clear_scrollback), color = OmniTheme.status.error)
                            }
                            TextButton(
                                onClick = { currentSession.copyOptionsOpen = false },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            ) {
                                Text(stringResource(R.string.cancel))
                            }
                        }
                        @Composable
                        fun FindAction() {
                            OutlinedButton(
                                onClick = {
                                    currentSession.copyOptionsOpen = false
                                    currentSession.findQuery = currentSession.findQuery ?: ""
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.find_in_terminal))
                            }
                        }
                        @Composable
                        fun CopyHeading(withDescription: Boolean) {
                            Text(stringResource(R.string.copy_terminal_text), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            if (withDescription) {
                                Text(stringResource(R.string.choose_the_terminal_text_range_to), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        @Composable
                        fun AllButClosing(sessionOptions: Modifier) {
                            PasteAction()
                            CopyHostAction()
                            SessionOptions(sessionOptions)
                            HorizontalDivider()
                            FindAction()
                            CopyHeading(withDescription = true)
                            RangeActions()
                            CopyCaptureErrorText()
                        }
                        // With large text or in a short window the actions alone are taller than the card, which cut
                        // the menu and Cancel off. Everything but that last row then scrolls as one.
                        // The buttons keep their height at every text size and only the text grows, so the room needed
                        // is a fixed part (system bars included) plus a part for the text.
                        val textScale = LocalDensity.current.fontScale
                        val short = LocalConfiguration.current.screenHeightDp < if (wideLayout) 240 + 70 * textScale else 250 + 300 * textScale
                        Column(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            // Keep primary/range actions visible; only settings and explanations scroll.
                            val ownScroll = Modifier.weight(1f, fill = false).verticalScrollWithIndicators(rememberScrollState())
                            // Each heading stays beside the controls it names. Landscape splits input/session options
                            // from the copy actions so neither group is squeezed behind the other's scroll area;
                            // the copy column omits its one-line explanation there to keep every action on screen.
                            if (wideLayout && !short) {
                                Row(
                                    Modifier.fillMaxWidth().weight(1f, fill = false),
                                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        PasteAction()
                                        CopyHostAction()
                                        SessionOptions(ownScroll)
                                    }
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        FindAction()
                                        CopyHeading(withDescription = false)
                                        RangeActions()
                                        CopyCaptureErrorText()
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) { ClosingActions() }
                                    }
                                }
                            } else {
                                if (short) {
                                    Column(ownScroll, verticalArrangement = Arrangement.spacedBy(6.dp)) { AllButClosing(Modifier) }
                                } else {
                                    AllButClosing(ownScroll)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) { ClosingActions() }
                            }
                        }
                    }
                }
            }
        }

        currentSession.pasteFeedback?.takeIf { isFocused }?.let { feedback ->
            if (feedback.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
            }
            if (!hidePasteFeedback || !feedback.busy) {
                fun dismissFeedback() {
                    if (feedback.busy) hidePasteFeedback = true else currentSession.pasteFeedback = null
                }
                AlertDialog(
                    onDismissRequest = { dismissFeedback() },
                    title = { Text(stringResource(R.string.terminal_paste)) },
                    text = {
                        Column(
                            Modifier.heightIn(max = 160.dp).verticalScrollWithIndicators(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (feedback.busy) CircularProgressIndicator(Modifier.size(24.dp))
                            Text(feedback.message)
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { dismissFeedback() }) {
                            Text(if (feedback.busy) stringResource(R.string.hide_progress) else stringResource(R.string.ok))
                        }
                    },
                )
            }
        }

        viewModel.pendingTerminalPaste?.takeIf { isFocused }?.let { pending ->
            fun cancelPaste() {
                viewModel.pendingTerminalPaste = null
                viewModel.cancelTerminalPaste(pending.target)
            }
            val characters = pending.text.codePointCount(0, pending.text.length)
            val pasteLines = pending.text.lines()
            val previewLines = pasteLines.take(8)
            AlertDialog(
                onDismissRequest = { cancelPaste() },
                title = { Text(pluralStringResource(R.plurals.paste_characters, characters, characters)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val severalTerminals = !pending.tmuxBufferPaste &&
                            (pending.target.receivers.orEmpty().size > 1 || viewModel.terminalTyping.enabled)
                        Text(when (terminalPasteConfirmReason(pending.text, severalTerminals)) {
                            TerminalPasteConfirmReason.SEVERAL_TERMINALS ->
                                pending.target.receivers.orEmpty().size.let { pluralStringResource(R.plurals.typing_paste_confirmation, it, it) }
                            TerminalPasteConfirmReason.LINE_BREAK -> stringResource(R.string.paste_has_line_breaks)
                            TerminalPasteConfirmReason.CONTROL_CHARACTERS -> stringResource(R.string.paste_has_control_characters)
                            TerminalPasteConfirmReason.LONG -> stringResource(R.string.you_re_about_to_paste_a)
                        })
                        Text(stringResource(R.string.paste_preview_label), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 160.dp)
                                .verticalScrollWithIndicators(rememberScrollState())
                                .testTag("terminal.paste.preview"),
                        ) {
                            Text(
                                terminalPastePreviewText(previewLines.joinToString("\n")),
                                fontFamily = OmniFonts.mono,
                                fontSize = 11.sp,
                            )
                        }
                        if (pasteLines.size > previewLines.size) {
                            Text(
                                stringResource(R.string.paste_preview_truncated),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        viewModel.pendingTerminalPaste = null
                        viewModel.confirmPendingTerminalPaste(pending)
                    }) { Text(stringResource(R.string.paste)) }
                },
                dismissButton = {
                    TextButton(onClick = { cancelPaste() }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        currentSession.copyDialogKind?.let { kind ->
            SafeLaunchedEffect(kind) { keyboard?.hide() }
            val title = stringResource(
                when (kind) {
                    CopyDialogKind.Visible -> R.string.visible_screen
                    CopyDialogKind.Full -> R.string.full_buffer
                },
            )
            fun dismiss() {
                currentSession.copyDialogKind = null
                currentSession.copyDialogText = ""
                currentSession.copyCaptureError = null
                if (!viewModel.terminalReadOnly) {
                    focusRequester.requestFocus()
                    keyboard?.show()
                }
            }
            Dialog(
                onDismissRequest = { dismiss() },
                properties = DialogProperties(usePlatformDefaultWidth = false),
            ) {
                // A roomy but not edge-to-edge sheet: lines WRAP (no horizontal scrolling), the font
                // is compact, and a one-tap "Copy all" handles the common case so you rarely need to
                // hand-select. Drag-select still works for grabbing just part of the output.
                Surface(
                    modifier = Modifier
                        .fillMaxWidth(0.96f)
                        .fillMaxHeight(0.82f),
                    shape = RoundedCornerShape(12.dp),
                    tonalElevation = 6.dp,
                ) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp)) {
                        // The hint goes under the title where large text leaves no room beside it.
                        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                            Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text(stringResource(R.string.drag_to_select_or_copy_all), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(8.dp))
                        val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
                        OutlinedButton(
                            onClick = {
                                if (currentSession.copyDialogKind != CopyDialogKind.Full) {
                                    // Full buffer captures off Main; the dialog keeps showing the
                                    // visible screen (button busy) until the capture lands.
                                    captureFullBufferText(fromOptions = false, kindBefore = currentSession.copyDialogKind)
                                } else {
                                    currentSession.copyDialogKind = CopyDialogKind.Visible
                                    currentSession.copyDialogText = viewModel.terminalBufferTextFor(
                                        currentSession, full = false,
                                        firstRow = viewport.firstVisibleRow,
                                        rowCount = visibleRowCount,
                                    )
                                }
                            },
                            enabled = !currentSession.copyCaptureBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            CopyCaptureBusyIndicator()
                            Text(if (kind == CopyDialogKind.Full) stringResource(R.string.show_visible_screen) else stringResource(R.string.show_full_buffer))
                        }
                        CopyCaptureErrorText()
                        // Only the rendering is capped: Copy all below writes the full text to
                        // the clipboard directly, however long it is.
                        val fullCopyText = currentSession.copyDialogText
                        val renderedCopyText = remember(fullCopyText) {
                            if (fullCopyText.length > COPY_RENDER_CAP_CHARS) {
                                fullCopyText.substring(0, COPY_RENDER_CAP_CHARS)
                            } else {
                                fullCopyText
                            }
                        }
                        if (fullCopyText.length > COPY_RENDER_CAP_CHARS) {
                            Text(
                                stringResource(R.string.copy_showing_first_of_total, COPY_RENDER_CAP_CHARS, fullCopyText.length),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        // Must be a theme surface, not a fixed dark token: with the light or
                        // high-contrast-light app theme, onSurface is near-black and a fixed
                        // OmniColors.bg2 pane rendered the copy text black-on-black.
                        val backgroundColor = MaterialTheme.colorScheme.surfaceContainerHigh.toArgb()
                        // Wrapping, selectable monospace text in a vertical scroller. No horizontal
                        // scroll: long lines wrap to the dialog width, so selection is a clean vertical
                        // drag — much easier than chasing text off the right edge.
                        AndroidView(
                            factory = { ctx ->
                                android.widget.ScrollView(ctx).apply {
                                    isVerticalScrollBarEnabled = true
                                    isScrollbarFadingEnabled = false
                                    setScrollIndicators(android.view.View.SCROLL_INDICATOR_TOP or android.view.View.SCROLL_INDICATOR_BOTTOM)
                                    isFillViewport = true
                                    val textView = android.widget.TextView(ctx).apply {
                                        tag = "terminal_copy_text"
                                        typeface = android.graphics.Typeface.MONOSPACE
                                        textSize = 11f
                                        setLineSpacing(0f, 1.05f)
                                        setTextColor(textColor)
                                        setBackgroundColor(backgroundColor)
                                        setPadding(20, 16, 20, 16)
                                        setTextIsSelectable(true)
                                        isFocusable = true
                                        isFocusableInTouchMode = true
                                        setHorizontallyScrolling(false) // wrap long lines
                                    }
                                    addView(
                                        textView,
                                        android.view.ViewGroup.LayoutParams(
                                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                                        ),
                                    )
                                }
                            },
                            update = { scroll ->
                                val tv = scroll.getChildAt(0) as android.widget.TextView
                                tv.setTextColor(textColor)
                                tv.setBackgroundColor(backgroundColor)
                                val nextText = renderedCopyText.ifBlank { "No terminal text in this range." }
                                // Identity, not toString(): comparing the full rendered text on
                                // every recomposition built a second copy of the whole buffer.
                                if (renderedCopyHolder.lastText !== nextText) {
                                    renderedCopyHolder.lastText = nextText
                                    tv.text = nextText
                                    scroll.scrollTo(0, 0)
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp)),
                        )
                        Spacer(Modifier.height(10.dp))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        ) {
                            TextButton(onClick = { dismiss() }) {
                                Text(stringResource(R.string.close))
                            }
                            OutlinedButton(
                                onClick = {
                                    val unwrapped = unwrapCopiedTerminalText(currentSession.copyDialogText)
                                    val tooLarge = terminalClipboardTooLargeMessage(unwrapped)
                                    if (tooLarge != null) {
                                        currentSession.copyCaptureError = tooLarge
                                    } else {
                                        copyWithConfirmation(unwrapped)
                                        dismiss()
                                    }
                                },
                                enabled = currentSession.copyDialogText.isNotBlank(),
                            ) {
                                Text(stringResource(R.string.copy_unwrapped))
                            }
                            Button(
                                onClick = {
                                    // Round-2 N5: a clipboard write past Android's Binder limit
                                    // fails there with a bare transaction exception; refuse it
                                    // here, naming the size, and keep the dialog (and text) open
                                    // so the user can copy a smaller range instead.
                                    val tooLarge = terminalClipboardTooLargeMessage(currentSession.copyDialogText)
                                    if (tooLarge != null) {
                                        currentSession.copyCaptureError = tooLarge
                                    } else {
                                        copyWithConfirmation(currentSession.copyDialogText)
                                        dismiss()
                                    }
                                },
                                enabled = currentSession.copyDialogText.isNotBlank(),
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.copy_all))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TerminalReadOnlyNavigationBar(viewModel: AppViewModel) {
    val chrome = shellChromePalette()
    Row(
        Modifier
            .fillMaxWidth()
            .background(chrome.keyBackground)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(R.string.read_only_drag_to_scroll),
            color = chrome.mutedText,
            fontFamily = OmniFonts.mono,
            fontSize = 10.sp,
            modifier = Modifier.weight(2f).align(Alignment.CenterVertically),
        )
        KeyCap("PGUP", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.PAGE_UP) }
        KeyCap("PGDN", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.PAGE_DOWN) }
    }
}

// A labelled Switch row for the terminal long-press menu's session toggles. The whole row is
// clickable (not just the switch) so it's an easy touch target on the terminal.
@Composable
private fun TerminalToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

/** The terminal's find bar, laid over its top rows. The keyboard's search key steps to the next older match. */
@Composable
private fun TerminalFindBar(
    query: String,
    onQuery: (String) -> Unit,
    find: TerminalFindState,
    onOlder: () -> Unit,
    onNewer: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focus = remember { FocusRequester() }
    SafeLaunchedEffect(Unit) { focus.requestFocus() }
    Surface(modifier, shape = RoundedCornerShape(8.dp), tonalElevation = 6.dp, shadowElevation = 4.dp) {
        FindFieldRow(
            query = query,
            onQuery = onQuery,
            matchCount = find.matches.size,
            currentIndex = find.current,
            onPrev = onOlder,
            onNext = onNewer,
            onClose = onClose,
            searching = find.searching,
            modifier = Modifier.padding(start = 8.dp),
            fieldModifier = Modifier.focusRequester(focus).testTag("terminalFind.query"),
            onSearch = onOlder,
        )
    }
}

@Composable
private fun TerminalCanvas(
    snapshot: TerminalSnapshot,
    palette: TerminalPalette,
    cursorOn: Boolean,
    cellWidthPx: Float,
    cellHeightPx: Float,
    fontSizePx: Float,
    modifier: Modifier = Modifier,
    findMatches: List<TerminalMatch> = emptyList(),
    currentFindMatch: TerminalMatch? = null,
    // Fractional drag offset from the viewport (see TerminalViewportState.scrollOffsetPx):
    // rows are drawn translated by -scrollOffsetPx so content follows the finger pixel-for-
    // pixel between row snaps. 0 whenever the gesture is settled.
    scrollOffsetPx: Float = 0f,
) {
    val backgroundArgb = palette.background.toArgb()
    val foregroundArgb = palette.foreground.toArgb()
    val cursorArgb = palette.cursor.toArgb()
    val ansiFg = palette.ansiFgOverride
    val ansiBg = palette.ansiBgOverride
    val findArgb = OmniTheme.status.warn.copy(alpha = 0.4f).toArgb()
    val findBorderArgb = OmniTheme.status.warn.toArgb()
    // Hoisted out of the draw loop: allocating five Paints (and a Typeface) on every frame of a
    // streaming terminal is pure GC churn. Per-span attributes (color/skew/underline/strike/
    // alpha) are reset for every span below before use, and the rest are fixed per remember key.
    val regularPaint = remember(fontSizePx, foregroundArgb) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = fontSizePx
            color = foregroundArgb
            textAlign = Paint.Align.CENTER
        }
    }
    val boldPaint = remember(fontSizePx, foregroundArgb) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = fontSizePx
            color = foregroundArgb
            textAlign = Paint.Align.CENTER
        }
    }
    val bgPaint = remember { Paint().apply { style = Paint.Style.FILL } }
    val cursorPaint = remember(cursorArgb) {
        Paint().apply {
            style = Paint.Style.FILL
            color = cursorArgb
        }
    }
    val findPaint = remember(findArgb) { Paint().apply { style = Paint.Style.FILL; color = findArgb } }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val findBorderPaint = remember(findBorderArgb, density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = with(density) { 2.dp.toPx() }
            color = findBorderArgb
        }
    }
    Canvas(modifier.background(palette.background)) {
        // One extra row while fractionally offset so the edge the content moves away from
        // still draws a row instead of a background strip.
        val rowsToDraw = ceil(size.height / cellHeightPx).toInt()
            .plus(if (scrollOffsetPx != 0f) 1 else 0).coerceAtLeast(1)
        val end = rowsToDraw.coerceAtMost(snapshot.rows.size)
        // A drag toward older rows (negative offset) moves the content down and exposes the top
        // edge instead: the published row above the window fills it, drawn at row -1.
        val start = if (scrollOffsetPx < 0f && snapshot.rowAbove != null) -1 else 0
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            // CENTER alignment so each glyph can be pinned to the centre of its grid cell (see the
            // per-character draw loop below) — this is what keeps text monospaced on the cell grid.
            val fm = regularPaint.fontMetrics
            val baselineOffset = (cellHeightPx - fm.ascent - fm.descent) / 2f
            native.drawColor(backgroundArgb)
            native.save()
            native.translate(0f, -scrollOffsetPx)

            for (rowIndex in start until end) {
                val absoluteRow = snapshot.firstRow + rowIndex
                val row = if (rowIndex < 0) snapshot.rowAbove ?: continue else snapshot.rows[rowIndex]
                val yTop = rowIndex * cellHeightPx
                bgPaint.color = backgroundArgb
                native.drawRect(0f, yTop, size.width, yTop + cellHeightPx, bgPaint)
                var col = 0
                for (span in row.spans) {
                    val fgInt = if (span.inverse) span.bg else span.fg
                    val bgInt = if (span.inverse) span.fg else span.bg
                    val paint = if (span.bold) boldPaint else regularPaint
                    // Cell background: theme background for the default, theme foreground for an
                    // inverse-of-default block, raw colour otherwise; foreground likewise (an
                    // inverse span whose bg was the default resolves to the theme background).
                    // The DEFAULT_* sentinels carry alpha 0x00, which no SGR path emits (palette
                    // and truecolour are always 0xFF), so they can't collide with a real colour:
                    // explicit black and a truecolour in the old default's RGB stay distinct.
                    val effectiveBg = when {
                        bgInt == TerminalEmulator.DEFAULT_BG -> backgroundArgb
                        bgInt == TerminalEmulator.DEFAULT_FG -> foregroundArgb
                        ansiBg != null -> ansi16Index(bgInt).let { if (it >= 0) ansiBg[it] else bgInt }
                        else -> bgInt
                    }
                    val resolvedFg = when {
                        fgInt == TerminalEmulator.DEFAULT_FG -> foregroundArgb
                        fgInt == TerminalEmulator.DEFAULT_BG -> backgroundArgb
                        ansiFg != null -> ansi16Index(fgInt).let { if (it >= 0) ansiFg[it] else fgInt }
                        else -> fgInt
                    }
                    // Dim pre-composites 60% toward the cell background (instead of paint alpha, so
                    // the legibility guard sees the colour actually shown). Every foreground then
                    // passes the guard: remote apps assume their own background colour, and e.g.
                    // 256-cube greys picked for a dark terminal are unreadable on the light theme.
                    val dimmedFg = if (span.dim) lerpArgb(effectiveBg, resolvedFg, 0.6f) else resolvedFg
                    paint.color = ensureLegibleOnBackground(dimmedFg, effectiveBg)
                    // SGR text attributes: italic via glyph skew (no italic monospace variant is
                    // guaranteed on-device), underline and strike-through natively.
                    paint.textSkewX = if (span.italic) -0.25f else 0f
                    paint.isUnderlineText = span.underline
                    paint.isStrikeThruText = span.strike
                    paint.alpha = 255
                    val x = col * cellWidthPx
                    val (glyphs, glyphWidths) = span.cellLayout()
                    val widthCells = glyphWidths.sum()
                    val width = widthCells * cellWidthPx
                    if (bgInt != TerminalEmulator.DEFAULT_BG || span.inverse) {
                        bgPaint.color = effectiveBg
                        native.drawRect(x, yTop, x + width, yTop + cellHeightPx, bgPaint)
                    }
                    // Draw each glyph pinned to its own grid cell. Drawing a whole span in one
                    // drawText() call lets the font advance glyphs by their intrinsic (subpixel)
                    // widths, which drifts away from the fixed cellWidthPx grid and makes characters
                    // look bunched up or spread out. Centering each char in its cell keeps the
                    // terminal perfectly monospaced regardless of the font's actual advances.
                    val baselineY = yTop + baselineOffset
                    for (i in glyphs.indices) {
                        val glyphWidth = glyphWidths[i].coerceIn(1, 2)
                        val cellCenterX = col * cellWidthPx + (glyphWidth * cellWidthPx) / 2f
                        // Concealed text (SGR 8) keeps its cells and background, not its glyphs.
                        if (!span.hidden) native.drawText(glyphs[i], cellCenterX, baselineY, paint)
                        col += glyphWidth
                    }
                }
                for (match in findMatches) {
                    val cols = match.colsOn(absoluteRow, snapshot.cols) ?: continue
                    if (cols.isEmpty()) continue
                    val left = cols.first * cellWidthPx
                    val right = (cols.last + 1).coerceAtMost(snapshot.cols) * cellWidthPx
                    native.drawRect(left, yTop, right, yTop + cellHeightPx, findPaint)
                    if (match == currentFindMatch) native.drawRect(left, yTop, right, yTop + cellHeightPx, findBorderPaint)
                }
                if (cursorOn && snapshot.cursorVisible && absoluteRow == snapshot.cursorRow) {
                    val cursorX = snapshot.cursorCol * cellWidthPx
                    native.drawRect(cursorX, yTop, cursorX + cellWidthPx, yTop + cellHeightPx, cursorPaint)
                    val glyph = rowGlyphAt(row, snapshot.cursorCol)
                    if (glyph != null) {
                        // Reset attributes the span loop may have left on the shared paint. The
                        // glyph must stay readable on the cursor block whatever the theme pairing.
                        regularPaint.textSkewX = 0f
                        regularPaint.isUnderlineText = false
                        regularPaint.isStrikeThruText = false
                        regularPaint.color = ensureLegibleOnBackground(backgroundArgb, cursorArgb)
                        // Clip to the cursor cell, but retain the glyph's original two-cell origin.
                        // Re-centering a wide glyph in the continuation cell shifts it and paints
                        // over neighbours.
                        native.save()
                        native.clipRect(cursorX, yTop, cursorX + cellWidthPx, yTop + cellHeightPx)
                        val glyphCenter = glyph.startColumn * cellWidthPx +
                            glyph.width * cellWidthPx / 2f
                        native.drawText(glyph.text, glyphCenter, yTop + baselineOffset, regularPaint)
                        native.restore()
                    }
                }
            }
            native.restore()
        }
    }
}

/**
 * Accessibility text for the terminal canvas: a stable, short label naming the output's shape.
 * It used to carry the last 2,000 characters of buffer text, which churned on every output
 * tick and made TalkBack re-announce (or truncate mid-sentence) constantly; the copy dialog is
 * the reading surface for buffer text. The shape still tells the user how much is on screen.
 */
internal fun terminalContentDescriptionText(rows: List<TermRow>, cols: Int, prefix: String): String =
    if (rows.isEmpty()) prefix.trimEnd()
    else "$prefix${rows.size} rows, ${cols.coerceAtLeast(0)} columns"

/**
 * Mirror an editor-style field edit to the remote shell: keep the shared prefix, BACKSPACE away the
 * rest of the old text, then type the new tail. This makes the hidden field behave like a normal text
 * line — swipe revision, autocorrect, and in-field backspace all reduce to "old → new" and reach the
 * shell as the right sequence of deletes + inserts.
 */
private fun diffToRemote(old: String, new: String, viewModel: AppViewModel) {
    if (old == new) return
    val prefix = commonCodePointPrefixIndex(old, new)
    viewModel.applyLineEdit(
        backspaces = old.codePointCount(prefix, old.length),
        insert = new.substring(prefix),
    )
}

private fun commonCodePointPrefixIndex(first: String, second: String): Int {
    var firstIndex = 0
    var secondIndex = 0
    while (firstIndex < first.length && secondIndex < second.length) {
        val firstCodePoint = first.codePointAt(firstIndex)
        val secondCodePoint = second.codePointAt(secondIndex)
        if (firstCodePoint != secondCodePoint) break
        firstIndex += Character.charCount(firstCodePoint)
        secondIndex += Character.charCount(secondCodePoint)
    }
    return firstIndex // equal code points always consume the same UTF-16 width
}

/**
 * The text an edit put in: what [new] holds between the start and end it shares with [old] (whole
 * Unicode scalar values). For an edit that appends, the appended text.
 */
internal fun insertedCodePoints(old: String, new: String): String {
    val prefix = commonCodePointPrefixIndex(old, new)
    var oldEnd = old.length
    var newEnd = new.length
    while (oldEnd > prefix && newEnd > prefix) {
        val oldPoint = old.codePointBefore(oldEnd)
        if (oldPoint != new.codePointBefore(newEnd)) break
        val width = Character.charCount(oldPoint)
        if (oldEnd - width < prefix || newEnd - width < prefix) break
        oldEnd -= width
        newEnd -= width
    }
    return new.substring(prefix, newEnd)
}

/** True only for one IME Enter commit; multi-line clipboard/paste blocks stay byte-preserving. */
internal fun isSingleTerminalEnter(text: String): Boolean =
    text == "\n" || text == "\r" || text == "\r\n"

/**
 * True for typed text plus one trailing Enter, as a keyboard commits a suggestion and Enter
 * together ("/context\n"): the only line break is that trailing Enter. A break anywhere else,
 * or more than one, is a paste, not typing.
 */
internal fun isTypedTextWithTerminalEnter(text: String): Boolean {
    val body = when {
        text.endsWith("\r\n") -> text.dropLast(2)
        text.endsWith("\n") || text.endsWith("\r") -> text.dropLast(1)
        else -> return false
    }
    return body.none { it == '\n' || it == '\r' }
}

private data class CursorGlyph(val text: String, val startColumn: Int, val width: Int)

private fun rowGlyphAt(row: TermRow, targetCol: Int): CursorGlyph? {
    if (targetCol < 0) return null
    var col = 0
    for (span in row.spans) {
        val (glyphs, widths) = span.cellLayout()
        for (index in glyphs.indices) {
            val next = col + widths[index].coerceIn(1, 2)
            if (targetCol in col until next) return CursorGlyph(glyphs[index], col, next - col)
            col = next
        }
    }
    return CursorGlyph(" ", targetCol, 1)
}

/**
 * One row of keys needs this much width: below it HOME and PGUP no longer fit their caps, and the
 * 20 symbols, which share the same room, get narrower than 24 dp to the touch. A phone in
 * landscape has it; a split-screen or pop-up window may not.
 */
private val ONE_ROW_KEY_BAR_MIN_WIDTH = 600.dp

/** The SYM layer's keys, shared by both bars so neither can lose one the other has. */
internal val TERMINAL_SYMBOL_KEYS =
    listOf("~", "_", ".", ":", ";", "'", "\"", "`", "|", "\\", "\$", "&", "*", "(", ")", "[", "]", "{", "}", "!")

@Composable
internal fun TerminalKeyBar(viewModel: AppViewModel, compact: Boolean = false) {
    val symbols = remember { mutableStateOf(false) }
    if (compact) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= ONE_ROW_KEY_BAR_MIN_WIDTH) OneRowKeyBar(viewModel, symbols) else TwoRowKeyBar(viewModel, symbols)
        }
    } else {
        TwoRowKeyBar(viewModel, symbols)
    }
}

@Composable
private fun OneRowKeyBar(viewModel: AppViewModel, symbols: MutableState<Boolean>) {
    val chrome = shellChromePalette()
    var showSymbols by symbols
    Row(
        Modifier
            .fillMaxWidth()
            .background(chrome.keyBackground)
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        // Like the two-row bar, every layer keeps SYM and FN (NAV in the FN layer) at one screen
        // position and size, so a layer swaps in under the finger: they are the last two caps, in
        // a block of their own that takes 2 of 20 columns whatever number of keys a layer has.
        Row(Modifier.weight(18f)) {
            when {
                showSymbols ->
                    TERMINAL_SYMBOL_KEYS.forEach { symbol ->
                        KeyCap(symbol, Modifier.weight(1f)) { viewModel.typeText(symbol) }
                    }
                viewModel.isFunctionSetVisible -> {
                    (1..12).forEach { number ->
                        val key = when (number) {
                            1 -> TermKey.F1; 2 -> TermKey.F2; 3 -> TermKey.F3; 4 -> TermKey.F4
                            5 -> TermKey.F5; 6 -> TermKey.F6; 7 -> TermKey.F7; 8 -> TermKey.F8
                            9 -> TermKey.F9; 10 -> TermKey.F10; 11 -> TermKey.F11; else -> TermKey.F12
                        }
                        KeyCap("F$number", Modifier.weight(1f)) { viewModel.sendKey(key) }
                    }
                }
                else -> {
                    // Same left-to-right zone order as the two-row bar, flattened onto one line. An
                    // inverted T isn't possible in a single row, so the arrows stay one contiguous
                    // ← ↑ ↓ → run — centred at exactly 50% on the 20-column grid (cols 9-12) — with
                    // HOME/END bracketing the cluster rather than splitting it:
                    //
                    //   ESC TAB CTRL ALT SHFT │ - / │ HOME ← ↑ ↓ → END │ PGUP PGDN ⌫ DEL ↵ │ SYM FN
                    //
                    // SHIFT stays here: it is a sticky modifier with no other route to it, unlike
                    // | and ~ which the SYM layer already covers.
                    KeyCap("ESC", Modifier.weight(1f)) { viewModel.sendKey(TermKey.ESC) }
                    KeyCap("TAB", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.TAB) }
                    ModifierKeyCap("CTRL", Modifier.weight(1f), StickyModifier.CTRL, viewModel)
                    ModifierKeyCap("ALT", Modifier.weight(1f), StickyModifier.ALT, viewModel)
                    ModifierKeyCap("SHFT", Modifier.weight(1f), StickyModifier.SHIFT, viewModel)
                    KeyCap("-", Modifier.weight(1f)) { viewModel.typeText("-") }
                    KeyCap("/", Modifier.weight(1f)) { viewModel.typeText("/") }
                    KeyCap("HOME", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.HOME) }
                    KeyCap("←", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.LEFT) }
                    KeyCap("↑", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.UP) }
                    KeyCap("↓", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.DOWN) }
                    KeyCap("→", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.RIGHT) }
                    KeyCap("END", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.END) }
                    KeyCap("PGUP", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.PAGE_UP) }
                    KeyCap("PGDN", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.PAGE_DOWN) }
                    KeyCap("⌫", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.BACKSPACE) }
                    KeyCap("DEL", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.DELETE) }
                    KeyCap("↵", Modifier.weight(1f)) { viewModel.sendKey(TermKey.ENTER) }
                }
            }
        }
        Row(Modifier.weight(2f)) {
            KeyCap("SYM", Modifier.weight(1f)) {
                viewModel.isFunctionSetVisible = false
                showSymbols = !showSymbols
            }
            KeyCap(if (viewModel.isFunctionSetVisible && !showSymbols) "NAV" else "FN", Modifier.weight(1f)) {
                viewModel.isFunctionSetVisible = showSymbols || !viewModel.isFunctionSetVisible
                showSymbols = false
            }
        }
    }
}

@Composable
private fun TwoRowKeyBar(viewModel: AppViewModel, symbols: MutableState<Boolean>) {
    val chrome = shellChromePalette()
    var showSymbols by symbols
    Column(
        Modifier
            .fillMaxWidth()
            .background(chrome.keyBackground)
            .padding(vertical = 4.dp),
    ) {
        // Every layer fills the same 11 weighted columns per row, so the toggle caps keep a fixed
        // screen position and size: FN/NAV always occupies the last column of row 1, SYM the last
        // column of row 2. Pressing one therefore swaps the layer in under the finger rather than
        // moving the control — an uneven column count would restretch `weight(1f)` and shift them.
        if (showSymbols) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                TERMINAL_SYMBOL_KEYS.take(10).forEach { symbol ->
                    KeyCap(symbol, Modifier.weight(1f)) { viewModel.typeText(symbol) }
                }
                KeyCap("FN", Modifier.weight(1f)) {
                    showSymbols = false
                    viewModel.isFunctionSetVisible = true
                }
            }
            Spacer(Modifier.height(OmniSpace.xs))
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                TERMINAL_SYMBOL_KEYS.drop(10).forEach { symbol ->
                    KeyCap(symbol, Modifier.weight(1f)) { viewModel.typeText(symbol) }
                }
                KeyCap("SYM", Modifier.weight(1f)) {
                    showSymbols = false
                    viewModel.isFunctionSetVisible = false
                }
            }
        } else if (!viewModel.isFunctionSetVisible) {
            // ELEVEN columns, deliberately odd: with an even count the screen's centre line falls
            // *between* two keys, so no arrow can sit on it. At 11, column 6 spans 45.5%-54.5% —
            // dead centre — so ↑/↓ land on the screen's midline with ← and → flanking them.
            //
            //   ESC  CTRL  -  |  │ HOME  ↑   END │ PGUP  ⌫   DEL   FN
            //   TAB  ALT   /  ~  │  ←    ↓    →  │ PGDN  ↵   SHFT  SYM
            //                            centre ^
            //
            // Every COLUMN is a functional pair, so the eye learns one map instead of two rows:
            //   1 ESC/TAB escapes · 2 CTRL/ALT the two modifiers you actually chord with
            //   3 -/ and 4 |~ the characters typed in almost every command (`ls -la`, `/usr/bin`,
            //     a pipe, a home path) — otherwise all four cost a trip through the SYM layer
            //   5-7 cursor: HOME/END bracket the arrows they belong with, ← ↓ → under ↑
            //   8 PGUP/PGDN paging · 9 ⌫/↵ the two highest-frequency keys, at the thumb edge
            //   10 DEL/SHFT the rarer pair · 11 layer toggle, pinned
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                KeyCap("ESC", Modifier.weight(1f)) { viewModel.sendKey(TermKey.ESC) }
                ModifierKeyCap("CTRL", Modifier.weight(1f), StickyModifier.CTRL, viewModel)
                KeyCap("-", Modifier.weight(1f)) { viewModel.typeText("-") }
                KeyCap("|", Modifier.weight(1f)) { viewModel.typeText("|") }
                KeyCap("HOME", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.HOME) }
                KeyCap("↑", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.UP) }
                KeyCap("END", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.END) }
                KeyCap("PGUP", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.PAGE_UP) }
                KeyCap("⌫", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.BACKSPACE) }
                KeyCap("DEL", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.DELETE) }
                KeyCap("FN", Modifier.weight(1f)) { viewModel.isFunctionSetVisible = true }
            }
            Spacer(Modifier.height(OmniSpace.xs))
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                KeyCap("TAB", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.TAB) }
                ModifierKeyCap("ALT", Modifier.weight(1f), StickyModifier.ALT, viewModel)
                KeyCap("/", Modifier.weight(1f)) { viewModel.typeText("/") }
                KeyCap("~", Modifier.weight(1f)) { viewModel.typeText("~") }
                KeyCap("←", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.LEFT) }
                KeyCap("↓", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.DOWN) }
                KeyCap("→", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.RIGHT) }
                KeyCap("PGDN", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.PAGE_DOWN) }
                KeyCap("↵", Modifier.weight(1f)) { viewModel.sendKey(TermKey.ENTER) }
                ModifierKeyCap("SHFT", Modifier.weight(1f), StickyModifier.SHIFT, viewModel)
                KeyCap("SYM", Modifier.weight(1f)) { showSymbols = true }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                KeyCap("F1", Modifier.weight(1f)) { viewModel.sendKey(TermKey.F1) }
                KeyCap("F2", Modifier.weight(1f)) { viewModel.sendKey(TermKey.F2) }
                KeyCap("F3", Modifier.weight(1f)) { viewModel.sendKey(TermKey.F3) }
                KeyCap("F4", Modifier.weight(1f)) { viewModel.sendKey(TermKey.F4) }
                KeyCap("F5", Modifier.weight(1f)) { viewModel.sendKey(TermKey.F5) }
                KeyCap("F6", Modifier.weight(1f)) { viewModel.sendKey(TermKey.F6) }
                KeyCap("PGUP", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.PAGE_UP) }
                KeyCap("HOME", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.HOME) }
                KeyCap("↑", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.UP) }
                KeyCap("ESC", Modifier.weight(1f)) { viewModel.sendKey(TermKey.ESC) }
                KeyCap("NAV", Modifier.weight(1f)) { viewModel.isFunctionSetVisible = false }
            }
            Spacer(Modifier.height(OmniSpace.xs))
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                KeyCap("F7", Modifier.weight(1f)) { viewModel.sendKey(TermKey.F7) }
                KeyCap("F8", Modifier.weight(1f)) { viewModel.sendKey(TermKey.F8) }
                KeyCap("F9", Modifier.weight(1f)) { viewModel.sendKey(TermKey.F9) }
                KeyCap("F10", Modifier.weight(1f)) { viewModel.sendKey(TermKey.F10) }
                KeyCap("F11", Modifier.weight(1f)) { viewModel.sendKey(TermKey.F11) }
                KeyCap("F12", Modifier.weight(1f)) { viewModel.sendKey(TermKey.F12) }
                KeyCap("PGDN", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.PAGE_DOWN) }
                KeyCap("END", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.END) }
                KeyCap("↓", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.DOWN) }
                KeyCap("⌫", Modifier.weight(1f), repeatable = true) { viewModel.sendKey(TermKey.BACKSPACE) }
                KeyCap("SYM", Modifier.weight(1f)) {
                    viewModel.isFunctionSetVisible = false
                    showSymbols = true
                }
            }
        }
    }
}

/** How long after a modifier cap's first tap a second tap still counts as its double tap. */
internal const val MODIFIER_DOUBLE_TAP_WINDOW_MS: Long = 350L

/** What one tap on a sticky-modifier cap should do, as decided by [ModifierDoubleTapTracker]. */
internal sealed interface ModifierTapAction {
    /** Fire the tap now as a single tap ([AppViewModel.tapKeyModifier]); no delay. */
    data object SingleTap : ModifierTapAction

    /** Second tap inside the window: set the modifier to [targetState] (the pair's net state). */
    data class DoubleTap(val targetState: StickyModifierState) : ModifierTapAction
}

/**
 * Manual double-tap detection for one sticky-modifier cap (pure logic; the cap supplies
 * [SystemClock.uptimeMillis] and the modifier's current state).
 *
 * The first tap of a pair is reported immediately as [ModifierTapAction.SingleTap] so it arms
 * (or disarms) with no double-tap disambiguation delay. A second tap within
 * [MODIFIER_DOUBLE_TAP_WINDOW_MS] is reported as [ModifierTapAction.DoubleTap] whose target
 * toggles the latch from the state *before the pair*: latched before the pair → OFF, otherwise
 * → LATCHED. The target is set explicitly by the caller because the first tap has already moved
 * the state machine to its intermediate state.
 */
internal class ModifierDoubleTapTracker(
    private val windowMs: Long = MODIFIER_DOUBLE_TAP_WINDOW_MS,
) {
    private var lastTapUptimeMs: Long? = null
    private var stateBeforePair: StickyModifierState? = null

    fun onTap(nowMs: Long, stateBeforeTap: StickyModifierState): ModifierTapAction {
        val lastTap = lastTapUptimeMs
        val beforePair = stateBeforePair
        val withinWindow = lastTap != null && beforePair != null &&
            nowMs >= lastTap && nowMs - lastTap <= windowMs
        return if (withinWindow) {
            lastTapUptimeMs = null
            stateBeforePair = null
            ModifierTapAction.DoubleTap(
                if (beforePair == StickyModifierState.LATCHED) {
                    StickyModifierState.OFF
                } else {
                    StickyModifierState.LATCHED
                },
            )
        } else {
            lastTapUptimeMs = nowMs
            stateBeforePair = stateBeforeTap
            ModifierTapAction.SingleTap
        }
    }
}

/**
 * A sticky-modifier cap (CTRL/ALT/SHFT): single tap arms it for the next keypress (or turns it
 * off), double tap latches it across keypresses (or turns a latched one off). See
 * [TerminalKeyModifiers] for the state machine; the cap renders armed and latched differently.
 *
 * Double-tap detection is manual ([ModifierDoubleTapTracker], remembered per cap) instead of
 * `combinedClickable(onDoubleClick)`, which withheld every single tap for disambiguation:
 * here the first tap fires immediately as a single tap, and a second tap inside the window
 * resolves the pair to its latched/off net state via [AppViewModel.setKeyModifierState].
 */
@Composable
private fun ModifierKeyCap(
    label: String,
    modifier: Modifier = Modifier,
    keyModifier: StickyModifier,
    viewModel: AppViewModel,
) {
    val state = viewModel.keyModifierState(keyModifier)
    // Keyed by session as well as modifier: the key bar serves whichever pane is focused, and a
    // tracker shared across panes let a tap on one terminal pair with a tap on another.
    val sessionId = viewModel.focusedTerminalSession?.id
    val tapTracker = remember(sessionId, keyModifier) { ModifierDoubleTapTracker() }
    // TalkBack has no double-tap gesture for this cap, so its semantics carry an explicit
    // latch action that drives the same tracker pair a physical double-tap would.
    val latchNow: () -> Unit = {
        val now = SystemClock.uptimeMillis()
        fun apply(action: ModifierTapAction) {
            when (action) {
                ModifierTapAction.SingleTap -> viewModel.tapKeyModifier(keyModifier)
                is ModifierTapAction.DoubleTap -> viewModel.setKeyModifierState(keyModifier, action.targetState)
            }
        }
        val first = tapTracker.onTap(now, viewModel.keyModifierState(keyModifier))
        apply(first)
        if (first == ModifierTapAction.SingleTap) {
            apply(tapTracker.onTap(now, viewModel.keyModifierState(keyModifier)))
        }
    }
    KeyCap(
        label,
        modifier,
        active = state != StickyModifierState.OFF,
        latched = state == StickyModifierState.LATCHED,
        onAccessibilityLatch = latchNow,
    ) {
        when (val action = tapTracker.onTap(
            SystemClock.uptimeMillis(),
            viewModel.keyModifierState(keyModifier),
        )) {
            ModifierTapAction.SingleTap -> viewModel.tapKeyModifier(keyModifier)
            is ModifierTapAction.DoubleTap -> viewModel.setKeyModifierState(keyModifier, action.targetState)
        }
    }
}

/**
 * The space beside a cap: 2.dp each side, 1.dp where eleven columns leave a cap too little room
 * for a four-letter label (a bar narrower than about 350.dp).
 */
private fun Modifier.keyGap(): Modifier = layout { measurable, constraints ->
    val gap = (if (constraints.maxWidth < 31.dp.roundToPx()) 1.dp else 2.dp).roundToPx()
    val placeable = measurable.measure(constraints.offset(horizontal = -2 * gap))
    layout(constraints.constrainWidth(placeable.width + 2 * gap), placeable.height) {
        placeable.place(gap, 0)
    }
}

@Composable
private fun KeyCap(
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    latched: Boolean = false,
    repeatable: Boolean = false,
    /** TalkBack latch action for sticky-modifier caps; null on ordinary caps. */
    onAccessibilityLatch: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    val chrome = shellChromePalette()
    val haptics = LocalHapticFeedback.current
    val currentOnClick by rememberUpdatedState(onClick)
    val scope = rememberSafeCoroutineScope("ShellScreen")
    val latchedCd = stringResource(R.string.key_latched)
    val armedCd = stringResource(R.string.key_armed)
    val latchHoldCd = stringResource(R.string.latch_hold_action)
    // The clickable is the drawn 34.dp cap itself. Its touch target is still 48.dp: Compose
    // extends a pointer-input node smaller than the minimum touch target (48.dp) for touch,
    // and between two caps the nearer one wins — without adding layout space. A 48.dp layout
    // floor put 7.dp of blank above and below every cap, 18.dp between the two rows (owner,
    // 2026-12-14: "a huge gap between the mini keyboard lines"); the rows are OmniSpace.xs apart.
    Box(
        modifier = modifier
            .keyGap()
            .then(
                if (repeatable) {
                    // The clickable supplies focus and a Button semantics click (one press)
                    // for TalkBack/keyboard, like the non-repeatable caps. Touch still goes
                    // through the pointerInput inside it: that inner gesture runs first,
                    // fires on the down and repeats on hold, and consumes the down and the up,
                    // so the clickable's tap never also fires for a touch press. Unconsumed,
                    // the clickable fired again on the up: one tap sent every arrow, ⌫ and
                    // DEL twice (owner, 2026-12-14: "skipping when moving through text").
                    Modifier.clickable(role = Role.Button) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentOnClick()
                    }.pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown().consume()
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnClick()
                            val job = scope.launch {
                                delay(400) // Initial delay before repeating
                                while (isActive) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentOnClick()
                                    delay(60) // Repeat interval
                                }
                            }
                            waitForUpOrCancellation()?.consume()
                            job.cancel()
                        }
                    }
                } else {
                    // Plain clickable on purpose, modifier caps included: their double-tap
                    // detection is manual (ModifierDoubleTapTracker in ModifierKeyCap), so no
                    // gesture here withholds a tap for double-click disambiguation. Role.Button
                    // plus the latch custom action give TalkBack the same two operations touch
                    // has (tap, and latch) without a double-tap gesture.
                    Modifier
                        .clickable(role = Role.Button) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnClick()
                        }
                }
            )
            // Inside the clickable so state and the latch action land on its node: a
            // semantics node placed before the clickable is a separate stop whose custom
            // action TalkBack never offers on the cap itself (the SftpScreen pattern).
            .then(
                if (latched || active || onAccessibilityLatch != null) {
                    Modifier.semantics {
                        if (latched) stateDescription = latchedCd
                        else if (active) stateDescription = armedCd
                        if (onAccessibilityLatch != null) {
                            customActions = listOf(
                                CustomAccessibilityAction(latchHoldCd) {
                                    onAccessibilityLatch()
                                    true
                                },
                            )
                        }
                    }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        // The drawn cap: 34.dp visual height, the whole clickable above. Its label stays at a
        // fixed size (fontScale 1f): the app Text-size and system font scales must not push it
        // past the cap. A label that still does not fit shrinks until it does, never an ellipsis
        // (owner, 2026-12-15 and 2026-12-24): four letters are 10.sp on a 320.dp phone, and only
        // a narrower split-screen window goes below that.
        CompositionLocalProvider(
            LocalDensity provides Density(LocalDensity.current.density, fontScale = 1f),
        ) {
            BoxWithConstraints(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 34.dp)
                    .background(
                        when {
                            latched -> chrome.latchedStrong
                            active -> chrome.latched
                            else -> chrome.keyCap
                        },
                        OmniShapes.key,
                    )
                    .border(
                        if (latched) 2.dp else 1.dp,
                        if (active || latched) chrome.latchedEdge else chrome.keyEdge,
                        OmniShapes.key,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val baseFs = when (label) {
                    "↵", "-" -> 18.sp
                    else -> 12.sp
                }
                val fontWeight = if (latched) FontWeight.Bold else FontWeight.Medium
                val style = TextStyle(fontFamily = OmniFonts.mono, fontWeight = fontWeight, fontSize = baseFs)
                val measurer = rememberTextMeasurer()
                val inset = if (maxWidth < 28.dp) 1.dp else 2.dp
                val availablePx = with(LocalDensity.current) { (maxWidth - inset * 2).toPx() }
                var fs = baseFs
                while (fs > 6.sp && measurer.measure(label, style.copy(fontSize = fs)).size.width > availablePx) {
                    fs = (fs.value - 1f).sp
                }
                Text(
                    label,
                    color = when {
                        latched -> chrome.onLatchedStrong
                        active -> chrome.onLatched
                        else -> chrome.keyText
                    },
                    fontSize = fs,
                    fontWeight = fontWeight,
                    textDecoration = if (latched) TextDecoration.Underline else TextDecoration.None,
                    fontFamily = OmniFonts.mono,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = inset),
                )
            }
        }
    }
}

/**
 * Whether a pointer of [type] goes to a terminal app that tracks the mouse as mouse buttons and
 * motion. Only a real mouse (a touchpad reports as one): a finger, stylus or eraser keeps the
 * terminal's own gestures (tap: keyboard, drag: scroll, long press: copy), as v0.9.319 did.
 */
internal fun forwardsPointerToMouseApp(type: PointerType): Boolean = type == PointerType.Mouse

// ── Terminal hyperlink detection ──
// Matched on tap only (never per draw frame): the tapped row's text is assembled from its spans
// and scanned for a URL covering the tapped column. Kept top-level for unit testing.
internal object TerminalUrlRegex {
    // Lazily created: a top-level Regex would compile at class load, and Android's ICU regex
    // engine rejects unescaped literal braces/brackets that the desktop JDK tolerates.
    val pattern: Regex by lazy { Regex("""(?:https?://|www\.)[^\s'"<>()\[\]\{\}]+""") }
}

/**
 * The URL under column [col] of a terminal [lineText], or null. Trailing punctuation that shells
 * and prose commonly glue onto a URL (`.` `,` `;` `:` `!` `?`) is trimmed; bare `www.` hosts get
 * an https scheme so they open. Column bounds use the untrimmed match so a tap on trimmed
 * punctuation still counts as "outside".
 */
internal fun terminalLinkAt(lineText: String, col: Int): String? {
    for (m in TerminalUrlRegex.pattern.findAll(lineText)) {
        if (col in m.range) {
            val url = m.value.trimEnd('.', ',', ';', ':', '!', '?')
            if (col >= m.range.first + url.length) return null
            return if (url.startsWith("www.")) "https://$url" else url
        }
    }
    return null
}

/** The bold, untappable label above a group of sessions in a session picker. */
@Composable
private fun SessionMenuHeader(@StringRes label: Int) {
    DropdownMenuItem(
        text = { Text(stringResource(label), fontSize = 10.sp, fontWeight = FontWeight.Bold) },
        enabled = false,
        onClick = {},
    )
}

/**
 * "Started 5m ago · backgrounded 2m ago" under a session in the Open menu and the session list; the
 * second part once it is backgrounded.
 */
@Composable
private fun SessionAgeLine(
    startedAtMs: Long,
    backgroundedAtMs: Long?,
    ageNowMs: Long,
    fontSize: TextUnit = 10.sp,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val started = ageText(R.string.started_ago, R.string.started_just_now, startedAtMs, ageNowMs)
    Text(
        if (backgroundedAtMs == null) {
            started
        } else {
            "$started · ${ageText(R.string.backgrounded_ago, R.string.backgrounded_just_now, backgroundedAtMs, ageNowMs)}"
        },
        fontSize = fontSize,
        color = color,
    )
}

/** A saved tmux session in a session picker: tap to resume it, ✕ to remove it. */
@Composable
private fun SavedSessionMenuItem(
    saved: PersistentSessionEntity,
    ageNowMs: Long,
    onResume: () -> Unit,
    onRemove: () -> Unit,
    enabled: Boolean = true,
) {
    DropdownMenuItem(
        text = {
            Column {
                Text(saved.serverName, fontFamily = OmniFonts.mono, fontSize = 12.sp)
                Text(displayTmuxSessionName(saved.tmuxName), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SessionAgeLine(saved.createdAt, saved.backgroundedAt, ageNowMs)
            }
        },
        enabled = enabled,
        onClick = onResume,
        trailingIcon = {
            IconButton(onClick = onRemove) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.remove_saved_session), tint = OmniTheme.status.error)
            }
        },
    )
}
