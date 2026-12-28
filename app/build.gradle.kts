import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val signingPropertiesFile = rootProject.file(".signing/signing.properties")
val releaseKeyStore = rootProject.file(".signing/music-demo.jks")
val releaseSigning = Properties().apply {
    if (signingPropertiesFile.isFile) signingPropertiesFile.inputStream().use { load(it) }
}
val hasReleaseSigning = signingPropertiesFile.isFile && releaseKeyStore.isFile
android {
    namespace = "com.ai.assistance.koisuru.musicdemo"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.ai.assistance.koisuru.musicdemo"
        minSdk = 26
        targetSdk = 36
        versionCode = 108
        versionName = "0.1.101"
    }
    if (hasReleaseSigning) signingConfigs {
        create("release") {
            storeFile = releaseKeyStore
            storePassword = releaseSigning.getProperty("storePassword")
            keyAlias = "music-demo"
            keyPassword = releaseSigning.getProperty("keyPassword")
        }
    }
    buildTypes {
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".playerpreview"
            versionNameSuffix = "-preview"
            matchingFallbacks += listOf("release")
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
        }
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }
dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.7.0")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation(platform("androidx.compose:compose-bom:2026.02.01"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("io.github.kyant0:backdrop:1.0.6")
    implementation("io.coil-kt:coil-compose:2.5.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}
