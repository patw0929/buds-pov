# buds2pocket

用 Sony LinkBuds S 的頭部動作，控制 DJI Osmo Pocket 4 的鏡頭方向。

```
LinkBuds S ──藍牙──> sony-head-tracker ──UDP 4243──> buds2pocket ──相機 Wi-Fi──> Pocket 4
                          （同一台電腦）
```

**狀態：尚未在真機上測試。** 封包格式已和上游的測試值、原始碼及真機擷取的姿態資料比對；
整條流程只在模擬相機上跑過。第一次請照下面的順序逐步確認。

## 需要

- 有藍牙和 Wi-Fi 的電腦（Windows 11、macOS 14 以上，或 Linux）
- Python 3.11 以上
- [sony-head-tracker](https://github.com/NicholasSlattery/sony-head-tracker/releases/latest)
- LinkBuds S 先用 Sony Sound Connect 更新韌體，再與**這台電腦**配對

## 安裝

```
pip install ".[ble]"
buds2pocket demo
```

`demo` 不需要硬體，用來確認安裝成功。

## 第一次使用

1. 開啟 sony-head-tracker，保持預設軸向（YXZ，反轉 X 和 Z）與 JSON 輸出 4243。
   Windows 若有聲音但沒有動作資料，按它的 **Repair Tracker**。
2. `buds2pocket calibrate`：照指示右轉、抬頭、右傾。
3. `buds2pocket monitor`：確認往右、往上都是正值。
4. 關閉手機上的 DJI Mimo，將 Pocket 4 開機並立穩，雲台周圍淨空。
5. `buds2pocket test-camera --ble`：在相機上同意配對，再把電腦的 Wi-Fi 連到畫面顯示的
   名稱。鏡頭應該右 10°、回來、上 10°、回來。
6. `buds2pocket run --ble --max-speed 30`：看向前方、頭不動，按 **C** 開始。
   方向都正確後，再拿掉 `--max-speed 30`。

電腦已連上相機 Wi-Fi 時，可以省略 `--ble`。

電腦連上相機 Wi-Fi 後通常會失去網路，這是正常的。

## 按鍵

| 鍵 | 功能 |
| --- | --- |
| C | 把目前的頭部與鏡頭方向設為正前方，開始跟隨 |
| 空白鍵 | 暫停／繼續 |
| R | 雲台回中，之後要再按 C |
| Q | 停止，還原雲台設定並離開 |

## 調整

| 參數 | 預設 | 說明 |
| --- | --- | --- |
| `--pan-gain` / `--tilt-gain` | 1.0 | 倍率。設 2 時，頭轉 20° 鏡頭轉 40° |
| `--reverse-pan` | 關 | 左右相反 |
| `--max-speed` | 120 | 最高轉速（度/秒） |
| `--smooth` | 1.5 | 越小越平穩，但延遲越高 |
| `--beta` | 0.08 | 越大，快速轉頭時延遲越低 |
| `--deadband` | 0.3 | 忽略小於此角度的抖動 |

## 安全行為

- 目標限制在水平 −48° 到 +225°、俯仰 −44° 到 +70°。
- 耳機資料超過 0.2 秒或雲台姿態超過 0.3 秒沒更新，就送出停止；恢復後會限速追上。
- 耳機座標重設，或相機切到 FPV、方向鎖定時，會停止並要求重新校正。
- 跟隨時會把雲台設為「快速、俯仰不鎖定」，離開時還原。

## 已知限制

- 頭部左右傾斜不會控制鏡頭；Pocket 的角度指令會忽略 roll。
- 水平方向可能會慢慢漂移，偏了就再按 C。
- 沒有顯示即時畫面。同時使用 Mimo 監看未經測試，請先關閉它。
- DJI 和 Sony 都沒有公開這些介面，韌體更新後可能失效。

## 測試

```
pip install ".[dev]"
python -m pytest
```

## 授權

Apache-2.0，來源見 `NOTICE`。與 Sony、DJI 無關，也未獲其認可。
