plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val luxinKeystorePath = System.getenv("LUXIN_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val luxinKeystorePassword = System.getenv("LUXIN_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val luxinKeyAlias = System.getenv("LUXIN_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val luxinKeyPassword = System.getenv("LUXIN_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val hasUnifiedSigning = luxinKeystorePath != null &&
    file(luxinKeystorePath).isFile &&
    luxinKeystorePassword != null &&
    luxinKeyAlias != null &&
    luxinKeyPassword != null
val moduleVersionCode = System.getenv("LUXIN_VERSION_CODE")?.toIntOrNull()?.takeIf { it >= 1 } ?: 1

android {
    namespace = "io.github.d3tal.luxin.dialogskip"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.d3tal.luxin.module.dialogskip"
        minSdk = 30
        targetSdk = 35
        versionCode = moduleVersionCode
        versionName = "0.1.0-luxin"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasUnifiedSigning) {
            create("luxin") {
                storeFile = file(luxinKeystorePath!!)
                storePassword = luxinKeystorePassword
                keyAlias = luxinKeyAlias
                keyPassword = luxinKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            if (hasUnifiedSigning) {
                signingConfig = signingConfigs.getByName("luxin")
            }
        }
        release {
            if (hasUnifiedSigning) {
                signingConfig = signingConfigs.getByName("luxin")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
