package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.terraformVarReferences
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The `var.<name>` tokens the Terraform editor warns about when main.tf refers to a variable
 * that is not declared on its Variables tab (a warning only; the config still saves).
 */
class TerraformVarReferencesTest {

    @Test
    fun extractsEachReferencedVariableOnce() {
        val mainTf = """
            resource "aws_instance" "web" {
              ami = var.ami_id
              instance_type = var.instance_type
              tags = { Region = var.region }
            }
            output "again" { value = var.ami_id }
        """.trimIndent()
        assertEquals(setOf("ami_id", "instance_type", "region"), terraformVarReferences(mainTf))
    }

    @Test
    fun ignoresLookalikesThatAreNotReferences() {
        // No name after the dot, a name that starts with a digit, and `var` as part of a
        // longer word are not variable references.
        assertEquals(
            emptySet<String>(),
            terraformVarReferences("value = var. and var.9lives and myvar.region and avar.x"),
        )
    }

    @Test
    fun emptyMainTfHasNoReferences() {
        assertEquals(emptySet<String>(), terraformVarReferences(""))
    }
}
