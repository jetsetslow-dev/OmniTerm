package com.jetsetslow.omniterm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * No build of the app trusts a certificate authority of its own for every host. The debug build
 * used to: whoever held that test authority's key could read a debug build's HTTPS traffic.
 */
class NetworkTrustConfigTest {
    @Test
    fun noBuildTrustsABundledAuthorityEverywhere() {
        val sources = listOf(File("src"), File("app/src")).first { File(it, "main/AndroidManifest.xml").isFile }
        val configs = sources.walkTopDown()
            .filter { it.name == "network_security_config.xml" && "res" in it.path.split(File.separatorChar) }
            .toList()
        assertTrue("the main configuration was not found", configs.any { "main" in it.path.split(File.separatorChar) })
        val wrong = configs.filter { config ->
            val everyHost = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(config).getElementsByTagName("base-config")
            (0 until everyHost.length).map { everyHost.item(it) as Element }.any { base ->
                val trusted = base.getElementsByTagName("certificates")
                (0 until trusted.length).any { (trusted.item(it) as Element).getAttribute("src") != "system" }
            }
        }
        assertEquals("these trust more than the system's authorities for every host", emptyList<File>(), wrong)
    }
}
