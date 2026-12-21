package com.jetsetslow.omniterm.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.WolTargetEntity

/** The saved Wake-on-LAN target for [server]: the one whose address is the host's address. */
internal fun wolTargetFor(server: ServerEntity, targets: List<WolTargetEntity>): WolTargetEntity? =
    targets.firstOrNull { it.ipAddress.isNotBlank() && it.ipAddress.trim().equals(server.host.trim(), ignoreCase = true) }

internal sealed interface HostWolMenuAction {
    data class Wake(val target: WolTargetEntity) : HostWolMenuAction
    data object SetUp : HostWolMenuAction
}

internal fun hostWolMenuAction(server: ServerEntity, targets: List<WolTargetEntity>): HostWolMenuAction =
    wolTargetFor(server, targets)?.let { HostWolMenuAction.Wake(it) } ?: HostWolMenuAction.SetUp

/**
 * Asks before sending [target] a magic packet, then says whether it went out. The one wake flow,
 * used by Tools → Network tools → Wake-on-LAN and by an offline host's card.
 */
fun confirmAndWake(confirm: ConfirmController, viewModel: AppViewModel, target: WolTargetEntity, context: Context) {
    confirm.ask(
        confirm.str(R.string.send_wake_packet),
        confirm.str(R.string.send_a_wake_on_lan_magic, target.name, target.macAddress),
        confirmLabel = confirm.str(R.string.wake),
    ) {
        viewModel.triggerWol(target, onResult = { sent ->
            Toast.makeText(
                context,
                context.getString(if (sent) R.string.magic_packet_sent_to else R.string.failed_to_send_magic_packet_to, target.name),
                Toast.LENGTH_SHORT,
            ).show()
        }, onBusy = { busyWith ->
            Toast.makeText(
                context,
                context.getString(R.string.wol_already_sending_to, busyWith),
                Toast.LENGTH_SHORT,
            ).show()
        })
    }
}

/**
 * The quick wake action of an offline host's card: Wake when the host has a saved target, through
 * the same flow as its action sheet, or, with [offerSetUp], the way to set one up.
 */
@Composable
internal fun HostWakeButton(
    viewModel: AppViewModel,
    server: ServerEntity,
    targets: List<WolTargetEntity>,
    confirm: ConfirmController,
    offerSetUp: Boolean = false,
) {
    val context = LocalContext.current
    when (val action = hostWolMenuAction(server, targets)) {
        is HostWolMenuAction.Wake -> OmniActionButton(
            label = stringResource(R.string.wake_2),
            onClick = { confirmAndWake(confirm, viewModel, action.target, context) },
            containerColor = OmniTheme.status.ok,
            small = true,
            modifier = Modifier.testTag("server.wake.${server.id}"),
        )
        HostWolMenuAction.SetUp -> if (offerSetUp) OmniActionButton(
            label = stringResource(R.string.set_up_wake_on_lan),
            onClick = { viewModel.beginWolSetupForHost(server) },
            role = OmniButtonRole.Text,
            small = true,
            modifier = Modifier.testTag("server.wolSetup.${server.id}"),
        )
    }
}

/** What a card says while its host is checked: after a wake packet, that the check follows the wake. */
@Composable
internal fun hostCheckingText(viewModel: AppViewModel, serverId: Int): String =
    stringResource(if (serverId in viewModel.wakingHosts) R.string.wake_sent_checking else R.string.checking_host)

/** Above an offline host's buttons after a wake packet, until the host answers or the checks end. */
@Composable
internal fun HostWakeNote(viewModel: AppViewModel, serverId: Int) {
    if (serverId in viewModel.wakingHosts) {
        Text(stringResource(R.string.wake_sent_checking), fontSize = 12.sp, color = OmniTheme.status.info)
    }
}
