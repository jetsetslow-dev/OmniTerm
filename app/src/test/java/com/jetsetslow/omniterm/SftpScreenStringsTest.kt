package com.jetsetslow.omniterm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OC-U2-files-8: the files UI's newer user-visible strings live in strings.xml (localised,
 * plural-aware) instead of hard-coded literals in SftpScreen.kt.
 */
class SftpScreenStringsTest {

    private val mainRoot = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private val sftpScreen = File(mainRoot, "java/com/jetsetslow/omniterm/ui/SftpScreen.kt").readText()
    private val stringsXml = File(mainRoot, "res/values/strings.xml").readText()

    @Test
    fun nestedOverwriteWarningUsesPluralsFromStringsXml() {
        assertFalse("no hard-coded overwrite warning left", sftpScreen.contains("\$count file(s) inside"))
        assertTrue(stringsXml.contains("name=\"nested_overwrite_files_inside\""))
        assertTrue(stringsXml.contains("name=\"nested_overwrite_at_least\""))
        assertTrue(sftpScreen.contains("R.plurals.nested_overwrite_files_inside"))
        assertTrue(sftpScreen.contains("R.plurals.nested_overwrite_at_least"))
    }

    @Test
    fun sshKeyProfileRefusalUsesStringsXml() {
        assertFalse(
            "no hard-coded SSH-key refusal left",
            sftpScreen.contains("SSH key profiles can only be used for SFTP shares."),
        )
        assertTrue(stringsXml.contains("name=\"ssh_key_profiles_sftp_shares_only\""))
        assertTrue(stringsXml.contains("SSH key profiles can only be used for SFTP shares."))
        assertTrue(sftpScreen.contains("R.string.ssh_key_profiles_sftp_shares_only"))
    }

    @Test
    fun savingLabelUsesTheSharedSavingString() {
        assertFalse("no hard-coded Saving… literal left", sftpScreen.contains("\"Saving…\""))
        assertTrue(sftpScreen.contains("R.string.saving"))
    }
}
