import org.jetbrains.kotlin.gradle.dsl.JvmTarget

val injectedApiBaseUrl = providers.gradleProperty("figureNote.apiBaseUrl")
    .orElse(providers.environmentVariable("FIGURE_NOTE_API_BASE_URL"))
    .orNull

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
    }
}
dependencies {
    implementation(projects.shared)

    implementation(libs.androidx.activity.compose)

    implementation(libs.compose.uiToolingPreview)
    debugImplementation(libs.compose.uiTooling)
}

android {
    namespace = "com.lestere.figurenote"
    compileSdk {
        version = release(libs.versions.android.compileSdk.get().toInt()) {
            minorApiLevel = 0
        }
    }

    defaultConfig {
        applicationId = "com.lestere.figurenote"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0"
        manifestPlaceholders["figureNoteApiBaseUrl"] = injectedApiBaseUrl.orEmpty()
        manifestPlaceholders["figureNoteAllowInsecureLocalApi"] = "false"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    buildTypes {
        getByName("debug") {
            manifestPlaceholders["figureNoteApiBaseUrl"] =
                injectedApiBaseUrl ?: "http://10.0.2.2:8088/v1"
            manifestPlaceholders["figureNoteAllowInsecureLocalApi"] = "true"
        }
        getByName("release") {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
