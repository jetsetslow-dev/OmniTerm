pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    // Google's read-only mirror of Maven Central, first: Sonatype rate-limits the
    // shared GitHub-hosted runner egress IPs (403/429 since 2026, worsening with
    // retries), which surfaced here as plugin "not found" failures (the portal
    // redirects non-hosted artifacts to Maven Central). Same artifacts and
    // checksums, different host; Maven Central stays as fallback for anything
    // the mirror has not synced yet.
    maven {
      url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins {
  id("com.gradle.develocity") version "4.6.2"
  id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

// Publish a Build Scan only for the deliberately selected CI Gradle invocation in each job.
// Local builds remain private by default, and foreground upload ensures an ephemeral Actions
// runner cannot exit before the scan URL is printed.
val isCiBuild = !System.getenv("CI").isNullOrBlank()
val publishSelectedCiBuildScan = isCiBuild && System.getProperty("omniterm.publishScan") == "true"

develocity {
  buildScan {
    termsOfUseUrl.set("https://gradle.com/help/legal-terms-of-use")
    termsOfUseAgree.set("yes")
    // Keep the predicate non-capturing so Gradle's configuration cache never tries to serialize
    // the settings script object itself. Publish one selected successful build per job, plus any
    // failed CI build so its diagnostics are never lost. A job that holds a signing key passes
    // -Domniterm.publishScan=false: nothing about it goes to a third party, not even a failure.
    publishing.onlyIf {
      !System.getenv("CI").isNullOrBlank() &&
        System.getProperty("omniterm.publishScan") != "false" &&
        (System.getProperty("omniterm.publishScan") == "true" || it.buildResult.failures.isNotEmpty())
    }
    uploadInBackground.set(false)
    if (isCiBuild) {
      tag("CI")
      if (publishSelectedCiBuildScan) tag("Selected")
      System.getenv("GITHUB_WORKFLOW")?.let { value("GitHub workflow", it) }
      val repository = System.getenv("GITHUB_REPOSITORY")
      val runId = System.getenv("GITHUB_RUN_ID")
      if (!repository.isNullOrBlank() && !runId.isNullOrBlank()) {
        link("GitHub Actions run", "https://github.com/$repository/actions/runs/$runId")
      }
    }
  }
}

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    // Mirror first, as in pluginManagement above.
    maven {
      url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
    }
    mavenCentral()
  }
}

rootProject.name = "OmniTerm"

include(":app")
include(":shared")
include(":benchmark")
