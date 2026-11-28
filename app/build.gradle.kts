import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
}

val route2ProbeBuild = providers.gradleProperty("shelfRoute2Probe").orNull == "true"
// On this branch a plain assemble must never silently produce the old clone.
val legacyBuild = providers.gradleProperty("shelfLegacyClone").orNull == "true"
val explicitLibrary = providers.gradleProperty("shelfRoute2Library").orNull == "true"
val drawerDemoBuild = providers.gradleProperty("shelfDrawerDemo").orNull == "true"
require(listOf(route2ProbeBuild, legacyBuild, explicitLibrary, drawerDemoBuild).count { it } <= 1) { "Choose only one Shelf entrypoint" }
val route2LibraryBuild = !route2ProbeBuild && !legacyBuild && !drawerDemoBuild

android {
    namespace = "dev.roy.applibrary"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.roy.applibrary"
        minSdk = 35
        targetSdk = 36
        // Recovery baseline: the route-two library artifact deliberately has *no* host hooks.
        versionCode = when { drawerDemoBuild -> 19; route2LibraryBuild -> 18; route2ProbeBuild -> 14; else -> 13 }
        versionName = when { drawerDemoBuild -> "1.5.0-drawer-demo.1"; route2LibraryBuild -> "1.5.0-route2-contained.1"; route2ProbeBuild -> "1.5.0-route2-probe.1"; else -> "1.5.0-interaction-debug.1" }
        buildConfigField("boolean", "DRAWER_DEMO", drawerDemoBuild.toString())
        buildConfigField("boolean", "ROUTE2_LIBRARY_BUILD", route2LibraryBuild.toString())
        buildConfigField("boolean", "ROUTE2_OBSERVE_ONLY", route2ProbeBuild.toString())
        buildConfigField("long", "APP_BUILD_TIMESTAMP", "${System.currentTimeMillis()}L")
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        debug {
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
    compileOnly(libs.libxposed.api)
    testImplementation(libs.libxposed.api)
    implementation(libs.libxposed.service)
    implementation(libs.dexkit)
    testImplementation(libs.junit)
}

tasks.withType<Test>().configureEach {
    systemProperty("java.net.preferIPv4Stack", "true")
}
