import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

// Konzolový spouštěč pro ruční test spojení s EET (jen JVM, na Android se nedostane).
// HTTP přes Ktor (engine Java z JDK), stejný transport a fronta jako v appce.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(project(":eet-data"))
    implementation(libs.ktor.client.java)
    implementation(libs.sqldelight.sqlite.driver)
    implementation(libs.coroutines.core)
}

application {
    mainClass.set("cz.eet.cli.MainKt")
    applicationName = "eet-cli"
}

tasks.named<JavaExec>("run") {
    // Relativní cesty (certs/) se berou od kořene repa.
    workingDir = rootDir
    standardInput = System.`in`
    // Výpis v UTF-8 nezávisle na kódové stránce Windows (Gradle ho přepošle do konzole).
    jvmArgs("-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    // Ktor loguje přes SLF4J; konzole logger nepotřebuje, jen bez hlášky „No SLF4J providers“.
    jvmArgs("-Dslf4j.internal.verbosity=ERROR")
}
