package com.jetsetslow.omniterm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The Settings screen changes nothing before Save: a setting is a draft that only `applyDrafts()`
 * stores. The background checks switch once stored itself on the tap, past Cancel.
 */
class SettingsWaitForSaveGuardTest {

    /** What the screen does at once: the app lock's own dialogs, which have their own Save, and "Lock now". */
    private val atOnce = setOf("launchReplaceUnreadablePin", "lockApp", "savePinConfiguration", "settingsDirty")

    @Test
    fun onlySaveStoresASetting() {
        val view = stripComments(File(appSources(), "ui/ToolsScreen.kt").readText())
            .substringAfter("fun SettingsToolView(").substringBefore("\n}\n")
        val apply = view.substringAfter("    fun applyDrafts() {").substringBefore("\n    }\n")
        assertTrue("applyDrafts() stores the drafts", "viewModel.setBackgroundChecks(" in apply && apply.length < view.length / 2)

        val changes = Regex("""viewModel(?:\.(\w+)(?:\(|\s*=(?!=))|::(\w+))""")
        val found = changes.findAll(view.replace(apply, "")).map { it.groupValues[1] + it.groupValues[2] }.toSet()
        assertEquals("a setting is stored in applyDrafts(), on Save", atOnce, found)
    }
}
