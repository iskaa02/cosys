plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.cosys"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.cosys"
        // X25519 (KeyPairGenerator "XDH") needs API 33.
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }

    // Release key comes from ~/.gradle/gradle.properties (COSYS_STORE_FILE, COSYS_STORE_PASSWORD,
    // COSYS_KEY_ALIAS, COSYS_KEY_PASSWORD), never from the repo. Without it, release builds are signed
    // with the debug key: still installable, and an update over the debug build keeps its data.
    val storePath = providers.gradleProperty("COSYS_STORE_FILE").orNull
    signingConfigs {
        if (storePath != null) create("release") {
            storeFile = file(storePath)
            storePassword = providers.gradleProperty("COSYS_STORE_PASSWORD").get()
            keyAlias = providers.gradleProperty("COSYS_KEY_ALIAS").get()
            keyPassword = providers.gradleProperty("COSYS_KEY_PASSWORD").get()
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }
}

kotlin {
    compilerOptions {
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
        )
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.animation)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.graphics.shapes)
    debugImplementation(libs.compose.ui.tooling)
}
