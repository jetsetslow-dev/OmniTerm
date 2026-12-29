package com.jetsetslow.omniterm.data.ssh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class HostKeyApprovalRequest(
    val host: String,
    val keyType: String,
    val fingerprint: String,
    val deferred: CompletableDeferred<Boolean>,
) {
    /** Where the question is; its time limit starts again with each phase but [HostKeyQuestionPhase.WAITING]. */
    val phase: StateFlow<HostKeyQuestionPhase> get() = currentPhase
    internal val currentPhase = MutableStateFlow(HostKeyQuestionPhase.ASKED)
}

enum class HostKeyQuestionPhase {
    /** Handed to the UI, which has not taken it yet. The limit runs, in case it never does. */
    ASKED,

    /** Behind another question, where nobody can see it. The limit is on hold. */
    WAITING,

    /** On screen. The limit runs. */
    SHOWN,
}
