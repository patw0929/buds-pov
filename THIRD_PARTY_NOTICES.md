# 第三方軟體

本專案整體採 [GPL-3.0-or-later](LICENSE)。下列部分保留各自原本的授權。

## 移植、改寫的原始碼（在這份 git 裡）

| 來源（固定版本） | 授權 | 用在哪裡 |
|---|---|---|
| [OpenPocketCine](https://github.com/erik-sutton95/OpenPocketCine) `8e64db83816fc11759d8bb6c56e1e274f5dcb821` | [Apache-2.0](licenses/Apache-2.0.txt) | `reference-python/buds2pocket/` 的 `duml.py`、`camera.py`、`gimbal.py`、`ble.py`，再移植成 `Duml.kt`、`CameraLink.kt`、`Gimbal.kt`、`Pairing.kt`；`DumlTest.kt` 的測試值 |
| [OpenCine](https://github.com/erik-sutton95/OpenCine) `eb302d290a2f49c6a878e988350ad5c50cf1c9a8` | [Apache-2.0](licenses/Apache-2.0.txt) | 同上，以及 `BleLink.kt`、`CameraWifiJoiner.kt` 的做法 |
| [Sony Head Tracker](https://github.com/NicholasSlattery/sony-head-tracker) `48ff34cd71108ca3b6f0433a40f006a8f8c47acd` | [MIT](licenses/MIT-sony-head-tracker.txt) | 耳機資料格式與測試數值（`head.py`、`HeadMath.kt` 和相關測試） |
| [Gradle Wrapper](https://github.com/gradle/gradle) | [Apache-2.0](licenses/Apache-2.0.txt) | `gradlew`、`gradlew.bat`、`gradle/wrapper/` |

除了 Gradle Wrapper 是原版，其他都已改寫，和原版不同。

## 編譯時下載、會包進 APK 的程式庫（不在這份 git 裡）

| 程式庫 | 授權 |
|---|---|
| **`com.github.Flyfish233:spake2-java` 1.0.5**（[來源](https://github.com/Flyfish233/spake2-java)，由 Kadb 帶入；含改自 Signal curve25519-java 的部分） | **[GPL-3.0-or-later](licenses/GPL-3.0.txt)** |
| `com.flyfishxu:kadb`、`kadb-android` 2.1.1（[來源](https://github.com/flyfishxu/Kadb)） | [Apache-2.0](licenses/Apache-2.0.txt) |
| `dev.rikka.shizuku:api`、`provider`、`aidl`、`shared` 13.1.5，Copyright (c) 2021 RikkaW | [MIT](licenses/MIT-Shizuku-API.txt) |
| `cafe.cryptography:curve25519-elisabeth` 0.1.0，Copyright (c) 2019 Jack Grigg | [MIT，含 BSD 等部分](licenses/MIT-curve25519-elisabeth.txt) |
| `cafe.cryptography:ed25519-elisabeth` 0.1.0，Copyright (c) 2019 Jack Grigg | [MIT](licenses/MIT-ed25519-elisabeth.txt) |
| `org.bouncycastle:bcprov-jdk18on`、`bcpkix-jdk18on`、`bcutil-jdk18on` 1.83 | [Bouncy Castle（MIT 形式）](licenses/Bouncy-Castle.txt) |
| `org.lsposed.hiddenapibypass:hiddenapibypass` 6.1，Copyright 2021-2025 LSPosed | [Apache-2.0](licenses/Apache-2.0.txt) |
| `com.squareup.okio:okio`、`okio-jvm` 3.17.0 | Apache-2.0 |
| `org.jetbrains.kotlin:kotlin-stdlib`、`org.jetbrains.kotlinx:kotlinx-coroutines-*`、`org.jetbrains:annotations` | Apache-2.0 |
| `androidx.*`、`com.google.guava:listenablefuture`、`org.jspecify:jspecify` | Apache-2.0 |

因為包含 GPL-3.0-or-later 的程式庫，**編譯出來的 APK 對外發布時，整體要以 GPL-3.0 的條件提供**，包括附上授權並提供對應的完整原始碼。
