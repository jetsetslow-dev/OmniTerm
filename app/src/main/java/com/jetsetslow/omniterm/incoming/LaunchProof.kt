package com.jetsetslow.omniterm.incoming

import android.content.Context
import android.content.Intent
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Tells OmniTerm's own shortcuts and widgets from any other app that starts [com.jetsetslow.omniterm.MainActivity].
 * That activity is exported, and saved hosts have small numbers: without this, another app could make
 * OmniTerm connect to one of them. Ours carry a random value made on this phone; without it OmniTerm asks first.
 */
object LaunchProof {
    private const val EXTRA = "com.jetsetslow.omniterm.extra.LAUNCH_PROOF"
    private const val PREFS = "launch_proof"
    private const val KEY = "value"

    @Synchronized
    private fun value(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getString(KEY, null) ?: ByteArray(32).also(SecureRandom()::nextBytes)
            .joinToString("") { "%02x".format(it) }
            .also { prefs.edit().putString(KEY, it).apply() }
    }

    fun addTo(context: Context, intent: Intent): Intent = intent.putExtra(EXTRA, value(context))

    fun isOn(context: Context, intent: Intent): Boolean {
        val carried = intent.getStringExtra(EXTRA) ?: return false
        return MessageDigest.isEqual(carried.toByteArray(), value(context).toByteArray())
    }

    fun consume(intent: Intent) = intent.removeExtra(EXTRA)
}
