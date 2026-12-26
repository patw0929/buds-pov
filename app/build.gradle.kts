plugins {
    id("com.android.application")
}

android {
    namespace = "com.buds2pocket"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.buds2pocket"
        minSdk = 33
        targetSdk = 36
        versionCode = 3
        versionName = "0.3"
    }
    packaging { resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/{AL2.0,LGPL2.1}") }
}

dependencies {
    // 連到手機自己的無線偵錯，啟動背景小程式。2.1.2 以後要 Kotlin 2.4 和 SDK 37
    implementation("com.flyfishxu:kadb:2.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    // Shizuku：背景小程式不能用時的備用。androidx.annotation 只是編譯用標註，執行時不需要
    for (name in listOf("api", "provider")) {
        implementation("dev.rikka.shizuku:$name:13.1.5") { exclude(group = "androidx.annotation") }
    }
    testImplementation("junit:junit:4.13.2")
}

// 端對端測試大多在等待真實時間，分開跑比較快
tasks.withType<Test>().configureEach { maxParallelForks = 5 }
