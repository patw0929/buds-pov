# 已確認的裝置 / Confirmed devices

這裡只列在真機上實際跟隨過的裝置。沒有列出來，代表還沒有人測試過，不代表不能用。

Only devices that have actually been used for following are listed. If a device is missing, nobody has tested it yet.

## 相機 / Cameras

這張表是實際測試過的機型。App 也能連接 Osmo Pocket 3 和 4P，但**還沒有測試過，可能不支援，請自行注意**，連線後畫面會提醒。使用 Pocket 3 前，請先切到「增穩」模式；App 無法檢查它的模式，在 FPV 模式下雲台可能突然大幅轉動。其他機型不會連線。

This table lists the models that have been tested. The app can also connect to the Osmo Pocket 3 and 4P, but they are **untested and may not work, so use them at your own risk**. The app reminds you once connected. On a Pocket 3, switch to the stabilized mode first: the app cannot check its mode, and in FPV the gimbal may swing suddenly. It does not connect to any other model.

App 用相機送出的機型代碼辨認，所以相機可以自由命名。

The app recognizes the model by a code the camera sends, so you can name your camera anything.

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

用沒測試過的相機時，先把相機立穩、清空周圍，再用 App 的「更多 → 雲台測試」確認 10° 小動作的方向和停止都正確。正常的話，歡迎回報，我們會加進這張表。改表時，`CameraModel.kt` 也要一起改。

With an untested camera, stand it securely, clear the space around it and run **More → Gimbal test** first. Check that the 10° moves go the right way and stop. If they do, please tell us so we can add it here. Changes to this table also need a change in `CameraModel.kt`.
