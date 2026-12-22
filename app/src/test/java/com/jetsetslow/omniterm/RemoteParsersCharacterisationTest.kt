package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteParsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteParsersCharacterisationTest {
    @Test
    fun parseImageUsersReadsRemainingImagesAndUnicodeContainers() {
        val mark = RemoteCommands.IMAGE_LEFT_MARK
        val output = "${mark}0\r\nweb (exited)\r\nworker (running)\r\n" +
            "${mark}1\r\n${mark}2\r\n数据库 (running)\r\n"

        assertEquals(
            mapOf(
                0 to listOf("web (exited)", "worker (running)"),
                1 to emptyList(),
                2 to listOf("数据库 (running)"),
            ),
            RemoteParsers.parseImageUsers(output),
        )
        assertEquals(emptyMap<Int, List<String>>(), RemoteParsers.parseImageUsers(""))
    }

    @Test
    fun parseImageUsersIgnoresOrphansMalformedMarkersAndOverflowingIndexes() {
        val mark = RemoteCommands.IMAGE_LEFT_MARK
        val output = "orphan (running)\n${mark}not-a-number\nignored\n" +
            "${mark}2147483648\nignored huge index\n${mark}3\npartial (running)\n" +
            "$mark\nignored after empty index\n"

        assertEquals(
            mapOf(3 to listOf("partial (running)")),
            RemoteParsers.parseImageUsers(output),
        )
    }

    @Test
    fun journalUnsupportedRecognisesOnlyTheNoLogsMarker() {
        assertTrue(RemoteParsers.journalUnsupported("journalctl: permission denied\r\n---NOLOGS---\r\n"))
        assertFalse(
            RemoteParsers.journalUnsupported(
                "2026-05-30T10:41:22+0000 host sshd[123]: Accepted publickey for déploy\r\n" +
                    "2026-05-30T10:42:00+0000 host nginx[9]: upstream timed out\r\n",
            ),
        )
        assertFalse(RemoteParsers.journalUnsupported(""))
        assertFalse(RemoteParsers.journalUnsupported("---NOLOGS--\n"))
    }

    @Test
    fun numericPairAcceptsNormalCrlfAndLongMaximumReadings() {
        val normalMem = "Mem: 8000000000 2000000000 1000000000 0 5000000000 6000000000"
        val normalDisk = "/dev/sda1 100000000000 18000000000 82000000000 18% /"
        assertTrue(RemoteParsers.hasReliableHealthMetrics(linuxHealth(normalMem, normalDisk)))
        assertTrue(RemoteParsers.hasReliableHealthMetrics(linuxHealth(normalMem, normalDisk, "\r\n")))

        val hugeMem = "Mem: ${Long.MAX_VALUE} ${Long.MAX_VALUE - 1} 0 0 0 1"
        val hugeDisk = "/dev/sda1 ${Long.MAX_VALUE} ${Long.MAX_VALUE - 1} 1 100% /"
        assertTrue(RemoteParsers.hasReliableHealthMetrics(linuxHealth(hugeMem, hugeDisk)))
    }

    @Test
    fun numericPairRejectsEmptyPartialMalformedAndImpossibleReadings() {
        val disk = "/dev/sda1 100 10 90 10% /"
        assertFalse(RemoteParsers.hasReliableHealthMetrics(""))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(linuxHealth("", disk)))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(linuxHealth("Mem: 100", disk)))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(linuxHealth("Mem: total used", disk)))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(linuxHealth("Mem: 0 0 0 0 0 0", disk)))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(linuxHealth("Mem: 100 -1 0 0 0 80", disk)))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(linuxHealth("Mem: 100 120 0 0 0 80", disk)))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(linuxHealth("Mem: 100 20 0 0 0 180", disk)))
        assertFalse(
            RemoteParsers.hasReliableHealthMetrics(
                linuxHealth("Mem: 9223372036854775808 20 0 0 0 80", disk),
            ),
        )

        val mem = "Mem: 100 20 0 0 0 80"
        assertFalse(RemoteParsers.hasReliableHealthMetrics(linuxHealth(mem, "")))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(linuxHealth(mem, "/dev/sda1 100")))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(linuxHealth(mem, "/dev/sda1 total used")))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(linuxHealth(mem, "/dev/sda1 100 120 0 120% /")))
    }

    @Test
    fun numericPairReadsWindowsTotalAndFreeColumns() {
        fun windowsHealth(memory: String, disk: String) = "@OS\nWindows\n@WINCPU\n12,5\n" +
            "@WINMEM\n$memory\n@WINDISK\n$disk\n"

        assertTrue(RemoteParsers.hasReliableHealthMetrics(windowsHealth("8000000000 6000000000", "C: 100000000000 40000000000")))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(windowsHealth("100 120", "C: 100 40")))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(windowsHealth("100 40", "C: 100 120")))
    }

    @Test
    fun parseUnavailableReturnsTrimmedReasonsAndSkipsEmptyOrMalformedMarkers() {
        val sections = linkedMapOf(
            "DISK" to "!UNAVAILABLE   df / timed out   ",
            "TEMP" to "42\r\n!UNAVAILABLE no thermal sensors\r\n",
            "LOAD" to "!UNAVAILABLE   \n0.1 0.2 0.3",
            "EMPTY" to "",
            "PARTIAL" to "UNAVAILABLE missing marker\n !UNAVAILABLE indented marker",
            "UNICODE" to "!UNAVAILABLE 传感器不可用",
        )

        assertEquals(
            mapOf(
                "DISK" to "df / timed out",
                "TEMP" to "no thermal sensors",
                "UNICODE" to "传感器不可用",
            ),
            RemoteParsers.parseUnavailable(sections),
        )
        assertEquals(emptyMap<String, String>(), RemoteParsers.parseUnavailable(emptyMap()))
    }

    @Test
    fun splitSectionsReadsRealisticCrlfProbeOutput() {
        val output = "motd before the probe\r\n@OS\r\nLinux\r\n@MEM\r\n" +
            "Mem: 8000000000 2000000000 1000000000 0 5000000000 6000000000\r\n" +
            "Swap: 0 0 0\r\n@DISK\r\n/dev/sda1 100000000000 18000000000 82000000000 18% /\r\n"

        assertEquals(
            mapOf(
                "OS" to "Linux",
                "MEM" to "Mem: 8000000000 2000000000 1000000000 0 5000000000 6000000000\nSwap: 0 0 0",
                "DISK" to "/dev/sda1 100000000000 18000000000 82000000000 18% /",
            ),
            RemoteParsers.splitSections(output),
        )
    }

    @Test
    fun splitSectionsHandlesEmptyPartialHugeAndUnicodeInput() {
        assertEquals(emptyMap<String, String>(), RemoteParsers.splitSections(""))
        assertEquals(
            mapOf(
                "EMPTY" to "",
                "PARTIAL" to "line without a terminator",
                "HUGE" to "9223372036854775808",
                "TEXT" to "传感器: 正常",
            ),
            RemoteParsers.splitSections(
                "ignored preamble\n@EMPTY\n@PARTIAL\nline without a terminator\n" +
                    "@HUGE\n9223372036854775808\n@TEXT\n传感器: 正常",
            ),
        )
    }

    private fun linuxHealth(memory: String, disk: String, separator: String = "\n"): String =
        listOf("@OS", "Linux", "@CPU", "50.0 id", "@MEM", memory, "@DISK", disk)
            .joinToString(separator)
}
