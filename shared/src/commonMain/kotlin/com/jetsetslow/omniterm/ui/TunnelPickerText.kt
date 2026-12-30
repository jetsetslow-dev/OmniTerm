package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.tunnel.TunnelRules
import com.jetsetslow.omniterm.text.TextIds as R

/** What [VpnTunnelPicker] says, in a host's words or a network share's. */
data class TunnelPickerText(
    val noneSetUp: Int,
    val directHelp: Int,
    val neverDirect: Int,
    val directOnWifi: Int,
    val addressHelp: Int,
    val accessChoose: Int,
) {
    companion object {
        val HOST = TunnelPickerText(
            R.string.vpn_host_none_set_up, R.string.vpn_host_direct_help, R.string.vpn_host_never_direct,
            R.string.vpn_host_direct_on_wifi, R.string.vpn_host_address_help, R.string.vpn_access_host_choose,
        )
        val SHARE = TunnelPickerText(
            R.string.vpn_share_none_set_up, R.string.vpn_share_direct_help, R.string.vpn_share_never_direct,
            R.string.vpn_share_direct_on_wifi, R.string.vpn_share_address_help, R.string.vpn_access_share_choose,
        )
    }
}

/**
 * Why a host or share draft cannot be saved with the Access tunnel picked, whose [hostnames] these are
 * (null when it is not one, or they are not read yet): it names none of them. Null too when it starts
 * at a proxy or jump host ([viaHop]), whose name, not its own, is what goes through Access.
 */
fun accessProblem(
    hostnames: List<String>?, ownAddress: String, tunnelHost: String, text: TunnelPickerText, viaHop: Boolean = false,
): UiText? = when {
    hostnames == null || viaHop || TunnelRules.accessHostFor(hostnames, ownAddress, tunnelHost) != null -> null
    hostnames.isEmpty() -> UiText.Res(R.string.vpn_access_no_hostname)
    tunnelHost.isNotBlank() -> UiText.Res(R.string.vpn_access_not_listed, listOf(tunnelHost.trim()))
    else -> UiText.Res(text.accessChoose)
}
