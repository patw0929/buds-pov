<p align="center"><img src="docs/images/icon.svg" width="112" alt="Buds POV icon"></p>
<h1 align="center">Buds POV</h1>
<p align="center">Turn your head, and the camera turns with you.</p>
<p align="center"><b>English</b> · <a href="README.zh-TW.md">正體中文</a></p>

Buds POV is an Android app that points a gimbal camera wherever you look. It reads head movement from the earbuds you are already wearing and moves the camera to match, so you can film from your own point of view without a camera on your head.

![Three app screens: Ready, Following and Paused](docs/images/follow_en.png)

> [!NOTE]
> This is an early, unofficial project. It is not affiliated with or endorsed by DJI or Sony. It has been tested with one phone, one pair of earbuds and one camera.

## How it works

```mermaid
flowchart LR
    A["Earbuds<br>sense head movement"] -- Bluetooth --> B["Phone<br>Buds POV"]
    B -- Camera Wi-Fi --> C["Gimbal camera<br>turns to match"]
```

Everything runs on the phone. You do not need a computer while using it, and the phone does not need root.

## What you need

| | Requirement | Confirmed |
| --- | --- | --- |
| Camera | A confirmed model. The app refuses to connect to others | DJI Osmo Pocket 4 |
| Earbuds | Head tracking over Bluetooth HID | Sony LinkBuds S |
| Phone | Android 13 or later | vivo X300 Pro, Android 17 |

See [SUPPORTED_DEVICES.md](SUPPORTED_DEVICES.md) for the full list. Other earbuds and phones may work, but nobody has tried them yet.

## Install

There is no ready-made download yet, so for now you build the app yourself. You need JDK 17, the Android SDK (platform 36) and a phone with USB debugging turned on.

```bash
git clone https://github.com/patw0929/buds-pov.git
cd buds-pov
./gradlew :app:assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

## First-time setup

You only do this once. It takes a few minutes, all on the phone.

![Three app screens: pairing guide, connecting the camera and ready to calibrate](docs/images/setup_en.png)

**1. Pair your earbuds** with the phone in Bluetooth settings, as you normally would.

**2. Let the phone read head movement.** Android normally hides this data from apps. Buds POV lifts the restriction through Wireless debugging, a developer feature built into Android.

1. Join any Wi-Fi network.
2. Open **Settings → Developer options** and turn on **Wireless debugging**. If you cannot find Developer options, open **About phone** and tap the build number 7 times.
3. In Buds POV, tap **Start pairing** and allow notifications.
4. In Wireless debugging, tap **Pair device with pairing code**. Keep that window open.
5. Pull down the notification shade and type the 6 digits into the Buds POV notification.

**3. Connect the camera.** Turn it on near the phone, close DJI Mimo and any VPN, then tap **Connect camera**. Approve the request on the camera screen, then allow the phone to join the camera's Wi-Fi.

## Every time you use it

> [!WARNING]
> The gimbal moves by itself. Stand the camera securely or hold it upright, clear the space around it, and keep your hands off the lens.

1. **Get ready.** Put the camera in its stabilized or tilt lock mode. Close DJI Mimo and any VPN.
2. **Connect.** Put on the earbuds, open Buds POV and tap **Connect camera**. The earbuds usually take about 7 seconds.
3. **Calibrate.** Look straight ahead, then turn right, look up and tilt right. Hold each move for about a second; a buzz means go on to the next one.

   ![Three calibration screens: turn right, look up and tilt right](docs/images/calibrate_en.png)

4. **Check the direction.** Turn your head and watch the screen. The camera does not move yet.
5. **Start.** Tap **Start following**, look straight ahead and hold still until it buzzes. The camera now follows you.
6. **Stop before putting the camera down.** Otherwise it may start turning when you pick it up again.

Connect the camera *before* you calibrate. The Wi-Fi prompt interrupts the app and clears the calibration.

**After restarting the phone**, join Wi-Fi, turn on Wireless debugging and open Buds POV once. There is no need to pair again, and you can turn both off afterwards.

## While following

| What happens | What the app does |
| --- | --- |
| You hold the camera and turn your body | It allows for that, so the lens follows only your head |
| The handle leans more than 50° or shakes hard | Pauses and buzzes twice. It continues once the handle is within 42° |
| You look further than the lens can turn | The lens stops at its limit |
| Head data is interrupted | Pauses. It stops if the data does not return within 3 seconds |
| The earbuds reconnect | Stops and asks you to calibrate again |
| You leave the app or turn off the screen | Stops. The camera stays connected for 3 minutes |

**To stop**, hold the large button at the bottom for 0.4 seconds.

**To prevent accidental touches**, tap the lock at the top right. Back then does nothing, unlocking takes a long press, and the stop button still works if you hold it for 1.5 seconds.

<img src="docs/images/stop_en.png" width="66%" alt="Two app screens: Following with the touch lock on, and Stopped">

## Adjust how it feels

Open **More → Preferences**. Settings cannot be changed while following.

- **Speed limit:** 30, 60 (default), 90 or 120°/s. 90 and 120 have not been tested on a real camera.
- **Smoothness:** steady, balanced or responsive.
- **Head sensitivity:** how far the camera turns for each degree you turn.
- **Reverse directions, stop button, vibration, appearance and language.**

## Troubleshooting

| Problem | Try this |
| --- | --- |
| No head data from the earbuds | Wait a few seconds; the app retries by itself. Then tap an earbud, or put both in the case for a moment |
| Camera not found, or no answer | Close DJI Mimo, turn off the VPN fully, move closer and try again |
| Calibration does not move on | Make the moves bigger, one direction at a time, and hold each one |
| “Head tracking is drifting” | Hold your head still until it settles |
| Cannot start in an FPV mode | Switch the camera back to its stabilized mode |
| It stopped working after a restart | Turn on Wi-Fi and Wireless debugging, then open the app |

If something odd happens, tap **Save** on the Stopped screen to keep the last 60 seconds of data. Records stay on your phone, and the app never uploads them.

## Known limits

- You need to calibrate every time, because the earbuds never sit at exactly the same angle.
- The earbuds sometimes drift or stop sending data, and the cause is not known yet. The app detects this and stops, but the lens may turn about 10° before it does.
- The handle has to stay roughly upright. Following pauses beyond 50°, so you cannot hold the camera sideways.
- The app relies on Android and camera interfaces that are not officially documented. A phone or camera update could break it.

## For developers

<details>
<summary>How the app reads head movement</summary>

Android 13 added a head tracker sensor type (`TYPE_HEAD_TRACKER`), but ordinary apps cannot see it. Buds POV connects to the phone's own Wireless debugging service and starts a small helper with shell permissions. The helper lifts the sensor restriction and connects the earbuds' HID channel. It accepts only a fixed set of commands, from the phone itself, protected by a key. It ends when the phone restarts.

The axes differ each time the earbuds are worn, so the three calibration moves work them out.

</details>

<details>
<summary>How the app controls the camera</summary>

The app pairs over Bluetooth, joins the camera's Wi-Fi, then sends absolute gimbal angles 20 times a second. If head data is more than 0.2 seconds old, or gimbal data more than 0.3 seconds old, it sends a stop command. Targets are always kept within the confirmed range of the model.

</details>

<details>
<summary>Code and tests</summary>

The app is written in Kotlin with plain Android views.

| Path | Contents |
| --- | --- |
| `app/src/main/kotlin/com/budspov/` | The app |
| `app/src/test/` | Unit tests, including replays of real head data |
| `reference-python/` | The desktop version that the protocol and follow logic were ported from |
| `recordings/` | Head data recordings used by the tests |

```bash
./gradlew :app:testDebugUnitTest
```

Code comments are mostly in Traditional Chinese.

</details>

Tried another phone or pair of earbuds? Please [open an issue](https://github.com/patw0929/buds-pov/issues) with the model, Android version and what happened. Cameras need a safety check first; see the end of [SUPPORTED_DEVICES.md](SUPPORTED_DEVICES.md).

## License and credits

Buds POV is licensed under [GPL-3.0-or-later](LICENSE) and comes with no warranty. `reference-python/` remains under Apache-2.0.

It builds on the work of:

- [OpenCine](https://github.com/erik-sutton95/OpenCine) and [OpenPocketCine](https://github.com/erik-sutton95/OpenPocketCine): the camera protocol
- [Sony Head Tracker](https://github.com/NicholasSlattery/sony-head-tracker): the head data format

See [NOTICE](NOTICE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for details. DJI, Osmo, Sony and LinkBuds are trademarks of their owners and are used here only to describe compatibility.
