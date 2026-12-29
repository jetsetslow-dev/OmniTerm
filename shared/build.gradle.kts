import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

// Code shared by the Android and iOS apps. commonMain is pure Kotlin: no android.*, no java.*, so
// the same logic and its tests run on both. The Android app depends on this module; the iOS app
// links it as the OmniTermShared framework.
plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.android.kotlin.multiplatform.library)
  alias(libs.plugins.jetbrains.compose)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
}

kotlin {
  android {
    namespace = "com.jetsetslow.omniterm.shared"
    // The same as the app: Compose 1.13 needs API 37.1.
    compileSdk {
      version = release(37) { minorApiLevel = 1 }
    }
    minSdk = 24
    // commonTest also runs on the JVM, beside the app's own unit tests.
    withHostTestBuilder {}.configure {}
    androidResources.enable = true
    compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
  }

  iosArm64()
  iosSimulatorArm64()

  // A dynamic framework: the app embeds it once, and its hosted XCTest bundle links that same copy
  // instead of carrying a second Kotlin runtime.
  targets.withType<KotlinNativeTarget>().configureEach {
    binaries.framework {
      baseName = "OmniTermShared"
    }
  }

  sourceSets {
    // Portable code shared by Android and iOS. No java.* / android.* here.
    commonMain.dependencies {
      implementation(libs.kotlinx.coroutines.core)
      implementation(project.dependencies.platform(libs.kotlinx.serialization.bom))
      implementation(libs.kotlinx.serialization.json)
      implementation(libs.androidx.room.runtime)
      // The file editor's Markdown preview parses with JetBrains' Kotlin Multiplatform parser
      // (Apache-2.0, depends on kotlin-stdlib only) and draws with the app's own renderer.
      implementation(libs.markdown)
      // The screens both apps share. On Android these only point at Jetpack Compose, whose versions
      // the app's Compose BOM decides.
      implementation(libs.compose.multiplatform.runtime)
      implementation(libs.compose.multiplatform.foundation)
      implementation(libs.compose.multiplatform.material3)
      implementation(libs.compose.multiplatform.icons.core)
      implementation(libs.compose.multiplatform.icons.extended)
      implementation(libs.lifecycle.multiplatform.runtime.compose)
      implementation(libs.compose.multiplatform.ui)
    }
    iosMain.dependencies {
      // SQLite built into the app. The driver for iOS's own SQLite does not link: its library calls
      // sqlite3_load_extension, which Apple leaves out.
      implementation(libs.androidx.sqlite.bundled)
    }
    commonTest.dependencies {
      implementation(kotlin("test"))
    }
  }
}

// Room writes the database code for each target. The schemas of all versions stay where the app's
// tests read them, so migrations can be written and tested against the committed prior shape.
val schemas = rootProject.layout.projectDirectory.dir("app/schemas").asFile.path
ksp {
  arg("room.schemaLocation", schemas)
}
dependencies {
  listOf("kspAndroid", "kspIosArm64", "kspIosSimulatorArm64").forEach { add(it, libs.androidx.room.compiler) }
}

// Every target's KSP exports into that one schema directory, and under the configuration cache
// tasks of a project can run side by side: one target then reads a schema file while another is
// still writing it. This service keeps the ksp tasks running one at a time.
abstract class RoomSchemaExportService : org.gradle.api.services.BuildService<org.gradle.api.services.BuildServiceParameters.None>

val roomSchemaExport = gradle.sharedServices.registerIfAbsent("roomSchemaExport", RoomSchemaExportService::class) {
  maxParallelUsages.set(1)
}
tasks.matching { it.name.startsWith("ksp") }.configureEach {
  usesService(roomSchemaExport)
}

// The database test upgrades an old database made from its exported schema. The simulator hands
// a variable named SIMCTL_CHILD_X to the test as X.
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
  environment("SIMCTL_CHILD_OMNITERM_SCHEMAS", "$schemas/com.jetsetslow.omniterm.data.AppDatabase")
}

// The app's texts for the screens both apps share. They stay in the Android app's strings.xml; this
// makes from it, for shared code, the ids (R.string.x, R.plurals.x), for Android this module's own copy
// of the resources, which the app's merge back into one, and for iOS the texts themselves. The ids are
// called TextIds, and imported as R: the Android build leaves a library's own classes named R out.
abstract class SharedTextsTask : DefaultTask() {
  @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val strings: RegularFileProperty
  @get:OutputDirectory abstract val common: DirectoryProperty
  @get:OutputDirectory abstract val android: DirectoryProperty
  @get:OutputDirectory abstract val ios: DirectoryProperty
  @get:OutputDirectory abstract val resources: DirectoryProperty

  @TaskAction
  fun write() {
    val file = strings.get().asFile
    val root = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
    fun children(of: org.w3c.dom.Element) =
      (0 until of.childNodes.length).map { of.childNodes.item(it) }.filterIsInstance<org.w3c.dom.Element>()
    val entries = children(root)
    entries.find { it.tagName != "string" && it.tagName != "plurals" }?.let { throw GradleException("${file.name}: <${it.tagName}> is not supported") }
    val texts = entries.filter { it.tagName == "string" }
    val counted = entries.filter { it.tagName == "plurals" }

    fun ids(keyword: String, value: ((String, String, Int) -> String)?) = buildString {
      append("package com.jetsetslow.omniterm.text\n\n/** The app's texts, from its strings.xml. */\n$keyword object TextIds {\n")
      listOf("string" to texts, "plurals" to counted).forEach { (kind, list) ->
        append("    ${if (value == null) "" else "actual "}object $kind {\n")
        list.forEachIndexed { index, entry ->
          val name = entry.getAttribute("name")
          val get = value?.let { " get() = ${it(kind, name, index)}" }.orEmpty()
          append("        ${if (value == null) "" else "actual "}val $name: Int$get\n")
        }
        append("    }\n")
      }
      append("}\n")
    }
    write(common, "TextIds.kt", ids("expect", null))
    write(android, "TextIds.android.kt", ids("actual") { kind, name, _ -> "com.jetsetslow.omniterm.shared.R.$kind.$name" })
    write(ios, "TextIds.ios.kt", ids("actual") { _, _, index -> "$index" })
    write(common, "BundledTexts.kt", buildString {
      append("package com.jetsetslow.omniterm.text\n\n/** The texts as the iOS app carries them, in the order of [TextIds]. */\nobject BundledTexts {\n")
      append("    val strings: Array<String> = arrayOf(\n")
      texts.forEach { append("        ${literal(it)},\n") }
      append("    )\n\n    /** One, and any other number. */\n    val plurals: Array<Pair<String, String>> = arrayOf(\n")
      counted.forEach { entry ->
        val forms = children(entry).associateBy { it.getAttribute("quantity") }
        if (forms.keys != setOf("one", "other")) throw GradleException("${entry.getAttribute("name")}: one and other are the only forms of an English text")
        append("        ${literal(forms.getValue("one"))} to ${literal(forms.getValue("other"))},\n")
      }
      append("    )\n}\n")
    })
    file.copyTo(resources.get().file("values/strings.xml").asFile, overwrite = true)
  }

  private fun write(directory: DirectoryProperty, name: String, text: String) = directory.get().file(name).asFile.writeText(text)

  /** [entry]'s text as Android reads it (quotes, escapes, white space), as a Kotlin literal. */
  private fun literal(entry: org.w3c.dom.Element): String {
    val raw = entry.textContent
    fun refuse(why: String): Nothing = throw GradleException("strings.xml, ${entry.getAttribute("name")}: $why: $raw")
    if (raw.startsWith("@") || raw.startsWith("?")) refuse("a reference is not supported")
    val text = StringBuilder()
    var quoted = false
    var gap = false
    var at = 0
    while (at < raw.length) {
      val char = raw[at++]
      if (!quoted && char.isWhitespace()) { gap = true; continue }
      if (gap && text.isNotEmpty()) text.append(' ')
      gap = false
      when (char) {
        '"' -> quoted = !quoted
        '\\' -> when (val escaped = raw.getOrNull(at++)) {
          'n' -> text.append('\n')
          't' -> text.append('\t')
          '"', '\'', '\\', '@', '?', '#' -> text.append(escaped)
          'u' -> { text.append(raw.substring(at, at + 4).toInt(16).toChar()); at += 4 }
          else -> refuse("the escape \\$escaped is not supported")
        }
        else -> text.append(char)
      }
    }
    Regex("%(?!(?:\\d+\\$)?[sd]|%)").find(text.toString().replace("%%", ""))?.let { refuse("only %s, %d and %% are supported") }
    return text.toString().map { char ->
      when (char) {
        '\\', '"', '$' -> "\\$char"
        '\n' -> "\\n"
        '\t' -> "\\t"
        else -> char.toString()
      }
    }.joinToString("", "\"", "\"")
  }
}

val sharedTexts = tasks.register<SharedTextsTask>("sharedTexts") {
  strings = rootProject.layout.projectDirectory.file("app/src/main/res/values/strings.xml")
  val made = layout.buildDirectory.dir("generated/sharedTexts")
  common = made.map { it.dir("common") }
  android = made.map { it.dir("android") }
  ios = made.map { it.dir("ios") }
}
kotlin {
  sourceSets {
    commonMain { kotlin.srcDir(sharedTexts.flatMap { it.common }) }
    androidMain { kotlin.srcDir(sharedTexts.flatMap { it.android }) }
    iosMain { kotlin.srcDir(sharedTexts.flatMap { it.ios }) }
  }
}
androidComponents.onVariants { variant ->
  variant.sources.res?.addGeneratedSourceDirectory(sharedTexts, SharedTextsTask::resources)
}
