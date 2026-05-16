// SPDX-License-Identifier: GPL-3.0-or-later OR Apache-2.0
//
// Fork of libadb-android (https://github.com/MuntashirAkon/libadb-android)
// Modified with Conscrypt support for Xiaomi/HyperOS TLS 1.3 compatibility

plugins {
    id("com.android.library")
}

android {
    compileSdk = 37
    namespace = "io.github.muntashirakon.adb"

    defaultConfig {
        minSdk = 26
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.annotation)
    api(libs.bouncycastle.prov)
    api(libs.bouncycastle.pkix)
    implementation(libs.spake2.android)
    // Conscrypt for Xiaomi/HyperOS compatibility (provides consistent TLS 1.3 across devices)
    implementation(libs.conscrypt.android)

    testImplementation(libs.junit)
}
