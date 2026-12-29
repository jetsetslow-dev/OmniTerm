package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.Kube
import com.jetsetslow.omniterm.data.KubeDeployment
import com.jetsetslow.omniterm.data.KubePod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KubeHelpersTest {
    @Test
    fun dns1123NamesHaveTheirDocumentedShapeAndLengthLimit() {
        assertTrue(Kube.isValidName("a"))
        assertTrue(Kube.isValidName("web-1.prod"))
        assertTrue(Kube.isValidName("a".repeat(253)))
        assertFalse(Kube.isValidName(""))
        assertFalse(Kube.isValidName("a".repeat(254)))
        assertFalse(Kube.isValidName("web-"))
        assertFalse(Kube.isValidName("Web"))
        assertFalse(Kube.isValidName(".web"))
        assertFalse(Kube.isValidName("web."))
        assertFalse(Kube.isValidName("web..prod"))
    }

    @Test
    fun namespaceParsingDropsNoiseHandlesCrlfAndSortsNames() {
        val output = "NAME\r\ndefault\r\n\r\n kube-system \n" +
            "Error from server (Forbidden): namespaces is forbidden\ninvalid_ns\nzeta\nalpha\n"

        assertEquals(listOf("alpha", "default", "kube-system", "zeta"), Kube.parseNamespaces(output))
    }

    @Test
    fun cpuQuantitiesAreShownAsCoresAndInvalidInputIsKept() {
        assertEquals("0.1 CPU", Kube.formatCpu("100m"))
        assertEquals("1.5 CPU", Kube.formatCpu("1500m"))
        assertEquals("2 CPU", Kube.formatCpu("2"))
        assertEquals("", Kube.formatCpu(""))
        assertEquals("junk", Kube.formatCpu("junk"))
        assertEquals("-1 CPU", Kube.formatCpu("-1"))
        // A half goes up, and what a host sends instead of a number does not crash.
        assertEquals("0.3 CPU", Kube.formatCpu("250m"))
        assertEquals("0 CPU", Kube.formatCpu("NaN"))
    }

    @Test
    fun memoryQuantitiesAreShownAsMiBOrGiBAndInvalidInputIsKept() {
        val expected = linkedMapOf(
            "1Ki" to "0 MiB",
            "1Mi" to "1 MiB",
            "1Gi" to "1 GiB",
            "1280Mi" to "1.3 GiB",
            "2304Mi" to "2.3 GiB",
            "128974848" to "123 MiB",
            "129e6" to "123 MiB",
            "12Ei" to "12884901888 GiB",
            "" to "",
            "junk" to "junk",
            "-1" to "-1",
        )

        for ((quantity, formatted) in expected) {
            assertEquals(quantity, formatted, Kube.formatMemory(quantity))
        }
    }

    @Test
    fun deploymentLogAndPodDeletionCommandsNameTheirExactKubectlArguments() {
        val deployment = KubeDeployment("shop", "web", 2, 2, 2, 2, emptyList(), null)
        val pod = KubePod("shop", "web-1", "Running", 1, 1, 0, "node", "", null, listOf("web"))

        assertEquals(
            "\$K --context='prod' --request-timeout=15s --namespace='shop' " +
                "logs 'deployment/web' --all-containers=true --prefix=true --tail=200",
            Kube.deploymentLogs("prod", deployment).substringAfterLast("; "),
        )
        assertEquals(
            "\$K --context='prod' --request-timeout=15s --namespace='shop' delete pod 'web-1' --wait=false",
            Kube.deletePod("prod", pod).substringAfterLast("; "),
        )
    }
}
