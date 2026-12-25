package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SudoPasswordSource
import com.jetsetslow.omniterm.data.SudoPasswords
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The one rule for a host's sudo password: its own wins, else the profile it signs in with. And
 * that every use of it goes through that rule: a command that read the host's column itself would
 * quietly run without the profile's password.
 */
class SudoPasswordSourceTest {
    private val profile = CredentialProfileEntity(id = 7, profileName = "Admins", username = "ops", authType = "password", sudoPassword = "from-profile")
    private val linked = ServerEntity(id = 1, name = "nas", host = "nas.invalid", username = "", authType = "profile", authProfileId = 7)

    @Test
    fun theHostsOwnWinsThenTheProfilesThenNone() {
        assertEquals("from-host", SudoPasswords.of(linked.copy(sudoPassword = "from-host"), profile))
        assertEquals("from-profile", SudoPasswords.of(linked, profile))
        assertEquals("", SudoPasswords.of(linked, profile.copy(sudoPassword = null)))
        assertEquals("", SudoPasswords.of(linked, null))

        assertEquals(SudoPasswordSource.Host, SudoPasswords.source(linked.copy(sudoPassword = "from-host"), profile))
        assertEquals(SudoPasswordSource.Profile("Admins"), SudoPasswords.source(linked, profile))
        assertEquals(SudoPasswordSource.None, SudoPasswords.source(linked, profile.copy(sudoPassword = " ")))
        val unreadable = profile.copy(sudoPassword = null).apply { sudoPasswordUnreadable = true }
        assertEquals(SudoPasswordSource.Profile("Admins", unreadable = true), SudoPasswords.source(linked, unreadable))
    }

    @Test
    fun onlyTheProfileTheHostSignsInWithCounts() {
        assertEquals("", SudoPasswords.of(linked.copy(authProfileId = 8), profile))
        // A host switched to its own password can keep the old profile's id in its row.
        assertEquals("", SudoPasswords.of(linked.copy(authType = "password"), profile))
        assertEquals(SudoPasswordSource.None, SudoPasswords.source(linked.copy(authType = "key"), profile))
    }

    @Test
    fun nothingElseReadsAStoredSudoPassword() {
        val root = appSources()
        val reads = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val name = file.relativeTo(root).invariantSeparatorsPath
            stripComments(file.readText()).lineSequence().filter { Regex("""\.sudoPassword\b""").containsMatchIn(it) }.map { "$name: ${it.trim()}" }
        }.filterNot { read -> OWN_VALUE.any { read.startsWith(it) } }.toList()
        assertEquals("read it with AppRepository.sudoPasswordOf:\n${reads.joinToString("\n")}\n", emptyList<String>(), reads)
    }

    private companion object {
        /** Where the stored value itself is meant: encryption, the rule, the editors, backups. */
        val OWN_VALUE = listOf(
            "data/AppRepository.kt: ",
            "data/SudoPassword.kt: ",
            "data/Entities.kt: sudoPasswordUnreadable = ",
            "ui/AppUi.kt: val hasStoredSudoPassword = ",
            "ui/AppUi.kt: else -> serverToEdit?.sudoPassword ?: \"\"",
            "ui/ToolsScreen.kt: hasStored = !profile.sudoPassword.isNullOrEmpty()",
            "ui/AppViewModel.kt: put(\"sudoPassword\", s.sudoPassword)",
            "ui/AppViewModel.kt: put(\"sudoPassword\", p.sudoPassword)",
            "ui/AppViewModel.kt: jsonNullableString(o, \"sudoPassword\")",
            "ui/AppViewModel.kt: sudoPassword = newSudoPassword ?: original.sudoPassword",
        )
    }
}
