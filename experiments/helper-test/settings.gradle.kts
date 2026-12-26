// 免 Shizuku 的小測試，和正式 App 分開。用上層的 gradlew：./gradlew -p experiments/helper-test assembleDebug
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Kadb 配對用的 spake2-java 只放在 JitPack，限定只能抓這一個
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeModule("com.github.Flyfish233", "spake2-java") }
        }
    }
}
rootProject.name = "helper-test"
