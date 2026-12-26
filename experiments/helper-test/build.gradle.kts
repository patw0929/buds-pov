plugins {
    id("com.android.application") version "9.5.3"
}

android {
    namespace = "com.buds2pocket.helpertest"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.buds2pocket.helpertest"
        minSdk = 33
        targetSdk = 36
        versionCode = 2
        versionName = "0.2"
    }
    packaging { resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/{AL2.0,LGPL2.1}") }
}

dependencies {
    // 2.1.2 以後要 Kotlin 2.4 和 SDK 37，這台電腦的 AGP 內建的是 2.2.10
    implementation("com.flyfishxu:kadb:2.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation("junit:junit:4.13.2")
}
