package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.selection.selectableGroup
import android.content.ClipData
import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SyncDisabled
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import com.jetsetslow.omniterm.data.HostTags
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.tunnel.LiveRoute
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.jetsetslow.omniterm.ui.theme.OmniColors
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniStatusColors
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import com.jetsetslow.omniterm.R
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import com.jetsetslow.omniterm.ui.theme.OmniShapes
import com.jetsetslow.omniterm.ui.theme.OmniSpace
import com.jetsetslow.omniterm.ui.theme.readableOn

/** Copy plain text through Compose's current, suspend-based clipboard API. */
@Composable
fun rememberClipboardCopy(): (String) -> Unit {
    val clipboard = LocalClipboard.current
    val scope = rememberSafeCoroutineScope("OmniComponents")
    return remember(clipboard, scope) {
        { text ->
            scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("OmniTerm", text)))
            }
        }
    }
}

/**
 * Copies [String] and shows the "Copied to clipboard" toast only after the clipboard write has
 * actually completed (it is a suspend call). The old fire-and-forget version toasted first and
 * asked later, so a failed copy still announced success.
 */
@Composable
fun rememberCopyWithConfirmation(): (String) -> Unit {
    val clipboard = LocalClipboard.current
    val scope = rememberSafeCoroutineScope("OmniComponents")
    val context = LocalContext.current
    val resources = LocalResources.current
    return remember(clipboard, scope, context, resources) {
        { text ->
            scope.launch {
                try {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("OmniTerm", text)))
                    android.widget.Toast.makeText(context, resources.getString(R.string.copied_to_clipboard), android.widget.Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    android.widget.Toast.makeText(context, resources.getString(R.string.copy_failed_toast, e.message ?: resources.getString(R.string.clipboard_unavailable)), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Primitive components ported from nexuscomplete.jsx, rebranded for OmniTerm.
// ─────────────────────────────────────────────────────────────────────────────

object OmniTextSize {
    val Section = 11.sp
    val Body = 14.sp
    val Dense = 12.sp
    val Meta = 11.sp
    val Tag = 10.sp
}

/**
 * The colour of a usage level in percent: the theme's critical colour above 85, its warning colour
 * above 70, and [normal] up to 70. Gauges, the host card's figures and Monitor's memory chart.
 */
fun usageLevelColor(percent: Float, status: OmniStatusColors, normal: Color = status.ok): Color = when {
    percent > 85f -> status.error
    percent > 70f -> status.warn
    else -> normal
}

/** Thin metric bar in [color], or the warning or critical colour once [value] is that high ([usageLevelColor]). */
@Composable
fun GaugeBar(value: Float, modifier: Modifier = Modifier, color: Color = OmniTheme.status.info, height: Dp = 4.dp, contentDescription: String? = null) {
    val barColor = usageLevelColor(value, OmniTheme.status, normal = color)
    val cdMod = if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier
    Box(
        modifier.then(cdMod)
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(50))
            .background(OmniTheme.status.track),
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth((value / 100f).coerceIn(0f, 1f))
                .clip(RoundedCornerShape(50))
                .background(barColor),
        )
    }
}

/**
 * A slider over whole numbers in [range] with [steps] stops between its ends (Settings' sizes and
 * limits). Material's SliderState follows [value] on every recomposition, as its value-based
 * Slider (deprecated in Material 3 1.5) did.
 */
@Composable
fun IntSlider(value: Int, onValueChange: (Int) -> Unit, range: IntRange, steps: Int, modifier: Modifier = Modifier) {
    val trackRange = range.first.toFloat()..range.last.toFloat()
    val state = remember(steps, trackRange) { androidx.compose.material3.SliderState(value.toFloat(), steps, trackRange) }
    state.value = value.toFloat()
    androidx.compose.material3.Slider(state = state, onValueChange = { onValueChange(it.toInt()) }, modifier = modifier)
}

/** A filled button in a status colour [fill], its text black or white, whichever reads on [fill]. */
@Composable
fun statusButtonColors(fill: Color): ButtonColors =
    ButtonDefaults.buttonColors(containerColor = fill, contentColor = readableOn(fill))

/** What a status dot shows. Each state has its theme's status colour; nothing else colours a dot. */
enum class DotState { Online, Offline, Warning, Unknown }

/** [state]'s colour in the current theme. */
@Composable
@ReadOnlyComposable
fun dotColor(state: DotState): Color = when (state) {
    DotState.Online -> OmniTheme.status.ok
    DotState.Offline -> OmniTheme.status.error
    DotState.Warning -> OmniTheme.status.warn
    DotState.Unknown -> OmniTheme.status.muted
}

/**
 * A status dot, read out as "Server online" or "Server offline". Anything else passes its own
 * [contentDescription], or "" when the row already prints the state, so the dot stays silent.
 *
 * The dot always shows the state. A host's own colour goes on its [IdentitySwatch] (or
 * [HostStatusMark] where there is no card): a host coloured green or red looked
 * online or failed whatever its state.
 */
@Composable
fun StatusDot(state: DotState, modifier: Modifier = Modifier, size: Dp = 8.dp, contentDescription: String? = null) {
    val desc = contentDescription ?: stringResource(
        when (state) {
            DotState.Online -> R.string.server_online
            DotState.Offline -> R.string.server_offline
            DotState.Warning -> R.string.server_connecting
            DotState.Unknown -> R.string.server_status_unknown
        },
    )
    val described = if (desc.isEmpty()) Modifier else Modifier.semantics { this.contentDescription = desc }
    Box(modifier.size(size).clip(CircleShape).background(dotColor(state)).then(described))
}

@Composable
fun StatusDot(online: Boolean, modifier: Modifier = Modifier, size: Dp = 8.dp, contentDescription: String? = null) =
    StatusDot(if (online) DotState.Online else DotState.Offline, modifier, size, contentDescription)

/**
 * A host's colour as a small square swatch (Direction A: host colour lives only on its swatch,
 * never as a stripe, tint or bar). [size] is the square's side; keep it clear of the text.
 */
@Composable
fun IdentitySwatch(color: Color, modifier: Modifier = Modifier, size: Dp = 10.dp) {
    Box(modifier.size(size).clip(RoundedCornerShape(3.dp)).background(color))
}

/** A status dot with its word beside it, for lists that print state as well as colour it. */
@Composable
fun StatusMark(state: DotState, modifier: Modifier = Modifier, label: String? = null, contentDescription: String? = null) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        StatusDot(state, size = 8.dp, contentDescription = contentDescription)
        if (label != null) {
            Text(label, color = dotColor(state), fontFamily = OmniFonts.ui, fontWeight = FontWeight.Medium, fontSize = 11.sp, maxLines = 1)
        }
    }
}

/**
 * A host in a list without a card of its own (pickers, menus, the host bar): its swatch,
 * then its status dot.
 */
@Composable
fun HostStatusMark(identity: Color, state: DotState, modifier: Modifier = Modifier, contentDescription: String? = null) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        IdentitySwatch(identity)
        StatusDot(state, size = 8.dp, contentDescription = contentDescription)
    }
}

/** A health [score]'s colour band (the thresholds the retired health ring drew). */
@Composable
@ReadOnlyComposable
fun healthScoreColor(score: Int): Color = when {
    score < 0 -> OmniTheme.status.muted
    score >= 90 -> OmniTheme.status.ok
    score >= 70 -> OmniTheme.status.info
    score >= 50 -> OmniTheme.status.warn
    else -> OmniTheme.status.error
}

/** A health score as a number in its band colour (the ring's text, without the ring). */
@Composable
fun HealthScoreText(score: Int, modifier: Modifier = Modifier) {
    val desc = if (score < 0) stringResource(R.string.health_unavailable_waiting) else stringResource(R.string.health_score_out_of_100, score)
    Text(
        if (score < 0) "—" else "$score",
        color = healthScoreColor(score),
        fontFamily = OmniFonts.mono,
        fontWeight = FontWeight.Bold,
        fontSize = 15.sp,
        maxLines = 1,
        modifier = modifier.semantics { contentDescription = desc },
    )
}

/**
 * When the poller's last cycle started, as ticking "Updated N s ago" text (Direction A: the
 * host bar shows words instead of rings). [short] drops the "Updated" word for crowded bars
 * (toolbars, host bars). The tick is scoped to this leaf and runs at the display's own
 * 1-second cadence, so it never recomposes the host screen around it. The tick runs only
 * while the lifecycle is STARTED: a stopped activity does not burn a wake-up every second
 * for text nobody can see, and resuming re-reads the clock at once, so the foreground
 * freshness is unchanged.
 *
 * When [intervalMs] is set, the configured refresh cadence rides along ("Updated 3 s ago ·
 * every 15 s", or "3s ago · 15s" when short), in the visible text and in the semantics
 * description alike. [intervalMs] is read fresh on every composition, so changing the setting
 * updates the label live. It is the configured interval: while the activity is stopped or
 * battery saver pauses the poller, the cadence pauses too, which is acceptable here because
 * the label is only visible in the foreground.
 */
@Composable
fun UpdatedAgoText(
    lastStartMs: Long,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    short: Boolean = false,
    intervalMs: Long? = null,
) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    SafeLaunchedEffect(lastStartMs, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                kotlinx.coroutines.delay(1_000)
            }
        }
    }
    val secs = ((now - lastStartMs).coerceAtLeast(0) / 1000).toInt()
    val base = stringResource(if (short) R.string.updated_seconds_ago_short else R.string.updated_seconds_ago, secs)
    val text = if (intervalMs == null) {
        base
    } else {
        val secondUnit = stringResource(R.string.updated_interval_second_unit)
        val minuteUnit = stringResource(if (short) R.string.updated_interval_minute_unit_short else R.string.updated_interval_minute_unit)
        val duration = formatIntervalDuration(intervalMs, short, secondUnit, minuteUnit)
        val cadence = if (short) duration else stringResource(R.string.updated_every, duration)
        "$base · $cadence"
    }
    Text(
        text,
        color = color,
        fontFamily = OmniFonts.mono,
        fontSize = 11.sp,
        // Bars at font scale 2 truncated the cadence away: allow the soft wrap to
        // a second line there (semantics already carried the whole text either way).
        maxLines = if (intervalMs != null) 2 else 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.semantics { contentDescription = text },
    )
}

/**
 * A telemetry interval as a readable duration for [UpdatedAgoText]'s cadence: seconds under a
 * minute ("15 s", or "15s" when [short]), then minutes ("1 min" / "1m", "1 min 30 s" /
 * "1m30s"). The unit labels come from resources at the call site, so this stays a pure,
 * JVM-testable formatter with no hardcoded wording of its own. [ageText]'s minute-based
 * [formatAge] does not fit the 5–300 s settings range, hence this small helper.
 */
internal fun formatIntervalDuration(intervalMs: Long, short: Boolean, secondUnit: String, minuteUnit: String): String {
    val totalSeconds = (intervalMs.coerceAtLeast(0) / 1000).toInt()
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return when {
        minutes == 0 -> if (short) "$seconds$secondUnit" else "$seconds $secondUnit"
        seconds == 0 -> if (short) "$minutes$minuteUnit" else "$minutes $minuteUnit"
        else -> if (short) "$minutes$minuteUnit$seconds$secondUnit" else "$minutes $minuteUnit $seconds $secondUnit"
    }
}

/** A list's empty state: the standard centred muted message (phase 4), instead of blank space. */
@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = OmniTheme.status.muted, modifier = Modifier.size(40.dp))
        }
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** A first-load state: centred spinner with an optional label (reload-with-content keeps a linear bar). */
@Composable
fun LoadingState(label: String? = null, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator()
        if (label != null) {
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

/** A short tonal label, e.g. a group name or a target OS (Direction A badge: 4 dp, no border). */
@Composable
fun OmniBadge(
    label: String,
    modifier: Modifier = Modifier,
    color: Color = OmniTheme.status.info,
    /** False lets a long label wrap inside the badge instead of ending in an ellipsis. */
    singleLine: Boolean = true,
) {
    Box(
        modifier
            .clip(OmniShapes.badge)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(label, color = color, fontFamily = OmniFonts.ui, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, maxLines = if (singleLine) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * "Through <tunnel>" while [route] is a live connection's VPN tunnel; nothing for a direct
 * connection, or for none. [compact] shows the icon alone, where a row has no room for the name;
 * either way it reads "Connected through tunnel <name>" to a screen reader. It is the theme's
 * neutral accent ([tunnelBadgeColor]), never a status or host colour: it says how, not how well.
 */
@Composable
fun TunnelRouteBadge(route: LiveRoute?, modifier: Modifier = Modifier, compact: Boolean = false, nameMaxWidth: Dp = 110.dp) {
    route ?: return
    val color = tunnelBadgeColor(MaterialTheme.colorScheme)
    val description = stringResource(R.string.tunnel_badge_description, route.tunnelName)
    Row(
        modifier
            .testTag(TUNNEL_BADGE_TAG)
            .clearAndSetSemantics { contentDescription = description }
            .outlinedBadge(color, compact),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.VpnLock, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
        if (!compact) {
            Spacer(Modifier.width(3.dp))
            Text(
                route.tunnelName,
                color = color,
                fontFamily = OmniFonts.mono,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
                // An unbounded [nameMaxWidth] means the caller has room to wrap the name; otherwise cap it.
                maxLines = if (nameMaxWidth == Dp.Infinity) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = nameMaxWidth),
            )
        }
    }
}

/**
 * The app's small outlined badge (the tunnel badge, Host Scan's SNMP, SSH and Proxmox VE badges):
 * a thin border in [color] around a short label. Outlined, not tinted: a tint behind the name took
 * Light's darkest cards below 4.5:1.
 */
fun Modifier.outlinedBadge(color: Color, compact: Boolean = false): Modifier =
    clip(RoundedCornerShape(4.dp))
        .border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
        .padding(horizontal = if (compact) 3.dp else 5.dp, vertical = 1.dp)

/** The badge for host [serverId]: the tunnel any of its live connections goes through, or [use]'s alone. */
@Composable
fun TunnelRouteBadge(serverId: Int, modifier: Modifier = Modifier, compact: Boolean = false, use: String? = null, nameMaxWidth: Dp = 110.dp) =
    TunnelRouteBadge(rememberLiveRoute(LiveRoutes.host(serverId), use), modifier, compact, nameMaxWidth)

/**
 * The badge for network share [shareId]: the tunnel its last check or its open Files browser went
 * through ([LiveRoutes.CHECK], [LiveRoutes.BROWSER]), or [use]'s alone.
 */
@Composable
fun ShareTunnelRouteBadge(shareId: Int, modifier: Modifier = Modifier, compact: Boolean = false, use: String? = null) =
    TunnelRouteBadge(rememberLiveRoute(LiveRoutes.share(shareId), use), modifier, compact)

/**
 * What a host or share whose VPN tunnel carries nothing shows instead of its own failure: it was
 * not tried, the tunnel's [reason] in its own words (tagged [reasonTag]), and a way to VPN tunnels,
 * where it is fixed. Emits its rows into the caller's column.
 */
@Composable
fun TunnelDownNotice(reason: String, reasonTag: String, onOpenTunnels: () -> Unit) {
    Text(stringResource(R.string.tunnel_down_title), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = OmniTheme.status.error)
    Text(reason, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag(reasonTag))
    TextButton(
        onClick = onOpenTunnels,
        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
    ) { Text(stringResource(R.string.open_vpn_tunnels), fontSize = 11.sp) }
}

/** [LiveRoutes.route] for [subject], following both the connections and the tunnels as they change. */
@Composable
fun rememberLiveRoute(subject: String, use: String? = null): LiveRoute? {
    val through by LiveRoutes.through.collectAsStateWithLifecycle()
    val tunnels by TunnelManager.statuses.collectAsStateWithLifecycle()
    // The tunnel's name as it is saved now, looked up by id: a rename shows at once.
    val names by TunnelManager.names.collectAsStateWithLifecycle()
    return LiveRoutes.route(through, tunnels, names, subject, use)
}

/**
 * An "i" that explains something when tapped (owner, 2026-12-01: "tapping it does nothing ideally
 * it should give the expansion of what it does"): a 48 dp button that opens [text] under [title] in
 * a dialog. A tooltip opened only on a long press or a mouse hover, which nobody tries on a phone.
 * A screen reader reads [title] and opens the same dialog.
 */
@Composable
fun InfoHint(title: String, text: String, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    var open by rememberSaveable { mutableStateOf(false) }
    // A full 48 dp button, as the layout reports it: an icon button's own is 40 dp.
    IconButton(onClick = { open = true }, modifier = modifier.testTag(INFO_HINT_TAG).size(48.dp)) {
        Icon(Icons.Outlined.Info, contentDescription = title, tint = tint, modifier = Modifier.size(18.dp))
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = { Text(text, modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()).testTag(INFO_HINT_TEXT_TAG)) },
            confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.close)) } },
        )
    }
}

/** Every [InfoHint]'s button, and the explanation it opens. */
const val INFO_HINT_TAG = "info.hint"
const val INFO_HINT_TEXT_TAG = "info.hint.text"

/** The tunnel badge's colour: the theme's neutral accent, readable as text on every surface. */
fun tunnelBadgeColor(scheme: ColorScheme): Color = scheme.primary

/** Every tunnel badge's test tag. */
const val TUNNEL_BADGE_TAG = "route.badge"

/**
 * An icon action in a dense bar (the terminal's quick actions, Monitor's host bar): drawn at
 * [OmniSpace.compactControl], so a row of them is no taller than its text. Its touch target is
 * still [OmniSpace.minTouch]: Compose extends a clickable smaller than that for touch, without
 * taking layout space, and between two neighbours the nearer one wins. A 48 dp layout floor in
 * the terminal's header made it a third taller (owner, 2026-12-14: "the top bar sizing in
 * terminal for quick shortcuts is too big").
 */
@Composable
fun CompactIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    IconButton(onClick = onClick, modifier = modifier.size(OmniSpace.compactControl), enabled = enabled, content = content)
}

/** The roles a labelled action can take (Direction A button roles); icon-only actions stay [IconButton]s. */
enum class OmniButtonRole { Filled, Tonal, Text, Destructive }

internal val OMNI_SMALL_BUTTON_PADDING = 10.dp

/** The text of an [OmniActionButton]; [ActionButtonRow] measures with it to know how many fit. */
@Composable
internal fun omniActionTextStyle(small: Boolean): TextStyle =
    MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = if (small) 11.sp else 13.sp)

/**
 * A labelled action as a Material button in the given [role]. [small] (dense rows) renders as
 * [OmniButtonRole.Tonal] unless a role was picked explicitly. [containerColor] colours a filled
 * or destructive button (its content takes the readable tone on it); tonal buttons tint toward
 * it. Pass [enabled] = false while the action cannot run: the button greys out and ignores taps
 * instead of looking ready. Minimum heights keep these tappable without inflating dense rows.
 * Pass [loading] = true while the action runs (with [enabled] = false): a spinner precedes the
 * label inside the same button, so the button itself shows its work.
 */
@Composable
fun OmniActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    role: OmniButtonRole = OmniButtonRole.Filled,
    containerColor: Color = OmniTheme.status.info,
    small: Boolean = false,
    contentDescription: String? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    val cdMod = if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier
    val effectiveRole = if (small && role == OmniButtonRole.Filled) OmniButtonRole.Tonal else role
    // Measured (UiFixesSemanticsRobolectricTest): minimumInteractiveComponentSize does
    // NOT enlarge the layout bounds — a small button laid out at 40.dp — so the 48.dp
    // floor is a real layout floor on the button itself, visuals included.
    val buttonModifier = modifier.then(cdMod).heightIn(min = 48.dp)
    val padding = PaddingValues(horizontal = if (small) OMNI_SMALL_BUTTON_PADDING else 14.dp, vertical = 4.dp)
    val textStyle = omniActionTextStyle(small)
    when (effectiveRole) {
        OmniButtonRole.Filled, OmniButtonRole.Destructive -> Button(
            onClick = onClick,
            modifier = buttonModifier,
            enabled = enabled,
            shape = OmniShapes.control,
            colors = statusButtonColors(containerColor),
            contentPadding = padding,
        ) { OmniActionButtonLabel(label, textStyle, loading) }
        OmniButtonRole.Tonal -> FilledTonalButton(
            onClick = onClick,
            modifier = buttonModifier,
            enabled = enabled,
            shape = OmniShapes.control,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = containerColor.copy(alpha = 0.18f),
                contentColor = containerColor,
            ),
            contentPadding = padding,
        ) { OmniActionButtonLabel(label, textStyle, loading) }
        OmniButtonRole.Text -> TextButton(
            onClick = onClick,
            modifier = buttonModifier,
            enabled = enabled,
            shape = OmniShapes.control,
            colors = ButtonDefaults.textButtonColors(contentColor = containerColor),
            contentPadding = padding,
        ) { OmniActionButtonLabel(label, textStyle, loading) }
    }
}

/** The label of an [OmniActionButton], preceded by a spinner while its action is running. */
@Composable
private fun OmniActionButtonLabel(label: String, style: TextStyle, loading: Boolean) {
    if (loading) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(6.dp))
    }
    Text(label, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/**
 * One metric: its [label] and [value], with a bar under them when [percent] (0–100, as
 * [GaugeBar] takes) is given. Without a percent it is a plain count. Replaces the stat box
 * and the mini metric (phases 2+3); callers colour the value themselves (level colours via
 * [usageLevelColor] for proportions — the bar levels on its own).
 */
@Composable
fun MetricBar(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
    percent: Float? = null,
    contentDescription: String? = null,
) {
    val desc = contentDescription ?: "$label: $value"
    Column(modifier.semantics(mergeDescendants = true) { this.contentDescription = desc }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = OmniFonts.ui, fontWeight = FontWeight.Medium, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Text(value, color = color, fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (percent != null) {
            Spacer(Modifier.height(3.dp))
            GaugeBar(value = percent, color = color, height = 3.dp)
        }
    }
}

/**
 * Up to four [MetricBar]s, each with `Modifier.weight(1f)`: side by side while a label and its value
 * fit next to each other, else two per line (large text on a narrow screen), so no label is cut.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MetricBarRow(modifier: Modifier = Modifier, content: @Composable FlowRowScope.() -> Unit) {
    val gap = 10.dp
    BoxWithConstraints(modifier) {
        val oneLine = (maxWidth - gap * 3) / 4 >= METRIC_BAR_MIN_WIDTH * LocalDensity.current.fontScale
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            maxItemsInEachRow = if (oneLine) 4 else 2,
            content = content,
        )
    }
}

/** "DISK 100%" at a font scale of 1. */
private val METRIC_BAR_MIN_WIDTH = 60.dp

@Composable
fun omniTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = OmniTheme.status.info,
    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
    cursorColor = OmniTheme.status.info,
    focusedLabelColor = OmniTheme.status.info,
)

/** Card surface: one tone step with a hairline border (Direction A; host colour is on the swatch, never a stripe). */
@Composable
fun OmniCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentDescription: String? = null,
    contentPadding: androidx.compose.ui.unit.Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    var m = modifier
        .clip(shape)
        .background(MaterialTheme.colorScheme.surfaceContainer)
        .border(1.dp, MaterialTheme.colorScheme.outline, shape)
    if (onClick != null) m = m.clickable { onClick() }
    if (contentDescription != null) m = m.semantics { this.contentDescription = contentDescription }
    Column(m.padding(contentPadding), content = content)
}

/**
 * A card's text with its buttons beside it, or below it when large text or a narrow screen would
 * leave less than [textMin] (at normal text size) beside [actionsWidth] of buttons.
 */
@Composable
fun TextWithActions(
    actionsWidth: Dp,
    textMin: Dp,
    modifier: Modifier = Modifier,
    text: @Composable ColumnScope.() -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (maxWidth - actionsWidth >= textMin * LocalDensity.current.fontScale) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), content = text)
                Row(verticalAlignment = Alignment.CenterVertically, content = actions)
            }
        } else {
            Column {
                text()
                Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically, content = actions)
            }
        }
    }
}

/**
 * A screen's title with its summary (counts, freshness) on the same line, the summary right-aligned
 * and dropping under the title only when the width runs out (large font sizes), so no part of it is
 * cut. Hosts uses it; Fleet's boxed summary is the same idea with a border.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OmniTitleSummaryBar(title: String, modifier: Modifier = Modifier, summary: @Composable RowScope.() -> Unit) {
    FlowRow(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, fontFamily = OmniFonts.ui)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = summary)
    }
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (trailing != null) {
            Spacer(Modifier.weight(1f))
            trailing()
        }
    }
}

// ─── Top app bar (OMNITERM wordmark) ─────────────────────────────────────────

@Composable
fun OmniAppBar(
    alertCount: Int,
    keepScreenOn: Boolean,
    onHome: () -> Unit,
    onAlerts: () -> Unit,
    onToggleKeepScreenOn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val divider = MaterialTheme.colorScheme.outlineVariant
    Row(
        modifier
            .fillMaxWidth()
            // Edge-to-edge: surface fills behind the status bar, content sits below it.
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
            .heightIn(min = 52.dp)
            .drawBehind { drawRect(divider, topLeft = Offset(0f, size.height - 1f), size = Size(size.width, 1f)) }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.clip(RoundedCornerShape(6.dp))
                .testTag("appbar.wordmark")
                .minimumInteractiveComponentSize()
                .heightIn(min = 48.dp)
                .clickable(onClickLabel = stringResource(R.string.servers_home)) { onHome() }
                .padding(4.dp),
        ) {
            // The app's one neutral accent, as on the selected tab; red, green and amber only mean a status.
            Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.omniterm_2),
                color = MaterialTheme.colorScheme.onSurface,
                fontFamily = OmniFonts.ui,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                letterSpacing = 2.sp,
            )
        }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onToggleKeepScreenOn) {
            Icon(
                Icons.Filled.Lightbulb,
                contentDescription = if (keepScreenOn) stringResource(R.string.disable_keep_screen_on) else stringResource(R.string.enable_keep_screen_on),
                tint = if (keepScreenOn) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onAlerts) {
            BadgedBox(
                badge = {
                    if (alertCount > 0) {
                        Badge { Text(alertCount.coerceAtMost(99).toString()) }
                    }
                },
            ) {
                Icon(
                    Icons.Filled.Notifications,
                    contentDescription = if (alertCount > 0) {
                        stringResource(R.string.open_alerts_popup_active, alertCount)
                    } else {
                        stringResource(R.string.open_alerts_popup)
                    },
                    tint = if (alertCount > 0) OmniTheme.status.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ─── Bottom navigation ───────────────────────────────────────────────────────

/**
 * A destination in the bottom bar and the landscape rail. The selected one takes the theme's
 * `primary`. [label] is the short visible text; [contentDescription] is what a screen reader
 * hears — the full destination name when the short label truncates it (Infra → Containers).
 */
data class OmniNavItem(
    val key: Any,
    val label: String,
    val icon: ImageVector,
    val contentDescription: String = label,
)

@Composable
fun OmniBottomNav(items: List<OmniNavItem>, isActive: (Any) -> Boolean, onNavigate: (Any) -> Unit, modifier: Modifier = Modifier) {
    val divider = MaterialTheme.colorScheme.outlineVariant
    Row(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .drawBehind { drawRect(divider, size = Size(size.width, 1f)) }
            .navigationBarsPadding(),
    ) {
        items.forEach { item ->
            val active = isActive(item.key)
            Column(
                Modifier
                    .weight(1f)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp) // a11y touch-target floor
                    .semantics(mergeDescendants = true) {
                        if (item.contentDescription != item.label) {
                            contentDescription = item.contentDescription
                        }
                    }
                    .selectable(selected = active, role = Role.Tab) { onNavigate(item.key) }
                    .padding(top = 6.dp, bottom = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Direction A: the selected destination fills its pill; the icon is filled only there.
                Box(
                    Modifier
                        .clip(OmniShapes.control)
                        .background(if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                        .padding(horizontal = 12.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        item.icon,
                        contentDescription = null,
                        tint = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.height(3.dp))
                FitNavLabel(
                    item.label,
                    color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = OmniFonts.ui,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxSize = 11.sp,
                )
            }
        }
    }
}

/**
 * A navigation label that shrinks to fit its slot instead of ending in an ellipsis: at the largest
 * system font scale "Servers" or "Monitor" would otherwise read "Ser..." / "Mon...". Never below
 * 6sp (about 12dp on screen at the 2.0 scale), and it stays one line. [maxSize] is the normal size.
 */
@Composable
fun FitNavLabel(
    text: String,
    color: Color,
    fontFamily: androidx.compose.ui.text.font.FontFamily,
    fontWeight: FontWeight,
    maxSize: androidx.compose.ui.unit.TextUnit,
    modifier: Modifier = Modifier,
) {
    // Every label shares one ceiling that never grows past what 130% text shows, so at 200% the
    // tabs shrink together instead of each settling on its own size.
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    val ceiling = (maxSize.value * minOf(fontScale, 1.3f) / fontScale).sp
    androidx.compose.foundation.text.BasicText(
        text,
        modifier = modifier,
        style = TextStyle(color = color, fontFamily = fontFamily, fontWeight = fontWeight, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
        maxLines = 1,
        softWrap = false,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = ceiling, stepSize = 0.5.sp),
    )
}

/**
 * The alerts button over a landscape terminal while the keyboard hides the app's bars. Only where it
 * fits above the terminal's keys ([keysHeight], in pixels): on a low phone it lay on FN, which could
 * then not be tapped. Closing the keyboard brings the rail's own alerts button back.
 */
@Composable
internal fun TerminalAlertsButton(count: Int, keysHeight: () -> Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier
            .layout { measurable, constraints ->
                val button = measurable.measure(constraints)
                val fits = button.height <= constraints.maxHeight - keysHeight()
                layout(button.width, button.height) { if (fits) button.place(0, 0) }
            }
            .padding(8.dp)
            .size(48.dp),
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        BadgedBox(badge = { if (count > 0) Badge { Text(count.coerceAtMost(99).toString()) } }) {
            Icon(
                Icons.Filled.Notifications,
                contentDescription = stringResource(R.string.open_alerts_popup),
                tint = if (count > 0) OmniTheme.status.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ─── Landscape navigation rail ───────────────────────────────────────────────

/** Whether the screen is lower than [dp] for the text on it, counted at normal text size: what stays above a list is then kept to one line. */
@Composable
internal fun screenIsLow(dp: Float = 480f): Boolean = LocalConfiguration.current.screenHeightDp / LocalDensity.current.fontScale < dp

/**
 * True while the keyboard is open in landscape, where it leaves almost no height. The global bars,
 * screen headers, host pickers and subtabs step aside until it closes, leaving the field being typed
 * in and the actions beside it. The terminal started this; every screen follows the same rule. What
 * steps aside must never hold a text field, or focusing it would close the keyboard it opened.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun typingInLandscape(): Boolean =
    WindowInsets.isImeVisible && LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

/**
 * A phone in landscape has tablet width but very little height: the app bar, the free-plan banner
 * and the bottom navigation left some screens (Fleet's broadcast) almost no room at all. The same
 * destinations and global actions move to this scrollable rail on the left; [showFreePlan] keeps
 * the free-plan entitlement visible and actionable as its own FREE item.
 */
@Composable
fun OmniLandscapeNav(
    items: List<OmniNavItem>,
    isActive: (Any) -> Boolean,
    onNavigate: (Any) -> Unit,
    alertCount: Int,
    keepScreenOn: Boolean,
    showFreePlan: Boolean,
    onHome: () -> Unit,
    onAlerts: () -> Unit,
    onToggleKeepScreenOn: () -> Unit,
    onUnlock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val divider = MaterialTheme.colorScheme.outlineVariant
    val selected = MaterialTheme.colorScheme.primary
    Column(
        modifier
            .width(82.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface)
            .drawBehind { drawRect(divider, topLeft = Offset(size.width - 1f, 0f), size = Size(1f, size.height)) }
            .verticalScrollWithIndicators(rememberScrollState())
            .padding(vertical = 4.dp),
    ) {
        Box(
            Modifier
                .testTag("rail.home")
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .heightIn(min = 48.dp)
                .clickable(onClickLabel = stringResource(R.string.servers_home)) { onHome() },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "OT",
                color = selected,
                fontFamily = OmniFonts.ui,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.5.sp,
            )
        }
        items.forEach { item ->
            val active = isActive(item.key)
            OmniRailItem(
                label = item.label,
                description = item.contentDescription,
                icon = item.icon,
                color = if (active) selected else MaterialTheme.colorScheme.onSurfaceVariant,
                marker = if (active) selected else null,
                selected = active,
                onClick = { onNavigate(item.key) },
            )
        }
        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = divider)
        OmniRailItem(
            label = stringResource(R.string.awake),
            description = if (keepScreenOn) stringResource(R.string.disable_keep_screen_on) else stringResource(R.string.enable_keep_screen_on),
            icon = Icons.Filled.Lightbulb,
            color = if (keepScreenOn) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = onToggleKeepScreenOn,
        )
        OmniRailItem(
            label = stringResource(R.string.alerts),
            description = if (alertCount > 0) stringResource(R.string.open_alerts_popup_active, alertCount) else stringResource(R.string.open_alerts_popup),
            icon = Icons.Filled.Notifications,
            color = if (alertCount > 0) OmniTheme.status.error else MaterialTheme.colorScheme.onSurfaceVariant,
            badge = alertCount,
            onClick = onAlerts,
        )
        if (showFreePlan) {
            OmniRailItem(
                label = stringResource(R.string.free_plan_rail_label),
                description = stringResource(R.string.free_plan_unlock_unlimited_hosts),
                icon = Icons.Filled.WorkspacePremium,
                color = OmniTheme.status.info,
                onClick = onUnlock,
            )
        }
    }
}

@Composable
private fun OmniRailItem(
    label: String,
    description: String,
    icon: ImageVector,
    color: Color,
    onClick: () -> Unit,
    marker: Color? = null,
    badge: Int = 0,
    selected: Boolean? = null,
) {
    // One merged node: the merge sits outside the interaction, so the description, the label
    // text and (for a destination) the Tab role + selected state land on a single stop.
    // A semantics block placed after clickable instead left a second, action-less node.
    val interaction = if (selected != null) {
        Modifier.selectable(selected = selected, role = Role.Tab, onClick = onClick)
    } else {
        Modifier.clickable(onClick = onClick)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .then(interaction)
            .drawBehind { if (marker != null) drawRect(marker, size = Size(3.dp.toPx(), size.height)) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BadgedBox(badge = { if (badge > 0) Badge { Text(badge.coerceAtMost(99).toString()) } }) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.height(2.dp))
        FitNavLabel(label, color = color, fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold, maxSize = 8.sp)
    }
}

// ─── Format Utilities ─────────────────────────────────────────────────────────

fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIndex = -1
    do {
        value /= 1024.0
        unitIndex++
    } while (value >= 1024.0 && unitIndex < units.lastIndex)
    return String.format(java.util.Locale.US, "%.1f %s", value, units[unitIndex])
}

/** How long something took: "42s" under a minute, else as [formatUptime] words it ("3m", "1h 4m"). */
fun formatTook(ms: Long): String {
    val seconds = (ms / 1000L).coerceAtLeast(0L)
    return if (seconds < 60L) "${seconds}s" else formatUptime(seconds)
}

fun formatUptime(seconds: Long): String {
    if (seconds <= 0) return "—"
    val d = seconds / 86400
    val h = (seconds % 86400) / 3600
    val mnt = (seconds % 3600) / 60
    return buildString {
        if (d > 0) append("${d}d ")
        if (h > 0 || d > 0) append("${h}h ")
        append("${mnt}m")
    }
}

/**
 * Whether OmniTerm checks a host by itself ([on]): a sync mark, or a crossed-out one when its auto
 * refresh is off. Quiet on purpose: it is a choice the user made, not a state, so no status colour.
 */
@Composable
fun AutoRefreshMark(on: Boolean, modifier: Modifier = Modifier, size: Dp = 14.dp) {
    Icon(
        if (on) Icons.Filled.Sync else Icons.Filled.SyncDisabled,
        contentDescription = stringResource(if (on) R.string.auto_refresh_on else R.string.auto_refresh_off),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.size(size),
    )
}

/**
 * "Started 12m ago", "Started 3h 04m ago" or "Started 2d 07h ago" through [ago], and [justNow]
 * ("Started just now") in the first minute, which [ago] would make "Started just now ago".
 * Used on terminal session entries, so a backgrounded or resumable tmux session shows its age, and
 * for when a host was last seen.
 */
@Composable
fun ageText(@StringRes ago: Int, @StringRes justNow: Int, sinceMs: Long, nowMs: Long = System.currentTimeMillis()): String =
    formatAge(sinceMs, nowMs)?.let { stringResource(ago, it) } ?: stringResource(justNow)

/** The age [ageText] puts in "%1$s ago": "12m", "3h 04m", "2d 07h", or null in the first minute. */
internal fun formatAge(sinceMs: Long, nowMs: Long): String? {
    if (sinceMs <= 0L) return "—"
    // A time ahead of the clock, which was set back since, counts as just now too.
    val totalMinutes = (nowMs - sinceMs) / 60_000L
    if (totalMinutes < 1L) return null
    val days = totalMinutes / 1440L
    val hours = (totalMinutes % 1440L) / 60L
    val minutes = totalMinutes % 60L
    return when {
        days > 0L -> String.format(java.util.Locale.US, "%dd %02dh", days, hours)
        hours > 0L -> String.format(java.util.Locale.US, "%dh %02dm", hours, minutes)
        else -> "${minutes}m"
    }
}

fun formatDateTime(timeMs: Long): String =
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(timeMs))

fun formatShortDateTime(timeMs: Long): String =
    java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault()).format(java.util.Date(timeMs))

// ─── Host picker (scales past a handful of hosts) ────────────────────────────

/**
 * Host selector for anywhere the host count can grow beyond a few: a compact field showing the
 * current selection that opens a searchable vertical list in a dialog. Replaces horizontal chip
 * strips, which hide most hosts offscreen once a fleet gets large.
 *
 * Selection semantics are owned by the caller through [selectedIds]/[onToggle]. When
 * [allHostsOption] is true a pseudo-entry with id 0 ("All hosts") is offered at the top of the
 * list — callers decide how picking it interacts with concrete ids. In [singleSelect] mode the
 * dialog closes as soon as a row is picked.
 */
@Composable
fun HostPickerField(
    label: String,
    servers: List<com.jetsetslow.omniterm.data.ServerEntity>,
    profiles: List<com.jetsetslow.omniterm.data.CredentialProfileEntity>,
    selectedIds: Set<Int>,
    onToggle: (Int) -> Unit,
    modifier: Modifier = Modifier,
    singleSelect: Boolean = false,
    allHostsOption: Boolean = false,
    isSelectable: (com.jetsetslow.omniterm.data.ServerEntity) -> Boolean = { true },
    onSelectAll: (() -> Unit)? = null,
    onClear: (() -> Unit)? = null,
) {
    var showDialog by rememberSaveable { mutableStateOf(false) }

    val summary = when {
        allHostsOption && 0 in selectedIds -> stringResource(R.string.all_hosts)
        selectedIds.isEmpty() -> if (singleSelect) stringResource(R.string.choose_host_ellipsis) else stringResource(R.string.choose_hosts_ellipsis)
        else -> {
            val names = servers.filter { it.id in selectedIds }.map { if (isSelectable(it)) it.name else "${it.name} (offline)" }
            if (singleSelect) names.firstOrNull() ?: stringResource(R.string.choose_host_ellipsis)
            else "${names.size} selected: ${names.joinToString(", ")}"
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
            .clickable { showDialog = true }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.sp)
            Text(
                summary,
                fontSize = 13.sp,
                fontFamily = OmniFonts.mono,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        Icon(
            Icons.Filled.ArrowDropDown,
            contentDescription = stringResource(R.string.choose_hosts),
            tint = OmniTheme.status.info,
        )
    }

    if (showDialog) {
        HostPickerDialog(
            title = label,
            servers = servers,
            profiles = profiles,
            selectedIds = selectedIds,
            onToggle = { id ->
                onToggle(id)
                if (singleSelect) showDialog = false
            },
            singleSelect = singleSelect,
            allHostsOption = allHostsOption,
            isSelectable = isSelectable,
            onSelectAll = onSelectAll,
            onClear = onClear,
            onDismiss = { showDialog = false },
        )
    }
}

@Composable
fun HostPickerDialog(
    title: String,
    servers: List<com.jetsetslow.omniterm.data.ServerEntity>,
    profiles: List<com.jetsetslow.omniterm.data.CredentialProfileEntity>,
    selectedIds: Set<Int>,
    onToggle: (Int) -> Unit,
    singleSelect: Boolean,
    allHostsOption: Boolean,
    isSelectable: (com.jetsetslow.omniterm.data.ServerEntity) -> Boolean,
    onSelectAll: (() -> Unit)?,
    onClear: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = servers.filter { hostMatchesSearch(it, query) }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Search only earns its space once the list is long enough to need it.
                if (servers.size > 6) {
                    androidx.compose.material3.OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text(stringResource(R.string.servers_search_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (!singleSelect && (onSelectAll != null || onClear != null)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (onSelectAll != null) {
                            Text(stringResource(R.string.select_all_2),
                                fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                // No wrapContentHeight here: it resets the min-height
                                // constraint, defeating the 48dp floor it sits inside.
                                modifier = Modifier.heightIn(min = 48.dp)
                                    .clickable(onClickLabel = stringResource(R.string.select_all_2)) { onSelectAll() }
                                    .padding(horizontal = 8.dp, vertical = 16.dp),
                            )
                        }
                        if (onClear != null) {
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(R.string.clear),
                                fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                color = OmniTheme.status.error,
                                modifier = Modifier.heightIn(min = 48.dp)
                                    .clickable(onClickLabel = stringResource(R.string.clear)) { onClear() }
                                    .padding(horizontal = 8.dp, vertical = 16.dp),
                            )
                        }
                    }
                }
                OverflowLazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                ) {
                    if (allHostsOption && query.isBlank()) {
                        item(key = 0) {
                            HostPickerRow(
                                name = stringResource(R.string.all_hosts),
                                detail = stringResource(R.string.all_hosts_detail),
                                online = true,
                                identity = null,
                                checked = 0 in selectedIds,
                                enabled = true,
                                singleSelect = singleSelect,
                                onClick = { onToggle(0) },
                            )
                        }
                    }
                    uniqueItems(filtered, key = { it.id }) { s ->
                        val selectable = isSelectable(s)
                        // A host picked earlier can always be unpicked, even once it cannot be picked.
                        val enabled = selectable || s.id in selectedIds
                        HostPickerRow(
                            name = s.name,
                            detail = HostDisplay.userAtHost(s, profiles) + if (selectable) "" else " · offline",
                            online = s.status == "online",
                            identity = getServerColor(s),
                            checked = s.id in selectedIds,
                            enabled = enabled,
                            singleSelect = singleSelect,
                            onClick = { onToggle(s.id) },
                        )
                    }
                }
                if (filtered.isEmpty()) {
                    Text(stringResource(R.string.no_hosts_match, query), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) }
        },
    )
}

@Composable
private fun HostPickerRow(
    name: String,
    detail: String,
    online: Boolean,
    /** The host's colour; null for a row that is not one host ("All hosts"), which gets no mark. */
    identity: Color?,
    checked: Boolean,
    enabled: Boolean,
    singleSelect: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // One control for the whole row, like CheckboxRow: the row carries the checkbox/radio
    // semantics and state, and the inner control below is decorative only.
    val rowToggle = if (singleSelect) {
        Modifier.selectable(selected = checked, enabled = enabled, role = Role.RadioButton) { onClick() }
    } else {
        Modifier.toggleable(value = checked, enabled = enabled, role = Role.Checkbox) { onClick() }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .then(rowToggle)
            .heightIn(min = 48.dp)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (identity != null) {
            HostStatusMark(identity = identity, state = if (online) DotState.Online else DotState.Offline)
        } else {
            Spacer(Modifier.width(17.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                name,
                fontFamily = OmniFonts.mono,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (singleSelect) {
            androidx.compose.material3.RadioButton(selected = checked, onClick = null, enabled = enabled, modifier = Modifier.clearAndSetSemantics {})
        } else {
            androidx.compose.material3.Checkbox(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.clearAndSetSemantics {})
        }
    }
}

/**
 * Outlined password field with a show/hide eye toggle. Use for real passwords/passphrases;
 * short numeric PINs keep the plain masked field.
 */
@Composable
fun OmniPasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    supportingText: (@Composable () -> Unit)? = null,
) {
    var visible by remember { mutableStateOf(false) }
    OmniSecretField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = modifier,
        isError = isError,
        supportingText = supportingText,
        visible = visible,
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = if (visible) stringResource(R.string.hide_password) else stringResource(R.string.show_password),
                )
            }
        },
    )
}

/**
 * The warning an editor shows under an address that will be used over plain HTTP: what an
 * unencrypted connection gives away there ([message]). WebDAV shares and Tailscale control servers
 * show it.
 */
@Composable
fun PlainHttpWarning(message: String, modifier: Modifier = Modifier) {
    Text(message, fontSize = 12.sp, color = OmniTheme.status.warn, modifier = modifier.fillMaxWidth())
}

/** Tags shown on a host's card; the rest are in its editor. */
internal const val HOST_CARD_TAGS = 3

/** Whether a host search for [query] finds [server]: by name, address, group or tag. */
internal fun hostMatchesSearch(server: ServerEntity, query: String): Boolean {
    val q = query.trim()
    if (q.isEmpty()) return true
    return server.name.contains(q, ignoreCase = true) ||
        server.host.contains(q, ignoreCase = true) ||
        server.groupName.orEmpty().contains(q, ignoreCase = true) ||
        HostTags.parse(server.tags).any { it.contains(q.removePrefix("#"), ignoreCase = true) }
}

/** One choice of [OmniSectionChips]: its [label] and test tag. */
data class OmniSection(val label: String, val testTag: String)

/**
 * A screen's sections as chips that never break a word: narrow enough for four on a 360 dp phone,
 * scrolled in one row so larger text sizes do not wrap them into a second row, with the selected
 * chip kept in view.
 */
@Composable
fun OmniSectionChips(sections: List<OmniSection>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    val selectedRequester = remember { BringIntoViewRequester() }
    // Again once the row is laid out (its extent is unknown before) and when the text size changes it.
    SafeLaunchedEffect(selected, scroll.maxValue) { selectedRequester.bringIntoView() }
    Row(
        modifier.fillMaxWidth().selectableGroup().horizontalScrollWithIndicators(scroll, arrowStrip = true),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        sections.forEachIndexed { index, section ->
            val isSelected = index == selected
            Box(
                Modifier.heightIn(min = 48.dp)
                    .then(if (isSelected) Modifier.bringIntoViewRequester(selectedRequester) else Modifier)
                    .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(index) })
                    .testTag(section.testTag),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                    contentColor = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    border = if (isSelected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Text(
                        section.label, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                    )
                }
            }
        }
    }
}

/** A one-line field that narrows the list under it as you type, with a clear button once it holds text. */
@Composable
fun OmniFilterField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder, fontSize = 13.sp) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = if (value.isEmpty()) null else {
            {
                IconButton(onClick = { onValueChange("") }) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.clear))
                }
            }
        },
        singleLine = true,
        shape = RoundedCornerShape(8.dp),
        colors = omniTextFieldColors(),
        modifier = modifier,
    )
}
