package com.jetsetslow.omniterm.data.ssh

/** One question a host asks during keyboard-interactive sign-in; [echo] false hides the answer as it is typed. */
data class AuthPrompt(val text: String, val echo: Boolean)

/** A host's keyboard-interactive questions: a one-time code, a security key's touch prompt, a new password. */
data class InteractiveAuthRequest(
    val destination: String,
    val name: String,
    val instruction: String,
    val prompts: List<AuthPrompt>,
)

/**
 * Asks the user a host's sign-in questions, for connections the user started (a terminal, Test
 * connection, browsing files). Returns the answers in order, or null when the user cancelled.
 *
 * Background work (Monitor, Containers, the status checks) passes none: it must never stop to ask,
 * so a host that wants an answer fails fast with [NEEDS_INTERACTIVE_AUTH] instead.
 */
fun interface InteractiveAuth {
    suspend fun answer(request: InteractiveAuthRequest): List<String>?

    /** Has the user's security key sign [request]; null when the user cancelled or nobody can ask. */
    suspend fun signWithSecurityKey(request: SecurityKeySignRequest): SecurityKeyAssertion? = null
}
