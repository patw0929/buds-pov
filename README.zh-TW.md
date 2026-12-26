<p align="center"><img src="docs/images/icon.svg" width="112" alt="Buds POV 圖示"></p>
<h1 align="center">Buds POV</h1>
<p align="center">你轉頭，鏡頭就跟著轉。</p>
<p align="center"><a href="README.md">English</a> · <b>正體中文</b></p>

Buds POV 是一個 Android App，讓雲台相機看向你看的地方。它從你戴著的耳機讀取頭部動作，再讓鏡頭轉到相同的方向。不用把相機戴在頭上，也能拍出第一人稱的畫面。

![三個 App 畫面：準備好了、跟隨中、暫停](docs/images/follow_zh.png)

> [!NOTE]
> 這是早期的非官方專案，和 DJI、Sony 沒有關係，也沒有得到它們的認可。目前只用一支手機、一副耳機和一台相機測試過。

## 運作方式

```mermaid
flowchart LR
    A["耳機<br>感應頭部動作"] -- 藍牙 --> B["手機<br>Buds POV"]
    B -- 相機 Wi-Fi --> C["雲台相機<br>轉到相同方向"]
```

全部都在手機上執行。使用時不需要電腦，手機也不用 root。

## 需要什麼

| | 條件 | 已確認 |
| --- | --- | --- |
| 相機 | 確認過的機型，其他機型 App 不會連線 | DJI Osmo Pocket 4 |
| 耳機 | 支援頭部追蹤（藍牙 HID） | Sony LinkBuds S |
| 手機 | Android 13 以上 | vivo X300 Pro，Android 17 |

完整清單在 [SUPPORTED_DEVICES.md](SUPPORTED_DEVICES.md)。其他耳機和手機也許能用，只是還沒有人試過。

## 安裝

目前還沒有可以直接下載的安裝檔，要自己編譯。需要 JDK 17、Android SDK（platform 36），以及一支打開 USB 偵錯的手機。

```bash
git clone https://github.com/patw0929/buds-pov.git
cd buds-pov
./gradlew :app:assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

## 第一次設定

只要做一次，幾分鐘就好，全部在手機上完成。

![三個 App 畫面：配對說明、連接相機、可以校正了](docs/images/setup_zh.png)

**1. 配對耳機。** 和平常一樣，在手機的藍牙設定裡配對。

**2. 讓手機讀到頭部動作。** Android 平常不讓 App 讀這些資料。Buds POV 用 Android 內建的開發者功能「無線偵錯」解除限制。

1. 連上任何一個 Wi-Fi。
2. 到「設定 → 開發人員選項」，打開「無線偵錯」。找不到開發人員選項時，到「關於手機」連點版本號 7 次。
3. 在 Buds POV 按「開始配對」，並允許通知。
4. 在無線偵錯裡按「使用配對碼配對裝置」。那個視窗要一直開著。
5. 拉下通知列，在 Buds POV 的通知輸入 6 位數。

**3. 連接相機。** 相機開機並靠近手機，關掉 DJI Mimo 和 VPN，再按「連接相機」。在相機螢幕上按同意，然後允許手機加入相機的 Wi-Fi。

## 每次使用

> [!WARNING]
> 雲台會自己轉動。請把相機立穩或拿直，清空周圍，手不要碰鏡頭。

1. **準備。** 相機切到「增穩」或「俯仰鎖定」模式，關掉 DJI Mimo 和 VPN。
2. **連線。** 戴上耳機，打開 Buds POV，按「連接相機」。耳機通常 7 秒左右會接上。
3. **校正。** 先看正前方，再依序往右轉頭、抬頭、頭往右歪。每個動作停住約 1 秒，震動就做下一個。

   ![三個校正畫面：往右轉頭、抬頭、頭往右歪](docs/images/calibrate_zh.png)

4. **檢查方向。** 轉轉頭，看畫面的方向對不對。這時鏡頭還不會動。
5. **開始。** 按「開始跟隨」，看正前方不要動，震動後鏡頭就會跟著你。
6. **放下相機前，先停止。** 不然下次拿起來時，鏡頭可能會自己轉動。

要**先連接相機，再校正**。加入 Wi-Fi 的視窗會打斷 App，清掉校正。

**手機重開機後**，要連上 Wi-Fi、打開無線偵錯，再開一次 Buds POV。不用重新配對，之後兩個都可以關掉。

## 跟隨的時候

| 發生什麼 | App 會怎麼做 |
| --- | --- |
| 拿著相機轉身 | 自動扣掉，鏡頭只跟著你的頭 |
| 手把斜超過 50°，或晃動太大 | 暫停並震兩下，回到 42° 以內就自動繼續 |
| 轉頭超過鏡頭能轉的範圍 | 鏡頭停在邊界 |
| 耳機資料中斷 | 暫停。3 秒內沒有恢復就停止 |
| 耳機重新連線 | 停止，並請你重新校正 |
| 離開 App 或關螢幕 | 停止。相機連線會保留 3 分鐘 |

**要停止時**，按住下方的大按鈕 0.4 秒。

**怕誤觸時**，按右上角的鎖頭。鎖定後返回鍵不會動作，長按鎖頭才能解鎖；停止鈕仍然可以用，要按住 1.5 秒。

<img src="docs/images/stop_zh.png" width="66%" alt="兩個 App 畫面：鎖定後的跟隨中、已停止">

## 調整手感

打開「更多 → 偏好設定」。跟隨時不能改設定。

- **跟隨速度上限**：每秒 30、60（預設）、90 或 120 度。90 和 120 還沒有在真的相機上測試。
- **平滑度**：穩定、平衡或靈敏。
- **頭部靈敏度**：你轉 1 度，鏡頭要轉多少。
- **其他**：左右或上下反轉、停止鈕、震動、外觀和語言。

## 遇到問題

| 問題 | 試試看 |
| --- | --- |
| 沒有耳機資料 | 等幾秒，App 會自己重試。還是沒有就點一下耳機，或把兩邊放回充電盒再拿出來 |
| 找不到相機，或相機沒有回應 | 關掉 DJI Mimo，完全關掉 VPN，靠近一點再試 |
| 校正停住，不會到下一步 | 動作做大一點，一次只往一個方向，並且停住 |
| 顯示「耳機角度在漂移」 | 頭不要動，等它穩定 |
| FPV 模式不能開始 | 把相機切回「增穩」模式 |
| 手機重開機後不能用 | 打開 Wi-Fi 和無線偵錯，再開 App |

如果剛才的動作怪怪的，在「已停止」畫面按「存下記錄」，可以留下最近 60 秒的資料。記錄只存在手機裡，App 不會上傳。

## 已知的限制

- 每次使用都要校正，因為耳機每次戴的角度都不太一樣。
- 耳機偶爾會漂移，或沒有送出資料，原因還不清楚。App 偵測到就會停止，但在那之前鏡頭可能會多轉約 10 度。
- 手把要大致拿直。斜超過 50° 就會暫停，所以不能橫著拿。
- App 用到 Android 和相機沒有公開說明的介面，手機或相機更新後可能會失效。

## 給開發者

<details>
<summary>怎麼讀到頭部動作</summary>

Android 13 加入了頭部追蹤感測器（`TYPE_HEAD_TRACKER`），但一般 App 看不到它。Buds POV 會連到手機自己的無線偵錯，啟動一個有 shell 權限的背景小程式，由它解除感測器限制，並接上耳機的 HID 通道。小程式只接受手機本機送來的固定指令，並用金鑰驗證，手機重開機後就會結束。

耳機每次戴的軸向都不同，所以要用三個校正動作算出來。

</details>

<details>
<summary>怎麼控制相機</summary>

App 先用藍牙配對，再加入相機的 Wi-Fi，每秒送出 20 次雲台的絕對角度。頭部資料超過 0.2 秒或雲台資料超過 0.3 秒沒有更新，就會送出停止指令。目標角度一定會限制在該機型確認過的範圍內。

</details>

<details>
<summary>程式與測試</summary>

App 用 Kotlin 和 Android 原生的 View 寫成。

| 路徑 | 內容 |
| --- | --- |
| `app/src/main/kotlin/com/budspov/` | App 本體 |
| `app/src/test/` | 單元測試，包含重播真實的頭部資料 |
| `reference-python/` | 電腦版，通訊協定和跟隨邏輯是從這裡移植的 |
| `recordings/` | 測試用的頭部資料記錄 |

```bash
./gradlew :app:testDebugUnitTest
```

</details>

試過其他手機或耳機嗎？歡迎[開一個 issue](https://github.com/patw0929/buds-pov/issues)，寫下型號、Android 版本和結果。相機要先做安全確認，請看 [SUPPORTED_DEVICES.md](SUPPORTED_DEVICES.md) 最後的說明。

## 授權與來源

Buds POV 以 [GPL-3.0-or-later](LICENSE) 授權，不提供任何保證。`reference-python/` 仍是 Apache-2.0。

這個專案建立在這些作品之上：

- [OpenCine](https://github.com/erik-sutton95/OpenCine) 和 [OpenPocketCine](https://github.com/erik-sutton95/OpenPocketCine)：相機通訊協定
- [Sony Head Tracker](https://github.com/NicholasSlattery/sony-head-tracker)：頭部資料格式

詳細內容在 [NOTICE](NOTICE) 和 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。DJI、Osmo、Sony、LinkBuds 是各自所有者的商標，這裡只用來說明相容性。
