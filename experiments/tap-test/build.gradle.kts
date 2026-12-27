plugins {
    id("com.android.application") version "9.5.3"
}

android {
    namespace = "com.budspov.taptest"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.budspov.taptest"
        minSdk = 33
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
