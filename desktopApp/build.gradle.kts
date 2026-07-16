import org.jetbrains.compose.desktop.application.dsl.TargetFormat

val desktopApiBaseUrl = providers.systemProperty("figurenote.apiBaseUrl")
    .orElse(providers.environmentVariable("FIGURE_NOTE_API_BASE_URL"))
    .orNull

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

dependencies {
    implementation(projects.shared)

    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutinesSwing)

    implementation(libs.compose.uiToolingPreview)
}

tasks.withType<JavaExec>().configureEach {
    if (desktopApiBaseUrl == null) {
        systemProperty("figurenote.allowInsecureLocalApi", "true")
    } else {
        systemProperty("figurenote.apiBaseUrl", desktopApiBaseUrl)
    }
}

compose.desktop {
    application {
        mainClass = "com.lestere.figurenote.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "com.lestere.figurenote"
            packageVersion = "1.0.0"
        }
    }
}
