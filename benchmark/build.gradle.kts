plugins {
    id("com.android.test")
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "com.jetsetslow.omniterm.benchmark"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        minSdk = 28
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // :app has a "distribution" flavor dimension this module doesn't declare.
        missingDimensionStrategy("distribution", "playStore")
    }

    buildTypes {
        create("benchmark") {
            isDebuggable = true
            signingConfig = getByName("debug").signingConfig
            // :app has no "benchmark" build type; benchmark against its release build.
            matchingFallbacks += "release"
        }
    }
    
    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true
}

dependencies {
    // Producer side of the baseline profile: the generator journey
    // (BaselineProfileGenerator) targets :app via targetProjectPath above. The
    // generation tasks are registered by the consumer plugin in :app; the producer
    // plugin collects what the journey records on device.
    implementation("androidx.test.ext:junit:1.3.0")
    implementation("androidx.test.espresso:espresso-core:3.7.0")
    implementation("androidx.test.uiautomator:uiautomator:2.4.1")
    implementation("androidx.benchmark:benchmark-macro-junit4:1.5.0")
}
