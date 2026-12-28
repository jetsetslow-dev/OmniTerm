// Android's own plugin classpath includes bundletool, SDK, and Jetifier libraries. Substitute
// vulnerable versions before Gradle loads those tools, not just in the app's configurations.
//
// The module and versions are deliberately separate strings: the map KEYS are the VULNERABLE
// transitive versions this protection exists to catch, and Dependabot's Gradle parser treats any
// full "group:name:version" literal as a dependency declaration and "bumps" the key — turning the
// substitution into a useless identity mapping (seen in its PRs #37/#38). Keeping the coordinate
// split stops the false positives without ignoring the real dependencies.
buildscript {
  configurations.configureEach {
    resolutionStrategy.dependencySubstitution {
      val patchedModules = listOf(
        Triple("com.google.guava:guava", "30.1.1-jre", "33.6.0-jre"),
        Triple("org.apache.commons:commons-lang3", "3.16.0", "3.22.0"),
        Triple("org.bitbucket.b_c:jose4j", "0.9.5", "0.9.6"),
        Triple("org.bouncycastle:bcprov-jdk18on", "1.79", "1.87"),
        Triple("org.bouncycastle:bcpkix-jdk18on", "1.79", "1.87"),
        Triple("org.bouncycastle:bcutil-jdk18on", "1.79", "1.87"),
        Triple("org.jdom:jdom2", "2.0.6", "2.0.6.1"),
      )
      patchedModules.forEach { (moduleId, vulnerableVersion, patchedVersion) ->
        substitute(module("$moduleId:$vulnerableVersion"))
          .using(module("$moduleId:$patchedVersion"))
          .because("Avoid loading vulnerable transitive build dependencies")
      }
    }
  }
}

// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.kotlin.multiplatform.library) apply false
  alias(libs.plugins.kotlin.multiplatform) apply false
  alias(libs.plugins.jetbrains.compose) apply false
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.google.devtools.ksp) apply false
  alias(libs.plugins.roborazzi) apply false
}

val kotlinBaseline = libs.versions.kotlin.get()
val bouncyCastleBaseline = libs.versions.bcprov.get()
val guavaAndroidBaseline = libs.versions.guavaAndroid.get()

fun baselineAtLeast(actual: String, minimum: String): Boolean {
  // "4.1.142.Final" counts as 4.1.142.
  fun numbers(version: String) = version.substringBefore('-').split('.').map(String::toIntOrNull).takeWhile { it != null }.filterNotNull()
  val actualParts = numbers(actual)
  val minimumParts = numbers(minimum)
  for (index in 0 until maxOf(actualParts.size, minimumParts.size)) {
    val difference = actualParts.getOrElse(index) { 0 }.compareTo(minimumParts.getOrElse(index) { 0 })
    if (difference != 0) return difference > 0
  }
  return true
}

/** Raises a request below [minimum] to it; a dependency that asks for a newer fixed release keeps it. */
fun DependencyResolveDetails.atLeast(minimum: String, reason: String) {
  if (baselineAtLeast(requested.version.orEmpty(), minimum)) return
  useVersion(minimum)
  because(reason)
}

// Catalog upgrades must remain effective without permitting a later downgrade below the existing
// patched security floors. Keep these minima independent of the catalog being reviewed.
require(baselineAtLeast(bouncyCastleBaseline, "1.85.2")) {
  "The Bouncy Castle catalog baseline must be at least 1.85.2"
}
require(baselineAtLeast(guavaAndroidBaseline, "33.6.0")) {
  "The Android Guava catalog baseline must be at least 33.6.0"
}

// Android's lint, emulator, bundle and test tooling resolves several older transitive libraries
// even though the top-level plugins are current. Keep those build-time parsers and network stacks
// on patched, binary-compatible releases as well as hardening the dependencies packaged in APKs.
allprojects {
  configurations.configureEach {
    val resolvedConfigurationName = name
    resolutionStrategy.dependencySubstitution {
      // Split coordinates for the same reason as the buildscript block above: the keys must stay
      // at the VULNERABLE versions, and Dependabot rewrites full-coordinate literals.
      val patchedModules = listOf(
        Triple("com.google.guava:guava", "30.1.1-jre", "33.6.0-jre"),
        Triple("org.apache.commons:commons-lang3", "3.16.0", "3.22.0"),
        Triple("org.bouncycastle:bcprov-jdk18on", "1.79", bouncyCastleBaseline),
        Triple("org.bouncycastle:bcpkix-jdk18on", "1.79", bouncyCastleBaseline),
        Triple("org.bouncycastle:bcutil-jdk18on", "1.79", bouncyCastleBaseline),
      )
      patchedModules.forEach { (moduleId, vulnerableVersion, patchedVersion) ->
        substitute(module("$moduleId:$vulnerableVersion"))
          .using(module("$moduleId:$patchedVersion"))
          .because("Avoid resolving vulnerable transitive build dependencies")
      }
    }
    resolutionStrategy.eachDependency {
      when {
        resolvedConfigurationName == "kotlinAbiValidationCompatClasspath" &&
          requested.group == "org.jetbrains.kotlin" -> {
          // Kotlin 2.4.0 declares this internal tool classpath as the open range
          // [2.4.0-Beta2, 2.5.0). Every new beta/RC published by JetBrains therefore changes a
          // previously green build and trips strict dependency verification. Keep the ABI helper
          // on the same reviewed Kotlin baseline as the compiler plugin; intentional Kotlin
          // upgrades update both through the version catalog and verification metadata.
          useVersion(kotlinBaseline)
          because("keep ABI validation tooling reproducible and aligned with the Kotlin plugin")
        }
        requested.group == "io.netty" && requested.name.startsWith("netty-") -> {
          atLeast("4.1.142.Final", "align the Netty family to the patched security baseline")
        }
        // Keep the security floor aligned with reviewed catalog updates. A hardcoded 1.85.2
        // previously overrode the catalog's 1.86 and silently shipped the older provider.
        requested.group == "org.bouncycastle" && requested.name in setOf(
          "bcprov-jdk18on", "bcpkix-jdk18on", "bcutil-jdk18on"
        ) -> {
          useVersion(bouncyCastleBaseline)
          because("align Bouncy Castle runtime and Android build tooling to patched releases")
        }
        requested.group == "com.google.guava" && requested.name == "guava" &&
          requested.version.orEmpty().endsWith("-android") -> {
          useVersion(guavaAndroidBaseline)
          because("replace vulnerable Android-flavoured Guava transitives")
        }
        requested.group == "org.apache.commons" && requested.name == "commons-lang3" -> {
          atLeast("3.22.0", "use a release with bounded recursive processing")
        }
        requested.group == "org.apache.httpcomponents" &&
          requested.name in setOf("httpclient", "httpmime") -> {
          atLeast("4.5.14", "align Apache HttpComponents clients to the patched maintenance release")
        }
        requested.group == "org.apache.httpcomponents" && requested.name == "httpcore" -> {
          atLeast("4.4.16", "align Apache HttpComponents core with the patched client family")
        }
      }
    }
  }
}
