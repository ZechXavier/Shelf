import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "dev.roy.applibrary"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.roy.applibrary"
        minSdk = 35
        targetSdk = 36
        versionCode = 4
        versionName = "1.0.3"
        // DexKit cache key: changes on every build so a stale launcher-targets
        // cache is never reused across module builds (same as upstream).
        buildConfigField("long", "APP_BUILD_TIMESTAMP", "${System.currentTimeMillis()}L")
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        debug {
            // Debug signing; installable for on-device testing.
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures {
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    // Modern Xposed API is supplied by the framework in hooked processes.
    compileOnly(libs.libxposed.api)
    testImplementation(libs.libxposed.api)
    // Module-app communication for modern remote preferences.
    implementation(libs.libxposed.service)
    // DexKit fallback lookups for the launcher (quickstep return target,
    // launcher mode manager) + LauncherDexResolver cache.
    implementation(libs.dexkit)
    testImplementation(libs.junit)
}

// Sandbox note: without preferIPv4Stack the test-executor JVM opens an IPv6
// socket for loopback, and the sandbox diverts it (connection never reaches
// the Gradle daemon). Force IPv4 on the test JVM.
tasks.withType<Test>().configureEach {
    systemProperty("java.net.preferIPv4Stack", "true")
}
