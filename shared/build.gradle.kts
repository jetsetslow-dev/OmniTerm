import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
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
    compileSdk = 37
    minSdk = 24
    // commonTest also runs on the JVM, beside the app's own unit tests.
    withHostTestBuilder {}.configure {}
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
    }
    // Compose Multiplatform is the iOS app's UI for now. Android keeps its Jetpack Compose BOM
    // until screens move to commonMain, so the shipped app's dependencies do not change.
    iosMain.dependencies {
      // SQLite built into the app. The driver for iOS's own SQLite does not link: its library calls
      // sqlite3_load_extension, which Apple leaves out.
      implementation(libs.androidx.sqlite.bundled)
      implementation(libs.compose.multiplatform.runtime)
      implementation(libs.compose.multiplatform.foundation)
      implementation(libs.compose.multiplatform.ui)
    }
    commonTest.dependencies {
      implementation(kotlin("test"))
    }
  }
}

// Only the iOS code is Compose for now, so only it gets the Compose compiler: the Android side of
// this module stays plain Kotlin, with no Compose runtime on its classpath.
composeCompiler {
  targetKotlinPlatforms.set(setOf(KotlinPlatformType.native))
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
