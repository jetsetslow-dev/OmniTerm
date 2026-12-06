package com.jetsetslow.omniterm.ui

import android.content.ClipData
import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import com.jetsetslow.omniterm.data.HostTags
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.tunnel.LiveRoute
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.ui.theme.OmniColors
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniStatusColors
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import com.jetsetslow.omniterm.R
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import com.jetsetslow.omniterm.ui.theme.readableOn

/** Copy plain text through Compose's current, suspend-based clipboard API. */
@Composable
fun rememberClipboardCopy(): (String) -> Unit {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    return remember(clipboard, scope) {
        { text ->
            scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("OmniTerm", text)))
            }
        }
    }
}

/** [rememberClipboardCopy] followed by the "Copied to clipboard" toast. */
@Composable
fun rememberCopyWithConfirmation(): (String) -> Unit {
    val copy = rememberClipboardCopy()
    val context = LocalContext.current
    val resources = LocalResources.current
    return remember(copy, context, resources) {
        { text ->
            copy(text)
            android.widget.Toast.makeText(context, resources.getString(R.string.copied_to_clipboard), android.widget.Toast.LENGTH_SHORT).show()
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
 * The dot always shows the state. A host's own colour goes on its row's stripe ([OmniCard]'s
 * `leftAccent`, or [HostStatusMark] where there is no card): a host coloured green or red looked
 * online or failed whatever its state.
 */
@Composable
fun StatusDot(state: DotState, modifier: Modifier = Modifier, size: Dp = 8.dp, contentDescription: String? = null) {
    val desc = contentDescription ?: when (state) {
        DotState.Online -> "Server online"
        DotState.Offline -> "Server offline"
        DotState.Warning -> "Server connecting"
        DotState.Unknown -> "Server status unknown"
    }
    val described = if (desc.isEmpty()) Modifier else Modifier.semantics { this.contentDescription = desc }
    Box(modifier.size(size).clip(CircleShape).background(dotColor(state)).then(described))
}

@Composable
fun StatusDot(online: Boolean, modifier: Modifier = Modifier, size: Dp = 8.dp, contentDescription: String? = null) =
    StatusDot(if (online) DotState.Online else DotState.Offline, modifier, size, contentDescription)

/**
 * A host in a list without a card of its own (pickers, menus, the host bar): its colour as a short
 * stripe, the same mark as a card's left stripe, then its status dot.
 */
@Composable
fun HostStatusMark(identity: Color, state: DotState, modifier: Modifier = Modifier, contentDescription: String? = null) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.width(3.dp).height(16.dp).clip(RoundedCornerShape(2.dp)).background(identity))
        StatusDot(state, size = 8.dp, contentDescription = contentDescription)
    }
}

/** Circular health score gauge with the value in the centre (display font). */
@Composable
fun ScoreRing(score: Int, modifier: Modifier = Modifier, size: Dp = 44.dp, contentDescription: String? = null) {
    val color = when {
        score < 0 -> OmniTheme.status.muted
        score >= 90 -> OmniTheme.status.ok
        score >= 70 -> OmniTheme.status.info
        score >= 50 -> OmniTheme.status.warn
        else -> OmniTheme.status.error
    }
    val desc = contentDescription ?: if (score < 0) "Health unavailable. Waiting for verified metrics." else "Health score: $score out of 100"
    Box(modifier.size(size).semantics { this.contentDescription = desc }, contentAlignment = Alignment.Center) {
        ProgressRing(fraction = (score / 100f).coerceIn(0f, 1f), color = color, strokeWidth = size * 0.09f)
        Text(
            if (score < 0) "—" else "$score",
            color = color,
            fontFamily = OmniFonts.display,
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.30f).sp,
        )
    }
}

/** A ring filled clockwise from the top by [fraction] over a full grey track, at least 3 px thick. */
@Composable
private fun ProgressRing(fraction: Float, color: Color, strokeWidth: Dp) {
    val track = OmniTheme.status.track
    Canvas(Modifier.fillMaxSize()) {
        val stroke = strokeWidth.toPx().coerceAtLeast(3f)
        val inset = stroke / 2 + 1f
        val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
        drawArc(
            color = track,
            startAngle = 0f, sweepAngle = 360f, useCenter = false,
            topLeft = Offset(inset, inset), size = arcSize,
            style = Stroke(width = stroke),
        )
        drawArc(
            color = color,
            startAngle = -90f, sweepAngle = 360f * fraction, useCenter = false,
            topLeft = Offset(inset, inset), size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

/**
 * Circular auto-refresh countdown: a depleting ring with the whole seconds remaining until the
 * next refresh in its centre. Driven by the poller's [lastStartMs] + [intervalMs] so it stays in
 * sync with the actual telemetry cadence and resets automatically each cycle.
 */
@Composable
fun RefreshCountdown(
    lastStartMs: Long,
    intervalMs: Long,
    modifier: Modifier = Modifier,
    size: Dp = 30.dp,
    color: Color = OmniTheme.status.info,
    contentDescription: String? = null,
) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(lastStartMs, intervalMs) {
        while (true) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(250)
        }
    }
    val elapsed = (now - lastStartMs).coerceAtLeast(0)
    val remainingMs = (intervalMs - elapsed).coerceIn(0, intervalMs)
    val frac = if (intervalMs > 0) remainingMs.toFloat() / intervalMs else 0f
    val secs = ((remainingMs + 999) / 1000).toInt()
    val desc = contentDescription ?: "Refreshing in $secs seconds"
    Box(modifier.size(size).semantics { this.contentDescription = desc }, contentAlignment = Alignment.Center) {
        ProgressRing(fraction = frac, color = color, strokeWidth = size * 0.10f)
        Text(
            "$secs",
            color = color,
            fontFamily = OmniFonts.mono,
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.34f).sp,
        )
    }
}

/** Small uppercase pill, e.g. a group label. */
@Composable
fun OmniTag(label: String, modifier: Modifier = Modifier, color: Color = OmniTheme.status.info) {
    Box(
        modifier
            .clip(RoundedCornerShape(4.dp))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.30f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(label, color = color, fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 0.8.sp)
    }
}

/**
 * "Through <tunnel>" while [route] is a live connection's VPN tunnel; nothing for a direct
 * connection, or for none. [compact] shows the icon alone, where a row has no room for the name;
 * either way it reads "Connected through tunnel <name>" to a screen reader. It is the theme's
 * neutral accent ([tunnelBadgeColor]), never a status or host colour: it says how, not how well.
 */
@Composable
fun TunnelRouteBadge(route: LiveRoute?, modifier: Modifier = Modifier, compact: Boolean = false) {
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
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 110.dp),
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
fun TunnelRouteBadge(serverId: Int, modifier: Modifier = Modifier, compact: Boolean = false, use: String? = null) =
    TunnelRouteBadge(rememberLiveRoute(LiveRoutes.host(serverId), use), modifier, compact)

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
 * Translucent accent button. Pass [enabled] = false while the action cannot run (no command, no
 * host, already running): the button greys out and ignores taps instead of looking ready.
 */
@Composable
fun OmniButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = OmniTheme.status.info, small: Boolean = false, contentDescription: String? = null, enabled: Boolean = true) {
    val cdMod = if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier
    val tint = if (enabled) color else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    // Minimum heights keep these tappable (a11y touch targets) without inflating dense rows to
    // a full 48dp; the text stays centered when the min height exceeds the padded text height.
    Box(
        modifier.then(cdMod)
            .clip(RoundedCornerShape(6.dp))
            .background(tint.copy(alpha = 0.12f))
            .border(1.dp, tint.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
            .clickable(enabled = enabled) { onClick() }
            .defaultMinSize(minHeight = if (small) 36.dp else 44.dp)
            .padding(horizontal = if (small) 10.dp else 14.dp, vertical = if (small) 5.dp else 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = tint, fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold, fontSize = if (small) 10.sp else 12.sp, letterSpacing = 0.6.sp)
    }
}

@Composable
fun MiniMetric(
    label: String,
    value: Float,
    modifier: Modifier = Modifier,
    color: Color = OmniTheme.status.info,
    displayValue: Float = value,
    unit: String = "%",
) {
    val metricColor = usageLevelColor(value, OmniTheme.status, normal = color)
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = OmniFonts.mono, fontSize = 10.sp)
            Text("${displayValue.toInt()}$unit", color = metricColor, fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold, fontSize = 10.sp)
        }
        Spacer(Modifier.height(3.dp))
        GaugeBar(value = value, color = color, height = 3.dp)
    }
}

@Composable
fun OmniStatBox(value: String, label: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface, contentDescription: String? = null) {
    val desc = contentDescription ?: "$label: $value"
    Column(modifier.semantics { this.contentDescription = desc }, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = color, fontFamily = OmniFonts.mono, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 1.1.sp)
    }
}

@Composable
fun omniTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = OmniTheme.status.info,
    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
    cursorColor = OmniTheme.status.info,
    focusedLabelColor = OmniTheme.status.info,
)

/** Card surface with an optional coloured left accent (host-colour coding in the prototype). */
@Composable
fun OmniCard(
    modifier: Modifier = Modifier,
    leftAccent: Color? = null,
    onClick: (() -> Unit)? = null,
    contentDescription: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(if (leftAccent != null) 4.dp else 10.dp)
    var m = modifier
        .clip(shape)
        .background(MaterialTheme.colorScheme.surfaceContainer)
        .border(1.dp, MaterialTheme.colorScheme.outline, shape)
    if (leftAccent != null) m = m.drawBehind {
        drawRect(color = leftAccent, size = Size(3.dp.toPx(), size.height))
    }
    if (onClick != null) m = m.clickable { onClick() }
    if (contentDescription != null) m = m.semantics { this.contentDescription = contentDescription }
    Column(m.padding(12.dp), content = content)
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
            letterSpacing = 1.5.sp,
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
            .height(52.dp)
            .drawBehind { drawRect(divider, topLeft = Offset(0f, size.height - 1f), size = Size(size.width, 1f)) }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onHome() }.padding(4.dp),
        ) {
            // The app's one neutral accent, as on the selected tab; red, green and amber only mean a status.
            Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.omniterm_2),
                color = MaterialTheme.colorScheme.onSurface,
                fontFamily = OmniFonts.display,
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
                        "Open alerts popup, $alertCount active"
                    } else {
                        "Open alerts popup"
                    },
                    tint = if (alertCount > 0) OmniTheme.status.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ─── Bottom navigation ───────────────────────────────────────────────────────

/** A destination in the bottom bar and the landscape rail. The selected one takes the theme's `primary`. */
data class OmniNavItem(val key: Any, val label: String, val icon: ImageVector)

@Composable
fun OmniBottomNav(items: List<OmniNavItem>, isActive: (Any) -> Boolean, onNavigate: (Any) -> Unit, modifier: Modifier = Modifier) {
    val divider = MaterialTheme.colorScheme.outlineVariant
    val selected = MaterialTheme.colorScheme.primary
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
                    .defaultMinSize(minHeight = 48.dp) // a11y touch-target floor
                    .clickable { onNavigate(item.key) }
                    .drawBehind {
                        if (active) drawRect(selected, size = Size(size.width, 2f))
                    }
                    .padding(top = 8.dp, bottom = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    item.icon,
                    contentDescription = item.label,
                    tint = if (active) selected else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    item.label,
                    color = if (active) selected else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = OmniFonts.mono,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    letterSpacing = 0.6.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

// ─── Landscape navigation rail ───────────────────────────────────────────────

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
                .fillMaxWidth()
                .height(40.dp)
                .clickable(onClickLabel = stringResource(R.string.servers_home)) { onHome() },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "OT",
                color = selected,
                fontFamily = OmniFonts.display,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.5.sp,
            )
        }
        items.forEach { item ->
            val active = isActive(item.key)
            OmniRailItem(
                label = item.label,
                description = item.label,
                icon = item.icon,
                color = if (active) selected else MaterialTheme.colorScheme.onSurfaceVariant,
                marker = if (active) selected else null,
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
            description = if (alertCount > 0) "Open alerts popup, $alertCount active" else stringResource(R.string.open_alerts_popup),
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
) {
    Column(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clickable { onClick() }
            .drawBehind { if (marker != null) drawRect(marker, size = Size(3.dp.toPx(), size.height)) }
            .semantics(mergeDescendants = true) { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BadgedBox(badge = { if (badge > 0) Badge { Text(badge.coerceAtMost(99).toString()) } }) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.height(2.dp))
        Text(
            label,
            color = color,
            fontFamily = OmniFonts.mono,
            fontWeight = FontWeight.Bold,
            fontSize = 8.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
private fun formatAge(sinceMs: Long, nowMs: Long): String? {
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
    selectedIds: Set<Int>,
    onToggle: (Int) -> Unit,
    modifier: Modifier = Modifier,
    singleSelect: Boolean = false,
    allHostsOption: Boolean = false,
    isSelectable: (com.jetsetslow.omniterm.data.ServerEntity) -> Boolean = { true },
    onSelectAll: (() -> Unit)? = null,
    onClear: (() -> Unit)? = null,
) {
    var showDialog by remember { mutableStateOf(false) }

    val summary = when {
        allHostsOption && 0 in selectedIds -> "All hosts"
        selectedIds.isEmpty() -> "Choose hosts…"
        else -> {
            val names = servers.filter { it.id in selectedIds }.map { if (isSelectable(it)) it.name else "${it.name} (offline)" }
            if (singleSelect) names.firstOrNull() ?: "Choose host…"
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
    selectedIds: Set<Int>,
    onToggle: (Int) -> Unit,
    singleSelect: Boolean,
    allHostsOption: Boolean,
    isSelectable: (com.jetsetslow.omniterm.data.ServerEntity) -> Boolean,
    onSelectAll: (() -> Unit)?,
    onClear: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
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
                        label = { Text(stringResource(R.string.search_hosts)) },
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
                                modifier = Modifier.clickable { onSelectAll() }.padding(4.dp),
                            )
                        }
                        if (onClear != null) {
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(R.string.clear),
                                fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                color = OmniTheme.status.error,
                                modifier = Modifier.clickable { onClear() }.padding(4.dp),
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
                                name = "All hosts",
                                detail = "Applies to every saved host",
                                online = true,
                                identity = null,
                                checked = 0 in selectedIds,
                                enabled = true,
                                singleSelect = singleSelect,
                                onClick = { onToggle(0) },
                            )
                        }
                    }
                    items(filtered.size, key = { filtered[it].id }) { idx ->
                        val s = filtered[idx]
                        val selectable = isSelectable(s)
                        // A host picked earlier can always be unpicked, even once it cannot be picked.
                        val enabled = selectable || s.id in selectedIds
                        HostPickerRow(
                            name = s.name,
                            detail = HostDisplay.userAtHost(s) + if (selectable) "" else " · offline",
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
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled) { onClick() }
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
            androidx.compose.material3.RadioButton(selected = checked, onClick = null, enabled = enabled)
        } else {
            androidx.compose.material3.Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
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
) {
    var visible by remember { mutableStateOf(false) }
    OmniSecretField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = modifier,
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
