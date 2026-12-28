package com.jetsetslow.omniterm.ui

import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import com.jetsetslow.omniterm.ui.theme.OmniMotion
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import androidx.activity.compose.BackHandler
import androidx.compose.ui.graphics.toArgb
import com.jetsetslow.omniterm.ui.markdown.MarkdownPreview
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.data.*
import com.jetsetslow.omniterm.data.shares.MAX_ENTRY_NAME_BYTES
import com.jetsetslow.omniterm.data.shares.decodeWebDavPathForDisplay
import com.jetsetslow.omniterm.data.shares.ShareRoute
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.jetsetslow.omniterm.R

/** One action in a file's dialog: its icon and words, a whole row to tap. */
@Composable
private fun FileActionButton(
    @StringRes label: Int,
    icon: ImageVector,
    testTag: String,
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = OmniTheme.status.error) else ButtonDefaults.textButtonColors(),
        modifier = Modifier.testTag(testTag),
    ) {
        Icon(icon, null)
        Spacer(modifier = Modifier.width(8.dp))
        Text(stringResource(label))
    }
}

/** A listing's sort fields as one toolbar button's menu, the field in use marked with its arrow. */
@Composable
private fun sortMenuGroup(fields: SortFields<FileSortField>, testTag: String) = MenuGroup(
    R.string.sort,
    fields.fields.map { field ->
        val arrow = when (fields.arrowUp(field)) {
            true -> " \u2191"
            false -> " \u2193"
            null -> ""
        }
        MenuAction(fields.label(field) + arrow, fields.tagOf(field), selected = fields.arrowUp(field) != null) {
            fields.onChoose(fields.choice.pick(field))
        }
    },
    icon = Icons.AutoMirrored.Filled.Sort,
    testTag = testTag,
)


@Composable
fun SftpScreen(viewModel: AppViewModel) {
    // Online hosts only, as the SFTP host bar lists: opened with an offline host selected, it shows the first online one.
    val srv = screenHost(viewModel, onlineOnly = true) {
        if (it != null) viewModel.ensureSftpLoadedForSelectedServer()
        // Only the SFTP subtab needs an online SSH host; Bookmarks/Shares/Transfers work without.
        else if (viewModel.activeSftpTab == 1) viewModel.redirectSubtab(Screen.SFTP, 0)
    }

    val typing = typingInLandscape()
    val pages = rememberSubtabPages(viewModel.activeSftpTab, 4) { viewModel.activeSftpTab = it }
    Column(modifier = Modifier.fillMaxSize()) {
        // The host picker belongs to the SFTP subtab only — Transfers and Bookmarks span every
        // endpoint and Shares has its own list, so a host bar there is misleading clutter.
        // The reset itself is driven by SftpFilesTab's LaunchedEffect on the selected host. It opens
        // and closes rather than appearing, so the tabs and pages below don't jump as a swipe settles.
        AnimatedVisibility(
            visible = srv != null && viewModel.activeSftpTab == 1 && !typing,
            enter = expandVertically(tween(OmniMotion.EXPAND_MS, easing = OmniMotion.Standard)),
            exit = shrinkVertically(tween(OmniMotion.EXPAND_MS, easing = OmniMotion.Standard)),
        ) {
            ServerSelectorBar(viewModel, onlineOnly = true, alsoOffer = { it.id == srv?.id }, onServerChange = {
                viewModel.activeSftpTab = 1
            })
        }
        // Subtab order puts the Bookmarks jump list first, then the two browsing surfaces
        // (SFTP host, then network Shares), and the Transfers activity log last.
        if (!typing) SubtabRow(pages, scrollableWhenOverflow = true, edgePadding = 0.dp) {
            Tab(selected = viewModel.activeSftpTab == 0, onClick = { viewModel.activeSftpTab = 0 }) { SubtabLabel(stringResource(R.string.bookmarks)) }
            Tab(selected = viewModel.activeSftpTab == 1, enabled = srv != null, onClick = { viewModel.activeSftpTab = 1 }) { SubtabLabel(stringResource(R.string.sftp)) }
            Tab(selected = viewModel.activeSftpTab == 2, onClick = { viewModel.activeSftpTab = 2 }) { SubtabLabel(stringResource(R.string.shares)) }
            Tab(selected = viewModel.activeSftpTab == 3, onClick = { viewModel.activeSftpTab = 3 }) {
                Row(Modifier.padding(horizontal = LocalSubtabLabelInset.current), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.transfers), fontSize = OmniTextSize.Dense, maxLines = 1)
                    if (viewModel.sftpTransfers.isNotEmpty()) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Box(modifier = Modifier.defaultMinSize(minWidth = 16.dp, minHeight = 16.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.primary).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                            Text("${viewModel.sftpTransfers.size}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onPrimary, maxLines = 1)
                        }
                    }
                }
            }
        }

        // Shared files can only go to an SFTP folder; elsewhere the bar says where to go.
        if (viewModel.sharedUploads.isNotEmpty() && (srv == null || viewModel.activeSftpTab != 1)) {
            Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp)) { SharedFilesBar(viewModel, onUpload = null) }
        }
        SubtabPager(pages, Modifier.fillMaxWidth().weight(1f)) { page ->
            Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                when (page) {
                    0 -> SftpBookmarksTab(viewModel)
                    1 -> if (srv != null) SftpFilesTab(viewModel) else NoOnlineSshHostMessage()
                    2 -> NetworkSharesTab(viewModel)
                    3 -> SftpTransfersTab(viewModel)
                }
            }
        }
    }
}

@Composable
private fun NoOnlineSshHostMessage() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.no_online_ssh_hosts_available_offline), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun NetworkSharesTab(viewModel: AppViewModel) {
    val dismissKeyboard = rememberDismissKeyboard()
    // A share is open in the file browser — the browser owns the tab until Back closes it.
    viewModel.browsingShare?.let { share ->
        ShareBrowserView(viewModel, share)
        return
    }
    val shares by viewModel.networkShares.collectAsStateWithLifecycle()
    val scannedHostsByIp = viewModel.hostScanResults.associateBy { it.ip }
    val credentialProfiles by viewModel.profiles.collectAsStateWithLifecycle()
    val credentialProfilesById = credentialProfiles.associateBy { it.id }
    val savedHosts by viewModel.servers.collectAsStateWithLifecycle()
    var showScanDialog by remember { mutableStateOf(false) }
    // The share editor's visibility derives from the ViewModel draft (shareDialogDraft):
    // a rotation recomposes this tab around the same draft — password and save error
    // included — instead of stranding it invisibly behind a plain remember flag.
    val confirm = rememberConfirm()
    val deleteScope = rememberSafeCoroutineScope("ShareDelete")
    ConfirmHost(confirm)

    FilesPage(onHeight = {}) {
        viewModel.networkShareMessage?.let { message ->
            val isError = viewModel.networkShareMessageIsError
            OmniCard(
                modifier = Modifier.fillMaxWidth().testTag("shares.message"),

            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        message,
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                        color = if (isError) OmniTheme.status.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    IconButton(onClick = { viewModel.dismissNetworkShareMessage() }) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.dismiss), modifier = Modifier.size(16.dp))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(stringResource(R.string.network_shares), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(stringResource(R.string.saved_smb_ftp_sftp_nfs_webdav),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(onClick = {
                viewModel.beginShareDialog(null)
            }) {
                Icon(Icons.Filled.Add, null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.add))
            }
        }

        Spacer(Modifier.height(12.dp))

        OutlinedButton(
            onClick = {
                viewModel.prepareNetworkShareScan(shares)
                showScanDialog = true
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Filled.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.scan_lan_for_shares), fontSize = 12.sp)
        }

        Spacer(Modifier.height(12.dp))

        if (shares.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.no_network_shares_saved_yet), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            OverflowLazyColumn(
                // Keyed by share id: a device suite scrolls to one share's card by its id.
                modifier = Modifier.fillMaxWidth().weight(1f).testTag("shares.list"),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                uniqueItems(shares, key = { it.id }) { share ->
                    val authProfile = share.authProfileId?.let { credentialProfilesById[it] }
                    NetworkShareCard(
                        share = share,
                        scannedHost = scannedHostsByIp[share.address],
                        authLabel = shareLoginNote(share, savedHosts) ?: when {
                            share.anonymous -> "anonymous"
                            authProfile != null -> "profile: ${authProfile.profileName}"
                            else -> listOf(share.workgroup, share.username).filter { it.isNotBlank() }.joinToString("\\").ifBlank { "credentials" }
                        },
                        browsable = viewModel.isShareBrowsable(share),
                        tunnelDown = viewModel.shareTunnelDownReasons[share.id],
                        onOpenTunnels = { viewModel.tunnelsPopupOpen = true },
                        onBrowse = { viewModel.openShareBrowser(share) },
                        onTest = {
                            dismissKeyboard()
                            viewModel.testNetworkShare(share)
                        },
                        onEdit = {
                            viewModel.beginShareDialog(share)
                        },
                        onDelete = {
                            deleteScope.launch {
                                val bookmarks = viewModel.shareBookmarkCount(share.id)
                                confirm.ask(
                                    confirm.str(R.string.delete_3, share.name),
                                    buildString {
                                        append(confirm.str(R.string.removes_this_saved_share_profile_files))
                                        if (bookmarks > 0) append("\n").append(confirm.str(R.string.share_delete_bookmarks, bookmarks))
                                    },
                                    confirmLabel = confirm.str(R.string.delete),
                                ) { viewModel.deleteNetworkShare(share) }
                            }
                        },
                    )
                }
            }
        }
    }

    ShareEditorDialog(viewModel)

    if (showScanDialog) {
        NetworkShareScanDialog(
            viewModel = viewModel,
            scannedHostsByIp = scannedHostsByIp,
            onDismiss = {
                // Dismissing the dialog stops a running scan instead of leaving it probing.
                viewModel.cancelNetworkShareScan()
                showScanDialog = false
            },
            onConfigure = { hit ->
                viewModel.beginShareDialog(shareDraftFromScan(hit, anonymous = hit.protocol != "SFTP"))
                showScanDialog = false
            },
            onSave = { hit ->
                // Close only once the save actually landed; on failure the dialog stays open
                // with the reason in its status line (and on the tab's message card).
                viewModel.addNetworkShareFromScan(hit) { saved ->
                    if (saved) showScanDialog = false
                }
            },
        )
    }
}

@Composable
private fun NetworkShareScanDialog(
    viewModel: AppViewModel,
    scannedHostsByIp: Map<String, AppViewModel.ScannedHost>,
    onDismiss: () -> Unit,
    onConfigure: (NetworkShareScanHit) -> Unit,
    onSave: (NetworkShareScanHit) -> Unit,
) {
    val hits = viewModel.networkShareScanHits
    val scanning = viewModel.networkShareScanRunning

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lan_share_scan)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = viewModel.networkShareScanCidr,
                    onValueChange = { viewModel.networkShareScanCidr = it },
                    label = { Text(stringResource(R.string.subnet_or_host)) },
                    placeholder = { Text(stringResource(R.string.str_192_168_1_0_24_or)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    colors = omniTextFieldColors(),
                )
                Button(
                    onClick = { viewModel.scanNetworkShares() },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !scanning,
                ) {
                    if (scanning) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.scanning_shares))
                    } else {
                        Icon(Icons.Filled.Search, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (hits.isEmpty()) stringResource(R.string.scan_lan_shares) else stringResource(R.string.rescan_lan_shares), fontSize = 12.sp)
                    }
                }
                if (scanning) {
                    val progress = viewModel.networkShareScanProgress
                    val barModifier = Modifier.fillMaxWidth().height(2.dp)
                    if (progress == null) LinearProgressIndicator(modifier = barModifier)
                    else LinearProgressIndicator(progress = { progress }, modifier = barModifier)
                    TextButton(onClick = { viewModel.cancelNetworkShareScan() }) {
                        Text(stringResource(R.string.stop))
                    }
                }
                // Protocol noise filter: e.g. drop WebDAV on networks where every printer
                // answers on 80/443. Persisted; at least one stays enabled.
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("SMB", "FTP", "SFTP", "NFS", "WEBDAV").forEach { proto ->
                        FilterChip(
                            selected = proto in viewModel.networkShareScanProtocols,
                            onClick = { viewModel.toggleShareScanProtocol(proto) },
                            enabled = !scanning,
                            label = { Text(proto, fontSize = 10.sp) },
                        )
                    }
                }
                Text(stringResource(R.string.probes_smb_445_ftp_21_sftp),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                viewModel.networkShareScanStatus?.let {
                    Text(it, fontSize = 12.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!scanning && hits.isEmpty()) {
                    Text(stringResource(R.string.no_shares_yet_run_a_scan), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OverflowLazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(hits) { hit ->
                        NetworkShareScanHitRow(
                            hit = hit,
                            scannedHost = scannedHostsByIp[hit.address],
                            onClick = {
                                if (hit.protocol in setOf("SMB", "SFTP")) onConfigure(hit) else onSave(hit)
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        },
    )
}

@Composable
private fun NetworkShareScanHitRow(
    hit: NetworkShareScanHit,
    scannedHost: AppViewModel.ScannedHost?,
    onClick: () -> Unit,
) {
    val hostLabel = scannedHost?.hostname?.takeIf { it.isNotBlank() } ?: hit.address
    // Enumerated SMB shares produce one hit per share on the same host:port — without the share
    // name the rows would be indistinguishable.
    val title = if (hit.sharePath.isNotBlank()) "$hostLabel · ${hit.protocol} · ${hit.sharePath}" else "$hostLabel · ${hit.protocol}"
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Icon(Icons.Filled.Lan, null, tint = OmniTheme.status.ok)
            Spacer(Modifier.width(8.dp))
            Column {
                Text(title, fontFamily = OmniFonts.mono, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                // Deliberately NOT routed through HostDisplay: this is a live discovery hit from a
                // scan the user just ran, not a saved endpoint — the address IS the result.
                Text("${hit.address}:${hit.port}", fontFamily = OmniFonts.mono, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        TextButton(onClick = onClick) {
            Text(if (hit.protocol in setOf("SMB", "SFTP")) stringResource(R.string.configure) else stringResource(R.string.save))
        }
    }
}

private fun shareDraftFromScan(hit: NetworkShareScanHit, anonymous: Boolean): NetworkShareEntity =
    NetworkShareEntity(
        name = hit.label,
        protocol = hit.protocol,
        address = hit.address,
        port = hit.port,
        sharePath = hit.sharePath,
        anonymous = anonymous,
        useHttps = hit.protocol == "WEBDAV" && (hit.port == 443 || hit.port == 8443),
        // Scanned is not checked: this draft has had no availability check yet.
        lastChecked = 0L,
        lastStatus = "unknown",
    )

/** What a share row needs before its name (swatch, folder icon, gaps), per button, and for the name itself. */
private val SHARE_ROW_LEAD = 52.dp
private val SHARE_ROW_BUTTON = 48.dp
private val SHARE_NAME_MIN = 110.dp

/**
 * One saved share in the list. Its tunnel badge shows while its last check or its open browser went
 * through a tunnel; [tunnelDown] is why its tunnel carries nothing, shown as a host's is.
 */
@Composable
internal fun NetworkShareCard(
    share: NetworkShareEntity,
    scannedHost: AppViewModel.ScannedHost?,
    authLabel: String,
    browsable: Boolean,
    tunnelDown: String?,
    onOpenTunnels: () -> Unit,
    onBrowse: () -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val accent = shareProtocolColor(share.protocol)
    val hostLabel = if (HostDisplay.hideSensitiveInfo) HostDisplay.address(share)
        else scannedHost?.hostname?.takeIf { it.isNotBlank() } ?: share.address
    val shareName = share.sharePath.ifBlank { share.name }
    val availability = shareAvailabilityUi(share.lastStatus, tunnelDown != null)
    Column(modifier = Modifier.fillMaxWidth().testTag("share.card.${share.id}")) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val actions: @Composable () -> Unit = {
                Row {
                    if (browsable) {
                        IconButton(onClick = onBrowse) {
                            Icon(
                                Icons.Filled.FolderOpen,
                                contentDescription = stringResource(R.string.browse_files),
                                tint = accent,
                            )
                        }
                    }
                    IconButton(onClick = onTest, modifier = Modifier.testTag("share.test.${share.id}")) {
                        Icon(Icons.Filled.NetworkPing, stringResource(R.string.test_share), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onEdit, modifier = Modifier.testTag("share.edit.${share.id}")) {
                        Icon(Icons.Filled.Edit, stringResource(R.string.edit_share), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.testTag("share.delete.${share.id}")) {
                        Icon(Icons.Filled.Delete, stringResource(R.string.delete_share), tint = OmniTheme.status.error)
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Beside the buttons only while the name keeps a readable width; else they get their own line.
                val nameRoom = maxWidth - SHARE_ROW_LEAD - SHARE_ROW_BUTTON * (if (browsable) 4 else 3)
                val beside = nameRoom >= SHARE_NAME_MIN * LocalDensity.current.fontScale
                Column(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IdentitySwatch(accent)
                        Spacer(Modifier.width(8.dp))
                        Icon(Icons.Filled.FolderShared, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            // The name has its line to itself (and the tunnel badge): beside the action
                            // buttons, a status such as "Offline (tunnel down)" left it no room at all.
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    share.name,
                                    modifier = Modifier.weight(1f, fill = false).testTag("share.name.${share.id}"),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                ShareTunnelRouteBadge(share.id, modifier = Modifier.padding(start = 6.dp), compact = true)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(availability.color),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    availability.label,
                                    fontSize = 11.sp,
                                    color = availability.color,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("share.status.${share.id}"),
                                )
                            }
                            Text(hostLabel, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (beside) actions()
                    }
                    if (!beside) Box(Modifier.align(Alignment.End)) { actions() }
                }
            }
            Text(
                "$shareName · ${share.protocol} · $authLabel",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (share.protocol.uppercase(Locale.ROOT) in setOf("NFS", "CUSTOM")) {
                OmniBadge(
                    stringResource(R.string.share_save_only_chip),
                    modifier = Modifier.testTag("share.saveOnly.${share.id}"),
                    color = OmniTheme.status.warn,
                )
            }
            Text(
                shareUri(share),
                fontFamily = OmniFonts.mono,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (scannedHost != null) {
                val details = buildString {
                    append(scannedHost.mac.ifBlank { "MAC unavailable" })
                    if (scannedHost.vendor.isNotBlank()) append(" · ${scannedHost.vendor}")
                    if (scannedHost.openPorts.isNotEmpty()) append(" · ports ${scannedHost.openPorts.joinToString(", ")}")
                }
                Text(details, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (tunnelDown != null && availability.tunnelDown) {
                // The share was not tried: its tunnel carries nothing. Say why, and where to fix it.
                TunnelDownNotice(tunnelDown, "share.tunnelDown.${share.id}", onOpenTunnels)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private data class ShareAvailabilityUi(val label: String, val color: Color, val tunnelDown: Boolean = false)

@Composable
@ReadOnlyComposable
private fun shareAvailabilityUi(status: String, tunnelDown: Boolean): ShareAvailabilityUi =
    when (status.lowercase(Locale.ROOT)) {
        "online", "available", "ok" -> ShareAvailabilityUi("Available", OmniTheme.status.ok)
        "checking", "testing" -> ShareAvailabilityUi("Checking", OmniTheme.status.warn)
        // Not tried because its tunnel is down: the host list's words.
        "unreachable", "offline", "failed", "error" ->
            if (tunnelDown) ShareAvailabilityUi(stringResource(R.string.offline_tunnel_down), OmniTheme.status.error, tunnelDown = true)
            else ShareAvailabilityUi("Unavailable", OmniTheme.status.error)
        else -> ShareAvailabilityUi("Unknown", OmniTheme.status.muted)
    }

/**
 * Full file browser for one saved network share (SMB/FTP/SFTP/WebDAV): navigation, mkdir, rename,
 * delete, device download/upload, and the cross-endpoint copy/paste clipboard shared with the
 * SFTP Files tab. Every mutating action is gated while it runs and confirms before overwriting
 * or deleting; transfers report live progress both inline and on the Transfers tab.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ShareBrowserView(viewModel: AppViewModel, share: NetworkShareEntity) {
    val dismissKeyboard = rememberDismissKeyboard()
    val context = androidx.compose.ui.platform.LocalContext.current
    val resources = LocalResources.current
    val confirm = rememberConfirm()
    ConfirmHost(confirm)

    var pendingDownloadName by rememberSaveable { mutableStateOf<String?>(null) }
    val downloadLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val name = pendingDownloadName
        if (uri != null && name != null) viewModel.shareDownload(name, uri, context)
        pendingDownloadName = null
    }
    // Same large-batch thresholds as the SFTP Files tab (the "SFTP Transfer Warnings" setting),
    // so a big multi-file upload/download warns identically on both browsers.
    val largeBatchFileThreshold = viewModel.sftpLargeBatchFileThreshold
    val largeBatchBytesThreshold = viewModel.sftpLargeBatchBytesThreshold
    var pendingLargeUploadUris by rememberSaveable(saver = listSaver(save = { state -> state.value.map(android.net.Uri::toString) }, restore = { saved -> mutableStateOf(saved.map(android.net.Uri::parse)) })) { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    var pendingLargeDownloadConfirm by rememberSaveable { mutableStateOf(false) }

    val uploadLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        confirmUploadOverwrites(confirm, context, uris, viewModel.shareEntries.mapTo(mutableSetOf()) { it.name }) {
            if (uris.size >= largeBatchFileThreshold) pendingLargeUploadUris = uris
            else viewModel.shareUploadMany(uris, context)
        }
    }

    var showCreateFolderDialog by rememberSaveable { mutableStateOf(false) }
    // The rename target is saved by name and re-resolved from the VM's listing, so the
    // dialog and its draft survive rotation (the listing is VM-held across it).
    var renameTargetName by rememberSaveable { mutableStateOf<String?>(null) }
    val renameTarget = renameTargetName?.let { name -> viewModel.shareEntries.firstOrNull { it.name == name } }
    var renameInput by rememberSaveable { mutableStateOf("") }
    var menuForName by rememberSaveable { mutableStateOf<String?>(null) }
    val copyToClipboard = rememberClipboardCopy()
    val selectionMode = viewModel.shareSelectionMode
    val shareAllPickKeys = filePickKeys(viewModel.shareEntries, viewModel.sharePath)
    val selectedSharePairs = viewModel.shareEntries.mapIndexedNotNull { i, f ->
        if (shareAllPickKeys[i] in viewModel.shareSelected && !f.isDirectory) shareAllPickKeys[i] to f else null
    }
    val selectedShareFileKeys = selectedSharePairs.map { it.first }
    val selectedShareFiles = selectedSharePairs.map { it.second }
    val selectedShareBytes = selectedShareFiles.sumOf { it.size.coerceAtLeast(0L) }

    // Batch download of selected share files into a SAF-picked folder.
    val downloadFolderLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null && selectedShareFileKeys.isNotEmpty()) {
            viewModel.shareDownloadSelectedToFolder(selectedShareFileKeys, uri, context)
        }
    }

    if (pendingLargeDownloadConfirm) {
        AlertDialog(
            onDismissRequest = { pendingLargeDownloadConfirm = false },
            title = { Text(stringResource(R.string.large_download_selection)) },
            text = {
                Text(
                    pluralStringResource(R.plurals.you_selected_file_s_about_this, selectedShareFileKeys.size, selectedShareFileKeys.size, formatBytes(selectedShareBytes)),
                    fontSize = 14.sp,
                    modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                )
            },
            confirmButton = {
                Button(onClick = {
                    pendingLargeDownloadConfirm = false
                    downloadFolderLauncher.launchOrTell(null, context)
                }) { Text(stringResource(R.string.continue_label)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingLargeDownloadConfirm = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    if (pendingLargeUploadUris.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { pendingLargeUploadUris = emptyList() },
            title = { Text(stringResource(R.string.large_upload_batch)) },
            text = {
                Text(
                    pluralStringResource(R.plurals.you_selected_file_s_they_will, pendingLargeUploadUris.size, pendingLargeUploadUris.size),
                    fontSize = 14.sp,
                    modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                )
            },
            confirmButton = {
                Button(onClick = {
                    val uris = pendingLargeUploadUris
                    pendingLargeUploadUris = emptyList()
                    viewModel.shareUploadMany(uris, context)
                }) { Text(stringResource(R.string.continue_label)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingLargeUploadUris = emptyList() }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    // Auto-clear the transient success banner, mirroring the SFTP Files tab.
    viewModel.shareStatus?.let { msg ->
        SafeLaunchedEffect(msg) {
            delay(4000)
            if (viewModel.shareStatus == msg) viewModel.shareStatus = null
        }
    }

    val atRoot = viewModel.sharePath.trim('/').isEmpty()
    // Back peels off state one layer at a time: selection → search → up the folders gone down → close browser.
    BackHandler {
        when {
            selectionMode -> viewModel.shareClearSelection()
            viewModel.shareSearchActive -> viewModel.shareSearchClear()
            viewModel.shareBackGoesUp -> viewModel.shareNavigateUp()
            else -> viewModel.closeShareBrowser()
        }
    }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    ScrollToTopOnChange(listState, viewModel.sharePath)

    Column(modifier = Modifier.fillMaxSize()) {
        if (selectionMode) {
            // Selection toolbar: mirrors the SFTP Files tab (select-all, download, copy/cut, delete).
            SelectionBar(
                stringResource(R.string.selected, viewModel.shareSelected.size),
                onClear = { viewModel.shareClearSelection() },
                moreTag = "share.selection.more",
                groups = listOf(
                    MenuGroup(
                        R.string.action_group_selection,
                        listOf(
                            MenuAction(stringResource(R.string.select_all_2), "share.selection.selectAll", icon = Icons.Filled.SelectAll) {
                                viewModel.shareSelectAll()
                            },
                            MenuAction(
                                stringResource(R.string.download_selected_files),
                                "share.selection.download",
                                enabled = selectedShareFileKeys.isNotEmpty() && !viewModel.shareTransferRunning,
                                icon = Icons.Filled.Download,
                            ) {
                                if (selectedShareFileKeys.size >= largeBatchFileThreshold || selectedShareBytes >= largeBatchBytesThreshold) {
                                    pendingLargeDownloadConfirm = true
                                } else {
                                    downloadFolderLauncher.launchOrTell(null, context)
                                }
                            },
                            MenuAction(stringResource(R.string.copy), "share.selection.copy", icon = Icons.Filled.ContentCopy) {
                                viewModel.shareClipSelection(move = false)
                            },
                            MenuAction(stringResource(R.string.cut), "share.selection.cut", icon = Icons.Filled.ContentCut) {
                                viewModel.shareClipSelection(move = true)
                            },
                            MenuAction(
                                stringResource(R.string.delete),
                                "share.selection.delete",
                                enabled = !viewModel.shareOpRunning,
                                destructive = true,
                                icon = Icons.Filled.Delete,
                            ) {
                                val count = viewModel.shareSelected.size
                                confirm.ask(
                                    confirm.plural(R.plurals.delete_item_s, count, count),
                                    confirm.str(R.string.delete_the_selected_items_from_the),
                                    confirmLabel = confirm.str(R.string.delete),
                                ) { viewModel.shareDeleteSelected() }
                            },
                        ),
                    ),
                ),
            )
        } else {
        // Header: back to the share list, identity, view/create/upload actions.
        TitledShortcuts(
            titleWidth = 240.dp,
            moreTag = "share.header.more",
            groups = listOf(
                MenuGroup(
                    R.string.action_group_view,
                    listOf(
                        MenuAction(
                            stringResource(if (viewModel.shareSearchActive) R.string.close_search else R.string.search),
                            "share.header.search",
                            icon = Icons.Filled.Search,
                            active = viewModel.shareSearchActive,
                        ) {
                            if (viewModel.shareSearchActive) viewModel.shareSearchClear() else viewModel.shareSearchActive = true
                        },
                        MenuAction(
                            stringResource(R.string.refresh_2),
                            "share.header.refresh",
                            enabled = !viewModel.shareLoading,
                            icon = Icons.Filled.Refresh,
                        ) { viewModel.loadShareDir(viewModel.sharePath.ifBlank { null }) },
                        MenuAction(
                            stringResource(R.string.upload_files_from_device),
                            "share.header.upload",
                            enabled = !viewModel.shareTransferRunning,
                            icon = Icons.Filled.UploadFile,
                        ) { uploadLauncher.launchOrTell(arrayOf("*/*"), context) },
                    ),
                ),
                sortMenuGroup(
                    fileSortFields(viewModel.shareSortOption, "share.sort") { viewModel.chooseShareSortOption(it) },
                    "share.header.sort",
                ),
                MenuGroup(
                    R.string.create,
                    listOf(
                        MenuAction(
                            stringResource(R.string.new_folder),
                            "share.header.newFolder",
                            enabled = !viewModel.shareOpRunning && !viewModel.shareLoading,
                            icon = Icons.Filled.CreateNewFolder,
                        ) { showCreateFolderDialog = true },
                        MenuAction(
                            stringResource(R.string.select_all_2),
                            "share.header.selectAll",
                            enabled = viewModel.shareEntries.isNotEmpty(),
                            icon = Icons.Filled.SelectAll,
                        ) { viewModel.shareSelectAll() },
                    ),
                ),
            ),
        ) {
            IconButton(onClick = { viewModel.closeShareBrowser() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back_to_share_list))
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(share.name, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    // This browser's own connection went through a tunnel: its badge, as the host bar's.
                    ShareTunnelRouteBadge(share.id, modifier = Modifier.padding(start = 6.dp), use = LiveRoutes.BROWSER)
                }
                Text(
                    shareUri(share),
                    fontFamily = OmniFonts.mono,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Search bar — non-recursive filters the listing live; recursive walks the tree.
        if (viewModel.shareSearchActive) {
            val currentDir = viewModel.sharePath.ifBlank { "/" }
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Column {
                    OutlinedTextField(
                        value = viewModel.shareSearchQuery,
                        onValueChange = { viewModel.shareSearchQuery = it },
                        placeholder = {
                            Text(
                                when {
                                    viewModel.shareSearchWildcard -> "Glob pattern, e.g. *.conf"
                                    viewModel.shareSearchRecursive -> "Search under $currentDir"
                                    else -> "Filter this folder"
                                },
                                fontSize = 13.sp,
                            )
                        },
                        singleLine = true,
                        textStyle = TextStyle(fontFamily = OmniFonts.mono, fontSize = 14.sp),
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (viewModel.shareSearchQuery.isNotEmpty()) {
                                IconButton(onClick = { viewModel.shareSearchQuery = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.clear_query))
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            if (viewModel.shareSearchRecursive) {
                                dismissKeyboard()
                                viewModel.runShareSearch()
                            }
                        }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilterChip(
                            selected = viewModel.shareSearchRecursive,
                            onClick = { viewModel.shareSearchToggleRecursive() },
                            label = { Text(stringResource(R.string.recursive), fontSize = 12.sp) },
                        )
                        FilterChip(
                            selected = viewModel.shareSearchWildcard,
                            onClick = { viewModel.shareSearchWildcard = !viewModel.shareSearchWildcard },
                            label = { Text(stringResource(R.string.wildcards), fontSize = 12.sp) },
                        )
                        Spacer(Modifier.weight(1f))
                        if (viewModel.shareSearchRecursive) {
                            Button(
                                onClick = {
                                    dismissKeyboard()
                                    viewModel.runShareSearch()
                                },
                                enabled = viewModel.shareSearchQuery.isNotBlank() && !viewModel.shareSearchRunning,
                            ) { Text(stringResource(R.string.search)) }
                        }
                    }
                    if (viewModel.shareSearchTruncated) {
                        Text(
                            stringResource(R.string.showing_first_matches_narrow_the_pattern, viewModel.shareSearchResults?.size ?: 0),
                            fontSize = 11.sp, color = OmniTheme.status.warn,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // Path bar with Up navigation and the listing spinner.
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (!atRoot) {
                IconButton(onClick = { viewModel.shareNavigateUp() }, enabled = !viewModel.shareLoading) {
                    Icon(Icons.Filled.ArrowUpward, contentDescription = stringResource(R.string.up_one_folder))
                }
            }
            Text(
                viewModel.sharePath.ifBlank { "/" },
                fontFamily = OmniFonts.mono,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // Star the current folder — mirrors the SFTP Files tab; lands in the Bookmarks tab.
            val currentDir = viewModel.sharePath.ifBlank { "/" }
            val bookmarked = currentDir in viewModel.shareBookmarks
            IconButton(onClick = {
                if (bookmarked) {
                    confirm.ask(
                        confirm.str(R.string.remove_bookmark),
                        confirm.str(R.string.remove_the_bookmark_for, currentDir),
                        confirmLabel = confirm.str(R.string.remove),
                    ) {
                        viewModel.removeShareBookmark(currentDir)
                    }
                } else {
                    viewModel.addShareBookmark(currentDir)
                }
            }) {
                Icon(
                    if (bookmarked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                    contentDescription = if (bookmarked) stringResource(R.string.remove_bookmark_2) else stringResource(R.string.bookmark_this_folder),
                    tint = if (bookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (viewModel.shareLoading || viewModel.shareOpRunning) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
        }
        } // end non-selection header block

        // Error banner with retry — connection/auth problems must be visible and recoverable.
        viewModel.shareError?.let { err ->
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.ErrorOutline, null, tint = OmniTheme.status.error)
                    Spacer(Modifier.width(8.dp))
                    Text(err, fontSize = 12.sp, fontFamily = OmniFonts.mono, modifier = Modifier.weight(1f))
                    TextButton(onClick = { viewModel.loadShareDir(viewModel.sharePath.ifBlank { null }) }) { Text(stringResource(R.string.retry)) }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // Transient success banner.
        viewModel.shareStatus?.let {
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null, tint = OmniTheme.status.ok)
                    Spacer(Modifier.width(8.dp))
                    Text(it, fontSize = 12.sp, fontFamily = OmniFonts.mono)
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // Cross-endpoint clipboard bar — paste files copied here, in another share, or in SFTP.
        if (viewModel.crossClipboard.isNotEmpty()) {
            CrossClipboardBar(
                viewModel = viewModel,
                existingNames = viewModel.shareEntries.map { it.name },
                confirm = confirm,
                onPaste = { viewModel.pasteIntoShare() },
                destShareId = share.id,
                destDir = viewModel.sharePath,
            )
            Spacer(Modifier.height(8.dp))
        }

        // Live aggregate progress for this share's in-flight transfers (files + total size,
        // Windows-style). A recursive folder paste also shows the file currently being copied.
        val hasActive = viewModel.sftpTransfers.any {
            it.serverId == -share.id && it.status == SftpTransferStatus.InProgress
        }
        // Cross-endpoint pastes into this share are logged under endpointId 0 (mixed source),
        // so surface those too whenever a cross paste is running while this browser is open.
        if (hasActive || viewModel.crossPasteRunning) {
            TransferAggregateBar(viewModel, endpointId = if (viewModel.crossPasteRunning) null else -share.id)
            viewModel.crossPasteProgress?.let { current ->
                Text(
                    stringResource(R.string.copying, current),
                    fontSize = 10.sp,
                    fontFamily = OmniFonts.mono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        // Live folder filter (non-recursive search) applied to the current listing.
        val searchQuery = viewModel.shareSearchQuery.trim()
        val filterActive = viewModel.shareSearchActive && !viewModel.shareSearchRecursive &&
            !selectionMode && searchQuery.isNotEmpty()
        // Remembered on the query: recompiling the glob on every recomposition otherwise.
        val wildcardRegex = remember(searchQuery) { globToRegex(searchQuery) }
        val displayedFiles = when {
            !filterActive -> viewModel.shareEntries
            viewModel.shareSearchWildcard -> viewModel.shareEntries.filter { wildcardRegex.matches(it.name) }
            else -> viewModel.shareEntries.filter { it.name.contains(searchQuery, ignoreCase = true) }
        }
        val showRecursiveResults = viewModel.shareSearchActive && viewModel.shareSearchRecursive && !selectionMode
        val recursiveResults = viewModel.shareSearchResults
        val currentDir = viewModel.sharePath.ifBlank { "/" }

        // The listing itself.
        when {
            showRecursiveResults && viewModel.shareSearchRunning -> {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.searching, currentDir), fontSize = 12.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            showRecursiveResults && recursiveResults != null -> {
                if (recursiveResults.isEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.no_matches_under, currentDir), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    OverflowLazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        uniqueItems(recursiveResults, key = { it.path }) { hit ->
                            OmniCard(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    val target = if (hit.isDirectory) hit.path else hit.path.substringBeforeLast('/').ifEmpty { "/" }
                                    viewModel.loadShareDir(target)
                                }
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        if (hit.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                                        null,
                                        tint = if (hit.isDirectory) shareProtocolColor(share.protocol) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            // Hits carry operation (encoded-segment) paths for
                                            // navigation; a WebDAV label shows the decoded names
                                            // (other protocols' names are used as-is).
                                            if (share.protocol.equals("WEBDAV", ignoreCase = true)) {
                                                decodeWebDavPathForDisplay(
                                                    hit.path.removePrefix(if (currentDir == "/") "/" else "$currentDir/"),
                                                )
                                            } else {
                                                hit.path.removePrefix(if (currentDir == "/") "/" else "$currentDir/")
                                            },
                                            fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono, fontSize = 13.sp,
                                        )
                                        Text(
                                            if (hit.isDirectory) stringResource(R.string.folder_tap_to_open) else stringResource(R.string.file_tap_to_open_its_folder),
                                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            showRecursiveResults -> {
                val searchError = viewModel.shareSearchError
                if (searchError != null) {
                    Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(searchError, color = OmniTheme.status.error, fontSize = 13.sp)
                            TextButton(onClick = { viewModel.runShareSearch() }) { Text(stringResource(R.string.retry)) }
                        }
                    }
                } else {
                    Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.type_a_and_hit_search_to, if (viewModel.shareSearchWildcard) "pattern" else "name", currentDir),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp,
                        )
                    }
                }
            }
            viewModel.shareLoading && viewModel.shareEntries.isEmpty() -> {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            viewModel.shareEntries.isEmpty() -> {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(
                        if (viewModel.shareListingFailed) stringResource(R.string.could_not_open_this_folder) else stringResource(R.string.empty_folder),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            displayedFiles.isEmpty() -> {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.no_matches_in_this_folder), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            else -> {
                val sharePickKeys = remember(displayedFiles, viewModel.sharePath) { filePickKeys(displayedFiles, viewModel.sharePath) }
                OverflowLazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), state = listState) {
                    uniqueItemsIndexed(displayedFiles, key = { i, _ -> sharePickKeys[i] }) { i, file ->
                        val isSelected = sharePickKeys[i] in viewModel.shareSelected
                        val selectLabel = stringResource(R.string.select_file)
                        val multiSelectLabel = stringResource(R.string.multi_select)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .combinedClickable(
                                    onClick = {
                                        when {
                                            selectionMode -> viewModel.shareToggleSelect(sharePickKeys[i])
                                            file.isDirectory && !viewModel.shareLoading -> viewModel.shareNavigateInto(file.name)
                                            !file.isDirectory -> menuForName = file.name
                                        }
                                    },
                                    onLongClick = { viewModel.shareToggleSelect(sharePickKeys[i]) },
                                    onLongClickLabel = multiSelectLabel,
                                )
                                // Inside the combinedClickable so the action merges into its node:
                                // a parent semantics node cannot merge a merging clickable child.
                                // Outside selection mode this mirrors the long-press; inside it a
                                // plain tap already toggles, so no custom action is offered.
                                .semantics {
                                    if (!selectionMode) {
                                        customActions = listOf(
                                            CustomAccessibilityAction(selectLabel) {
                                                viewModel.shareToggleSelect(sharePickKeys[i])
                                                true
                                            },
                                        )
                                    }
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (selectionMode) {
                                Icon(
                                    if (isSelected) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                                    null,
                                    tint = if (isSelected) OmniTheme.status.info else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Icon(
                                if (file.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                                null,
                                tint = if (file.isDirectory) shareProtocolColor(share.protocol) else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(file.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    listOfNotNull(
                                        if (file.isDirectory) null else formatBytes(file.size),
                                        file.modDate.takeIf { it.isNotBlank() },
                                    ).joinToString(" · ").ifBlank { "folder" },
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!selectionMode) Box {
                                IconButton(onClick = { menuForName = file.name }) {
                                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.actions_for, file.name))
                                }
                                ActionMenu(
                                    expanded = menuForName == file.name,
                                    groups = listOf(
                                        MenuGroup(
                                            null,
                                            buildList {
                                                if (!file.isDirectory) {
                                                    if (viewModel.isImageFile(file.name)) {
                                                        add(MenuAction(stringResource(R.string.view_image), "share.row.viewImage") {
                                                            viewModel.openShareImagePreview(file)
                                                        })
                                                    }
                                                    add(
                                                        MenuAction(
                                                            stringResource(R.string.open_with_device_app),
                                                            "share.row.openWith",
                                                            enabled = !viewModel.openWithBusy,
                                                        ) { viewModel.openShareFileWithDevice(file, context) },
                                                    )
                                                    add(MenuAction(stringResource(R.string.edit_text_file), "share.row.edit") {
                                                        viewModel.openShareFileForEdit(file)
                                                    })
                                                }
                                                add(MenuAction(stringResource(R.string.copy), "share.row.copy") {
                                                    viewModel.shareClipFile(file, move = false)
                                                })
                                                add(MenuAction(stringResource(R.string.cut), "share.row.cut") {
                                                    viewModel.shareClipFile(file, move = true)
                                                })
                                                add(MenuAction(stringResource(R.string.copy_path), "share.row.copyPath") {
                                                    val full = (viewModel.sharePath.ifBlank { "" } + "/" + file.name).replace("//", "/")
                                                    copyToClipboard(full)
                                                    viewModel.shareStatus = resources.getString(R.string.path_copied, full)
                                                })
                                                if (!file.isDirectory) {
                                                    add(
                                                        MenuAction(
                                                            stringResource(R.string.download_to_device),
                                                            "share.row.download",
                                                            enabled = !viewModel.shareTransferRunning,
                                                        ) {
                                                            pendingDownloadName = file.name
                                                            downloadLauncher.launchOrTell(file.name, context, R.string.no_app_saves_files)
                                                        },
                                                    )
                                                }
                                                add(
                                                    MenuAction(
                                                        stringResource(R.string.rename),
                                                        "share.row.rename",
                                                        enabled = !viewModel.shareOpRunning,
                                                    ) {
                                                        renameInput = file.name
                                                        renameTargetName = file.name
                                                    },
                                                )
                                            },
                                        ),
                                        MenuGroup(
                                            R.string.action_group_remove,
                                            listOf(
                                                MenuAction(
                                                    stringResource(R.string.delete),
                                                    "share.row.delete",
                                                    enabled = !viewModel.shareOpRunning,
                                                    destructive = true,
                                                ) {
                                                    confirm.ask(
                                                        confirm.str(R.string.delete_4, file.name),
                                                        when {
                                                            file.isSymbolicLink -> confirm.str(R.string.deletes_this_link_on_the_share)
                                                            file.isDirectory -> confirm.str(R.string.deletes_this_folder_on_the_share)
                                                            else -> confirm.str(R.string.deletes_this_file_on_the_share)
                                                        },
                                                        confirmLabel = confirm.str(R.string.delete),
                                                    ) { viewModel.shareDelete(file) }
                                                },
                                            ),
                                        ),
                                    ),
                                ) { menuForName = null }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateFolderDialog) {
        NewNameDialog(R.string.new_folder, R.string.folder_name, onDismiss = { showCreateFolderDialog = false }) {
            viewModel.shareMkdir(it)
            showCreateFolderDialog = false
        }
    }

    renameTarget?.let { target ->
        val newName = renameInput.trim()
        val nameError = entryNameError(renameInput)
        AlertDialog(
            onDismissRequest = { renameTargetName = null },
            title = { Text(stringResource(R.string.rename_2, target.name)) },
            text = {
                OverflowDialogBody {
                    OutlinedTextField(
                        value = renameInput,
                        onValueChange = { renameInput = it },
                        label = { Text(stringResource(R.string.new_name)) },
                        singleLine = true,
                        colors = omniTextFieldColors(),
                        isError = nameError != null,
                        supportingText = nameError?.let { message -> { Text(message) } },
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = isValidEntryName(renameInput) && newName != target.name,
                    onClick = {
                        renameTargetName = null
                        // Renaming onto an existing name replaces that entry on every protocol
                        // here (WebDAV MOVE sends Overwrite: T, SFTP/SMB/FTP rename over) — warn
                        // before clobbering, exactly as the SFTP pane does. The check is against
                        // the open folder's listing; when that listing is unavailable or stale
                        // the rename proceeds as it always has.
                        val clobbers = newName != target.name && viewModel.shareEntries.any { it.name == newName }
                        if (!clobbers) viewModel.shareRename(target, newName)
                        else confirm.ask(
                            confirm.str(R.string.overwrite_2, newName),
                            confirm.str(R.string.already_exists_in_this_folder_and, newName),
                            confirmLabel = confirm.str(R.string.overwrite),
                        ) { viewModel.shareRename(target, newName) }
                    },
                ) { Text(stringResource(R.string.rename)) }
            },
            dismissButton = { TextButton(onClick = { renameTargetName = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * The shared paste bar for the cross-endpoint clipboard. Shows what's staged and from where,
 * warns about same-named entries at the destination, and gates itself while a paste runs.
 */
@Composable
private fun CrossClipboardBar(
    viewModel: AppViewModel,
    existingNames: List<String>,
    confirm: ConfirmController,
    onPaste: () -> Unit,
    modifier: Modifier = Modifier,
    destServerId: Int? = null,
    destShareId: Int? = null,
    destDir: String = "",
) {
    val hasFolders = viewModel.crossClipboard.any { it.isDirectory }
    // Nested overwrites inside staged folders are invisible to the top-level name check, so
    // count them (bounded) for this destination and warn below before the paste runs.
    val warningKey = "$destServerId|$destShareId|$destDir|${viewModel.crossPasteRecurseFolders}|" +
        viewModel.crossClipboard.joinToString(";") { "${it.serverId}|${it.shareId}|${it.dir}|${it.name}" }
    SafeLaunchedEffect(warningKey) {
        viewModel.refreshCrossPasteNestedOverwriteWarning(destServerId, destShareId, destDir.ifBlank { "/" })
    }
    OmniCard(modifier = modifier.fillMaxWidth(), ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        if (viewModel.crossClipboardIsMove) Icons.Filled.ContentCut else Icons.Filled.ContentCopy,
                        contentDescription = null,
                        tint = OmniTheme.status.ok,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            pluralStringResource(R.plurals.item_s_ready_to, viewModel.crossClipboard.size, viewModel.crossClipboard.size, if (viewModel.crossClipboardIsMove) "move" else "copy"),
                            fontSize = 12.sp,
                            fontFamily = OmniFonts.mono,
                        )
                        Text(
                            stringResource(R.string.from, viewModel.crossClipboard.map { it.sourceLabel }.distinct().joinToString(", ")),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (viewModel.crossPasteRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Row {
                        TextButton(onClick = { viewModel.sftpClearClipboard() }) { Text(stringResource(R.string.clear)) }
                        Button(onClick = {
                            // Same large-transfer thresholds as uploads/downloads: a cross-endpoint
                            // paste streams every byte through this device, so it deserves the same
                            // heads-up. Runs after the (destructive) overwrite confirm when both apply.
                            val totalBytes = viewModel.crossClipboard.sumOf { if (it.isDirectory) 0L else it.size.coerceAtLeast(0L) }
                            fun pasteWithSizeGate() {
                                val large = viewModel.crossClipboard.size >= viewModel.sftpLargeBatchFileThreshold ||
                                    totalBytes >= viewModel.sftpLargeBatchBytesThreshold
                                if (!large) { onPaste(); return }
                                confirm.ask(
                                    confirm.str(R.string.large_paste),
                                    confirm.plural(R.plurals.you_are_pasting_items, viewModel.crossClipboard.size, viewModel.crossClipboard.size, formatBytes(totalBytes)) +
                                        (if (hasFolders && viewModel.crossPasteRecurseFolders) " plus folder contents" else "") +
                                        ". This meets your configured large-transfer warning threshold; files stream one at a time through this device.",
                                    confirmLabel = confirm.str(R.string.paste),
                                    destructive = false,
                                ) { onPaste() }
                            }
                            val conflicts = viewModel.crossClipboard
                                .map { it.name }
                                .filter { it in existingNames }
                                .distinct()
                            if (conflicts.isEmpty()) pasteWithSizeGate()
                            else confirm.ask(
                                confirm.plural(R.plurals.overwrite_existing_item_s, conflicts.size),
                                "Already in this folder and will be replaced: " +
                                    conflicts.take(5).joinToString(", ") +
                                    (if (conflicts.size > 5) " and ${conflicts.size - 5} more" else "") +
                                    ". This cannot be undone.",
                                confirmLabel = confirm.str(R.string.overwrite),
                            ) { pasteWithSizeGate() }
                        }) {
                            Icon(Icons.Filled.ContentPaste, null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.paste_here))
                        }
                    }
                }
            }
            // Folders in a cross-endpoint paste are copied file-by-file, which is slower and moves
            // more data — off by default, opt in here. Only shown when the clipboard has folders.
            if (hasFolders && !viewModel.crossPasteRunning) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Checkbox(
                        checked = viewModel.crossPasteRecurseFolders,
                        onCheckedChange = { viewModel.toggleCrossPasteRecurseFolders(it) },
                    )
                    Text(stringResource(R.string.include_folders_copy_their_contents_recursively),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // Files inside a staged folder that already exist at the destination are replaced
            // by the merge even when no top-level name clashes — warn with the count here.
            viewModel.crossPasteNestedOverwriteCount?.takeIf { it > 0 }?.let { count ->
                Text(
                    if (viewModel.crossPasteNestedOverwriteTruncated) {
                        pluralStringResource(R.plurals.nested_overwrite_at_least, count, count)
                    } else {
                        pluralStringResource(R.plurals.nested_overwrite_files_inside, count, count)
                    },
                    fontSize = 11.sp,
                    color = OmniTheme.status.warn,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/** The share kinds the share editor offers. */
internal val SHARE_PROTOCOLS = listOf("SMB", "FTP", "SFTP", "NFS", "WEBDAV", "CUSTOM")

/**
 * The share editor for the ViewModel's share draft ([AppViewModel.beginShareDialog]), wherever it
 * was opened from: the Shares tab, or a "Used by" list naming the share.
 */
@Composable
internal fun ShareEditorDialog(viewModel: AppViewModel) {
    val credentialProfiles by viewModel.profiles.collectAsStateWithLifecycle()
    val savedTunnels by viewModel.tunnels.collectAsStateWithLifecycle()
    val homeWifi by viewModel.homeWifi.collectAsStateWithLifecycle()
    val accessHostnames by viewModel.accessHostnames.collectAsStateWithLifecycle()
    val savedHosts by viewModel.servers.collectAsStateWithLifecycle()
    // Open exactly while a draft exists: a rotation (or a save finishing mid-rotation)
    // recomposes around the same draft and its error instead of losing the dialog.
    viewModel.shareDialogDraft?.let { shareDraft ->
        NetworkShareDialog(
            initial = shareDraft.takeIf { it.editingId > 0 }?.toEntity(viewModel::defaultNetworkSharePort),
            protocols = SHARE_PROTOCOLS,
            credentialProfiles = credentialProfiles,
            tunnels = savedTunnels,
            servers = savedHosts,
            homeWifi = homeWifi,
            accessHostnames = accessHostnames,
            defaultPort = { viewModel.defaultNetworkSharePort(it) },
            onDismiss = {
                // Dismissing forgets the ViewModel draft (password included); a rotation is
                // not a dismiss and keeps it.
                viewModel.dismissShareDialogDraft()
            },
            onSave = {
                viewModel.saveNetworkShare(it)
            },
            draft = shareDraft,
            onDraftChange = viewModel::updateShareDialogDraft,
            saving = viewModel.shareDialogSaving,
            saveError = viewModel.shareDialogSaveError,
            onSaveRequest = {
                // The dialog stays open until the persist answers: success clears the draft
                // (and with it this dialog); failure leaves both in place.
                viewModel.saveShareDialogDraft { }
            },
            onManageTunnels = { viewModel.tunnelsPopupOpen = true },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NetworkShareDialog(
    initial: NetworkShareEntity?,
    protocols: List<String>,
    credentialProfiles: List<CredentialProfileEntity>,
    tunnels: List<TunnelEntity>,
    defaultPort: (String) -> Int,
    onDismiss: () -> Unit,
    onSave: (NetworkShareEntity) -> Unit,
    // Production wiring: the ViewModel-held draft (survives rotation; see
    // AppViewModel.ShareDialogDraft). When [draft] is given the fields seed from it and every
    // edit is pushed back through [onDraftChange]; [onSaveRequest] then persists the draft in
    // the ViewModel and the dialog stays open until that answers ([saving]/[saveError] report
    // its state). Null draft keeps the standalone behaviour the dialog tests exercise.
    draft: AppViewModel.ShareDialogDraft? = null,
    onDraftChange: (AppViewModel.ShareDialogDraft) -> Unit = {},
    saving: Boolean = false,
    saveError: String? = null,
    onSaveRequest: (() -> Unit)? = null,
    // Each Cloudflare Access tunnel's hostnames, null until read (AppViewModel.accessHostnames).
    accessHostnames: Map<Int, List<String>>? = null,
    servers: List<ServerEntity> = emptyList(),
    homeWifi: List<String> = emptyList(),
    onManageTunnels: (() -> Unit)? = null,
) {
    val seedProtocol = draft?.protocol ?: initial?.protocol ?: "SMB"
    var name by remember { mutableStateOf(draft?.name ?: initial?.name.orEmpty()) }
    var protocol by remember { mutableStateOf(seedProtocol) }
    var address by remember { mutableStateOf(draft?.address ?: initial?.address.orEmpty()) }
    var portText by remember { mutableStateOf(draft?.portText ?: (initial?.port ?: defaultPort(seedProtocol)).toString()) }
    var sharePath by remember { mutableStateOf(draft?.sharePath ?: initial?.sharePath.orEmpty()) }
    var workgroup by remember { mutableStateOf(draft?.workgroup ?: initial?.workgroup.orEmpty()) }
    var username by remember { mutableStateOf(draft?.username ?: initial?.username.orEmpty()) }
    var password by remember { mutableStateOf(draft?.password ?: initial?.password.orEmpty()) }
    var authProfileId by remember { mutableStateOf(draft?.authProfileId ?: initial?.authProfileId) }
    var anonymous by remember { mutableStateOf(draft?.anonymous ?: initial?.anonymous ?: true) }
    var useHttps by remember { mutableStateOf(draft?.useHttps ?: initial?.useHttps ?: (seedProtocol == "WEBDAV")) }
    var notes by remember { mutableStateOf(draft?.notes ?: initial?.notes.orEmpty()) }
    var tunnelId by remember { mutableStateOf(draft?.tunnelId ?: initial?.tunnelId) }
    var tunnelHost by remember { mutableStateOf(draft?.tunnelHost ?: initial?.tunnelHost.orEmpty()) }
    var hostId by remember { mutableStateOf(if (draft != null) draft.hostId else initial?.hostId) }
    val linkedHost = servers.firstOrNull { it.id == hostId }
    fun unlinkHost() {
        // The host's address, port, user, tunnel and profile stay as the share's own; never its password or key.
        linkedHost?.let { host ->
            address = host.host
            portText = host.port.toString()
            username = jumpHostFields(host, credentialProfiles).username
            authProfileId = host.authProfileId.takeIf { id -> host.authType == "profile" && credentialProfiles.any { it.id == id } }
            tunnelId = host.tunnelId
            tunnelHost = if (host.tunnelId != null) host.tunnelHost else ""
        }
        password = ""
        hostId = null
    }
    var menuExpanded by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    // Mirror every edit into the ViewModel draft as it happens, so a rotation (which kills the
    // remembers above) re-seeds from the draft instead of losing the half-typed share. The
    // effect itself is unconditional (its keys are the fields); the draft seed it writes from
    // is read through rememberUpdatedState, and with no draft (standalone use) it is a no-op.
    val currentDraft by rememberUpdatedState(draft)
    SafeLaunchedEffect(name, protocol, address, portText, sharePath, workgroup, username, password, authProfileId, anonymous, useHttps, notes, tunnelId, tunnelHost, hostId) {
        val seed = currentDraft ?: return@SafeLaunchedEffect
        onDraftChange(
            AppViewModel.ShareDialogDraft(
                editingId = seed.editingId,
                name = name,
                protocol = protocol,
                address = address,
                portText = portText,
                sharePath = sharePath,
                workgroup = workgroup,
                username = username,
                password = password,
                authProfileId = authProfileId,
                anonymous = anonymous,
                useHttps = useHttps,
                notes = notes,
                tunnelId = tunnelId,
                tunnelHost = tunnelHost,
                lastChecked = seed.lastChecked,
                lastStatus = seed.lastStatus,
                hostId = hostId,
                draftKey = seed.draftKey,
            ),
        )
    }
    // Why the tunnel picked cannot carry this protocol (a Cloudflare Access tunnel and an SMB share).
    val tunnelProblem = tunnelId?.let { id -> tunnels.firstOrNull { it.id == id } }
        ?.let { ShareRoute.cannotCarry(protocol, it.kind, it.name) }
    // The share must name one of an Access tunnel's hostnames; the tunnel picker shows them.
    val accessUnchosen = accessProblem(accessHostnames?.get(tunnelId), address, tunnelHost, TunnelPickerText.SHARE)?.resolve()

    val hostMissing = stringResource(R.string.share_host_missing)
    @Composable
    fun validateDraft(): String? {
        val normalizedProtocol = protocol.uppercase(Locale.ROOT)
        val port = portText.toIntOrNull()
        return when {
            hostId != null -> if (linkedHost == null) hostMissing else null
            address.isBlank() -> "Address is required."
            normalizedProtocol != "CUSTOM" && (port == null || port !in 1..65535) -> "Port must be between 1 and 65535."
            normalizedProtocol == "SMB" && sharePath.trim().trim('/').isBlank() ->
                "SMB needs a Share/path value such as Public or Media."
            normalizedProtocol == "SFTP" && anonymous ->
                "SFTP needs a username or credential profile."
            credentialProfiles.firstOrNull { it.id == authProfileId }
                ?.let { !shareProfileOffered(it.authType, normalizedProtocol) } == true ->
                stringResource(R.string.ssh_key_profiles_sftp_shares_only)
            !anonymous && authProfileId == null && username.isBlank() ->
                if (normalizedProtocol == "SFTP") stringResource(R.string.share_username_required)
                else "Username is required when anonymous login is off and no profile is selected."
            tunnelProblem != null -> tunnelProblem
            accessUnchosen != null -> accessUnchosen
            else -> null
        }
    }

    // Computed once per recomposition, so Save's gate and the messages shown on the fields agree.
    // validateDraft() returns its first failing reason, in the order address, port, SMB share,
    // SFTP/username, tunnel; each field below shows that reason only when it is the first failure,
    // and any reason no field owns (SFTP anonymous, the tunnel) is shown under the fields instead.
    // Before this, the reason was only written to errorText by Save's click — unreachable while
    // Save stayed disabled — so an invalid draft just looked like a mysteriously dead button.
    val shareProtocol = protocol.uppercase(Locale.ROOT)
    val addressMissing = address.isBlank()
    val portInvalid = shareProtocol != "CUSTOM" && portError(portText) != null
    val smbShareMissing = shareProtocol == "SMB" && sharePath.trim().trim('/').isBlank()
    val usernameMissing = !anonymous && authProfileId == null && username.isBlank()
    val draftError = validateDraft()
    // A linked share shows none of those fields; its missing host is said where the host is picked.
    val fieldErrorShown = hostId != null || addressMissing || portInvalid || smbShareMissing || usernameMissing

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (initial == null) stringResource(R.string.add_network_share) else stringResource(R.string.edit_network_share)) },
        text = {
            Column(
                modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.custom_name)) }, modifier = Modifier.fillMaxWidth(), singleLine = true, colors = omniTextFieldColors())
                ExposedDropdownMenuBox(
                    expanded = menuExpanded,
                    onExpandedChange = { menuExpanded = !menuExpanded },
                ) {
                    OutlinedTextField(
                        value = protocol,
                        onValueChange = {},
                        label = { Text(stringResource(R.string.protocol)) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                        readOnly = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = menuExpanded) },
                        colors = omniTextFieldColors(),
                    )
                    val menuScroll = rememberScrollState()
                    ExposedDropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        scrollState = menuScroll,
                        modifier = Modifier.scrollOverflowIndicators(menuScroll),
                    ) {
                        protocols.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option) },
                                onClick = {
                                    if (option != "SFTP" && hostId != null) unlinkHost()
                                    portText = portAfterProtocolSwitch(portText, defaultPort(protocol), defaultPort(option))
                                    protocol = option
                                    // A key profile selected for SFTP is not offered (and cannot
                                    // sign in) on any other protocol: drop back to inline login
                                    // rather than saving a share that can only fail.
                                    if (credentialProfiles.firstOrNull { it.id == authProfileId }
                                        ?.let { !shareProfileOffered(it.authType, option) } == true) {
                                        authProfileId = null
                                    }
                                    if (option == "SFTP") anonymous = false
                                    // Sensible TLS default when switching to WebDAV; still user-editable.
                                    if (option == "WEBDAV") useHttps = true
                                    menuExpanded = false
                                    errorText = null
                                },
                            )
                        }
                    }
                }
                if (protocol.uppercase(Locale.ROOT) in setOf("NFS", "CUSTOM")) {
                    Text(
                        stringResource(R.string.share_save_only_note),
                        fontSize = 12.sp,
                        color = OmniTheme.status.warn,
                        modifier = Modifier.fillMaxWidth().testTag("share.saveOnlyNote"),
                    )
                }
                if (protocol == "SFTP") {
                    ShareHostLinkFields(
                        servers = servers,
                        profiles = credentialProfiles,
                        linkedId = hostId,
                        onPick = { id ->
                            // From here the host's login is used: nothing typed or picked before stays on the share.
                            hostId = id
                            username = ""
                            password = ""
                            authProfileId = null
                            anonymous = false
                            errorText = null
                        },
                        onUnlink = ::unlinkHost,
                    )
                }
                if (hostId == null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = address, onValueChange = { address = it }, label = { Text(stringResource(R.string.address)) }, modifier = Modifier.weight(1f), singleLine = true, colors = omniTextFieldColors(), isError = addressMissing, supportingText = if (addressMissing) draftError?.let { message -> { Text(message) } } else null)
                        OutlinedTextField(
                            value = portText,
                            onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                            isError = protocol.uppercase(Locale.ROOT) != "CUSTOM" && portError(portText) != null,
                            supportingText = if (!addressMissing && portInvalid) draftError?.let { message -> { Text(message) } } else null,
                            label = { Text(stringResource(R.string.port)) },
                            modifier = Modifier.width(96.dp),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = omniTextFieldColors(),
                        )
                    }
                }
                PathTextField(value = sharePath, onValueChange = { sharePath = it }, label = { Text(stringResource(R.string.share_path)) }, placeholder = { Text(stringResource(R.string.sharedfolder_or_exports_media)) }, modifier = Modifier.fillMaxWidth(), colors = omniTextFieldColors(), isError = smbShareMissing, supportingText = if (!addressMissing && !portInvalid && smbShareMissing) draftError?.let { message -> { Text(message) } } else null)
                if (protocol == "WEBDAV") {
                    // Explicit rather than inferred from the port: Basic auth over plain HTTP on a
                    // nonstandard TLS port (Synology's 5006, say) would send the password unseen.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .toggleable(value = useHttps, role = Role.Switch) { useHttps = it }
                            .padding(vertical = 4.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.use_https))
                            Text(stringResource(R.string.use_https_not_inferred_from_port),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(checked = useHttps, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {})
                    }
                    if (!useHttps && !anonymous) {
                        PlainHttpWarning(stringResource(R.string.webdav_without_https_sends_password))
                    }
                }
                if (hostId == null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .toggleable(value = anonymous, enabled = protocol != "SFTP", role = Role.Checkbox) { on ->
                                anonymous = on
                                if (on) {
                                    authProfileId = null
                                    username = ""
                                    password = ""
                                }
                            }
                            .padding(vertical = 4.dp)
                    ) {
                        Checkbox(
                            checked = anonymous,
                            onCheckedChange = null,
                            enabled = protocol != "SFTP",
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.anonymous_guest_login))
                    }
                    if (!anonymous) {
                        if (protocol == "FTP") {
                            Text(stringResource(R.string.ftp_sends_usernames_and_passwords_in),
                                fontSize = 12.sp,
                                color = OmniTheme.status.warn,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(stringResource(R.string.credential_profile), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OverflowLazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                FilterChip(
                                    selected = authProfileId == null,
                                    onClick = { authProfileId = null },
                                    label = { Text(stringResource(R.string.new_profile)) },
                                )
                            }
                            uniqueItems(
                                credentialProfiles.filter { shareProfileOffered(it.authType, protocol) },
                                key = { it.id },
                            ) { profile ->
                                FilterChip(
                                    selected = authProfileId == profile.id,
                                    onClick = { authProfileId = profile.id },
                                    label = { Text(profile.profileName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                )
                            }
                        }
                        if (authProfileId == null) {
                            Text(stringResource(R.string.saving_will_create_a_reusable_credential), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(value = workgroup, onValueChange = { workgroup = it }, label = { Text(stringResource(R.string.workgroup_domain)) }, modifier = Modifier.fillMaxWidth(), singleLine = true, colors = omniTextFieldColors())
                            OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text(stringResource(R.string.username)) }, modifier = Modifier.fillMaxWidth(), singleLine = true, colors = omniTextFieldColors(), isError = usernameMissing, supportingText = if (!addressMissing && !portInvalid && !smbShareMissing && usernameMissing) draftError?.let { message -> { Text(message) } } else null)
                            OmniPasswordField(value = password, onValueChange = { password = it }, label = stringResource(R.string.password), modifier = Modifier.fillMaxWidth())
                        }
                    }
                    VpnTunnelPicker(
                        tunnels = tunnels,
                        selected = tunnelId,
                        onSelect = { tunnelId = it; errorText = null },
                        tunnelHost = tunnelHost,
                        onTunnelHostChange = { tunnelHost = it },
                        text = TunnelPickerText.SHARE,
                        tagPrefix = "share",
                        problem = tunnelProblem,
                        accessHostnames = accessHostnames,
                        ownAddress = address,
                        onOwnAddress = { address = it },
                        directOn = homeWifi,
                        onManageTunnels = onManageTunnels,
                    )
                }
                OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text(stringResource(R.string.notes)) }, modifier = Modifier.fillMaxWidth(), minLines = 2, colors = omniTextFieldColors())
                (errorText ?: saveError ?: draftError?.takeIf { !fieldErrorShown })?.let {
                    Text(it, color = OmniTheme.status.error, fontSize = 12.sp, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            // Keep Save disabled while the draft is invalid; the same computed draftError is shown
            // on the offending field above, so the reason is visible before Save is ever tapped.
            Button(enabled = draftError == null && !saving, onClick = {
                draftError?.let {
                    errorText = it
                    return@Button
                }
                if (onSaveRequest != null) {
                    // Draft mode: the ViewModel persists its snapshot and answers through
                    // onResult — the caller closes the dialog only on success, and a failure
                    // leaves the dialog open with the draft (and [saveError]) intact.
                    onSaveRequest()
                    return@Button
                }
                onSave(
                    NetworkShareEntity(
                        id = initial?.id ?: 0,
                        name = name,
                        protocol = protocol,
                        address = address,
                        port = portText.toIntOrNull() ?: defaultPort(protocol),
                        sharePath = sharePath,
                        workgroup = workgroup,
                        username = username,
                        password = password,
                        authProfileId = authProfileId,
                        anonymous = anonymous,
                        useHttps = protocol == "WEBDAV" && useHttps,
                        notes = notes,
                        lastChecked = initial?.lastChecked ?: 0L,
                        lastStatus = initial?.lastStatus ?: "unknown",
                        tunnelId = tunnelId,
                        tunnelHost = if (tunnelId != null) tunnelHost.trim() else "",
                        hostId = hostId,
                    )
                )
            }) { Text(if (saving) stringResource(R.string.saving) else stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * The port field after the share's protocol changes from one whose default is [oldDefault]: a blank
 * port or the old default moves to [newDefault] (blank for a protocol without one), and a port the
 * user typed is kept. Overwriting it is how a share stops reaching a NAS on a non-standard port with
 * no visible cause. Ported from Flutter's `NetworkShareDraft.withProtocol`.
 */
internal fun portAfterProtocolSwitch(portText: String, oldDefault: Int, newDefault: Int): String {
    val typed = portText.trim()
    val wasDefault = typed.isEmpty() || typed.toIntOrNull() == oldDefault
    return if (!wasDefault) portText else newDefault.takeIf { it > 0 }?.toString().orEmpty()
}

/**
 * Whether a credential profile of [authType] may be offered for a share of [protocol]: SSH key
 * profiles can only sign in to SFTP shares, so every other protocol is offered password
 * profiles only (a key chip there saved a share that could never sign in).
 */
internal fun shareProfileOffered(authType: String, protocol: String): Boolean =
    protocol.uppercase(Locale.ROOT) == "SFTP" || !authType.equals("key", ignoreCase = true)

private fun shareUri(share: NetworkShareEntity): String {
    val scheme = when (share.protocol.uppercase(Locale.ROOT)) {
        "SMB" -> "smb"
        "WEBDAV" -> if (share.useHttps) "https" else "http"
        else -> share.protocol.lowercase(Locale.ROOT)
    }
    val port = if (share.port > 0) ":${share.port}" else ""
    val path = share.sharePath.trim('/').takeIf { it.isNotBlank() }?.let { "/$it" }.orEmpty()
    return "$scheme://${HostDisplay.address(share)}$port$path"
}

@Composable
@ReadOnlyComposable
private fun shareProtocolColor(protocol: String): Color = when (protocol.uppercase(Locale.ROOT)) {
    "SMB" -> OmniTheme.status.info
    "FTP" -> OmniTheme.status.ok
    "SFTP" -> OmniTheme.status.warn
    "NFS" -> OmniTheme.status.accent
    "WEBDAV" -> OmniTheme.status.caution
    else -> OmniTheme.status.info
}

/**
 * The Files tab's column. What stands above the list grows with the text size, and on a short screen
 * it left no room for the list or for an error's button: below that height the whole page scrolls.
 */
@Composable
private fun FilesPage(onHeight: (Int) -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    val needed = 320.dp * LocalDensity.current.fontScale.coerceIn(1f, 2f)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            (if (maxHeight < needed) Modifier.fillMaxWidth().verticalScrollWithIndicators(scroll).height(needed) else Modifier.fillMaxSize())
                .onSizeChanged { onHeight(it.height) },
            content = content,
        )
    }
}

@OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)
@Composable
fun SftpFilesTab(viewModel: AppViewModel) {
    val dismissKeyboard = rememberDismissKeyboard()
    val srv = viewModel.selectedServer ?: return
    val filesList = viewModel.sftpVisibleEntries
    val currentPath = viewModel.sftpPath.ifBlank { "~" }
    val selectionMode = viewModel.sftpSelectionMode
    val sftpAllPickKeys = filePickKeys(filesList, viewModel.sftpPath)
    val selectedRemotePairs = filesList.mapIndexedNotNull { i, f ->
        if (sftpAllPickKeys[i] in viewModel.sftpSelected && !f.isDirectory) sftpAllPickKeys[i] to f else null
    }
    val selectedRemoteFileKeys = selectedRemotePairs.map { it.first }
    val selectedRemoteFiles = selectedRemotePairs.map { it.second }
    val selectedRemoteBytes = selectedRemoteFiles.sumOf { it.size.coerceAtLeast(0L) }
    val largeBatchFileThreshold = viewModel.sftpLargeBatchFileThreshold
    val largeBatchBytesThreshold = viewModel.sftpLargeBatchBytesThreshold

    var showCreateFolderDialog by rememberSaveable { mutableStateOf(false) }
    var showNewFileDialog by rememberSaveable { mutableStateOf(false) }
    var showSudoConfirmDialog by remember { mutableStateOf(false) }
    val copyToClipboard = rememberClipboardCopy()

    // Editable path bar: tap the path to type a destination and jump straight there.
    var editingPath by rememberSaveable { mutableStateOf(false) }
    var pathInput by rememberSaveable { mutableStateOf("") }

    // Scroll the file list back to the top on every directory change. Without an explicit state,
    // Compose reuses the prior scroll offset because common entry names (bin, etc, var…) collide
    // across folders, leaving the new listing scrolled partway down.
    val fileListState = androidx.compose.foundation.lazy.rememberLazyListState()
    ScrollToTopOnChange(fileListState, viewModel.sftpPath)

    // Saved by name and re-resolved from the VM's listing, as in the shares pane above.
    var renameTargetName by rememberSaveable { mutableStateOf<String?>(null) }
    val showRenameDialog = renameTargetName?.let { name -> viewModel.sftpEntries.firstOrNull { it.name == name } }
    var renameInput by rememberSaveable { mutableStateOf("") }

    var selectedFileForOption by remember { mutableStateOf<SftpFile?>(null) }
    var pendingLargeDownloadConfirm by rememberSaveable { mutableStateOf(false) }
    var pendingLargeUploadUris by rememberSaveable(saver = listSaver(save = { state -> state.value.map(android.net.Uri::toString) }, restore = { saved -> mutableStateOf(saved.map(android.net.Uri::parse)) })) { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    PasteConflictDialog(viewModel)
    val coroutineScope = rememberSafeCoroutineScope("SftpScreen")
    val context = androidx.compose.ui.platform.LocalContext.current
    val resources = LocalResources.current

    // Auto-clear transient status banners (save confirmed, copied, moved…) after a few seconds.
    viewModel.sftpStatus?.let { msg ->
        SafeLaunchedEffect(msg) {
            delay(4000)
            if (viewModel.sftpStatus == msg) viewModel.sftpStatus = null
        }
    }

    // Real download-to-device: remember which remote file the SAF picker is saving.
    var pendingDownloadName by rememberSaveable { mutableStateOf<String?>(null) }
    val downloadLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val name = pendingDownloadName
        if (uri != null && name != null) viewModel.sftpDownload(name, uri, context)
        pendingDownloadName = null
    }

    // Device files (picked here, or shared from another app) go into the current remote directory,
    // after asking about any same-named file they would replace.
    fun uploadFromDevice(uris: List<android.net.Uri>) {
        // The full listing, not the visible one: an overwrite warning blind to hidden dotfiles
        // silently replaced them (rename/paste already check the full listing).
        confirmUploadOverwrites(confirm, context, uris, viewModel.sftpEntries.mapTo(mutableSetOf()) { it.name }) {
            if (uris.size >= largeBatchFileThreshold) pendingLargeUploadUris = uris
            else viewModel.sftpUploadMany(uris, context)
        }
    }

    // Pick a file from the device and upload it into the current remote directory. OpenDocument
    // (Storage Access Framework) hands back a stable, readable content URI; the older GetContent
    // contract often returns URIs whose read grant is already gone by the time we open the stream,
    // which surfaced as a bogus "No such file" and a broken upload button.
    val uploadLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> uploadFromDevice(uris) }

    var pendingFolderDownloadNames by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val downloadFolderLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        val names = pendingFolderDownloadNames
        if (uri != null && names.isNotEmpty()) viewModel.sftpDownloadFilesToFolder(names, uri, context)
        pendingFolderDownloadNames = emptyList()
    }

    // Back exits selection mode first, then closes the search bar, then goes up the folders the user went down.
    BackHandler(enabled = selectionMode || viewModel.sftpSearchActive || viewModel.sftpBackGoesUp) {
        when {
            selectionMode -> viewModel.sftpClearSelection()
            viewModel.sftpSearchActive -> viewModel.sftpSearchClear()
            else -> viewModel.sftpUp()
        }
    }

    // Dual-pane split ratio (pane B's share of the vertical space). In-session only, defaults 50/50.
    var dualPaneFraction by remember { mutableStateOf(0.5f) }
    var columnHeightPx by remember { mutableStateOf(0f) }
    val density = androidx.compose.ui.platform.LocalDensity.current

    val srvId = viewModel.selectedServerId
    val hasHostTransfers = srvId != null && viewModel.sftpTransfers.any {
        it.serverId == srvId && it.status == SftpTransferStatus.InProgress
    }

    FilesPage(onHeight = { columnHeightPx = it.toFloat() }) {
        // Files another app shared wait here for the folder the user opens.
        SharedFilesBar(viewModel) { uploadFromDevice(viewModel.takeSharedUploads()) }
        // Breadcrumb / selection toolbar
        OmniCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(0.dp),
            ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (selectionMode) {
                    val busy = viewModel.sftpOpRunning
                    SelectionBar(
                        stringResource(R.string.selected_2, viewModel.sftpSelected.size),
                        onClear = { viewModel.sftpClearSelection() },
                        moreTag = "sftp.selection.more",
                        groups = listOf(
                            MenuGroup(
                                R.string.action_group_selection,
                                listOf(
                                    MenuAction(stringResource(R.string.select_all_2), "sftp.selection.selectAll", icon = Icons.Filled.SelectAll) {
                                        viewModel.sftpSelectAll()
                                    },
                                    MenuAction(
                                        stringResource(R.string.download_selected_files),
                                        "sftp.selection.download",
                                        enabled = selectedRemoteFileKeys.isNotEmpty() && !hasHostTransfers,
                                        icon = Icons.Filled.Download,
                                    ) {
                                        pendingFolderDownloadNames = selectedRemoteFileKeys
                                        if (selectedRemoteFileKeys.size >= largeBatchFileThreshold || selectedRemoteBytes >= largeBatchBytesThreshold) {
                                            pendingLargeDownloadConfirm = true
                                        } else {
                                            downloadFolderLauncher.launchOrTell(null, context)
                                        }
                                    },
                                    MenuAction(stringResource(R.string.copy), "sftp.selection.copy", enabled = !busy, icon = Icons.Filled.ContentCopy) {
                                        viewModel.sftpClipSelection(move = false)
                                    },
                                    MenuAction(stringResource(R.string.cut), "sftp.selection.cut", enabled = !busy, icon = Icons.Filled.ContentCut) {
                                        viewModel.sftpClipSelection(move = true)
                                    },
                                ),
                            ),
                            MenuGroup(
                                R.string.action_group_archive,
                                listOf(
                                    "zip" to stringResource(R.string.archive_format_zip),
                                    "tar.gz" to stringResource(R.string.archive_format_tar_gz),
                                    "tar" to stringResource(R.string.archive_format_tar),
                                    "7z" to stringResource(R.string.archive_format_7z),
                                ).map { (fmt, label) ->
                                    MenuAction(label, "sftp.selection.archive.$fmt", enabled = !busy) {
                                        // The archive name is derived, not picked, so an earlier
                                        // archive of the same selection is silently replaced.
                                        // Null = timestamped multi-item name, which can't collide.
                                        val target = viewModel.plannedArchiveName(fmt)
                                        if (target == null || viewModel.sftpEntries.none { it.name == target }) {
                                            viewModel.sftpArchiveSelection(fmt)
                                        } else {
                                            confirm.ask(
                                                confirm.str(R.string.replace_2, target),
                                                confirm.str(R.string.a_file_named_already_exists_in, target),
                                                confirmLabel = confirm.str(R.string.replace),
                                            ) { viewModel.sftpArchiveSelection(fmt) }
                                        }
                                    }
                                },
                                icon = Icons.Filled.Archive,
                                testTag = "sftp.selection.archive",
                            ),
                            MenuGroup(
                                R.string.action_group_remove,
                                listOf(
                                    MenuAction(
                                        stringResource(R.string.delete),
                                        "sftp.selection.delete",
                                        enabled = !busy,
                                        destructive = true,
                                        icon = Icons.Filled.Delete,
                                    ) {
                                        val count = viewModel.sftpSelected.size
                                        confirm.ask(
                                            confirm.plural(R.plurals.delete_item_s_2, count, count),
                                            confirm.str(R.string.permanently_delete_the_selected_items_from),
                                            confirmLabel = confirm.str(R.string.delete),
                                        ) { viewModel.sftpDeleteSelected() }
                                    },
                                ),
                            ),
                        ),
                    )
                } else {
                  // Path gets its own full-width row (like an address box) above the action
                  // buttons, so it's always visible and never squeezed by the icon row, which would
                  // otherwise overflow with 8 buttons on a phone.
                  Column(modifier = Modifier.weight(1f)) {
                    if (editingPath) {
                        PathTextField(
                            value = pathInput,
                            onValueChange = { pathInput = it },
                            textStyle = TextStyle(fontFamily = OmniFonts.mono, fontSize = 14.sp),
                            leadingIcon = { Icon(Icons.Filled.FolderOpen, contentDescription = null, tint = OmniTheme.status.warn) },
                            imeAction = ImeAction.Go,
                            onImeAction = {
                                RemoteCommands.resolveTypedPath(viewModel.sftpPath, pathInput)
                                    ?.let { viewModel.loadSftp(it) }
                                editingPath = false
                            },
                            trailingIcon = {
                                Row {
                                    IconButton(onClick = {
                                        RemoteCommands.resolveTypedPath(viewModel.sftpPath, pathInput)
                                            ?.let { viewModel.loadSftp(it) }
                                        editingPath = false
                                    }) { Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.go_to_path), tint = OmniTheme.status.info) }
                                    IconButton(onClick = { editingPath = false }) {
                                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cancel_path_edit))
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            autofocus = true,
                        )
                    } else {
                        // Tappable path box: full width, mono, click to edit and type a destination.
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                                .clickable {
                                    pathInput = viewModel.sftpPath.ifBlank { "" }
                                    editingPath = true
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Icon(Icons.Filled.FolderOpen, contentDescription = null, tint = OmniTheme.status.warn, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            // Long paths: keep the path on one line but horizontally scrollable, and
                            // auto-scroll to the end so the current (deepest) folder — the part that
                            // matters — is what's visible by default. Tap anywhere to edit the full path.
                            val pathScroll = rememberScrollState()
                            SafeLaunchedEffect(currentPath) { pathScroll.scrollTo(pathScroll.maxValue) }
                            Text(
                                text = currentPath,
                                fontFamily = OmniFonts.mono,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier
                                    .weight(1f)
                                    .horizontalScrollWithIndicators(pathScroll),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.edit_path), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                        }
                    }

                    // As many shortcuts as the width has room for, most used first; the rest go in the More menu.
                    if (!editingPath) ShortcutRow(
                        moreTag = "sftp.toolbar.more",
                        groups = listOf(
                            MenuGroup(
                                null,
                                listOf(
                                    MenuAction(stringResource(R.string.go_to_home_folder), "sftp.toolbar.home", icon = Icons.Filled.Home) { viewModel.sftpHome() },
                                    MenuAction(
                                        stringResource(R.string.go_up),
                                        "sftp.toolbar.up",
                                        enabled = viewModel.sftpPath.isNotEmpty() && viewModel.sftpPath != "/",
                                        icon = Icons.Filled.ArrowUpward,
                                    ) { viewModel.sftpUp() },
                                    MenuAction(stringResource(R.string.reload), "sftp.toolbar.reload", enabled = !viewModel.sftpLoading, icon = Icons.Filled.Refresh) {
                                        viewModel.loadSftp(viewModel.sftpPath.ifBlank { null })
                                    },
                                    MenuAction(stringResource(R.string.upload_files), "sftp.toolbar.upload", icon = Icons.Filled.Upload) {
                                        uploadLauncher.launchOrTell(arrayOf("*/*"), context)
                                    },
                                    MenuAction(
                                        stringResource(if (viewModel.sftpSearchActive) R.string.close_search else R.string.search_this_directory),
                                        "sftp.toolbar.search",
                                        icon = Icons.Filled.Search,
                                        active = viewModel.sftpSearchActive,
                                    ) {
                                        if (viewModel.sftpSearchActive) viewModel.sftpSearchClear() else viewModel.sftpSearchActive = true
                                    },
                                    MenuAction(
                                        stringResource(if (viewModel.showSftpFolderSizes) R.string.hide_folder_sizes else R.string.show_folder_sizes),
                                        "sftp.toolbar.folderSizes",
                                        icon = Icons.Filled.Straighten,
                                        active = viewModel.showSftpFolderSizes,
                                    ) { viewModel.toggleSftpFolderSizes() },
                                ),
                            ),
                            sortMenuGroup(fileSortFields(viewModel.sftpSortOption, "sftp.sort") { viewModel.chooseSftpSortOption(it) }, "sftp.toolbar.sort"),
                            MenuGroup(
                                R.string.create,
                                listOf(
                                    MenuAction(
                                        stringResource(R.string.create_folder),
                                        "sftp.toolbar.newFolder",
                                        enabled = !viewModel.sftpOpRunning && !viewModel.sftpLoading,
                                        icon = Icons.Filled.CreateNewFolder,
                                    ) { showCreateFolderDialog = true },
                                    MenuAction(
                                        stringResource(R.string.new_file),
                                        "sftp.toolbar.newFile",
                                        enabled = viewModel.sftpFileCreation == null,
                                        icon = Icons.AutoMirrored.Filled.NoteAdd,
                                    ) { showNewFileDialog = true },
                                ),
                            ),
                            MenuGroup(
                                R.string.action_group_view,
                                listOf(
                                    MenuAction(
                                        stringResource(R.string.select_all_2),
                                        "sftp.toolbar.selectAll",
                                        enabled = viewModel.sftpVisibleEntries.isNotEmpty(),
                                        icon = Icons.Filled.SelectAll,
                                    ) { viewModel.sftpSelectAll() },
                                    MenuAction(
                                        stringResource(if (viewModel.showSftpHidden) R.string.hide_dotfiles else R.string.show_dotfiles),
                                        "sftp.toolbar.hidden",
                                        icon = if (viewModel.showSftpHidden) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                    ) { viewModel.toggleSftpHidden() },
                                    MenuAction(
                                        stringResource(if (viewModel.dualPaneEnabled) R.string.close_second_pane else R.string.open_second_pane),
                                        "sftp.toolbar.dualPane",
                                        icon = Icons.Filled.VerticalSplit,
                                        active = viewModel.dualPaneEnabled,
                                    ) { viewModel.toggleDualPane() },
                                ),
                            ),
                            MenuGroup(
                                R.string.host,
                                buildList {
                                    add(
                                        MenuAction(
                                            stringResource(if (viewModel.sftpSudo) R.string.sudo_mode_turn_off else R.string.sudo_mode_turn_on),
                                            "sftp.toolbar.sudo",
                                            icon = Icons.Filled.AdminPanelSettings,
                                            active = viewModel.sftpSudo,
                                        ) {
                                            when {
                                                // Turning sudo OFF needs no auth.
                                                viewModel.sftpSudo -> viewModel.toggleSftpSudo()
                                                // Turning sudo ON: warning first (unless dismissed), then the sudo check.
                                                !viewModel.sftpSudoConfirmDismissed -> showSudoConfirmDialog = true
                                                else -> viewModel.toggleSftpSudo()
                                            }
                                        },
                                    )
                                    val bookmarked = viewModel.sftpPath.isNotBlank() && viewModel.sftpPath in viewModel.sftpBookmarks
                                    add(
                                        MenuAction(
                                            stringResource(if (bookmarked) R.string.remove_bookmark_2 else R.string.bookmark_this_directory),
                                            "sftp.toolbar.bookmark",
                                            enabled = viewModel.sftpPath.isNotBlank(),
                                            icon = if (bookmarked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                                            active = bookmarked,
                                        ) {
                                            if (bookmarked) {
                                                val path = viewModel.sftpPath
                                                confirm.ask(
                                                    confirm.str(R.string.remove_bookmark),
                                                    confirm.str(R.string.remove_the_bookmark_for_2, path),
                                                    confirmLabel = confirm.str(R.string.remove),
                                                ) {
                                                    viewModel.removeSftpBookmark(path)
                                                }
                                            } else {
                                                viewModel.addSftpBookmark(viewModel.sftpPath)
                                            }
                                        },
                                    )
                                },
                            ),
                        ),
                    )
                  }
                }
            }
        }

        // Search bar — non-recursive filters the listing live; recursive runs `find` host-side.
        if (viewModel.sftpSearchActive && !selectionMode) {
            Spacer(modifier = Modifier.height(8.dp))
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Column {
                    OutlinedTextField(
                        value = viewModel.sftpSearchQuery,
                        onValueChange = { viewModel.sftpSearchQuery = it },
                        placeholder = {
                            Text(
                                when {
                                    viewModel.sftpSearchWildcard -> "Glob pattern, e.g. *.conf"
                                    viewModel.sftpSearchRecursive -> "Search under $currentPath"
                                    else -> "Filter this folder"
                                },
                                fontSize = 13.sp,
                            )
                        },
                        singleLine = true,
                        textStyle = TextStyle(fontFamily = OmniFonts.mono, fontSize = 14.sp),
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (viewModel.sftpSearchQuery.isNotEmpty()) {
                                IconButton(onClick = { viewModel.sftpSearchQuery = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.clear_query))
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            if (viewModel.sftpSearchRecursive) {
                                dismissKeyboard()
                                viewModel.runSftpSearch()
                            }
                        }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = viewModel.sftpSearchRecursive,
                            onClick = { viewModel.sftpSearchToggleRecursive() },
                            label = { Text(stringResource(R.string.recursive), fontSize = 12.sp) },
                        )
                        FilterChip(
                            selected = viewModel.sftpSearchWildcard,
                            onClick = { viewModel.sftpSearchWildcard = !viewModel.sftpSearchWildcard },
                            label = { Text(stringResource(R.string.wildcards), fontSize = 12.sp) },
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        if (viewModel.sftpSearchRecursive) {
                            Button(
                                onClick = {
                                    dismissKeyboard()
                                    viewModel.runSftpSearch()
                                },
                                enabled = viewModel.sftpSearchQuery.isNotBlank() && !viewModel.sftpSearchRunning,
                            ) { Text(stringResource(R.string.search)) }
                        }
                    }
                    if (viewModel.sftpSearchTruncated) {
                        Text(
                            stringResource(R.string.showing_first_matches_narrow_the_pattern_2, viewModel.sftpSearchResults?.size ?: 0),
                            fontSize = 11.sp,
                            color = OmniTheme.status.warn,
                        )
                    }
                }
            }
        }

        if (pendingLargeDownloadConfirm) {
            AlertDialog(
                onDismissRequest = { pendingLargeDownloadConfirm = false },
                title = { Text(stringResource(R.string.large_download_selection)) },
                text = {
                    Text(
                        pluralStringResource(R.plurals.you_selected_file_s_about_this_2, selectedRemoteFileKeys.size, selectedRemoteFileKeys.size, formatBytes(selectedRemoteBytes)),
                        fontSize = 14.sp,
                        modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        pendingLargeDownloadConfirm = false
                        downloadFolderLauncher.launchOrTell(null, context)
                    }) { Text(stringResource(R.string.continue_label)) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingLargeDownloadConfirm = false }) { Text(stringResource(R.string.cancel)) }
                }
            )
        }

        if (pendingLargeUploadUris.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = { pendingLargeUploadUris = emptyList() },
                title = { Text(stringResource(R.string.large_upload_batch)) },
                text = {
                    Text(
                        pluralStringResource(R.plurals.you_selected_file_s_they_will_2, pendingLargeUploadUris.size, pendingLargeUploadUris.size),
                        fontSize = 14.sp,
                        modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        val uris = pendingLargeUploadUris
                        pendingLargeUploadUris = emptyList()
                        viewModel.sftpUploadMany(uris, context)
                    }) { Text(stringResource(R.string.continue_label)) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingLargeUploadUris = emptyList() }) { Text(stringResource(R.string.cancel)) }
                }
            )
        }

        // Sudo-mode notice — this elevates writes/deletes/copies, so make it unmistakable.
        if (viewModel.sftpSudo) {
            Spacer(modifier = Modifier.height(8.dp))
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.AdminPanelSettings, null, tint = OmniTheme.status.error)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.sudo_mode_edits_copy_move_and),
                        fontSize = 12.sp,
                        fontFamily = OmniFonts.mono,
                    )
                }
            }
        }

        // Clipboard / paste bar — server-side cp/mv, so only when the staged files live on THIS
        // host. After switching hosts the cross-endpoint bar below takes over (streamed paste).
        if (viewModel.sftpClipboardIsLocal) {
            Spacer(modifier = Modifier.height(8.dp))
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            if (viewModel.sftpClipboardIsMove) Icons.Filled.ContentCut else Icons.Filled.ContentCopy,
                            contentDescription = null,
                            tint = OmniTheme.status.ok,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            pluralStringResource(R.plurals.item_s_ready_to_2, viewModel.sftpClipboard.size, viewModel.sftpClipboard.size, if (viewModel.sftpClipboardIsMove) "move" else "copy"),
                            fontSize = 12.sp,
                            fontFamily = OmniFonts.mono,
                        )
                    }
                    if (viewModel.sftpPasteRunning) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Row {
                            TextButton(onClick = { viewModel.sftpClearClipboard() }) { Text(stringResource(R.string.clear)) }
                            Button(
                                // Compares by content (size, then checksum) and opens the
                                // per-item resolution dialog only when something really clashes.
                                enabled = !viewModel.pasteConflictScanRunning,
                                onClick = { viewModel.sftpBeginPaste() },
                            ) {
                                Icon(Icons.Filled.ContentPaste, null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.paste_here))
                            }
                        }
                    }
                }
            }
        }

        // Windows-style aggregate progress for transfers on this host (uploads/downloads) and any
        // running cross-endpoint paste. Full per-file history stays on the Transfers tab.
        if (hasHostTransfers || viewModel.crossPasteRunning) {
            Spacer(modifier = Modifier.height(8.dp))
            TransferAggregateBar(viewModel, endpointId = if (viewModel.crossPasteRunning) null else srvId)
            viewModel.crossPasteProgress?.let { current ->
                Text(
                    stringResource(R.string.copying_2, current),
                    fontSize = 10.sp,
                    fontFamily = OmniFonts.mono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Cross-endpoint paste bar — appears when files copied from a network share or a *different*
        // SSH host are staged. Pasting here streams them onto the current host (the same-host case
        // above already handles server-side cp/mv, so this bar hides when the clipboard is local).
        if (viewModel.crossClipboard.isNotEmpty() && !viewModel.sftpClipboardIsLocal) {
            Spacer(modifier = Modifier.height(8.dp))
            CrossClipboardBar(
                viewModel = viewModel,
                existingNames = viewModel.sftpEntries.map { it.name },
                confirm = confirm,
                onPaste = { viewModel.pasteIntoSftp() },
                destServerId = viewModel.selectedServerId,
                destDir = viewModel.sftpPath,
            )
        }

        viewModel.sftpFileCreation?.let {
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
                Text(it, fontSize = 12.sp, fontFamily = OmniFonts.mono)
            }
        }

        // Transient success/info banner (save confirmed, copied, moved, deleted…).
        viewModel.sftpStatus?.let {
            Spacer(modifier = Modifier.height(8.dp))
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null, tint = OmniTheme.status.ok)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(it, fontSize = 12.sp, fontFamily = OmniFonts.mono)
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        SftpErrorText(viewModel)

        // Live filter of the current listing (non-recursive search). Recursive results render
        // separately below because they're full paths, not entries of this folder.
        val searchQuery = viewModel.sftpSearchQuery.trim()
        val filterActive = viewModel.sftpSearchActive && !viewModel.sftpSearchRecursive &&
            !selectionMode && searchQuery.isNotEmpty()
        // Remembered on the query: recompiling the glob on every recomposition otherwise.
        val wildcardRegex = remember(searchQuery) { globToRegex(searchQuery) }
        val displayedFiles = when {
            !filterActive -> filesList
            viewModel.sftpSearchWildcard -> filesList.filter { wildcardRegex.matches(it.name) }
            else -> filesList.filter { it.name.contains(searchQuery, ignoreCase = true) }
        }
        val searchResults = viewModel.sftpSearchResults
        val showRecursiveResults = viewModel.sftpSearchActive && viewModel.sftpSearchRecursive && !selectionMode

        // Files listing grid
        if (showRecursiveResults && viewModel.sftpSearchRunning) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(stringResource(R.string.searching_2, currentPath), fontSize = 12.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else if (showRecursiveResults && searchResults != null) {
            if (searchResults.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.no_matches_under_2, currentPath), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                OverflowLazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    uniqueItems(searchResults, key = { it.path }) { hit ->
                        OmniCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    // Folders open in place; files open their parent folder, so the
                                    // hit is visible in a normal listing with all actions available.
                                    val target = if (hit.isDirectory) hit.path
                                    else hit.path.substringBeforeLast('/').ifEmpty { "/" }
                                    viewModel.loadSftp(target)
                                }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (hit.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                                    contentDescription = null,
                                    tint = if (hit.isDirectory) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        hit.path.removePrefix(if (currentPath == "/") "/" else "$currentPath/"),
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = OmniFonts.mono,
                                        fontSize = 13.sp,
                                    )
                                    Text(
                                        if (hit.isDirectory) stringResource(R.string.folder_tap_to_open) else stringResource(R.string.file_tap_to_open_its_folder),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else if (showRecursiveResults) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.type_a_and_hit_search_to_2, if (viewModel.sftpSearchWildcard) "pattern" else "name", currentPath),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            }
        } else if (viewModel.sftpLoading && filesList.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (filesList.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    viewModel.sftpError ?: stringResource(R.string.empty_directory),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (displayedFiles.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.no_matches_in_this_folder), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth().weight(1f)) {
            if (viewModel.sftpLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            val folderSizes = viewModel.sftpShownFolderSizes
            if (folderSizes != null && !viewModel.sftpLoading) {
                FolderSizesBar(
                    sizes = folderSizes,
                    // Hidden files count too: the total is of the folder, not of what is shown.
                    fileBytes = filesList.sumOf { if (it.isDirectory) 0L else it.size },
                    onStop = { viewModel.stopSftpFolderSizes() },
                    onMeasureAgain = { viewModel.retrySftpFolderSizes() },
                )
            }
            val sftpPickKeys = remember(displayedFiles, viewModel.sftpPath) { filePickKeys(displayedFiles, viewModel.sftpPath) }
            OverflowLazyColumn(
                state = fileListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                uniqueItemsIndexed(displayedFiles, key = { i, _ -> sftpPickKeys[i] }) { i, file ->
                    val isSelected = sftpPickKeys[i] in viewModel.sftpSelected
                    val selectLabel = stringResource(R.string.select_file)
                    val multiSelectLabel = stringResource(R.string.multi_select)
                    // Direction A: hairline file rows (the ShareBrowser row pattern), not cards.
                    Column(modifier = Modifier.fillMaxWidth().animateItem(fadeInSpec = OmniMotion.effects(), placementSpec = OmniMotion.listPlacement, fadeOutSpec = OmniMotion.effects())) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .combinedClickable(
                                    onClick = {
                                        when {
                                            selectionMode -> viewModel.sftpToggleSelect(sftpPickKeys[i])
                                            file.isDirectory -> if (!viewModel.sftpLoading) viewModel.sftpCd(file.name)
                                            else -> selectedFileForOption = file
                                        }
                                    },
                                    onLongClick = { viewModel.sftpToggleSelect(sftpPickKeys[i]) },
                                    onLongClickLabel = multiSelectLabel,
                                )
                                // Inside the combinedClickable so the action merges into its node:
                                // a parent semantics node cannot merge a merging clickable child.
                                // Outside selection mode this mirrors the long-press; inside it a
                                // plain tap already toggles, so no custom action is offered.
                                .semantics {
                                    if (!selectionMode) {
                                        customActions = listOf(
                                            CustomAccessibilityAction(selectLabel) {
                                                viewModel.sftpToggleSelect(sftpPickKeys[i])
                                                true
                                            },
                                        )
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                if (selectionMode) {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                                        contentDescription = null,
                                        tint = if (isSelected) OmniTheme.status.info else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                Icon(
                                    imageVector = if (file.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(file.name, fontWeight = FontWeight.SemiBold, fontFamily = OmniFonts.mono, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        text = listOfNotNull(if (file.isDirectory) "Folder" else "File", entrySize(file, folderSizes), file.modDate).joinToString(" · "),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            if (!selectionMode) {
                                IconButton(onClick = { selectedFileForOption = file }) {
                                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.file_options))
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }

        // Dual-pane: a second SFTP browser below the primary listing. Copy/cut here stages onto the
        // cross-endpoint clipboard, so pasting in the primary pane streams the files across. A
        // draggable handle adjusts the split; the primary list (weight 1f above) fills whatever
        // height pane B leaves. Free drag, generous clamp, double-tap to rebalance — not persisted.
        if (viewModel.dualPaneEnabled) {
            SftpSplitHandle(
                onReset = { dualPaneFraction = 0.5f },
                onDrag = { dy ->
                    // Dragging up grows pane B (it sits below the handle), so subtract dy.
                    if (columnHeightPx > 0f) dualPaneFraction = (dualPaneFraction - dy / columnHeightPx).coerceIn(0.15f, 0.85f)
                },
            )
            val paneBHeight = with(density) { (columnHeightPx * dualPaneFraction).toDp() }
            SftpSecondPane(
                viewModel, confirm,
                modifier = if (columnHeightPx > 0f) Modifier.height(paneBHeight) else Modifier.weight(1f),
            )
        }

        viewModel.sftpMeasuredFolder?.let { (name, size) ->
        AlertDialog(
            onDismissRequest = { viewModel.closeSftpMeasuredFolder() },
            title = { Text(name) },
            text = {
                Column(modifier = Modifier.verticalScrollWithIndicators(rememberScrollState())) {
                    if (size == null) {
                        Text(stringResource(R.string.measuring_folder))
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().testTag("sftp.measure.progress"))
                    } else {
                        Text(stringResource(R.string.size_on_disk, formatBytes(size.bytes ?: 0L)), fontFamily = OmniFonts.mono)
                        if (!size.complete) {
                            Spacer(Modifier.height(8.dp))
                            // `du` that could not read part of the tree still prints a total; shown
                            // alone it would be a confident wrong number about something larger.
                            Text(
                                stringResource(R.string.size_on_disk_partial),
                                fontSize = 12.sp,
                                color = OmniTheme.status.warn,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.closeSftpMeasuredFolder() }) {
                    Text(stringResource(if (size == null) R.string.cancel else R.string.close))
                }
            },
        )
    }

    // Selected cell Actions popup drawer
        selectedFileForOption?.let { file ->
            val openWithContext = androidx.compose.ui.platform.LocalContext.current
            AlertDialog(
                onDismissRequest = { selectedFileForOption = null },
                title = { Text(file.name, fontFamily = OmniFonts.mono) },
                text = {
                    Column(
                        modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isArchive = !file.isDirectory && viewModel.isArchiveFile(file.name)
                        val isImage = !file.isDirectory && viewModel.isImageFile(file.name)
                        if (isImage) {
                            FileActionButton(R.string.view_image, Icons.Filled.Image, "sftp.file.viewImage") {
                                selectedFileForOption = null
                                viewModel.openSftpImagePreview(file)
                            }
                        }
                        if (!file.isDirectory) {
                            FileActionButton(
                                R.string.open_with_device_app,
                                Icons.AutoMirrored.Filled.OpenInNew,
                                "sftp.file.openWith",
                                enabled = !viewModel.openWithBusy,
                            ) {
                                selectedFileForOption = null
                                viewModel.openSftpFileWithDevice(file, openWithContext)
                            }
                            FileActionButton(R.string.download_to_device, Icons.Filled.Download, "sftp.file.download", enabled = !hasHostTransfers) {
                                pendingDownloadName = file.name
                                selectedFileForOption = null
                                downloadLauncher.launchOrTell(file.name, context, R.string.no_app_saves_files)
                            }
                            FileActionButton(R.string.edit_text_file, Icons.Filled.EditNote, "sftp.file.edit", enabled = !viewModel.sftpOpRunning) {
                                selectedFileForOption = null
                                viewModel.openSftpFileForEdit(file)
                            }
                        }
                        if (isArchive) {
                            FileActionButton(R.string.extract_here, Icons.Filled.Unarchive, "sftp.file.extract", enabled = !viewModel.sftpOpRunning) {
                                selectedFileForOption = null
                                // Extraction unpacks into a same-named subfolder of this folder (not into this
                                // folder itself), replacing only same-named files inside that subfolder; the
                                // ViewModel additionally lists the archive first and refuses unsafe entries
                                // before extracting anything.
                                confirm.ask(
                                    confirm.str(R.string.extract_here_2),
                                    confirm.str(R.string.unpacks_into_this_folder_existing_files, file.name),
                                    confirmLabel = confirm.str(R.string.extract),
                                ) { viewModel.sftpExtractArchive(file) }
                            }
                        }
                        FileActionButton(R.string.rename, Icons.Filled.DriveFileRenameOutline, "sftp.file.rename", enabled = !viewModel.sftpOpRunning) {
                            selectedFileForOption = null
                            renameInput = file.name
                            renameTargetName = file.name
                        }
                        FileActionButton(R.string.copy, Icons.Filled.ContentCopy, "sftp.file.copy") {
                            selectedFileForOption = null
                            viewModel.sftpSelected.clear()
                            viewModel.sftpSelected.add(file.name)
                            viewModel.sftpClipSelection(move = false)
                        }
                        FileActionButton(R.string.cut, Icons.Filled.ContentCut, "sftp.file.cut") {
                            selectedFileForOption = null
                            viewModel.sftpSelected.clear()
                            viewModel.sftpSelected.add(file.name)
                            viewModel.sftpClipSelection(move = true)
                        }
                        FileActionButton(R.string.copy_path, Icons.Filled.FileCopy, "sftp.file.copyPath") {
                            selectedFileForOption = null
                            val fullPath = (viewModel.sftpPath.ifBlank { "" } + "/" + file.name).replace("//", "/")
                            copyToClipboard(fullPath)
                            viewModel.sftpStatus = resources.getString(R.string.path_copied, fullPath)
                        }
                        if (file.isDirectory) {
                            // A listing shows a folder's index size, not what is inside it.
                            FileActionButton(R.string.measure_size, Icons.Filled.Straighten, "sftp.file.measure") {
                                selectedFileForOption = null
                                viewModel.measureSftpFolderSize(file)
                            }
                            FileActionButton(R.string.bookmark_directory, Icons.Filled.BookmarkAdd, "sftp.file.bookmark") {
                                selectedFileForOption = null
                                val fullPath = viewModel.sftpPath.ifBlank { "" } + "/" + file.name
                                viewModel.addSftpBookmark(fullPath.replace("//", "/"), file.name)
                            }
                        }
                        FileActionButton(R.string.compress_to_tar_gz, Icons.Filled.Archive, "sftp.file.compress", enabled = !viewModel.sftpOpRunning) {
                            selectedFileForOption = null
                            // Single-file archives get a derived name (foo -> foo.tar.gz), so
                            // compressing twice would silently replace the earlier archive.
                            val target = viewModel.plannedArchiveName("tar.gz", only = file)
                            if (target == null || viewModel.sftpEntries.none { it.name == target }) {
                                viewModel.sftpArchiveSelection("tar.gz", only = file)
                            } else {
                                confirm.ask(
                                    confirm.str(R.string.replace_3, target),
                                    confirm.str(R.string.a_file_named_already_exists_in_2, target),
                                    confirmLabel = confirm.str(R.string.replace),
                                ) { viewModel.sftpArchiveSelection("tar.gz", only = file) }
                            }
                        }
                        FileActionButton(
                            R.string.delete,
                            Icons.Filled.Delete,
                            "sftp.file.delete",
                            enabled = !viewModel.sftpOpRunning,
                            destructive = true,
                        ) {
                            selectedFileForOption = null
                            confirm.ask(
                                confirm.str(R.string.delete_5, file.name),
                                if (file.isDirectory)
                                    confirm.str(R.string.permanently_delete_this_directory_and_its)
                                else
                                    confirm.str(R.string.permanently_delete_this_file_from_the),
                                confirmLabel = confirm.str(R.string.delete),
                            ) { viewModel.sftpDelete(file) }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { selectedFileForOption = null }) { Text(stringResource(R.string.dismiss)) }
                }
            )
            }
        }

        // NOTE: The full-screen text editor is hosted at the top level in MainAppScreen (above
        // the app Scaffold), not here. Rendering it inside this screen put it under the app
        // Scaffold's consumeWindowInsets(), which zeroed out the IME inset and pushed the editor's
        // action bar off-screen behind the keyboard. See SftpFileEditor + MainAppScreen.

        if (showSudoConfirmDialog) {
            var dontShowAgain by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { showSudoConfirmDialog = false },
                title = { Text(stringResource(R.string.enable_sudo_mode)) },
                text = {
                    OverflowDialogBody {
                        Text(stringResource(R.string.all_file_operations_will_run_as))
                        Spacer(Modifier.height(12.dp))
                        CheckboxRow(dontShowAgain, { dontShowAgain = it }, stringResource(R.string.don_t_show_again), fontSize = 13.sp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (dontShowAgain) viewModel.sftpSudoConfirmDismissed = true
                        showSudoConfirmDialog = false
                        // The sudo check comes before sudo actually turns on.
                        viewModel.toggleSftpSudo()
                    }) { Text(stringResource(R.string.authenticate), color = OmniTheme.status.error) }
                },
                dismissButton = {
                    TextButton(onClick = { showSudoConfirmDialog = false }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        if (showCreateFolderDialog) {
            NewNameDialog(R.string.new_folder, R.string.folder_name, onDismiss = { showCreateFolderDialog = false }) {
                viewModel.sftpMkdir(it)
                showCreateFolderDialog = false
            }
        }
        if (showNewFileDialog) {
            NewNameDialog(R.string.new_file, R.string.file_name, onDismiss = { showNewFileDialog = false }) {
                viewModel.sftpNewFile(it)
                showNewFileDialog = false
            }
        }

        // Renamer Dialog Box
        showRenameDialog?.let { renameFile ->
            val renameNameError = entryNameError(renameInput)
            AlertDialog(
                onDismissRequest = { renameTargetName = null },
                title = { Text(stringResource(R.string.rename_file)) },
                text = {
                    OverflowDialogBody {
                        OutlinedTextField(
                            value = renameInput,
                            onValueChange = { renameInput = it },
                            label = { Text(stringResource(R.string.new_name_2)) },
                            modifier = Modifier.fillMaxWidth(),
                            isError = renameNameError != null,
                            supportingText = renameNameError?.let { message -> { Text(message) } },
                        )
                    }
                },
                confirmButton = {
                    Button(
                        enabled = isValidEntryName(renameInput) && renameInput.trim() != renameFile.name,
                        onClick = {
                            if (renameInput.isNotBlank()) {
                                val newName = renameInput.trim()
                                renameTargetName = null
                                // Renaming onto an existing name replaces that entry (`mv` semantics
                                // in sudo mode) — warn before clobbering.
                                val clobbers = newName != renameFile.name &&
                                    viewModel.sftpEntries.any { it.name == newName }
                                if (!clobbers) viewModel.sftpRename(renameFile, newName)
                                else confirm.ask(
                                    confirm.str(R.string.overwrite_2, newName),
                                    confirm.str(R.string.already_exists_in_this_folder_and, newName),
                                    confirmLabel = confirm.str(R.string.overwrite),
                                ) { viewModel.sftpRename(renameFile, newName) }
                            }
                        }
                    ) {
                        Text(stringResource(R.string.rename))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { renameTargetName = null }) { Text(stringResource(R.string.cancel)) }
                }
            )
        }
    }
}

/**
 * Horizontal draggable divider for the SFTP dual-pane split. Reports raw vertical drag pixels to
 * [onDrag] (free movement, no snap); double-tap resets to balanced. A wide strip is the touch
 * target, with a short grip bar centred in it.
 */
@Composable
private fun SftpSplitHandle(onReset: () -> Unit, onDrag: (Float) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val stepPx = with(density) { 24.dp.toPx() }
    val resizeLabel = stringResource(R.string.split_resize_cd)
    val growLabel = stringResource(R.string.split_grow_first)
    val shrinkLabel = stringResource(R.string.split_shrink_first)
    val resetLabel = stringResource(R.string.split_reset_even)
    Box(
        Modifier
            .fillMaxWidth()
            // 48.dp touch strip around the 4.dp drawn grip below (F11).
            .height(48.dp)
            .semantics {
                contentDescription = resizeLabel
                customActions = listOf(
                    CustomAccessibilityAction(growLabel) { onDrag(stepPx); true },
                    CustomAccessibilityAction(shrinkLabel) { onDrag(-stepPx); true },
                    CustomAccessibilityAction(resetLabel) { onReset(); true },
                )
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                ) { _, dy -> onDrag(dy) }
            }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onReset() }) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.width(40.dp).height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(OmniTheme.status.info),
        )
    }
}

/**
 * The dual-pane second browser: an independent SFTP listing for a chosen host. Read/copy oriented —
 * navigate folders, and copy/cut files onto the cross-endpoint clipboard to stream them into the
 * primary pane. Keeps its own state on the ViewModel (paneB*) so the two panes never interfere.
 */
@Composable
private fun SftpSecondPane(viewModel: AppViewModel, confirm: ConfirmController, modifier: Modifier = Modifier) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    var serverMenu by remember { mutableStateOf(false) }
    val srvName = servers.find { it.id == viewModel.paneBServerId }?.name ?: stringResource(R.string.select_host)

    Column(modifier = modifier.fillMaxWidth()) {
        // Pane header: host picker + up/refresh + path.
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box {
                TextButton(onClick = { serverMenu = true }) {
                    Icon(Icons.Filled.Dns, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(srvName, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Filled.ArrowDropDown, null)
                }
                OverflowDropdownMenu(expanded = serverMenu, onDismissRequest = { serverMenu = false }) {
                    servers.forEach { s ->
                        DropdownMenuItem(text = { Text(s.name) }, onClick = { serverMenu = false; viewModel.paneBSelectServer(s.id) })
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { viewModel.paneBNavigateUp() }, enabled = viewModel.paneBPath.trim('/').isNotEmpty()) {
                Icon(Icons.Filled.ArrowUpward, contentDescription = stringResource(R.string.up_one_folder))
            }
            IconButton(
                onClick = { viewModel.loadPaneB(viewModel.paneBPath.ifBlank { null }) },
                enabled = viewModel.paneBServerId != null && !viewModel.paneBLoading,
            ) {
                if (viewModel.paneBLoading) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh_2))
                }
            }
        }
        Text(
            viewModel.paneBPath.ifBlank { "/" },
            fontFamily = OmniFonts.mono, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp),
        )
        viewModel.paneBError?.let {
            Text(it, color = OmniTheme.status.error, fontSize = 11.sp, fontFamily = OmniFonts.mono, modifier = Modifier.padding(horizontal = 4.dp))
        }
        // With entries already showing, a reload keeps them and reports itself the way the
        // primary pane does: a thin progress bar over the listing, not a blanking spinner.
        if (viewModel.paneBLoading && viewModel.paneBEntries.isNotEmpty()) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        when {
            viewModel.paneBServerId == null -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.pick_a_host_to_browse), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
            viewModel.paneBLoading && viewModel.paneBEntries.isEmpty() -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            viewModel.paneBEntries.isEmpty() -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(stringResource(if (viewModel.paneBError != null) R.string.could_not_open_this_folder else R.string.empty_folder), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
            else -> OverflowLazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                uniqueItems(viewModel.paneBEntries, key = { it.name }) { file ->
                    var menu by remember(file.name) { mutableStateOf(false) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = file.isDirectory) { viewModel.paneBNavigateInto(file.name) }
                            .padding(vertical = 5.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (file.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                            null,
                            tint = if (file.isDirectory) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(file.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (!file.isDirectory) Text(formatBytes(file.size), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Box {
                            IconButton(onClick = { menu = true }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.actions), modifier = Modifier.size(16.dp))
                            }
                            OverflowDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.copy_other_pane)) },
                                    leadingIcon = { Icon(Icons.Filled.ContentCopy, null) },
                                    onClick = { menu = false; viewModel.paneBClipFile(file, move = false) },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.cut_other_pane)) },
                                    leadingIcon = { Icon(Icons.Filled.ContentCut, null) },
                                    onClick = { menu = false; viewModel.paneBClipFile(file, move = true) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Windows-style aggregate transfer banner: "Copying 3 files · 1.2 GB of 4.7 GB · 18.4 MB/s · ETA 2m".
 * Shows a combined progress bar over every in-flight transfer for the given [endpointId] (null =
 * all endpoints). Renders nothing when idle. Reused by the Transfers tab, the share browser, and
 * the SFTP Files tab so every transfer surface reports files + total size consistently.
 */
@Composable
fun TransferAggregateBar(viewModel: AppViewModel, endpointId: Int? = null, modifier: Modifier = Modifier) {
    val agg = viewModel.transferAggregate(endpointId) ?: return
    val etaStr = if (agg.etaSeconds > 0) " · ETA ${formatEta(agg.etaSeconds)}" else ""
    val speedStr = if (agg.speedKbps >= 1024f) "%.1f MB/s".format(agg.speedKbps / 1024f)
        else if (agg.speedKbps > 0f) "%.0f KB/s".format(agg.speedKbps) else ""
    // Batches run one file at a time, so the in-flight count alone would always read "1 file".
    // When a batch is active, show the overall position instead: current index + done/pending.
    val batch = viewModel.transferBatchOn(endpointId)
    val batchTotal = batch?.total ?: 0
    val batchDone = batch?.done ?: 0
    val title = if (batchTotal > 1) {
        val pending = (batchTotal - batchDone - 1).coerceAtLeast(0)
        "Transferring file ${(batchDone + 1).coerceAtMost(batchTotal)} of $batchTotal · $batchDone done, $pending pending"
    } else {
        "Transferring ${agg.activeFiles} file${if (agg.activeFiles == 1) "" else "s"}"
    }
    OmniCard(modifier = modifier.fillMaxWidth(), ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.SyncAlt, null, tint = OmniTheme.status.info)
                Spacer(Modifier.width(8.dp))
                Text(
                    title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            if (agg.hasKnownTotal) {
                LinearProgressIndicator(progress = { agg.fraction }, modifier = Modifier.fillMaxWidth(), color = OmniTheme.status.info)
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = OmniTheme.status.info)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                buildString {
                    if (agg.hasKnownTotal) append("${formatBytes(agg.bytesTransferred)} of ${formatBytes(agg.totalBytes)}")
                    else append(formatBytes(agg.bytesTransferred))
                    if (speedStr.isNotBlank()) append(" · $speedStr")
                    append(etaStr)
                },
                fontSize = 11.sp,
                fontFamily = OmniFonts.mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun formatEta(seconds: Int): String = when {
    seconds >= 3600 -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
    seconds >= 60 -> "${seconds / 60}m ${seconds % 60}s"
    else -> "${seconds}s"
}

@Composable
fun SftpTransfersTab(viewModel: AppViewModel) {
    var confirmClearTransfers by remember { mutableStateOf(false) }
    var confirmCancelAllTransfers by remember { mutableStateOf(false) }
    val hasRunningTransfers = viewModel.sftpTransfers.any { it.status == SftpTransferStatus.InProgress }
    if (viewModel.sftpTransfers.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.no_transfers_recorded_this_session), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.transfer_log_feed), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (hasRunningTransfers) {
                    TextButton(
                        onClick = { confirmCancelAllTransfers = true },
                        modifier = Modifier.testTag("sftp.transfers.cancelAll").heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(stringResource(R.string.cancel_all), fontSize = 11.sp, color = OmniTheme.status.warn)
                    }
                } else {
                    TextButton(
                        onClick = { confirmClearTransfers = true },
                        modifier = Modifier.testTag("sftp.transfers.clearLogs").heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(stringResource(R.string.clear_logs), fontSize = 11.sp, color = OmniTheme.status.error)
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            // Windows-style rollup across every in-flight transfer, above the per-file rows.
            if (hasRunningTransfers) {
                TransferAggregateBar(viewModel)
                Spacer(modifier = Modifier.height(12.dp))
            }
            OverflowLazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                uniqueItems(viewModel.sftpTransfers, key = { it.id }) { item ->
                    val cancelled = item.status == SftpTransferStatus.Failure && item.message == TRANSFER_CANCELLED_MESSAGE
                    val accent = when {
                        cancelled -> OmniTheme.status.warn
                        item.status == SftpTransferStatus.Success -> OmniTheme.status.ok
                        item.status == SftpTransferStatus.Failure -> OmniTheme.status.error
                        else -> OmniTheme.status.info
                    }
                    val progress = if (item.totalBytes > 0) {
                        (item.bytesTransferred.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else null
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp).animateItem(fadeInSpec = OmniMotion.effects(), placementSpec = OmniMotion.listPlacement, fadeOutSpec = OmniMotion.effects())) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    when {
                                        item.status == SftpTransferStatus.Failure -> Icons.Filled.Error
                                        item.status == SftpTransferStatus.Success -> Icons.Filled.CheckCircle
                                        item.direction == "Download" -> Icons.Filled.Downloading
                                        else -> Icons.Filled.Upload
                                    },
                                    contentDescription = null,
                                    tint = accent
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${item.direction}: ${item.name}", fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${item.serverName} · ${item.message.ifBlank { item.remotePath }}",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    when {
                                        cancelled -> "Cancelled"
                                        item.status == SftpTransferStatus.InProgress -> "Running"
                                        item.status == SftpTransferStatus.Success -> "Done"
                                        else -> "Failed"
                                    },
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = accent,
                                )
                                if (item.status == SftpTransferStatus.InProgress) {
                                    IconButton(onClick = { viewModel.cancelSftpTransfer(item.id) }, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cancel_transfer), tint = OmniTheme.status.warn, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                            if (item.status == SftpTransferStatus.InProgress) {
                                Spacer(Modifier.height(8.dp))
                                if (progress != null) {
                                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = accent)
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = accent)
                                }
                                if (item.speedKbps > 0f) {
                                    Spacer(Modifier.height(4.dp))
                                    val speedStr = if (item.speedKbps >= 1024f) "${"%.1f".format(item.speedKbps / 1024f)} MB/s" else "${"%.0f".format(item.speedKbps)} KB/s"
                                    val etaStr = if (item.etaSeconds > 0) " · ETA ${item.etaSeconds}s" else ""
                                    Text(speedStr + etaStr, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (item.retryable) {
                                Spacer(Modifier.height(8.dp))
                                OmniActionButton(stringResource(R.string.retry), onClick = { viewModel.retrySftpTransfer(item) }, small = true, containerColor = OmniTheme.status.warn)
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(top = 10.dp))
                    }
                }
            }
        }
    }

    if (confirmClearTransfers) {
        AlertDialog(
            onDismissRequest = { confirmClearTransfers = false },
            title = { Text(stringResource(R.string.clear_transfer_history)) },
            text = { Text(stringResource(R.string.this_clears_completed_transfer_rows_running), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.sftpTransfers.clear()
                        confirmClearTransfers = false
                    }
                ) { Text(stringResource(R.string.clear), color = OmniTheme.status.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearTransfers = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (confirmCancelAllTransfers) {
        AlertDialog(
            onDismissRequest = { confirmCancelAllTransfers = false },
            title = { Text(stringResource(R.string.cancel_all_transfers_title)) },
            text = { Text(stringResource(R.string.cancel_all_transfers_body), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.cancelAllRunningTransfers()
                        confirmCancelAllTransfers = false
                    },
                    modifier = Modifier.testTag("sftp.transfers.cancelAll.confirm"),
                ) { Text(stringResource(R.string.cancel_all), color = OmniTheme.status.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmCancelAllTransfers = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/**
 * Full-screen remote text-file editor. Uses a plain [BasicTextField] (markedly cheaper than
 * OutlinedTextField for large buffers) over the entire screen so text is actually selectable and
 * scrollable on a phone. Save is explicit and verified by the ViewModel before the editor closes;
 * a dirty buffer prompts before discarding so edits are never lost to an accidental dismiss.
 */
@Composable
fun SftpFileEditor(
    file: SftpFile,
    saving: Boolean,
    error: String?,
    sudo: Boolean,
    onToggleSudo: () -> Unit,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    confirm: ConfirmController,
    highlightLimit: Int = HIGHLIGHT_MAX_CHARS_DEFAULT,
    // Network shares can't elevate, so their editor hides the sudo toggle entirely (rather than
    // showing a dead control). SFTP hosts leave it on.
    showSudo: Boolean = true,
    // Held by the ViewModel so the text typed so far survives App Lock locking and unlocking, a
    // rotation, or any other rebuild of this screen (EditorDraft).
    draftSlot: EditorDraftSlot = remember { EditorDraftSlot() },
    // The user's choice of opening links in the app (a Custom Tab) or in their browser.
    linkOpenInApp: Boolean = true,
    // Under [error]: what can be done about it.
    errorAction: @Composable () -> Unit = {},
) {
    val draft = remember(file) { draftSlot.draftFor(file) }
    var buffer by draft::text
    // Markdown files (README.md and the like) can be read as formatted text. The preview shows the
    // text as it is now, saved or not, and leaving it returns to the editor exactly as it was.
    val markdown = remember(file.name) { isMarkdownFileName(file.name) }
    var preview by draft::preview
    val showPreview = markdown && preview
    val previewList = rememberLazyListState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val linkToolbarColor = MaterialTheme.colorScheme.surface.toArgb()
    val noLinkApp = stringResource(R.string.no_app_on_this_device_can)
    // Files open read-only so browsing a config can't corrupt it with a stray IME keystroke;
    // the pencil toggle in the top bar enables editing (and with it, Save). An empty file, such as
    // one just made with New file, has nothing to corrupt and opens ready to type.
    var editMode by draft::editMode
    val dirty = buffer != file.content
    val lineCount = remember(buffer) { buffer.count { it == '\n' } + 1 }

    fun attemptDismiss() {
        if (dirty) {
            confirm.ask(
                confirm.str(R.string.discard_changes),
                confirm.str(R.string.you_have_unsaved_edits_to_discard, file.name),
                confirmLabel = confirm.str(R.string.discard),
            ) { onDismiss() }
        } else onDismiss()
    }

    FullScreenCodeEditor(
        title = file.name,
        value = buffer,
        onValueChange = { buffer = it },
        onClose = { attemptDismiss() },
        onSave = { onSave(buffer) },
        subtitle = stringResource(R.string.lines_chars_2, lineCount, buffer.length) +
            (if (showPreview) " · preview" else if (!editMode) " · read-only" else "") + (if (sudo) " · sudo" else ""),
        subtitleColor = if (sudo) OmniTheme.status.error else null,
        dirty = dirty,
        saving = saving,
        canSave = dirty && editMode,
        error = error,
        errorAction = errorAction,
        saveLabel = if (sudo) "Save as root" else "Save & verify",
        readOnly = !editMode,
        language = remember(file.name) { languageForFileName(file.name, file.content.lineSequence().firstOrNull()) },
        highlightMaxChars = highlightLimit,
        preview = if (!showPreview) null else {
            {
                MarkdownPreview(
                    text = buffer,
                    listState = previewList,
                    highlightMaxChars = highlightLimit,
                    onOpenLink = { url ->
                        val web = url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
                        if (!openLink(context, url, linkOpenInApp && web, linkToolbarColor)) {
                            android.widget.Toast.makeText(context, noLinkApp, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        },
        topBarAction = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (markdown) {
                    IconToggleButton(
                        checked = showPreview,
                        onCheckedChange = { preview = it },
                        modifier = Modifier.testTag(EDITOR_PREVIEW_TOGGLE_TAG),
                    ) {
                        Icon(
                            Icons.Filled.Preview,
                            contentDescription = if (showPreview) stringResource(R.string.markdown_preview_on) else stringResource(R.string.markdown_preview_off),
                            tint = if (showPreview) OmniTheme.status.info else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconToggleButton(checked = editMode, onCheckedChange = {
                    editMode = it
                    // Turning editing on is a wish to type: back to the text.
                    if (it) preview = false
                }) {
                    Icon(
                        if (editMode) Icons.Filled.Edit else Icons.Filled.EditOff,
                        contentDescription = if (editMode) stringResource(R.string.edit_mode_on) else stringResource(R.string.edit_mode_off_read_only),
                        tint = if (editMode) OmniTheme.status.info else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (showSudo) {
                    IconToggleButton(checked = sudo, onCheckedChange = { onToggleSudo() }) {
                        Icon(
                            Icons.Filled.AdminPanelSettings,
                            contentDescription = if (sudo) stringResource(R.string.save_as_root_on) else stringResource(R.string.save_as_root_off),
                            tint = if (sudo) OmniTheme.status.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
    )
    // Composed after the editor's own Back, so it is asked first: Back leaves the preview, not the file.
    BackHandler(enabled = showPreview) { preview = false }
}

/** The editor's Markdown preview toggle, for tests. */
internal const val EDITOR_PREVIEW_TOGGLE_TAG = "editor-preview-toggle"

/**
 * Add/edit/clone dialog state. [prefill] seeds the endpoint and path fields; [replacing] is
 * non-null only for edits, where saving removes the original bookmark.
 */
/**
 * One saved folder in Files' Bookmarks: its path, its host or share (with the tunnel badge while
 * that host's connection goes through one), and edit, clone and remove.
 */
@Composable
internal fun BookmarkRow(
    bookmark: AppViewModel.EndpointBookmark,
    available: Boolean,
    endpointColor: Color,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onClone: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (available) 1f else 0.38f)
            .clickable(enabled = available, onClick = onOpen)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IdentitySwatch(endpointColor)
            Spacer(modifier = Modifier.width(10.dp))
            Icon(
                if (bookmark.shareId != null) Icons.Filled.Lan else Icons.Filled.Bookmark,
                contentDescription = null,
                tint = if (available) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = bookmark.path,
                    fontFamily = OmniFonts.mono,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = bookmark.endpointName + if (available) "" else " · offline",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // Its host's or share's connection goes through a tunnel now: their list's badge.
                    val serverId = bookmark.serverId
                    val shareId = bookmark.shareId
                    when {
                        serverId != null -> TunnelRouteBadge(serverId, modifier = Modifier.padding(start = 6.dp), compact = true)
                        shareId != null -> ShareTunnelRouteBadge(shareId, modifier = Modifier.padding(start = 6.dp), compact = true)
                    }
                }
            }
            IconButton(onClick = onEdit) {
                Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.edit_bookmark), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onClone) {
                Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.clone_bookmark), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.delete_bookmark), tint = OmniTheme.status.error)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private data class BookmarkEditorState(
    val prefill: AppViewModel.EndpointBookmark?,
    val replacing: AppViewModel.EndpointBookmark?,
)

@Composable
fun SftpBookmarksTab(viewModel: AppViewModel) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val shares by viewModel.networkShares.collectAsStateWithLifecycle()
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    // Bookmarks span every host and share; reload on entry so stars set elsewhere show up.
    SafeLaunchedEffect(Unit) { viewModel.loadAllBookmarks() }
    var editor by remember { mutableStateOf<BookmarkEditorState?>(null) }
    var removalProblem by remember { mutableStateOf<String?>(null) }

    editor?.let { state ->
        BookmarkEditDialog(
            servers = servers,
            shares = shares,
            state = state,
            onDismiss = { editor = null },
            onSave = { serverId, shareId, path ->
                viewModel.saveEndpointBookmark(serverId, shareId, path, replacing = state.replacing)
                editor = null
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.quick_access_bookmarks_every_host_and),
                fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Button(onClick = { editor = BookmarkEditorState(prefill = null, replacing = null) }) {
                Icon(Icons.Filled.BookmarkAdd, contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.add))
            }
        }
        removalProblem?.let { Text(it, fontSize = 13.sp, color = OmniTheme.status.error) }

        when {
            viewModel.allBookmarksLoading && viewModel.allBookmarks.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            viewModel.allBookmarksError != null && viewModel.allBookmarks.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            viewModel.allBookmarksError.orEmpty(),
                            color = OmniTheme.status.error,
                            fontSize = 13.sp,
                        )
                        TextButton(onClick = { viewModel.loadAllBookmarks() }) { Text(stringResource(R.string.retry)) }
                    }
                }
            }
            viewModel.allBookmarks.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.no_bookmarks_yet_star_a_folder),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            else -> OverflowLazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                uniqueItems(viewModel.allBookmarks, key = { "${it.serverId}|${it.shareId}|${it.path}" }) { bmk ->
                val share = bmk.shareId?.let { id -> shares.firstOrNull { it.id == id } }
                // A host must be probed online; a share is selectable unless its last test failed
                // (an untested share is still worth attempting — browsing dials it anyway).
                val available = when {
                    bmk.serverId != null -> servers.any { it.id == bmk.serverId && it.status == "online" }
                    share != null -> !shareUnavailable(share)
                    else -> false
                }
                val endpointColor = when {
                    bmk.shareId != null -> shareProtocolColor(share?.protocol ?: "")
                    bmk.serverId != null -> hostAccent(servers, bmk.serverId)
                    else -> OmniTheme.status.info
                }
                BookmarkRow(
                    bookmark = bmk,
                    available = available,
                    endpointColor = endpointColor,
                    onOpen = { viewModel.openEndpointBookmark(bmk) },
                    onEdit = { editor = BookmarkEditorState(prefill = bmk, replacing = bmk) },
                    onClone = { editor = BookmarkEditorState(prefill = bmk, replacing = null) },
                    onRemove = {
                        confirm.ask(confirm.str(R.string.remove_bookmark), confirm.str(R.string.remove_on, bmk.path, bmk.endpointName), confirmLabel = confirm.str(R.string.remove)) {
                            removalProblem = null
                            viewModel.removeEndpointBookmark(bmk) { removalProblem = it }
                        }
                    },
                )
                }
            }
        }
    }
}

/**
 * Add / edit / clone a bookmark with an explicit endpoint choice. The endpoint starts
 * unselected on a plain add — bookmarks are host-specific, so a hidden default to whatever
 * server happens to be selected in the SFTP tab would silently file them on the wrong host.
 */
@Composable
private fun BookmarkEditDialog(
    servers: List<ServerEntity>,
    shares: List<NetworkShareEntity>,
    state: BookmarkEditorState,
    onDismiss: () -> Unit,
    onSave: (serverId: Int?, shareId: Int?, path: String) -> Unit,
) {
    var path by remember { mutableStateOf(state.prefill?.path ?: "") }
    var selServerId by remember { mutableStateOf(state.prefill?.serverId) }
    var selShareId by remember { mutableStateOf(state.prefill?.shareId) }
    var menuExpanded by remember { mutableStateOf(false) }
    val endpointLabel = when {
        selServerId != null -> servers.firstOrNull { it.id == selServerId }?.name ?: "Unknown host"
        selShareId != null -> shares.firstOrNull { it.id == selShareId }?.let { "${it.name} (${it.protocol})" } ?: "Unknown share"
        else -> "Select server or share…"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when {
                    state.replacing != null -> "Edit bookmark"
                    state.prefill != null -> "Clone bookmark"
                    else -> "Add bookmark"
                }
            )
        },
        text = {
            OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { menuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(
                            if (selShareId != null) Icons.Filled.Lan else Icons.Filled.Dns,
                            contentDescription = null,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(endpointLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OverflowDropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        servers.forEach { server ->
                            DropdownMenuItem(
                                text = { Text(server.name) },
                                leadingIcon = { Icon(Icons.Filled.Dns, contentDescription = null) },
                                onClick = {
                                    selServerId = server.id
                                    selShareId = null
                                    menuExpanded = false
                                },
                            )
                        }
                        shares.forEach { share ->
                            DropdownMenuItem(
                                text = { Text("${share.name} (${share.protocol})") },
                                leadingIcon = { Icon(Icons.Filled.Lan, contentDescription = null) },
                                onClick = {
                                    selShareId = share.id
                                    selServerId = null
                                    menuExpanded = false
                                },
                            )
                        }
                    }
                }
                PathTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text(stringResource(R.string.path)) },
                    modifier = Modifier.fillMaxWidth().testTag("bookmark.path"),
                    autofocus = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = (selServerId != null || selShareId != null) && path.isNotBlank(),
                onClick = { onSave(selServerId, selShareId, path) },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Resolves a content URI's display name (the filename an upload will use), or null if unknown. */
/** The name the device file [uri] takes on the host (see [UploadName]), or null when it reports none usable. */
internal fun deviceUploadName(context: android.content.Context, uri: android.net.Uri): String? =
    UploadName.from(contentDisplayName(context, uri))

/**
 * Uploads replace same-named files without asking, so this asks first when any of [uris] would
 * replace one of [existing], the folder's names, and runs [proceed] once the user agrees. A file
 * with no usable name gets a generated one and cannot collide.
 */
internal fun confirmUploadOverwrites(
    confirm: ConfirmController,
    context: android.content.Context,
    uris: List<android.net.Uri>,
    existing: Set<String>,
    proceed: () -> Unit,
) {
    if (uris.isEmpty()) return
    val conflicts = uris.mapNotNull { deviceUploadName(context, it) }.filter { it in existing }.distinct()
    if (conflicts.isEmpty()) proceed()
    else confirm.ask(
        confirm.plural(R.plurals.overwrite_existing_file_s, conflicts.size),
        "Already in this folder and will be replaced: " +
            conflicts.take(5).joinToString(", ") +
            (if (conflicts.size > 5) " and ${conflicts.size - 5} more" else "") +
            ". This cannot be undone.",
        confirmLabel = confirm.str(R.string.overwrite),
    ) { proceed() }
}

internal fun contentDisplayName(context: android.content.Context, uri: android.net.Uri): String? =
    runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    }.getOrNull()

/**
 * Per-item resolution for paste/upload name clashes.
 *
 * The verdict shown for each row comes from comparing CONTENT (size, then a digest when sizes
 * match) — not from the name, size and timestamp, which a copy tool reproduces exactly. When the
 * host had no digest tool the dialog says so plainly instead of presenting an unverified guess as
 * though it were a real comparison.
 */
@Composable
fun PasteConflictDialog(viewModel: AppViewModel) {
    val conflicts = viewModel.pasteConflicts
    if (conflicts.isEmpty()) return

    AlertDialog(
        onDismissRequest = { viewModel.cancelPasteConflicts() },
        title = { Text(pluralStringResource(R.plurals.item_s_already_exist, conflicts.size, conflicts.size)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (viewModel.pasteConflictUnverified) {
                    // Never imply a comparison happened when it could not.
                    Text(
                        stringResource(R.string.this_host_has_no_checksum_tool),
                        fontSize = 11.sp,
                        color = OmniTheme.status.warn,
                    )
                }
                Box {
                    var applyAllOpen by remember { mutableStateOf(false) }
                    TextButton(
                        onClick = { applyAllOpen = true },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.testTag("paste.applyAll"),
                    ) { Text(stringResource(R.string.apply_to_all_menu), fontSize = 11.sp) }
                    ActionMenu(
                        expanded = applyAllOpen,
                        groups = listOf(
                            MenuGroup(
                                null,
                                ConflictAction.entries.map { act ->
                                    MenuAction(stringResource(conflictActionLabelRes(act)), "paste.applyAll.${act.name.lowercase()}") {
                                        viewModel.setAllPasteConflictActions(act)
                                    }
                                },
                            ),
                        ),
                    ) { applyAllOpen = false }
                }
                HorizontalDivider()
                OverflowLazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    uniqueItems(conflicts, key = { it.name }) { c ->
                        Column {
                            Text(c.name, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                conflictDetail(c, viewModel.pasteConflictNestedOverwrites[c.name] ?: 0),
                                fontSize = 11.sp,
                                color = when (c.verdict) {
                                    ConflictVerdict.IDENTICAL -> OmniTheme.status.ok
                                    ConflictVerdict.DIFFERENT -> OmniTheme.status.error
                                    ConflictVerdict.DIRECTORY -> OmniTheme.status.info
                                    ConflictVerdict.UNKNOWN -> OmniTheme.status.warn
                                },
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                ConflictAction.entries.forEach { act ->
                                    FilterChip(
                                        selected = c.action == act,
                                        onClick = { viewModel.setPasteConflictAction(c.name, act) },
                                        label = { Text(stringResource(conflictActionLabelRes(act)), fontSize = 11.sp) },
                                        modifier = Modifier.testTag("paste.conflict.${c.name}.${act.name.lowercase()}"),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { viewModel.confirmPasteConflicts() }) { Text(stringResource(R.string.continue_label)) }
        },
        dismissButton = {
            TextButton(onClick = { viewModel.cancelPasteConflicts() }) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun conflictActionLabelRes(action: ConflictAction) = when (action) {
    ConflictAction.OVERWRITE -> R.string.overwrite
    ConflictAction.SKIP -> R.string.conflict_action_skip
    ConflictAction.KEEP_BOTH -> R.string.conflict_action_keep_both
}

@Composable
private fun conflictDetail(c: TransferConflict, nestedOverwrites: Int = 0): String = when (c.verdict) {
    ConflictVerdict.DIRECTORY ->
        stringResource(R.string.conflict_folder_merge) +
            if (nestedOverwrites > 0) {
                "; " + pluralStringResource(R.plurals.conflict_folder_nested_overwrites, nestedOverwrites, nestedOverwrites)
            } else {
                ""
            }
    ConflictVerdict.IDENTICAL ->
        stringResource(R.string.conflict_identical)
    ConflictVerdict.DIFFERENT ->
        stringResource(R.string.conflict_different, formatBytes(c.sourceSize), formatBytes(c.destSize))
    ConflictVerdict.UNKNOWN ->
        stringResource(R.string.conflict_unverified, formatBytes(c.sourceSize), formatBytes(c.destSize))
}

/**
 * Whether [name] (trimmed) can be one entry's name in either file browser: never blank, never
 * a path separator ('/' or '\' — a backslash is a separator on the Windows-flavoured protocols
 * and must not smuggle a path into a rename), never the dot segments "." or "..", and never
 * longer than [MAX_ENTRY_NAME_BYTES] UTF-8 *bytes* (the entry-name limit of the filesystems
 * behind both browsers — counted in bytes, so a CJK name reaches it in a third of the
 * characters). Names that merely start with a dot (".hidden", "...") stay valid.
 */
internal fun isValidEntryName(name: String): Boolean {
    val trimmed = name.trim()
    return trimmed.isNotEmpty() && trimmed != "." && trimmed != ".." && '/' !in trimmed && '\\' !in trimmed &&
        trimmed.toByteArray(Charsets.UTF_8).size <= MAX_ENTRY_NAME_BYTES
}

/** The inline error for [isValidEntryName], or null when the name is acceptable (blank included: the confirm button's disabled state covers it). */
internal fun entryNameError(name: String): String? {
    if (name.isBlank() || isValidEntryName(name)) return null
    val bytes = name.trim().toByteArray(Charsets.UTF_8).size
    if (bytes > MAX_ENTRY_NAME_BYTES) {
        return "Names can't be longer than $MAX_ENTRY_NAME_BYTES bytes (this one is $bytes bytes)."
    }
    return "Names can't contain '/' or '\\', and can't be '.' or '..'."
}

/** Asks for the name of a new folder or file here; [onCreate] gets it, never blank and never an invalid entry name (see [isValidEntryName]). */
@Composable
private fun NewNameDialog(@StringRes title: Int, @StringRes label: Int, onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    SafeLaunchedEffect(Unit) { focus.requestFocus() }
    val valid = isValidEntryName(name)
    val nameError = entryNameError(name)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            OverflowDialogBody {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(label)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (valid) onCreate(name.trim()) }),
                    colors = omniTextFieldColors(),
                    isError = nameError != null,
                    supportingText = nameError?.let { message -> { Text(message) } },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
        },
        confirmButton = { Button(enabled = valid, onClick = { onCreate(name.trim()) }) { Text(stringResource(R.string.create)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A Files or share listing's sort fields ([SortMenu]) for [current], tagged [tagPrefix]. */
private fun fileSortFields(current: SftpSortOption, tagPrefix: String, onChoose: (SftpSortOption) -> Unit) = SortFields(
    fields = FileSortField.entries,
    choice = current.choice,
    naturalUp = FileSortField::naturalUp,
    label = { stringResource(it.label) },
    onChoose = { onChoose(it.field.option(it.direction)) },
    tag = { "$tagPrefix.${it.name.lowercase()}" },
)

/** A row's size: a file's own, or for a folder what its measurement says while folder sizes are shown. */
@Composable
private fun entrySize(file: SftpFile, sizes: FolderSizes?): String? {
    if (!file.isDirectory || sizes == null) return formatBytes(file.size)
    val size = sizes.of(file.name)
    val bytes = size?.bytes
    return when {
        bytes != null -> formatBytes(bytes).let { if (size.complete) it else stringResource(R.string.size_at_least, it) }
        size != null -> stringResource(R.string.size_unknown)
        file.name == sizes.current -> stringResource(R.string.size_measuring)
        sizes.state == FolderSizes.State.RUNNING && file.name in sizes.names -> stringResource(R.string.size_waiting)
        // A link (its contents are counted where they are), or a measurement that ended before this folder.
        else -> null
    }
}

/** How far the folder sizes are, and what everything in the folder adds up to. */
@Composable
private fun FolderSizesBar(sizes: FolderSizes, fileBytes: Long, onStop: () -> Unit, onMeasureAgain: () -> Unit) {
    val running = sizes.state == FolderSizes.State.RUNNING
    val done = sizes.measured.size
    val total = formatBytes(sizes.total(fileBytes))
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("sftp.folderSizes")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    when {
                        running -> stringResource(R.string.folder_sizes_so_far, total)
                        sizes.exact -> stringResource(R.string.folder_sizes_total, total)
                        else -> stringResource(R.string.folder_sizes_total_at_least, total)
                    },
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                )
                val detail = when {
                    running -> stringResource(R.string.folder_sizes_progress, (done + 1).coerceAtMost(sizes.names.size), sizes.names.size, sizes.current.orEmpty())
                    sizes.state == FolderSizes.State.DONE ->
                        sizes.measured.values.count { !it.complete }.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.folder_sizes_unread, it, it) }
                    else -> stringResource(R.string.folder_sizes_stopped, done, sizes.names.size)
                }
                if (detail != null) {
                    Text(detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                sizes.error?.let { Text(it, fontSize = 12.sp, color = OmniTheme.status.error) }
            }
            if (running) {
                TextButton(onClick = onStop, modifier = Modifier.testTag("sftp.folderSizes.stop")) { Text(stringResource(R.string.stop)) }
            } else if (sizes.names.isNotEmpty()) {
                TextButton(onClick = onMeasureAgain, modifier = Modifier.testTag("sftp.folderSizes.again")) { Text(stringResource(R.string.measure_again)) }
            }
        }
        if (running) {
            LinearProgressIndicator(progress = { done.toFloat() / sizes.names.size }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** What is selected, and what can be done with it. */
@Composable
internal fun SelectionBar(count: String, onClear: () -> Unit, moreTag: String, groups: List<MenuGroup>) {
    TitledShortcuts(groups, moreTag, titleWidth = 200.dp) {
        IconButton(onClick = onClear) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cancel_selection_2))
        }
        Text(count, fontFamily = OmniFonts.mono, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}
