plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

/*
 * Release signing. The keystore lives outside the repo (default ~/.android/musicremote-release.jks,
 * override with -Pmusicremote.keystore=<path>). Its password comes from MUSICREMOTE_KEYSTORE_PASSWORD
 * or, on macOS, the Keychain item "musicremote-release". See docs/TECHNICAL.md.
 */
val releaseKeystore = file(
    providers.gradleProperty("musicremote.keystore").orNull
        ?: "${System.getProperty("user.home")}/.android/musicremote-release.jks",
)
val releaseKeyPassword: String? = if (!releaseKeystore.exists()) null else
    System.getenv("MUSICREMOTE_KEYSTORE_PASSWORD")?.takeIf { it.isNotEmpty() }
        ?: runCatching {
            providers.exec {
                commandLine("security", "find-generic-password", "-s", "musicremote-release", "-w")
                isIgnoreExitValue = true
            }.standardOutput.asText.get().trim().takeIf { it.isNotEmpty() }
        }.getOrNull()

android {
    namespace = "app.musicremote"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.musicremote"
        minSdk = 29
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"
    }

    signingConfigs {
        if (releaseKeyPassword != null) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = releaseKeyPassword
                keyAlias = "musicremote"
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: run {
                logger.warn("Release signing key not found: the release APK will be signed with the debug key. See docs/TECHNICAL.md.")
                signingConfigs.getByName("debug")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

ksp { arg("room.generateKotlin", "true") }

dependencies {
    implementation(project(":protocol"))

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-process:2.9.1")

    implementation(platform("androidx.compose:compose-bom:2025.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.media3:media3-session:1.7.1")
    implementation("androidx.media3:media3-common:1.7.1")

    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    implementation("androidx.room:room-paging:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")
    implementation("androidx.paging:paging-compose:3.3.6")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.10.2")

    testImplementation("junit:junit:4.13.2")
}
