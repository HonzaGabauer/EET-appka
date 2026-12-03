import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.sqldelight)
}

// Databáze tržeb a fronta odesílání. Sdílené pro Android i desktop: platforma dodá jen
// SQLite driver (AndroidSqliteDriver / JdbcSqliteDriver), HTTP engine pro Ktor a úložiště
// certifikátů. SQL musí běžet na SQLite 3.18 (Android 8) – výchozí dialekt SQLDelight.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
    explicitApi()
}

sqldelight {
    databases {
        create("EetDatabase") {
            packageName.set("cz.eet.data.db")
        }
    }
}

dependencies {
    api(project(":eet-core"))
    api(libs.ktor.client.core)
    api(libs.coroutines.core)
    api(libs.sqldelight.coroutines)

    testImplementation(testFixtures(project(":eet-core")))
    testImplementation(libs.sqldelight.sqlite.driver)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.coroutines.test)
    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
