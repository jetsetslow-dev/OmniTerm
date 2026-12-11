package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.AnsibleTask
import com.jetsetslow.omniterm.data.InventoryHost
import com.jetsetslow.omniterm.data.PlaybookForm
import com.jetsetslow.omniterm.data.TfVariable
import com.jetsetslow.omniterm.data.buildInventory
import com.jetsetslow.omniterm.data.generatePlaybookYaml
import com.jetsetslow.omniterm.data.generateVariablesTf
import com.jetsetslow.omniterm.data.parsePlaybookYaml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure generation/parsing for Fleet playbooks and Terraform variables (no Android types). */
class AutomationGenTest {
    private val form = PlaybookForm(
        name = "Web tier: \"prod\" hosts",
        group = "web servers",
        become = true,
        becomeUser = "deploy",
        tasks = listOf(
            AnsibleTask.Shell("Say hello", "echo \"hi\\nthere\" && echo done"),
            AnsibleTask.Copy("Config file", "/etc/app.conf", "key=value\nsecond line"),
            AnsibleTask.ServiceTask("App service", "myapp", "started", enabled = true),
            AnsibleTask.PackageTask("Nginx", "nginx"),
        ),
    )

    @Test
    fun generatedYamlRoundTripsThroughTheParser() {
        val yaml = generatePlaybookYaml(form)
        val parsed = parsePlaybookYaml(yaml)
        assertTrue("generated YAML parses complete:\n$yaml", parsed.complete)
        assertEquals(form, parsed.form)
    }

    @Test
    fun blankGroupGeneratesAllAndParsesBackBlank() {
        val parsed = parsePlaybookYaml(generatePlaybookYaml(form.copy(group = "")))
        assertEquals("", parsed.form.group)
        assertTrue(parsed.complete)
    }

    @Test
    fun unknownModuleMarksTheParseIncomplete() {
        val yaml = generatePlaybookYaml(form) + "    - name: \"Raw\"\n      debug:\n        msg: hi\n"
        val parsed = parsePlaybookYaml(yaml)
        assertFalse(parsed.complete)
    }

    @Test
    fun inventoryCarriesPasswordHostsInlineAndKeyHostsAsFiles() {
        val files = buildInventory(
            "web servers",
            listOf(
                InventoryHost("Web 1", "10.0.0.1", 22, "admin", password = "s3cret", becomePassword = "sudo1"),
                InventoryHost("Web-1", "10.0.0.2", 2222, "deploy", keyPem = "KEYDATA", certPem = "CERTDATA"),
                InventoryHost("Web 1", "10.0.0.3", 22, "admin", password = "dup"),
            ),
        )
        assertTrue(files.inventoryYaml.contains("\"web servers\":"))
        // Aliases sanitised and deduped in order.
        assertTrue(files.inventoryYaml.contains("Web_1:"))
        assertTrue(files.inventoryYaml.contains("Web-1:"))
        assertTrue(files.inventoryYaml.contains("Web_1_2:"))
        assertTrue(files.inventoryYaml.contains("ansible_password: \"s3cret\""))
        assertTrue(files.inventoryYaml.contains("ansible_become_password: \"sudo1\""))
        assertTrue(files.inventoryYaml.contains("ansible_port: 2222"))
        assertFalse(files.inventoryYaml.contains("ansible_port: 22\n"))
        assertEquals("KEYDATA", files.files["keys/Web-1.pem"])
        assertEquals("CERTDATA", files.files["keys/Web-1-cert.pub"])
        assertTrue(files.inventoryYaml.contains("keys/Web-1.pem"))
    }

    @Test
    fun blankGroupInventoryPutsHostsUnderAllItself() {
        val files = buildInventory(
            "",
            listOf(InventoryHost("Solo", "10.0.0.9", 22, "admin", password = "x")),
        )
        assertTrue(files.inventoryYaml.contains("\n  hosts:\n"))
        assertFalse(files.inventoryYaml.contains("children:"))
        assertTrue(files.inventoryYaml.contains("    Solo:"))
    }

    @Test
    fun localHostUsesLocalConnectionWithoutCredentials() {
        val files = buildInventory(
            "",
            listOf(
                InventoryHost("Control", "127.0.0.1", 2205, "someone", password = "must-not-leak", local = true),
                InventoryHost("Target", "10.0.0.4", 22, "admin", password = "target-pw"),
            ),
        )
        assertTrue(files.inventoryYaml.contains("ansible_connection: local"))
        assertFalse(files.inventoryYaml.contains("must-not-leak"))
        assertFalse(files.inventoryYaml.contains("2205"))
        assertTrue(files.inventoryYaml.contains("ansible_password: \"target-pw\""))
        assertTrue(files.files.isEmpty())
    }

    @Test
    fun variablesTfQuotesDefaultsAndMarksSensitive() {
        val tf = generateVariablesTf(
            listOf(
                TfVariable("region", "eu-west-1"),
                TfVariable("token", "a\"b\nc", sensitive = true),
                TfVariable("", "skipped"),
            ),
        )
        assertTrue(tf.contains("variable \"region\" {"))
        assertTrue(tf.contains("default = \"eu-west-1\""))
        assertTrue(tf.contains("sensitive = true"))
        assertTrue(tf.contains("a\\\"b\\nc"))
        assertFalse(tf.contains("skipped"))
        assertEquals("", generateVariablesTf(emptyList()))
    }
}
