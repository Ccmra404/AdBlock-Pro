plugins {
    id("com.android.application") version "8.9.1"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

android {
    namespace = "com.ccmra.adblockpro"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ccmra.adblockpro"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "0.2.1"
    }

    buildFeatures {
        compose = true
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlinOptions {
        jvmTarget = "21"
    }

    // Bundle the repository webroot/ straight from the single source of truth.
    // No copy task and no timestamps, so the APK stays reproducible for F-Droid.
    sourceSets.getByName("main") {
        assets.srcDir(rootProject.file("../webroot"))
    }

    // The app only talks to the module over loopback/su: no packaged native code.
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")

    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Authentic HyperOS Miuix Compose library for dual-theme (Material 3 + Miuix) UI.
    implementation("top.yukonga.miuix.kmp:miuix:0.7.2")

    testImplementation("junit:junit:4.13.2")
}
