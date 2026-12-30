plugins {
    id("com.android.application")
}

android {
    namespace = "com.budspov"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.budspov"
        minSdk = 33
        targetSdk = 36
        versionCode = 19
        versionName = "0.10.0"
    }
    // 金鑰和密碼都不在專案裡，由 tools/build_release.sh 帶入；沒有金鑰時正式版不簽章
    val keystore = providers.environmentVariable("BUDSPOV_KEYSTORE").orNull
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = providers.environmentVariable("BUDSPOV_STORE_PASSWORD").get()
            keyAlias = "budspov"
            keyPassword = storePassword
        }
    }
    buildTypes {
        release {
            // 不縮減程式：背景小程式靠類別名稱啟動，也用到隱藏介面
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }
    dependenciesInfo { includeInApk = false } // 只有 Google 看得懂的加密清單，不放進公開的 APK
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
