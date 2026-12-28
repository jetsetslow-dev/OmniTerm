package com.jetsetslow.omniterm.data

import kotlin.test.Test
import kotlin.test.assertEquals

class RemoteParsersCommonTest {

    @Test
    fun formatOneDecimalUsMatchesJvmResults() {
        val cases = listOf(
            0.0 to "0.0",
            0.04 to "0.0",
            0.05 to "0.1",
            1.0 to "1.0",
            1.15 to "1.2",
            9.95 to "10.0",
            1023.9 to "1023.9",
        )
        cases.forEach { (input, expected) ->
            assertEquals(expected, RemoteParsers.formatOneDecimalUs(input), "input=$input")
        }
    }

    @Test
    fun parseProcessesReadsPidOwnerCpuAndState() {
        val out = """
            1234 root      2.5  1.2 123456 01:02:03 S    nginx
            5678 deploy   10.0  4.0 654321 10-00:00 Rl   node
        """.trimIndent()
        val procs = RemoteParsers.parseProcesses(out)
        assertEquals(2, procs.size)
        assertEquals(1234, procs[0].pid)
        assertEquals("root", procs[0].owner)
        assertEquals("R", procs[1].state)
    }
}
