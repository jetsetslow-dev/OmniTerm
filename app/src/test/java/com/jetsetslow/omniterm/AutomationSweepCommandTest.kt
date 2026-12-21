package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.RemoteCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * The orphaned Ansible run-dir sweep (`RemoteCommands.staleAnsibleRunDirs`), run for real
 * under this machine's `sh` against a scratch tree: only a stale, 700, same-owner dir with
 * the runner's own name directly under the parent may be removed — everything the bounds
 * exist to protect (a fresh run, a foreign-mode dir, an unrelated name, a plain file, a
 * symlink and its target) must survive. Terraform state dirs have no sweep at all (U4-2:
 * state is never auto-deleted); that is pinned in ContainerHostScopeRobolectricTest.
 */
class AutomationSweepCommandTest {

    private val hour = 60L * 60 * 1000

    @Test
    fun sweepRemovesOnlyStaleMatchingPrivateRunDirs() {
        assumeTrue("POSIX sh is required to run the sweep", TestShell.sh != null)
        val root = Files.createTempDirectory("omniterm-sweep").toFile()
        try {
            val parent = File(root, ".omniterm-ansible").apply { mkdirs() }
            val staleRun = runDir(parent, "run-1111111111111-12345-7", "rwx------", ageMillis = 2 * hour)
            val freshRun = runDir(parent, "run-2222222222222-23456-7", "rwx------", ageMillis = 0)
            val wrongMode = runDir(parent, "run-3333333333333-34567-7", "rwxr-xr-x", ageMillis = 2 * hour)
            val unrelated = runDir(parent, "keep-me", "rwx------", ageMillis = 2 * hour)
            val staleFile = File(parent, "run-4444444444444-45678-7").apply {
                writeText("not a dir")
                setLastModified(System.currentTimeMillis() - 2 * hour)
            }
            val symlinkTarget = runDir(root, "real-target", "rwx------", ageMillis = 2 * hour)
            val link = File(parent, "run-5555555555555-56789-7")
            Files.createSymbolicLink(link.toPath(), symlinkTarget.toPath())

            val result = TestShell.run(RemoteCommands.staleAnsibleRunDirs(parent.absolutePath))

            assertEquals(result.output, 0, result.exit)
            assertFalse("stale matching 700 run dir is swept", staleRun.exists())
            assertTrue("a fresh run dir is untouched", freshRun.exists())
            assertTrue("a dir the runner would not have made (mode) is untouched", wrongMode.exists())
            assertTrue("an unrelated dir is untouched", unrelated.exists())
            assertTrue("a plain file with a run-like name is untouched", staleFile.exists())
            assertTrue("a symlink with a run-like name is untouched", Files.isSymbolicLink(link.toPath()))
            assertTrue("the symlink's target is untouched", File(symlinkTarget, "inventory.yml").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun sweepOfAMissingParentStillSucceeds() {
        assumeTrue("POSIX sh is required to run the sweep", TestShell.sh != null)
        val missing = File(Files.createTempDirectory("omniterm-sweep").toFile(), "nope/.omniterm-ansible")
        val result = TestShell.run(RemoteCommands.staleAnsibleRunDirs(missing.absolutePath))
        assertEquals(result.output, 0, result.exit)
    }

    /** A run-like dir holding the kind of file a real run leaves behind, aged as asked. */
    private fun runDir(parent: File, name: String, mode: String, ageMillis: Long): File {
        val dir = File(parent, name).apply { mkdirs() }
        File(dir, "inventory.yml").writeText("secrets")
        Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString(mode))
        if (ageMillis > 0) dir.setLastModified(System.currentTimeMillis() - ageMillis)
        return dir
    }
}
