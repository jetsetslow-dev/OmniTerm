package com.jetsetslow.omniterm.ui

import androidx.annotation.StringRes
import com.jetsetslow.omniterm.R

/** The host editor's tabs, in their order. */
internal enum class HostEditorTab(@StringRes val label: Int) {
    Connection(R.string.connection),
    Credentials(R.string.credentials),
    Advanced(R.string.advanced),
}

/**
 * Something that stops a host draft being saved: what is wrong, the tab its field is on, and whether
 * a Test of the draft could still run (it cannot without an address or with a port out of range).
 */
internal data class HostDraftProblem(val tab: HostEditorTab, val message: UiText, val stopsTest: Boolean = false)

/**
 * Everything wrong with a host draft, in tab order. Save refuses while any is left and opens the
 * first one's tab; switching tabs runs the same check and marks a tab left with a problem. Only Next
 * checked before, and the port only when leaving Credentials: jumping to Advanced and saving kept a
 * port of 70000, and a number too long to read was saved as 22.
 */
internal fun hostDraftProblems(
    name: String,
    host: String,
    port: String,
    user: String,
    authType: String,
    profileId: Int?,
    keyAlias: String,
    proxyType: String,
    proxyHost: String,
    proxyPort: String,
    // Why the Cloudflare Access tunnel picked cannot be used as the draft stands ([accessProblem]).
    accessProblem: UiText? = null,
): List<HostDraftProblem> = buildList {
    if (name.isBlank() || host.isBlank()) {
        add(HostDraftProblem(HostEditorTab.Connection, UiText.Res(R.string.host_draft_name_and_host), stopsTest = host.isBlank()))
    }
    if (host.isNotBlank() && host.trim().any { it.isWhitespace() }) {
        add(HostDraftProblem(HostEditorTab.Connection, UiText.Res(R.string.host_draft_host_whitespace), stopsTest = true))
    }
    portError(port)?.let { add(HostDraftProblem(HostEditorTab.Connection, UiText.Res(R.string.host_draft_ssh_port, listOf(it)), stopsTest = true)) }
    if (authType != "profile" && user.isBlank()) add(HostDraftProblem(HostEditorTab.Credentials, UiText.Res(R.string.host_draft_user_required)))
    if (authType == "profile" && profileId == null) add(HostDraftProblem(HostEditorTab.Credentials, UiText.Res(R.string.host_draft_profile_required)))
    if (authType == "key" && keyAlias.isBlank()) add(HostDraftProblem(HostEditorTab.Credentials, UiText.Res(R.string.host_draft_key_required)))
    accessProblem?.let { add(HostDraftProblem(HostEditorTab.Advanced, it, stopsTest = true)) }
    if (proxyType != "none") {
        // A named proxy with no host or port used to save and then dial directly, silently
        // bypassing the proxy the user asked for (and Test Connection passed over the direct
        // route). Require both, as Quick Connect does.
        if (proxyHost.isBlank()) {
            add(HostDraftProblem(HostEditorTab.Advanced, UiText.Res(R.string.host_draft_proxy_host_required), stopsTest = true))
        } else if (proxyHost.trim().any { it.isWhitespace() }) {
            add(HostDraftProblem(HostEditorTab.Advanced, UiText.Res(R.string.host_draft_proxy_host_whitespace), stopsTest = true))
        }
        portError(proxyPort)?.let { add(HostDraftProblem(HostEditorTab.Advanced, UiText.Res(R.string.host_draft_proxy_port, listOf(it)), stopsTest = true)) }
    }
}

/** The port of a draft that [hostDraftProblems] passed. */
internal fun checkedPort(text: String): Int = text.trim().toInt()

/** A proxy port that [hostDraftProblems] passed, or 0 when no proxy is used. */
internal fun checkedProxyPort(text: String): Int = text.trim().toIntOrNull() ?: 0
