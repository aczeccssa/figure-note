import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.kotlinSerialization)
    application
}

kotlin {
    jvmToolchain(17)

    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    // Ktor is intentionally client-only; the server transport remains Vert.x.
    implementation(projects.apiContract)
    implementation(libs.argon2.jvm)
    implementation(libs.hibernate.reactive.core)
    implementation(libs.hibernate.validator)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.logback.classic)
    implementation(libs.vertx.auth.jwt)
    implementation(libs.vertx.lang.kotlin)
    implementation(libs.vertx.lang.kotlin.coroutines)
    implementation(libs.vertx.pg.client)
    implementation(libs.vertx.web)
    implementation(libs.vertx.web.client)

    testImplementation(libs.kotlin.testJunit)
    testImplementation(libs.postgresql.jdbc)
    testImplementation(libs.testcontainers.junit)
    testImplementation(libs.testcontainers.postgresql)
}

application {
    mainClass = "com.lestere.figurenote.server.MainKt"
}
