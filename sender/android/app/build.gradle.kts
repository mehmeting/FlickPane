import java.io.File
import java.io.FileInputStream
import java.util.Properties
import org.gradle.api.GradleException

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing is read from keystore.properties in this folder. Both that file and the
// signing/ folder are git-ignored. When keystore.properties is absent, release builds still
// compile but remain unsigned, so a fresh clone can build without any secrets.
val releaseSigningFile = rootProject.file("keystore.properties")
val releaseSigningProps = Properties()
val hasReleaseSigning = releaseSigningFile.isFile
if (hasReleaseSigning) {
    FileInputStream(releaseSigningFile).use { releaseSigningProps.load(it) }
    val requiredKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    val missingKeys = requiredKeys.filter { releaseSigningProps.getProperty(it).isNullOrBlank() }
    if (missingKeys.isNotEmpty()) {
        throw GradleException("keystore.properties is missing required entries: ${missingKeys.joinToString()}")
    }
}

android {
    namespace = "com.flickpane.sender"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.flickpane.sender"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "1.3.1"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                val configuredStore = releaseSigningProps.getProperty("storeFile")
                storeFile = if (File(configuredStore).isAbsolute) {
                    File(configuredStore)
                } else {
                    rootProject.file(configuredStore)
                }
                storePassword = releaseSigningProps.getProperty("storePassword")
                keyAlias = releaseSigningProps.getProperty("keyAlias")
                keyPassword = releaseSigningProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        viewBinding = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
}
