import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

// AGP 9 má Kotlin vestavěný – plugin org.jetbrains.kotlin.android se nepoužívá.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Podpis release buildu (upload key pro Google Play). Hodnoty z keystore.properties v kořeni repa
// (je v .gitignore), nebo z proměnných prostředí EET_KEYSTORE, EET_KEYSTORE_PASSWORD, EET_KEY_ALIAS,
// EET_KEY_PASSWORD. Bez nich se release podepíše debug klíčem – jen pro zkoušku, na Play nepůjde.
val podpis = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.isFile }?.reader()?.use { load(it) }
}
fun podpisHodnota(klic: String, env: String): String? = podpis.getProperty(klic) ?: System.getenv(env)
val keystoreSoubor = podpisHodnota("storeFile", "EET_KEYSTORE")?.let { rootProject.file(it) }

android {
    namespace = "cz.eet.app"
    // Compose 1.12 a OkHttp 5.5 vyžadují kompilaci proti API 37; běží dál od Androidu 8 (minSdk 26).
    compileSdk = 37

    defaultConfig {
        // Identifikátor na Google Play – po prvním nahrání už nejde změnit. Balík kódu (namespace)
        // zůstává cz.eet.app, uživatel ho nevidí.
        applicationId = "cz.gabauer.eetpokladna"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        if (keystoreSoubor != null) {
            create("upload") {
                storeFile = keystoreSoubor
                storePassword = podpisHodnota("storePassword", "EET_KEYSTORE_PASSWORD")
                keyAlias = podpisHodnota("keyAlias", "EET_KEY_ALIAS")
                keyPassword = podpisHodnota("keyPassword", "EET_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("upload") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/INDEX.LIST", "/META-INF/io.netty.versions.properties")
        }
    }
    testOptions {
        unitTests.all { it.useJUnitPlatform() }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":eet-data"))
    implementation(libs.sqldelight.android.driver)
    implementation(libs.ktor.client.okhttp)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.work.runtime)
    implementation(libs.zxing.core)
    implementation(libs.play.services.auth)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.kotlin.test.junit5)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
