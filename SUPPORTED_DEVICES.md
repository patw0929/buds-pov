# 已確認的裝置 / Confirmed devices

這裡只列在真機上實際跟隨過的裝置。沒有列出來，代表還沒有人測試過，不代表不能用。

Only devices that have actually been used for following are listed. If a device is missing, nobody has tested it yet.

## 相機 / Cameras

App 只會連接這張表裡的相機。每個機型的轉動範圍不同，沒有確認過就轉動可能會傷到雲台。

The app connects only to cameras in this table. Each model has its own range, and moving an unconfirmed one could damage the gimbal.

| 機型 Model | 可用模式 Modes | 水平範圍 Pan | 俯仰範圍 Tilt | 確認日期 Confirmed |
| --- | --- | --- | --- | --- |
| DJI Osmo Pocket 4 | 增穩 Stabilized、俯仰鎖定 Tilt lock | −48° … +225° | −44° … +70° | 2026-12-26 |

## 耳機 / Headphones

耳機要支援 Android 頭部追蹤，也就是藍牙服務裡有 HID（`00001124`）。符合條件但不在表裡的耳機，App 會提醒「未測試」，仍然可以試用。

Headphones must support Android head tracking, which means they offer the Bluetooth HID service (`00001124`). The app marks others that meet this as untested, and you can still try them.

| 機型 Model | 資料頻率 Data rate | 確認日期 Confirmed |
| --- | --- | --- |
| Sony LinkBuds S | 約 about 25 Hz | 2026-12-26 |

## 手機 / Phones

需要 Android 13 以上，不需要 root。

Android 13 or later. Root is not needed.

| 機型 Model | Android | 確認日期 Confirmed |
| --- | --- | --- |
| vivo X300 Pro | 17 | 2026-12-26 |

---

新增相機前，要先在真機確認 10° 小動作的方向、範圍和停止都正確，再修改 `CameraModel.kt` 和這張表。

Before adding a camera, confirm on a real device that the 10° test moves the right way, stays in range and stops. Then update both `CameraModel.kt` and this table.
