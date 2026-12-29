package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.automation.AlertRunbooks
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.carryUnreadableFlagFrom
import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.data.PhoneEndpointChecks
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.shares.MAX_ENTRY_NAME_BYTES
import com.jetsetslow.omniterm.data.shares.commitBackupDestName
import com.jetsetslow.omniterm.data.shares.commitBackupSiblingName
import com.jetsetslow.omniterm.data.shares.decodeBase64Strict
import com.jetsetslow.omniterm.data.shares.decodeUtf8Strict
import com.jetsetslow.omniterm.data.shares.editorOpenRefusal
import com.jetsetslow.omniterm.data.shares.isCommitBackupName
import com.jetsetslow.omniterm.data.shares.stagedSiblingName
import com.jetsetslow.omniterm.data.shares.staleStagedFilePaths
import com.jetsetslow.omniterm.data.ssh.SESSION_POOL_IDLE_TTL_MS
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshSessionPool
import com.jetsetslow.omniterm.ui.sftpFindSearchScript
import com.jcraft.jsch.Session
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The c13 logic/data audit fixes that need no Android runtime: backup-name byte budgets,
 * strict sudo-edit decoding, the null-boot cooldown boundary, endpoint budgets, the pool
 * sweep throttle, copy() flag preservation, and the generated shell scripts executed under
 * a real `sh`.
 */
class C13LogicDataFixesTest {

    // ── P1-2: commit-backup names on long destinations ─────────────────────────────────────

    @Test
    fun commitBackupNameKeepsItsMarkerOnALongCjkDestination() {
        // 66 CJK chars = 198 UTF-8 bytes: the old construction (stagedSiblingName of
        // "<dest>.previous") truncated over ~194 bytes and ate the ".previous" marker, so
        // the only copy of the file looked like an ordinary staging file to the janitor.
        val dest = "界".repeat(66)
        assertEquals(198, dest.toByteArray(Charsets.UTF_8).size)
        val backup = commitBackupSiblingName(dest, "u".repeat(36))
        assertTrue("backup fits the entry budget: ${backup.toByteArray(Charsets.UTF_8).size}", backup.toByteArray(Charsets.UTF_8).size <= MAX_ENTRY_NAME_BYTES)
        assertTrue("backup is recognised as a commit backup", isCommitBackupName(backup))
        // Recovery parses back exactly the destination embedded in the name (truncated to
        // the reserved budget: 255 - 1 - 9 (.previous) - 51 (marker+uuid) = 194 bytes,
        // 64 whole CJK chars), deterministically — never a name with the marker eaten.
        assertEquals("界".repeat(64), commitBackupDestName(backup))
        // The janitor never sweeps it, however old.
        val entry = SftpFile(backup, false, 10L, "", modTimeSeconds = 1L)
        assertEquals(emptyList<String>(), staleStagedFilePaths("/d", listOf(entry), nowMs = 9_999_999_999L))
    }

    @Test
    fun commitBackupNameIsExactWhenTheDestinationFitsAndCappedAt255Ascii() {
        val dest = "界".repeat(60) + ".txt" // 184 bytes: fits with marker intact, round-trips exactly.
        val backup = commitBackupSiblingName(dest, "u".repeat(36))
        assertEquals(dest, commitBackupDestName(backup))
        assertTrue(isCommitBackupName(backup))

        val ascii255 = "a".repeat(255)
        val cappedBackup = commitBackupSiblingName(ascii255, "u".repeat(36))
        assertTrue(cappedBackup.toByteArray(Charsets.UTF_8).size <= MAX_ENTRY_NAME_BYTES)
        assertTrue(isCommitBackupName(cappedBackup))
        // And the plain staging name still caps at 255 for an exact-255 destination.
        val staged = stagedSiblingName(ascii255, "u".repeat(36))
        assertTrue(staged.toByteArray(Charsets.UTF_8).size <= MAX_ENTRY_NAME_BYTES)
        assertFalse(isCommitBackupName(staged))
    }

    // ── P1-6: strict base64 sudo-editor bytes ──────────────────────────────────────────────

    @Test
    fun sudoEditorBytesAreJudgedStrictlyNotLossily() {
        // Latin-1 payload (0xE9 alone is invalid UTF-8): the old lossy String decode made it
        // "valid text" and the editor wrote replacement characters back over the file.
        val latin1 = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x0A)
        val encoded = java.util.Base64.getEncoder().encodeToString(latin1)
        val decoded = decodeBase64Strict(encoded)
        assertArrayEquals(latin1, decoded)
        assertTrue(editorOpenRefusal(decoded!!) != null)
        runCatching { decodeUtf8Strict(decoded) }.exceptionOrNull().let {
            assertTrue("strict decode refuses Latin-1: $it", it is java.io.IOException)
        }

        // Valid UTF-8 (with CJK) decodes and opens.
        val text = "café 界\n".repeat(20)
        val valid = decodeBase64Strict(java.util.Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8)))
        assertEquals(text, decodeUtf8Strict(valid!!))
        assertNull(editorOpenRefusal(valid))

        // Binary NUL refuses at the byte check, before any decode.
        val withNul = decodeBase64Strict(java.util.Base64.getEncoder().encodeToString(byteArrayOf(0x61, 0x00, 0x62)))
        assertTrue(editorOpenRefusal(withNul!!) != null)

        // Not base64 at all refuses to decode (null), never a lossy fallback.
        assertNull(decodeBase64Strict("not base64!!"))
        assertNull(decodeBase64Strict("abc")) // unpadded length
        // Line-wrapped encoder output (the host's base64) is accepted.
        val wrapped = java.util.Base64.getMimeEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
        assertArrayEquals(text.toByteArray(Charsets.UTF_8), decodeBase64Strict(wrapped))
    }

    @Test
    fun sudoBase64MissingMarkerIsDetectedBeforeDecoding() {
        val out = "sudo lecture\n${RemoteCommands.SUDO_OUTPUT_MARKER}\n${RemoteCommands.SUDO_BASE64_MISSING_MARKER}\n"
        val payload = com.jetsetslow.omniterm.data.RemoteParsers.parseSudoRead(out)
        assertTrue(payload!!.startsWith(RemoteCommands.SUDO_BASE64_MISSING_MARKER))
    }

    // ── Runbook cooldown boots: null == null, regressed elapsed lapses ─────────────────────

    @Test
    fun nullBootCountMatchesItselfAndOnlyItself() {
        assertTrue(AlertRunbooks.sameBoot(null, null))
        assertFalse(AlertRunbooks.sameBoot(null, 4))
        assertFalse(AlertRunbooks.sameBoot(4, null))
        assertFalse(AlertRunbooks.sameBoot(4, 5))
        assertTrue(AlertRunbooks.sameBoot(4, 4))
        // A stamp persisted with unknown boot (b-1) decodes to null: it matches a later
        // unknown boot, and the elapsed-regression guard (cooldownActive) lapses it across
        // an unreported reboot instead.
        val decoded = AlertRunbooks.decodeCooldowns("1:2:e5000b-1")
        assertEquals(null, decoded[1 to 2]?.bootCount)
        assertTrue(AlertRunbooks.sameBoot(decoded[1 to 2]?.bootCount, null))
        assertFalse(AlertRunbooks.cooldownActive(decoded[1 to 2]!!, elapsedNowMs = 4_000L, currentBoot = null))
        assertTrue(AlertRunbooks.cooldownActive(decoded[1 to 2]!!, elapsedNowMs = 5_000L, currentBoot = null))
        assertTrue(AlertRunbooks.sameBoot(AlertRunbooks.decodeCooldowns("1:2:e5000b7")[1 to 2]?.bootCount, 7))
    }

    // ── P2-14: endpoint budgets ─────────────────────────────────────────────────────────────

    private fun withLookup(lookup: (String) -> InetAddress?, block: () -> Unit) {
        val original = PhoneEndpointChecks.addressLookup
        PhoneEndpointChecks.addressLookup = lookup
        try {
            block()
        } finally {
            PhoneEndpointChecks.addressLookup = original
        }
    }

    @Test
    fun malformedColonHostGoesThroughTheBoundedResolverNotALiteralParse() {
        // "host:port"-shaped colon text used to count as an IPv6 literal (any ':') and skip
        // the resolver. Now only a syntactically valid IPv6 literal does; anything else is
        // resolved through the (seamed, here) bounded lookup.
        withLookup({ InetAddress.getByName("127.0.0.1") }) {
            assertEquals("127.0.0.1", PhoneEndpointChecks.resolveBounded("not:a:valid:::ip", 5_000)?.hostAddress)
            assertEquals("127.0.0.1", PhoneEndpointChecks.resolveBounded("example.com:443", 5_000)?.hostAddress)
            // Genuine literals still resolve locally, even with a 1 ms budget.
            assertTrue(PhoneEndpointChecks.resolveBounded("::1", 1)?.isLoopbackAddress == true)
            assertEquals("127.0.0.1", PhoneEndpointChecks.resolveBounded("127.0.0.1", 1)?.hostAddress)
        }
    }

    @Test
    fun resolveAndConnectShareOneDeadline() {
        // The resolver burns 200 ms of a 400 ms budget; the connect to an unroutable address
        // must get only the remainder, so the whole check lands near 400 ms, not 200 + 400.
        withLookup({
            Thread.sleep(200)
            InetAddress.getByName("10.255.255.1")
        }) {
            val started = System.nanoTime()
            PhoneEndpointChecks.connect("slow.example", 65000, timeoutMs = 400)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("resolve+connect took ${elapsedMs}ms for a 400ms budget", elapsedMs < 700)
        }
    }

    @Test
    fun resolverPoolStaysBoundedUnderStuckLookups() {
        val release = CountDownLatch(1)
        withLookup({
            var released = false
            while (!released) {
                try {
                    if (release.await(50, TimeUnit.MILLISECONDS)) released = true
                } catch (e: InterruptedException) {
                    // A blackhole resolver ignores interruption (as the JDK's does): stay stuck.
                }
            }
            InetAddress.getByName("127.0.0.1")
        }) {
            try {
                // Far more stuck lookups than the pool has workers: excess fails fast (null
                // within its own timeout) instead of growing threads without limit.
                repeat(PhoneEndpointChecks.MAX_LOOKUP_THREADS * 3) {
                    assertNull(PhoneEndpointChecks.resolveBounded("blackhole.invalid", 60))
                }
                // Count THIS pool instance only: a full-suite JVM also hosts the copies other
                // Robolectric sandbox classloaders loaded, each with its own bounded pool whose
                // threads carry that copy's prefix. The bare shared name summed them all (18
                // against a cap of 8) although no single pool — the production bound — exceeded it.
                val resolverThreads = Thread.getAllStackTraces().keys.count {
                    it.name.startsWith(PhoneEndpointChecks.resolverThreadNamePrefix)
                }
                assertTrue(
                    "resolver threads $resolverThreads exceed the cap ${PhoneEndpointChecks.MAX_LOOKUP_THREADS}",
                    resolverThreads <= PhoneEndpointChecks.MAX_LOOKUP_THREADS,
                )
            } finally {
                release.countDown()
            }
        }
    }

    // ── 22b: pool sweep throttle ────────────────────────────────────────────────────────────

    @Test
    fun poolSweepIsThrottledBetweenRuns() {
        val pool = SshSessionPool(connectTimeoutMs = 1_000)
        fun session(): Session = mockk<Session>(relaxed = true).also { every { it.isConnected } returns true }
        fun creds(host: String) = SshCredentials(host = host, port = 22, username = "user", password = "pw")

        val first = session()
        val firstLease = pool.adopt(creds("one.example"), first)!!
        firstLease.close()
        val farFuture = System.currentTimeMillis() + SESSION_POOL_IDLE_TTL_MS + 60_000
        pool.sweepIdle(nowMs = farFuture)
        verify(exactly = 1) { first.disconnect() }

        // A second session adopted now is past TTL by farFuture+1s, but the sweep is throttled
        // (30 s minimum interval): that call must not scan, let alone evict.
        val second = session()
        val secondLease = pool.adopt(creds("two.example"), second)!!
        secondLease.close()
        pool.sweepIdle(nowMs = farFuture + 1_000)
        verify(exactly = 0) { second.disconnect() }

        // Past the throttle interval the sweep runs again and evicts it.
        pool.sweepIdle(nowMs = farFuture + 31_000)
        verify(exactly = 1) { second.disconnect() }
    }

    // ── 22e: @Ignore unreadable flags survive copy() ───────────────────────────────────────

    @Test
    fun unreadableFlagSurvivesCopyOnlyViaTheCarryHelperAtCopySites() {
        // The generated data-class copy resets the @Ignore body flag (by design — the sole
        // copy owner); sites that copy a flagged entity re-carry it explicitly.
        val server = ServerEntity(name = "h", host = "h", username = "u", authPassword = null)
            .apply { authPasswordUnreadable = true }
        assertFalse("plain copy() drops the body flag", server.copy(name = "renamed").authPasswordUnreadable)
        assertTrue(server.copy(name = "renamed").carryUnreadableFlagFrom(server).authPasswordUnreadable)
        assertTrue(com.jetsetslow.omniterm.ui.BulkHostEdit(groupName = "Work").applyTo(server).authPasswordUnreadable)
        // A credential-changing bulk edit replaces the password: the flag must not carry.
        assertFalse(
            com.jetsetslow.omniterm.ui.BulkHostEdit(credentialKeyAlias = "main-key").applyTo(server).authPasswordUnreadable,
        )
        assertFalse(
            "a newly typed password is readable by construction",
            server.copy(authPassword = "typed").carryUnreadableFlagFrom(server).authPasswordUnreadable,
        )

        val profile = CredentialProfileEntity(profileName = "p", username = "u", authType = "password", password = null)
            .apply { passwordUnreadable = true }
        assertFalse(profile.copy(profileName = "q").passwordUnreadable)
        assertTrue(profile.copy(profileName = "q").carryUnreadableFlagFrom(profile).passwordUnreadable)
        assertFalse(profile.copy(password = "typed").carryUnreadableFlagFrom(profile).passwordUnreadable)
        profile.sudoPasswordUnreadable = true
        assertTrue(profile.copy(profileName = "q").carryUnreadableFlagFrom(profile).sudoPasswordUnreadable)
        assertFalse(profile.copy(sudoPassword = "typed").carryUnreadableFlagFrom(profile).sudoPasswordUnreadable)
        assertNotEquals(server.copy(name = "x"), server.copy(name = "y"))
    }

    // ── P2-11 + P1-1(c): generated scripts under a real sh ─────────────────────────────────

    private fun shAvailable(): Boolean = TestShell.sh != null &&
        TestShell.run("command -v find >/dev/null && command -v python3 >/dev/null").exit == 0

    private fun runSh(script: String, dir: File, env: Map<String, String> = emptyMap()): Pair<Int, String> {
        // Absolute sh: a child PATH override (the missing-python3 test) must not hide the shell.
        val pb = ProcessBuilder(TestShell.sh!!.absolutePath, "-c", script).directory(dir).redirectErrorStream(true)
        pb.environment().putAll(env)
        val process = pb.start()
        val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
        return process.waitFor() to out
    }

    @Test
    fun findSearchScriptRunsUnderDashAndTagsHits() {
        assumeTrue("needs sh, find and python3", shAvailable())
        val base = Files.createTempDirectory("findsearch").toFile()
        File(base, "plain.txt").writeText("x")
        File(base, "with space.txt").writeText("x")
        File(base, "sub dir").mkdir()
        File(base, "sub dir/nested.txt").writeText("x")
        File(base, "line\nbreak.txt").writeText("x")
        val script = sftpFindSearchScript(base.absolutePath, "*.txt")
        val (exit, out) = runSh(script, base)
        assertEquals("script failed: $out", 0, exit)
        // Records carry base64 path bytes (b64:) so non-UTF-8 names survive the exec channel;
        // decode them back here to assert the paths themselves.
        fun decode(record: String): String {
            val payload = record.substringAfter('\t')
            return if (payload.startsWith("b64:")) {
                java.util.Base64.getDecoder().decode(payload.removePrefix("b64:")).toString(Charsets.UTF_8)
            } else {
                payload
            }
        }
        val hits = out.split('\u0000').filter { it.isNotEmpty() }
        val decodedHits = hits.map { it.substringBefore('\t') + "\t" + decode(it) }
        assertTrue("hits: $decodedHits", decodedHits.any { it == "f\t${base.absolutePath}/plain.txt" })
        assertTrue("hits: $decodedHits", decodedHits.any { it == "f\t${base.absolutePath}/with space.txt" })
        assertTrue("hits: $decodedHits", decodedHits.any { it == "f\t${base.absolutePath}/sub dir/nested.txt" })
        assertTrue("newline name survives: $decodedHits", decodedHits.any { it == "f\t${base.absolutePath}/line\nbreak.txt" })
        assertFalse("the base itself never matches *.txt anyway", decodedHits.any { it == "d\t${base.absolutePath}" })
    }

    @Test
    fun findSearchScriptRefusesLoudlyWithoutPython3() {
        assumeTrue("needs sh", TestShell.sh != null)
        val base = Files.createTempDirectory("findsearch").toFile()
        val emptyBin = Files.createTempDirectory("emptybin").toFile()
        val script = sftpFindSearchScript(base.absolutePath, "*.txt")
        // No python3 (or anything) on PATH: the marker, never an empty success.
        val (_, out) = runSh(script, base, env = mapOf("PATH" to emptyBin.absolutePath))
        assertTrue("marker expected, got: $out", out.lines().any { it.trim() == RemoteCommands.FIND_READER_MISSING_MARKER })
    }

    @Test
    fun archiveListCommandRefusesWhenTheLinkScanToolFails() {
        assumeTrue("needs sh", TestShell.sh != null)
        val dir = Files.createTempDirectory("archivegate").toFile()
        File(dir, "x.zip").writeBytes(byteArrayOf(1, 2, 3))
        val bin = Files.createTempDirectory("archivestubs").toFile()
        // A busybox-shaped unzip: lists names (-l) but has no -Z and no permissions column;
        // zipinfo exists but fails (and a missing zipinfo takes the same || path). No
        // permissions-capable scan remains, so the whole listing must be marked failed and a
        // symlink zip cannot pass with an empty link scan.
        File(bin, "unzip").apply {
            writeText("#!/bin/sh\ncase \"\$*\" in *-Z*) exit 1;; esac\nprintf '%s\\n' 'evil-link'\n")
            setExecutable(true)
        }
        File(bin, "zipinfo").apply {
            writeText("#!/bin/sh\nexit 1\n")
            setExecutable(true)
        }
        val script = RemoteCommands.archiveListCommand(dir.absolutePath, "x.zip")
        val (exit, out) = runSh(script, dir, env = mapOf("PATH" to "${bin.absolutePath}:/usr/bin:/bin"))
        assertNotEquals(0, exit)
        assertEquals(null, RemoteCommands.parseArchiveList("x.zip", out))
        assertTrue("failure sentinel present: $out", out.contains(RemoteCommands.ARCHIVE_LIST_FAILED))
    }

    @Test
    fun archiveListCommandFallsBackToUnzipDetailListingForTheLinkScan() {
        assumeTrue("needs sh", TestShell.sh != null)
        val dir = Files.createTempDirectory("archivegate").toFile()
        File(dir, "x.zip").writeBytes(byteArrayOf(1, 2, 3))
        val bin = Files.createTempDirectory("archivestubs").toFile()
        // No usable zipinfo, but this host's unzip prints a permissions-bearing detail
        // listing (-Z -l): that must serve as the link scan (U2-12), flagging the symlink.
        File(bin, "zipinfo").apply {
            writeText("#!/bin/sh\nexit 1\n")
            setExecutable(true)
        }
        File(bin, "unzip").apply {
            writeText(
                "#!/bin/sh\n" +
                    "case \"\$*\" in\n" +
                    "  *-Z1*) printf '%s\\n' 'evil-link' 'good.txt' ;;\n" +
                    "  *-Z*) printf '%s\\n' 'lrwxrwxrwx 1 u g 4 Jan 1 2026 evil-link -> /etc/passwd' '-rw-r--r-- 1 u g 3 Jan 1 2026 good.txt' ;;\n" +
                    "  *) printf '%s\\n' 'evil-link' 'good.txt' ;;\n" +
                    "esac\n",
            )
            setExecutable(true)
        }
        val script = RemoteCommands.archiveListCommand(dir.absolutePath, "x.zip")
        val (exit, out) = runSh(script, dir, env = mapOf("PATH" to "${bin.absolutePath}:/usr/bin:/bin"))
        assertEquals("listing run failed: $out", 0, exit)
        val entries = RemoteCommands.parseArchiveList("x.zip", out)
        assertTrue("listing parsed: $out", entries != null)
        assertTrue("symlink flagged: $entries", entries!!.any { it.isLink })
        assertTrue(
            "link refused: ${RemoteCommands.archiveEntryRefusal(entries)}",
            RemoteCommands.archiveEntryRefusal(entries)?.contains("link") == true,
        )
    }

    @Test
    fun archiveListCommandDoesNotTrustPlainUnzipListingForTheLinkScan() {
        assumeTrue("needs sh", TestShell.sh != null)
        val dir = Files.createTempDirectory("archivegate").toFile()
        File(dir, "x.zip").writeBytes(byteArrayOf(1, 2, 3))
        val bin = Files.createTempDirectory("archivestubs").toFile()
        File(bin, "zipinfo").apply {
            writeText("#!/bin/sh\nexit 1\n")
            setExecutable(true)
        }
        // Plain unzip -l has no trustworthy permissions column: a crafted filename line can
        // imitate one. With no zipinfo and no -Z -l, the whole listing must fail closed instead
        // of letting the plain text pass the link scan.
        File(bin, "unzip").apply {
            writeText(
                "#!/bin/sh\n" +
                    "case \"\$*\" in\n" +
                    "  *-Z*) exit 1 ;;\n" +
                    "  *-l*) printf '%s\\n' '-rw-r--r-- 2.0 unx 1 2026-01-01 00:00 crafted-name' ;;\n" +
                    "  *) exit 1 ;;\n" +
                    "esac\n",
            )
            setExecutable(true)
        }
        val script = RemoteCommands.archiveListCommand(dir.absolutePath, "x.zip")
        val (exit, out) = runSh(script, dir, env = mapOf("PATH" to "${bin.absolutePath}:/usr/bin:/bin"))
        assertNotEquals("plain unzip -l must not satisfy the link scan: $out", 0, exit)
        assertEquals(null, RemoteCommands.parseArchiveList("x.zip", out))
        assertTrue("failure sentinel present: $out", out.contains(RemoteCommands.ARCHIVE_LIST_FAILED))
    }

    @Test
    fun archiveListCommandFallsBackToUnrarTechnicalListingForTheLinkScan() {
        assumeTrue("needs sh", TestShell.sh != null)
        val dir = Files.createTempDirectory("archivegate").toFile()
        File(dir, "x.rar").writeBytes(byteArrayOf(1, 2, 3))
        val bin = Files.createTempDirectory("archivestubs").toFile()
        // No usable bsdtar, but unrar is present: its technical listing (lt) must serve as the
        // link scan (U2-12). unrar lt prints Name/Type/Target/Attributes fields.
        File(bin, "bsdtar").apply {
            writeText("#!/bin/sh\nexit 1\n")
            setExecutable(true)
        }

        fun runCase(name: String, ltLines: String) {
            File(bin, "unrar").apply {
                writeText(
                    "#!/bin/sh\n" +
                        "case \"\$*\" in\n" +
                        "  *lb*) printf '%s\\n' '$name' 'safe.txt' ;;\n" +
                        "  *lt*) printf '%s\\n' $ltLines '        Name: safe.txt' '        Type: File' ' Attributes: -rw-r--r--' ;;\n" +
                        "  *) exit 1 ;;\n" +
                        "esac\n",
                )
                setExecutable(true)
            }
            val script = RemoteCommands.archiveListCommand(dir.absolutePath, "x.rar")
            val (exit, out) = runSh(script, dir, env = mapOf("PATH" to "${bin.absolutePath}:/usr/bin:/bin"))
            assertEquals("$name listing run failed: $out", 0, exit)
            val entries = RemoteCommands.parseArchiveList("x.rar", out)
            assertTrue("$name listing parsed: $out", entries != null)
            assertTrue(
                "$name link refused: ${RemoteCommands.archiveEntryRefusal(entries!!)} out=$out",
                RemoteCommands.archiveEntryRefusal(entries)?.contains("link") == true,
            )
        }

        runCase(
            "unix-link",
            "'        Name: unix-link' '        Type: File' '        Target: /etc/passwd' ' Attributes: lrwxrwxrwx'",
        )
        runCase(
            "win-link",
            "'        Name: win-link' '        Type: Symbolic link' '        Target: ..\\\\target.txt' ' Attributes: -rw-r--r--'",
        )
        runCase(
            "junction",
            "'        Name: junction' '        Type: Junction' '        Target: C:\\\\target' ' Attributes: drwxr-xr-x'",
        )
        runCase(
            "hardlink",
            "'        Name: hardlink' '        Type: Hard link' '        Target: original.txt' ' Attributes: -rw-r--r--'",
        )
    }
}
