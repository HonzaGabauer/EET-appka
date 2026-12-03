import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-test-fixtures`
}

// Sdílený JVM modul: Android (minSdk 26) i desktop. Bytecode Java 17 = co umí AGP 8+.
// Kód smí používat jen API dostupné na Androidu 8 (java.security, java.time, java.util.Base64,
// javax.xml.parsers). javax.xml.crypto ani javax.xml.validation na Androidu nejsou – jen v testech.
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

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    // Kořen repa – testy z něj čtou docs/spec/EETXMLSchema.xsd.
    systemProperty("eet.repoRoot", rootDir.absolutePath)
    // Volitelné: složka s veřejnými testovacími .p12 playgroundu (do repa se nekopírují).
    System.getenv("EET_TEST_CERTS_DIR")?.let { environment("EET_TEST_CERTS_DIR", it) }
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
