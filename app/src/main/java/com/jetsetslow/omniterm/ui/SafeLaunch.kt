package com.jetsetslow.omniterm.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.StringRes
import com.jetsetslow.omniterm.R

/**
 * Opens what this launcher asks Android for (a file picker, a folder picker, a save dialog). A
 * phone with no app for it (some TV, car and work-profile builds have no documents app) threw
 * ActivityNotFoundException and ended the app; now it says so in a short message, [noApp], and
 * returns false. True when Android took the request.
 */
fun <I> ActivityResultLauncher<I>.launchOrTell(
    input: I,
    context: Context,
    @StringRes noApp: Int = R.string.no_app_opens_files,
): Boolean = try {
    launch(input)
    true
} catch (_: ActivityNotFoundException) {
    Toast.makeText(context, context.getString(noApp), Toast.LENGTH_LONG).show()
    false
}
