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
internal data class HostDraftProblem(val tab: HostEditorTab, val message: String, val stopsTest: Boolean = false)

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
    proxyPort: String,
): List<HostDraftProblem> = buildList {
    if (name.isBlank() || host.isBlank()) {
        add(HostDraftProblem(HostEditorTab.Connection, "Name and host are required.", stopsTest = host.isBlank()))
    }
    portError(port)?.let { add(HostDraftProblem(HostEditorTab.Connection, "SSH port: $it", stopsTest = true)) }
    if (authType != "profile" && user.isBlank()) add(HostDraftProblem(HostEditorTab.Credentials, "SSH username is required."))
    if (authType == "profile" && profileId == null) add(HostDraftProblem(HostEditorTab.Credentials, "Select a credential profile."))
    if (authType == "key" && keyAlias.isBlank()) add(HostDraftProblem(HostEditorTab.Credentials, "Select a key."))
    if (proxyType != "none" && proxyPort.isNotBlank()) {
        portError(proxyPort)?.let { add(HostDraftProblem(HostEditorTab.Advanced, "Proxy port: $it", stopsTest = true)) }
    }
}

/** The port of a draft that [hostDraftProblems] passed. */
internal fun checkedPort(text: String): Int = text.trim().toInt()

/** A proxy port that [hostDraftProblems] passed: 0, the proxy type's default, when left blank. */
internal fun checkedProxyPort(text: String): Int = text.trim().toIntOrNull() ?: 0
