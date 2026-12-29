package com.jetsetslow.omniterm

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The README's stated Room schema version must be the one the database declares. */
class ReadmeSchemaVersionTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .firstOrNull {
            File(it, "README.md").isFile &&
                File(it, "shared/src/commonMain/kotlin/com/jetsetslow/omniterm/data/AppDatabase.kt").isFile
        }
        ?: error("the repository root was not found")

    @Test
    fun theReadmeNamesTheCurrentSchemaVersion() {
        val database = File(root, "shared/src/commonMain/kotlin/com/jetsetslow/omniterm/data/AppDatabase.kt").readText()
        val version = Regex("""\bversion\s*=\s*(\d+)""").find(database)?.groupValues?.get(1)?.toInt()
            ?: error("AppDatabase's version was not found")
        val readme = File(root, "README.md").readText()
        val stated = Regex("""current schema v(\d+)""").find(readme)?.groupValues?.get(1)?.toInt()
            ?: error("the README no longer states a schema version")
        assertEquals("README's schema version", version, stated)
    }
}
