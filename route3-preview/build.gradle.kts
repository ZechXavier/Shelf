import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "dev.roy.shelf.preview"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.roy.shelf.preview"
        minSdk = 35
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-route3-preview"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    // Reuse the actual page, not the Shelf application module, catalog or Xposed code.
    sourceSets.named("main") {
        kotlin.directories.add(rootProject.file("app/src/main/java/dev/roy/applibrary/lsp/route3/ui").absolutePath)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}
