import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { alias(libs.plugins.android.application) }

val labHostSources = tasks.register<Sync>("syncLabHostSources") {
    from(rootProject.file("app/src/main/java/dev/roy/applibrary/lsp/route3")) {
        include("Route3StandardHostRead.kt", "Route3SurfaceLease.kt", "Route3PageHost.kt", "Route3Session.kt",
            "Route3AppLaunch.kt", "Route3ColorOsPaletteRead.kt", "Route3ColorOsSearchGlyphRead.kt",
            "Route3WorkspaceIconCoreRead.kt", "Route3StaticIconGeometry.kt", "catalog/**", "ui/**")
        exclude("catalog/Route3PlatformLaunch.kt")
        filter { line: String -> if (line == "import dev.roy.applibrary.R") "import dev.roy.shelf.route3lab.R" else line }
    }
    from(rootProject.file("app/src/main/java/dev/roy/applibrary/lsp")) {
        include("ShelfViewGeometry.kt", "LauncherCategoryPageRules.kt", "common/TerminalGesture.kt",
            "common/WorkspaceEdgeRead.kt", "common/EdgeSafeArea.kt")
    }
    into(layout.buildDirectory.dir("generated/labHostSources"))
}
val labLabels = tasks.register<Sync>("syncLabCatalogLabels") {
    from(rootProject.file("app/src/main/res")) { include("values/route3_categories.xml", "values-zh/route3_categories.xml") }
    into(layout.buildDirectory.dir("generated/labCatalogLabels"))
}

android {
    sourceSets.named("main") {
        kotlin.directories.add(layout.buildDirectory.dir("generated/labHostSources").get().asFile.absolutePath)
        res.directories.add(layout.buildDirectory.dir("generated/labCatalogLabels").get().asFile.absolutePath)
    }
    namespace = "dev.roy.shelf.route3lab"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.roy.shelf.route3lab"
        minSdk = 35
        targetSdk = 36
        versionCode = 7
        versionName = "0.3.3"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_21) } }

tasks.named("preBuild") { dependsOn(labLabels) }

tasks.matching { it.name.startsWith("compile") && it.name.endsWith("Kotlin") }.configureEach {
    dependsOn(labHostSources)
}

dependencies {
    compileOnly(libs.libxposed.api)
    testImplementation(libs.libxposed.api)
    implementation(libs.libxposed.service)
    testImplementation(libs.junit)
}
