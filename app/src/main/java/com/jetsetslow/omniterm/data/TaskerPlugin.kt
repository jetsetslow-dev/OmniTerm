package com.jetsetslow.omniterm.data

import android.os.Bundle

/**
 * The Locale and Tasker plug-in protocol, from their published pages.
 *
 * Credit: the Tasker plug-in protocol is from Tasker's plug-in pages (tasker.joaoapps.com/plugins.html)
 * and the Locale plug-in spec (twofortyfouram/android-monorepo, Apache-2.0); the protocol's names
 * are implemented from those pages, no code is copied.
 */
object TaskerPlugin {
    const val ACTION_EDIT_SETTING = "com.twofortyfouram.locale.intent.action.EDIT_SETTING"
    const val ACTION_FIRE_SETTING = "com.twofortyfouram.locale.intent.action.FIRE_SETTING"
    const val EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE"
    const val EXTRA_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB"

    private const val TASKER = "net.dinglisch.android.tasker"
    const val EXTRA_COMPLETION_INTENT = "$TASKER.extras.COMPLETION_INTENT"
    const val EXTRA_RESULT_CODE = "$TASKER.extras.RESULT_CODE"
    const val EXTRA_VARIABLES = "$TASKER.extras.VARIABLES"
    const val EXTRA_REQUESTED_TIMEOUT = "$TASKER.extras.REQUESTED_TIMEOUT"
    const val EXTRA_HOST_CAPABILITIES = "$TASKER.extras.HOST_CAPABILITIES"
    const val EXTRA_RELEVANT_VARIABLES = "$TASKER.RELEVANT_VARIABLES"
    /** The host waits for [EXTRA_COMPLETION_INTENT]. */
    const val CAPABILITY_SYNCHRONOUS = 32
    const val CAPABILITY_RELEVANT_VARIABLES = 16

    /** The fire broadcast's result code meaning "the result follows on the completion intent". */
    const val RESULT_PENDING = 3
    const val RESULT_OK = -1
    const val RESULT_FAILED = 2

    // Ours, inside the plug-in bundle.
    const val BUNDLE_TOKEN = "com.jetsetslow.omniterm.bundle.TOKEN"
    const val BUNDLE_VERSION = "com.jetsetslow.omniterm.bundle.VERSION"
    const val BUNDLE_VERSION_CURRENT = 1

    const val VAR_OUTPUT = "%output"
    const val VAR_EXIT = "%exit"
    const val VAR_FAILED_HOSTS = "%failed_hosts"
    const val VAR_ERRMSG = "%errmsg"

    /** The token a plug-in bundle carries, or null when it is not one of ours. */
    fun tokenFrom(bundle: Bundle?): String? =
        runCatching { bundle?.getString(BUNDLE_TOKEN) }.getOrNull()?.takeIf(Automation::looksLikeToken)

    fun bundleFor(token: String): Bundle = Bundle().apply {
        putString(BUNDLE_TOKEN, token)
        putInt(BUNDLE_VERSION, BUNDLE_VERSION_CURRENT)
    }

    /** Tasker's variables for [result]; %errmsg only on failure, as Tasker expects. */
    fun variables(result: Automation.RunResult): Bundle = Bundle().apply {
        putString(VAR_OUTPUT, result.combinedOutput())
        putString(VAR_EXIT, result.exit.toString())
        putString(VAR_FAILED_HOSTS, result.failed.joinToString(",") { it.name })
        result.errorMessage?.takeUnless { result.succeeded }?.let { putString(VAR_ERRMSG, it) }
    }
}
