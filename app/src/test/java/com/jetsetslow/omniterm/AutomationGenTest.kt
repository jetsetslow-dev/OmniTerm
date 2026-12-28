package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.AnsibleTask
import com.jetsetslow.omniterm.data.InventoryHost
import com.jetsetslow.omniterm.data.PlaybookForm
import com.jetsetslow.omniterm.data.TfVariable
import com.jetsetslow.omniterm.data.ansibleTargetRefusal
import com.jetsetslow.omniterm.data.buildInventory
import com.jetsetslow.omniterm.data.generatePlaybookYaml
import com.jetsetslow.omniterm.data.generateVariablesTf
import com.jetsetslow.omniterm.data.parsePlaybookYaml
import com.jetsetslow.omniterm.data.parseVariablesTf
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
    fun generatedYamlEscapesControlCharacters() {
        val yaml = generatePlaybookYaml(PlaybookForm(name = "a\u0001\u001fb", group = "g", tasks = emptyList()))
        assertTrue(yaml.contains("\"a\\u0001\\u001fb\""))
        val parsed = parsePlaybookYaml(yaml)
        assertEquals("a\u0001\u001fb", parsed.form.name)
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
        // Aliases sanitised, deduped in order, and quoted (YAML 1.1 boolean/number keys).
        assertTrue(files.inventoryYaml.contains("\"Web_1\":"))
        assertTrue(files.inventoryYaml.contains("\"Web-1\":"))
        assertTrue(files.inventoryYaml.contains("\"Web_1_2\":"))
        assertTrue(files.inventoryYaml.contains("ansible_password: !unsafe \"s3cret\""))
        assertTrue(files.inventoryYaml.contains("ansible_become_password: !unsafe \"sudo1\""))
        assertTrue(files.inventoryYaml.contains("ansible_port: 2222"))
        assertFalse(files.inventoryYaml.contains("ansible_port: 22\n"))
        assertEquals("KEYDATA", files.files["keys/Web-1.pem"])
        // OpenSSH looks for "<key>-cert.pub" (suffix applies to the whole path).
        assertEquals("CERTDATA", files.files["keys/Web-1.pem-cert.pub"])
        assertTrue(files.inventoryYaml.contains("keys/Web-1.pem"))
    }

    @Test
    fun inventorySecretsAreUnsafeQuotedAgainstJinjaTemplating() {
        // U4-8: Ansible templates inventory values when it uses them, so a password holding
        // Jinja syntax must be tagged !unsafe to stay a literal instead of breaking the run.
        val files = buildInventory(
            "",
            listOf(
                InventoryHost("Templ", "10.0.0.7", 22, "admin", password = "a{{b", becomePassword = "x{%y"),
            ),
        )
        assertTrue(files.inventoryYaml, files.inventoryYaml.contains("ansible_password: !unsafe \"a{{b\""))
        assertTrue(files.inventoryYaml, files.inventoryYaml.contains("ansible_become_password: !unsafe \"x{%y\""))
    }

    @Test
    fun blankGroupInventoryPutsHostsUnderAllItself() {
        val files = buildInventory(
            "",
            listOf(InventoryHost("Solo", "10.0.0.9", 22, "admin", password = "x")),
        )
        assertTrue(files.inventoryYaml.contains("\n  hosts:\n"))
        assertFalse(files.inventoryYaml.contains("children:"))
        assertTrue(files.inventoryYaml.contains("    \"Solo\":"))
    }

    @Test
    fun routedTargetsAreRefusedForAnsibleAndDirectOnesAreNot() {
        // U4-7: a route only this phone dials (jump/proxy) does not exist on the control
        // host, so the target is refused with its reason instead of dialled direct. A tunnel
        // is no refusal: the control host reaches the saved address itself.
        assertTrue(ansibleTargetRefusal("Jumped", "ssh").orEmpty().contains("Jumped"))
        assertTrue(ansibleTargetRefusal("Jumped", "ssh").orEmpty().contains("jump host"))
        assertTrue(ansibleTargetRefusal("Proxied", "socks5").orEmpty().contains("SOCKS5"))
        assertEquals(null, ansibleTargetRefusal("Direct", "none"))
        assertEquals(null, ansibleTargetRefusal("Direct", ""))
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
        assertTrue(files.inventoryYaml.contains("ansible_password: !unsafe \"target-pw\""))
        assertTrue(files.files.isEmpty())
    }

    @Test
    fun theHostsScalarIsReadInItsCommonSpellings() {
        val cases = listOf(
            "  hosts: webservers" to "webservers",
            "  hosts: 'webservers'" to "webservers",
            "  hosts: \"web\" # prod" to "web",
            "- hosts: web" to "web",
        )
        for ((line, expected) in cases) {
            val yaml = "$line\n  tasks:\n    - name: t\n      shell: \"true\"\n"
            assertEquals(line, expected, parsePlaybookYaml(yaml).form.group)
        }
    }

    @Test
    fun secondPlayMarksTheParseIncompleteInsteadOfMerging() {
        val yaml = generatePlaybookYaml(form) + generatePlaybookYaml(form.copy(name = "Second", group = "db"))
        val parsed = parsePlaybookYaml(yaml)
        assertFalse(parsed.complete)
        assertEquals("web servers", parsed.form.group)
    }

    @Test
    fun unknownPlayAndTaskKeysMarkTheParseIncomplete() {
        val withPlayKey = generatePlaybookYaml(form).replace("  hosts:", "  gather_facts: false\n  hosts:")
        assertFalse(parsePlaybookYaml(withPlayKey).complete)
        val withTaskKey = generatePlaybookYaml(form).replace("      shell:", "      when: true\n      shell:")
        // `when:` at task level precedes the module line in this construction; the module
        // seen first wins, so use the field form instead:
        val withExtraField = generatePlaybookYaml(form).replace(
            "        content:",
            "        mode: \"0644\"\n        content:",
        )
        assertFalse(parsePlaybookYaml(withExtraField).complete)
        assertFalse(parsePlaybookYaml(withTaskKey).complete)
    }

    @Test
    fun blockScalarMarksTheParseIncomplete() {
        val yaml = generatePlaybookYaml(form).replace("content: \"key=value\\nsecond line\"", "content: |")
        assertFalse(parsePlaybookYaml(yaml).complete)
    }

    @Test
    fun emptyTaskListGeneratesEmptyTasksAndRoundTrips() {
        val yaml = generatePlaybookYaml(form.copy(tasks = emptyList()))
        assertTrue(yaml.contains("  tasks: []\n"))
        val parsed = parsePlaybookYaml(yaml)
        assertTrue(parsed.complete)
        assertTrue(parsed.form.tasks.isEmpty())
    }

    @Test
    fun booleanLikeHostNamesStayDistinctQuotedAliases() {
        val files = buildInventory(
            "",
            listOf(
                InventoryHost("true", "10.0.0.1", 22, "a", password = "1"),
                InventoryHost("yes", "10.0.0.2", 22, "a", password = "2"),
                InventoryHost("123", "10.0.0.3", 22, "a", password = "3"),
            ),
        )
        assertTrue(files.inventoryYaml.contains("\"true\":"))
        assertTrue(files.inventoryYaml.contains("\"yes\":"))
        assertTrue(files.inventoryYaml.contains("\"123\":"))
    }

    @Test
    fun variablesTfRoundTripsIncludingLiteralBackslashAndTemplates() {
        val vars = listOf(
            TfVariable("path", "C:\\new\\temp"),
            TfVariable("tmpl", "\${not_a_var} and %{ if x }"),
            TfVariable("token", "s3cr3t", sensitive = true),
        )
        val tf = generateVariablesTf(vars)
        assertEquals(vars, parseVariablesTf(tf))
    }

    @Test
    fun variableNamesAreTrimmedWhenGenerated() {
        // The editor validates the trimmed name, so generation must emit that same
        // name: " foo " is variable foo, never a block Terraform cannot refer to.
        val tf = generateVariablesTf(listOf(TfVariable(" foo ", "bar")))
        assertTrue(tf.contains("variable \"foo\" {"))
        assertEquals(listOf(TfVariable("foo", "bar")), parseVariablesTf(tf))
    }

    @Test
    fun literalDollarBraceDefaultRoundTripsAndEscapesItsFirstDollar() {
        // HCL's scanner takes "$$" as one template-escape token, so a literal
        // "$${x}" written plainly would leave "${x}" as a live interpolation.
        // The first dollar is escaped as \\u0024 before template doubling, and
        // the value still reads back as the literal the user typed.
        val vars = listOf(TfVariable("tmpl", "\$\${x}"), TfVariable("pct", "%%{x}"))
        val tf = generateVariablesTf(vars)
        assertTrue(tf.contains("\"\\u0024\$\${x}\""))
        assertTrue(tf.contains("\"\\u0025%%{x}\""))
        assertEquals(vars, parseVariablesTf(tf))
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
