import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing details live outside version control; see README.md.
val signing = Properties().apply {
    val text = providers.fileContents(rootProject.layout.projectDirectory.file("keystore.properties")).asText.orNull
    if (text != null) load(text.reader())
}

// A side-by-side copy for trying builds: -PidSuffix=.check, optionally with -PtestVersion and -PtestFeed.
val idSuffix = providers.gradleProperty("idSuffix").orNull
val feed = providers.gradleProperty("testFeed").orNull?.takeIf { idSuffix != null }
    ?: "https://api.github.com/repos/tacokev/PDFReader/releases/latest"

android {
    namespace = "com.example.pdfreader"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.pdfreader"
        minSdk = 29
        targetSdk = 37
        versionCode = 6
        versionName = "1.5"
        providers.gradleProperty("testVersion").orNull?.takeIf { idSuffix != null }?.let { versionName = it; versionCode = 1 }
        buildConfigField("String", "UPDATE_FEED", "\"$feed\"")
        manifestPlaceholders["cleartext"] = feed.startsWith("http:").toString()

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // The voice engine is large; ship only the ABI modern phones use.
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        if (signing.containsKey("storeFile")) create("release") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        debug { idSuffix?.let { applicationIdSuffix = it } }
        release {
            signingConfig = signingConfigs.findByName("release")
            optimization {
                enable = true
            }
            idSuffix?.let { applicationIdSuffix = it }
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        // C and C++ interfaces of the voice engine; the app only uses the JNI one.
        jniLibs.excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        // Tables for post-quantum ciphers that no PDF uses.
        resources.excludes += "org/bouncycastle/pqc/**"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    // On-device speech synthesis, fetched from the project's GitHub releases.
    implementation(variantOf(libs.sherpa.onnx) { artifactType("aar") })
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.pdfbox.android)
    implementation(libs.jsoup)
    implementation(libs.mlkit.text.recognition)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.print)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}