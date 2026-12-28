package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.data.SimService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Every host action picks the command its OS understands.
 *
 * The BSD and macOS service lists are shell logic over tools this machine does not have, so they
 * run against small fake `service`, `rcctl`, `launchctl` and `id` scripts that print what the real
 * tools print. That checks the parsing loop itself rather than only the command text.
 */
class HostOsCommandsTest {

    private fun services(output: String) = RemoteParsers.parseServices(output).associateBy { it.name }

    private fun assertService(service: SimService?, status: String, enabled: Boolean) {
        requireNotNull(service)
        assertEquals(service.name, status, service.status)
        assertEquals(service.name, enabled, service.enabled)
    }

    /** Runs [script] with only [fakes] and the base system tools on PATH. */
    private fun runWithFakes(script: String, fakes: Map<String, String>): String {
        assumeTrue("POSIX sh is required to run the service scripts", TestShell.sh != null)
        val dir = Files.createTempDirectory("omniterm-fake-tools").toFile()
        try {
            fakes.forEach { (name, body) ->
                File(dir, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }
            }
            return TestShell.run(script, env = mapOf("PATH" to "${dir.absolutePath}:/usr/bin:/bin")).output
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun eachOsGetsItsOwnServiceList() {
        assertEquals(RemoteCommands.SERVICES, RemoteCommands.servicesFor("Linux"))
        assertEquals(RemoteCommands.SERVICES_BSD, RemoteCommands.servicesFor("FreeBSD"))
        assertEquals(RemoteCommands.SERVICES_BSD, RemoteCommands.servicesFor("OpenBSD"))
        assertEquals(RemoteCommands.SERVICES_DARWIN, RemoteCommands.servicesFor("Darwin"))
        assertEquals(RemoteCommands.SERVICES_WINDOWS, RemoteCommands.servicesFor("Windows"))
    }

    @Test
    fun freeBsdServicesComeFromRcD() {
        val out = runWithFakes(
            RemoteCommands.SERVICES_BSD,
            mapOf(
                "service" to """
                    case "${'$'}1" in
                      -e) printf '/etc/rc.d/sshd\n/usr/local/etc/rc.d/nginx\n/etc/rc.d/cron\n';;
                      -l) printf 'DAEMON\nLOGIN\ncron\nnginx\nntpd\nsshd\nsyslogd\n';;
                      sshd|ntpd) [ "${'$'}2" = onestatus ] && exit 0; exit 1;;
                      cron|syslogd) echo "eval: cannot open /var/run/${'$'}1.pid: Permission denied"; echo "${'$'}1 is not running."; exit 1;;
                      *) exit 1;;
                    esac
                """.trimIndent(),
                // As FreeBSD's own: cron runs, while syslogd's pidfile outlived it.
                "pgrep" to """[ "${'$'}1 ${'$'}2" = "-x cron" ]""",
            ),
        )
        val list = services(out)
        assertEquals(setOf("cron", "nginx", "ntpd", "sshd", "syslogd"), list.keys)
        assertService(list["sshd"], "running", enabled = true)
        assertService(list["nginx"], "dead", enabled = true)
        assertService(list["ntpd"], "running", enabled = false)
        // Without root a pidfile only root reads says "not running"; the process decides instead.
        assertService(list["cron"], "running", enabled = true)
        assertService(list["syslogd"], "dead", enabled = false)
    }

    @Test
    fun openBsdServicesComeFromRcctl() {
        val out = runWithFakes(
            RemoteCommands.SERVICES_BSD,
            mapOf(
                "rcctl" to """
                    case "${'$'}1 ${'$'}2" in
                      "ls all") printf 'ntpd\nsmtpd\nsshd\n';;
                      "ls on") printf 'smtpd\nsshd\n';;
                      "ls started") printf 'sshd\n';;
                    esac
                """.trimIndent(),
            ),
        )
        val list = services(out)
        assertService(list["sshd"], "running", enabled = true)
        assertService(list["smtpd"], "dead", enabled = true)
        assertService(list["ntpd"], "dead", enabled = false)
    }

    private val launchctl = """
        case "${'$'}1" in
          print) exit 0;;
          print-disabled) printf 'disabled services = {\n\t"com.example.off" => disabled\n\t"com.example.web" => enabled\n}\n';;
          list) printf 'PID\tStatus\tLabel\n412\t0\tcom.example.web\n-\t0\tcom.example.off\n-\t78\tcom.example.crashy\n';;
          *) echo "launchctl ${'$'}*";;
        esac
    """.trimIndent()

    @Test
    fun macServicesComeFromLaunchd() {
        val out = runWithFakes(RemoteCommands.SERVICES_DARWIN, mapOf("launchctl" to launchctl, "id" to "echo 501"))
        val list = services(out)
        assertService(list["com.example.web"], "running", enabled = true)
        assertService(list["com.example.off"], "dead", enabled = false)
        assertService(list["com.example.crashy"], "failed", enabled = true)
    }

    @Test
    fun macServiceActionsUseTheDomainTheListCameFrom() {
        val out = runWithFakes(
            RemoteCommands.serviceAction("com.example.web", "restart", os = "Darwin"),
            mapOf("launchctl" to launchctl, "id" to "echo 501"),
        )
        assertEquals("launchctl kickstart -k gui/501/com.example.web", out.trim())
        assertFalse(RemoteCommands.serviceActionUsesSudo("Darwin"))
    }

    @Test
    fun windowsServicesReadTheirStatusAndStartType() {
        val out = "---SERVICE-TABLE---\r\n" +
            "Spooler\tRunning\tAutomatic\tPrint Spooler\r\n" +
            "wuauserv\tStopped\tManual\tWindows Update\r\n" +
            "BITS\tRunning\tAutomaticDelayedStart\tBackground Intelligent Transfer Service\r\n" +
            "Fax\tStopped\tDisabled\tFax\r\n"
        val list = services(out)
        assertService(list["Spooler"], "running", enabled = true)
        assertService(list["wuauserv"], "dead", enabled = false)
        assertService(list["BITS"], "running", enabled = true)
        assertService(list["Fax"], "dead", enabled = false)
        assertEquals("Print Spooler", list["Spooler"]?.desc)
        assertTrue(RemoteCommands.SERVICES_WINDOWS.startsWith("powershell "))
    }

    @Test
    fun serviceActionsSpeakEachServiceManager() {
        val bsd = RemoteCommands.serviceAction("sshd", "start", "pw", "FreeBSD")
        assertTrue(bsd, bsd.startsWith("sudo -S -p '' sh -c "))
        assertTrue(bsd, bsd.contains("rcctl start ") && bsd.contains("service ") && bsd.contains(" onestart"))
        assertTrue(RemoteCommands.serviceActionUsesSudo("FreeBSD"))

        assertEquals(
            "Restart-Service -Name 'Spooler' -Force",
            powershellScript(RemoteCommands.serviceAction("Spooler", "restart", "pw", "Windows")),
        )
        assertTrue(powershellScript(RemoteCommands.serviceAction("it's", "stop", os = "Windows")).contains("-Name 'it''s'"))
        // Encoded, no shell reads the name, so names cmd once could not carry work too.
        assertEquals("Stop-Service -Name '50% \"x\"' -Force", powershellScript(RemoteCommands.serviceAction("50% \"x\"", "stop", os = "Windows")))
        assertFalse(RemoteCommands.serviceActionUsesSudo("Windows"))

        val linux = RemoteCommands.serviceAction("nginx", "restart", "", "Linux")
        // sudoShWrap quotes the whole script again, so the name's own quotes come out as '\''.
        assertTrue(linux, linux.contains("systemctl restart ") && linux.contains("nginx") && linux.contains("rc-service"))
    }

    @Test
    fun rebootUsesEachOsShutdown() {
        assertEquals("shutdown /r /t 0 2>&1", RemoteCommands.reboot("pw", "Windows"))
        assertFalse(RemoteCommands.rebootUsesSudo("Windows"))
        assertTrue(RemoteCommands.reboot("pw", "FreeBSD").startsWith("sudo -S -p '' shutdown -r now"))
        assertTrue(RemoteCommands.reboot("", "Darwin").startsWith("sudo -n shutdown -r now"))
        assertTrue(RemoteCommands.reboot("", "Linux").startsWith("sudo -n reboot"))
        assertEquals("sudo reboot", RemoteCommands.rebootLabel("Linux"))
        assertEquals("sudo shutdown -r now", RemoteCommands.rebootLabel("FreeBSD"))
        assertEquals("shutdown /r /t 0", RemoteCommands.rebootLabel("Windows"))
    }

    @Test
    fun powerOffUsesEachOsShutdown() {
        // Without a saved password sudo runs non-interactively; with one it reads it from stdin.
        assertEquals("sudo -n poweroff 2>&1 || poweroff 2>&1", RemoteCommands.powerOff("", "Linux"))
        assertEquals("sudo -n poweroff 2>&1 || poweroff 2>&1", RemoteCommands.powerOff("", ""))
        assertEquals("sudo -S -p '' poweroff 2>&1 || poweroff 2>&1", RemoteCommands.powerOff("pw", "Linux"))
        assertEquals("sudo -n shutdown -p now 2>&1 || shutdown -p now 2>&1", RemoteCommands.powerOff("", "FreeBSD"))
        assertEquals("sudo -S -p '' shutdown -p now 2>&1 || shutdown -p now 2>&1", RemoteCommands.powerOff("pw", "FreeBSD"))
        assertEquals("sudo -n shutdown -h now 2>&1 || shutdown -h now 2>&1", RemoteCommands.powerOff("", "Darwin"))
        assertEquals("sudo -S -p '' shutdown -h now 2>&1 || shutdown -h now 2>&1", RemoteCommands.powerOff("pw", "Darwin"))
        assertEquals("shutdown /s /t 0 2>&1", RemoteCommands.powerOff("", "Windows"))
        assertEquals("shutdown /s /t 0 2>&1", RemoteCommands.powerOff("pw", "Windows"))
        assertFalse(RemoteCommands.hasSudo("Windows"))
        assertEquals("sudo poweroff", RemoteCommands.powerOffLabel("Linux"))
        assertEquals("sudo shutdown -p now", RemoteCommands.powerOffLabel("FreeBSD"))
        assertEquals("sudo shutdown -h now", RemoteCommands.powerOffLabel("Darwin"))
        assertEquals("shutdown /s /t 0", RemoteCommands.powerOffLabel("Windows"))
    }

    @Test
    fun endingAProcessUsesTaskkillOnWindows() {
        assertEquals("taskkill /PID 42", RemoteCommands.killProcess(42, 15, "Windows"))
        assertEquals("taskkill /PID 42 /F", RemoteCommands.killProcess(42, 9, "Windows"))
        assertEquals("kill -9 42", RemoteCommands.killProcess(42, 9, "Linux"))
        assertEquals("kill -15 42", RemoteCommands.killProcess(42, 15, "Darwin"))
    }

    @Test
    fun fleetChecksAskWindowsInPowerShell() {
        RemoteCommands.QuickCheck.entries.forEach { check ->
            assertTrue(check.name, powershellScript(RemoteCommands.quickCheck(check, "Windows")).contains("Get-"))
        }
        assertEquals("uptime", RemoteCommands.quickCheck(RemoteCommands.QuickCheck.Uptime, "FreeBSD"))
        assertTrue(RemoteCommands.quickCheck(RemoteCommands.QuickCheck.Disk, "Linux").endsWith("ot_space"))
    }

    @Test
    fun onlyWindowsLacksAUnixShell() {
        assertFalse(RemoteCommands.hasUnixShell("Windows"))
        listOf("Linux", "FreeBSD", "Darwin", "").forEach { assertTrue(it, RemoteCommands.hasUnixShell(it)) }
    }

    @Test
    fun aPowerShellLoginShellIsRecognisedAsWindows() {
        val parseError = """
            SSH Error: command failed (1): At line:1 char:10
            + uname -s || echo Windows; echo ${'$'}SHELL
            +          ~~
            The token '||' is not a valid statement separator in this version.
                + CategoryInfo          : ParserError: (:) [], ParentContainsErrorRecordException
                + FullyQualifiedErrorId : InvalidEndOfLine
        """.trimIndent()
        assertEquals("Windows", RemoteCommands.normaliseOs(parseError))
        assertEquals("", RemoteParsers.parseLoginShell(parseError))
    }

    /** What [RemoteCommands.OS_PROBE] printed on each lab host, login shell by login shell. */
    @Test
    fun theOsProbeReadsTheSameUnderEveryLoginShell() {
        val answers = mapOf(
            "FreeBSD\n/bin/sh\n" to ("FreeBSD" to "/bin/sh"),
            "FreeBSD\n/bin/tcsh\n" to ("FreeBSD" to "/bin/tcsh"),
            "FreeBSD\n/usr/local/bin/fish\n" to ("FreeBSD" to "/usr/local/bin/fish"),
            "Darwin\n/bin/zsh\n" to ("Darwin" to "/bin/zsh"),
            "Linux\n/bin/bash\n" to ("Linux" to "/bin/bash"),
            // cmd has no `;`, so it echoes the rest of the line.
            "'uname' is not recognized as an internal or external command,\r\noperable program or batch file.\r\n" +
                "Windows; echo ${'$'}SHELL\r\n" to ("Windows" to ""),
            // Git for Windows' uname on cmd's PATH.
            "MINGW64_NT-10.0-26100\r\n${'$'}SHELL\r\n" to ("Windows" to ""),
        )
        answers.forEach { (output, expected) ->
            assertEquals(output, expected.first, RemoteCommands.normaliseOs(output))
            assertEquals(output, expected.second, RemoteParsers.parseLoginShell(output))
        }
    }

    @Test
    fun osTokenIsFoundPastBannerAndErrorLines() {
        // A banner, motd or shell error can precede the probe's answer; every line is scanned.
        assertEquals("FreeBSD", RemoteCommands.normaliseOs("Welcome to the lab\nsome notice\nFreeBSD\n/bin/sh\n"))
        assertEquals("Darwin", RemoteCommands.normaliseOs("Last login: today\nDarwin\n/bin/zsh\n"))
        assertEquals("Linux", RemoteCommands.normaliseOs("motd line\nLinux\n/bin/bash\n"))
        assertEquals("Windows", RemoteCommands.normaliseOs("noise first\nMINGW64_NT-10.0-26100\r\n"))
        // Localized `ver` output names Windows in words, on any line.
        assertEquals("Windows", RemoteCommands.normaliseOs("\nMicrosoft Windows [Version 10.0.19045]\r\n"))
        assertEquals("Windows", RemoteCommands.normaliseOs("banner\nMicrosoft Windows [Version 10.0.26100]\n"))
    }

    /** The script inside a [RemoteCommands.powershell] command. */
    private fun powershellScript(command: String): String {
        val prefix = "powershell -NoProfile -NonInteractive -EncodedCommand "
        assertTrue(command, command.startsWith(prefix))
        return String(java.util.Base64.getDecoder().decode(command.removePrefix(prefix)), Charsets.UTF_16LE)
            .removePrefix(RemoteCommands.POWERSHELL_PRELUDE)
    }
}
