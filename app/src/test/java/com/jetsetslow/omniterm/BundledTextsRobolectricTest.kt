package com.jetsetslow.omniterm

import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.text.BundledTexts
import com.jetsetslow.omniterm.text.fillIn
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The texts the iOS app carries are the ones Android shows, plain and filled in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BundledTextsRobolectricTest {
    private val resources = ApplicationProvider.getApplicationContext<android.content.Context>().resources
    private val document = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/res/values/strings.xml") }.first { it.isFile }
        .let { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }

    private fun names(tag: String) = document.getElementsByTagName(tag)
        .let { found -> (0 until found.length).map { found.item(it).attributes.getNamedItem("name").nodeValue } }

    private fun id(name: String, type: String) =
        resources.getIdentifier(name, type, BuildConfig.APPLICATION_ID).also { check(it != 0) { "$type $name" } }

    /** One value for each place of [text]: a number where it wants one. */
    private fun values(text: String): Array<Any> {
        val places = Regex("%(?:(\\d+)\\$)?([sd])").findAll(text.replace("%%", "")).toList()
        val values = sortedMapOf<Int, Any>()
        places.forEachIndexed { index, place ->
            val at = place.groupValues[1].toIntOrNull() ?: (index + 1)
            if (values[at] !is Int) values[at] = if (place.groupValues[2] == "d") 1200 + at else "<$at>"
        }
        return Array(values.keys.maxOrNull() ?: 0) { values[it + 1] ?: "unused" }
    }

    @Test
    fun everyTextIsAndroidsOwn() {
        val names = names("string")
        assertEquals(names.size, BundledTexts.strings.size)
        names.forEachIndexed { index, name ->
            val android = resources.getString(id(name, "string"))
            val ios = BundledTexts.strings[index]
            assertEquals(name, android, ios)
            val values = values(android)
            if (values.isNotEmpty()) assertEquals(name, resources.getString(id(name, "string"), *values), fillIn(ios, *values))
        }
    }

    @Test
    fun everyCountedTextIsAndroidsOwn() {
        val names = names("plurals")
        assertEquals(names.size, BundledTexts.plurals.size)
        names.forEachIndexed { index, name ->
            val (one, other) = BundledTexts.plurals[index]
            for ((count, ios) in listOf(0 to other, 1 to one, 2 to other, 21 to other)) {
                assertEquals("$name $count", resources.getQuantityText(id(name, "plurals"), count).toString(), ios)
                val values = values(ios)
                if (values.isNotEmpty()) {
                    assertEquals("$name $count", resources.getQuantityString(id(name, "plurals"), count, *values), fillIn(ios, *values))
                }
            }
        }
    }
}
