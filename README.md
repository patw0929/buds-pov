<p align="center"><img src="docs/images/icon.svg" width="112" alt="Buds POV icon"></p>
<h1 align="center">Buds POV</h1>
<p align="center">Turn your head, and the camera turns with you.</p>
<p align="center"><b>English</b> · <a href="README.zh-TW.md">正體中文</a></p>

Buds POV is an Android app that points a gimbal camera wherever you look. It reads head movement from the earbuds you are already wearing and moves the camera to match, so you can film from your own point of view without a camera on your head.

![Three app screens: Ready, Following and Paused](docs/images/follow_en.png)

> [!NOTE]
> This is a personal research project, not an official product. It is not affiliated with DJI, Sony or Insta360. It has been tested with one phone, one pair of earbuds and one camera.

## Why I made this

The Insta360 Luna Ultra has a head tracking accessory: put it on, and the camera turns with your head, which is great for first-person video. I wanted to film like that with a DJI Pocket camera, but as far as I know DJI does not offer anything similar. Some earbuds can already sense head movement, so I tried connecting the two, and that became Buds POV.

It works, but it is still far from convenient:

- **There is a lot to set up.** You need to turn on Developer options and pair once, start the app again after each phone restart, and calibrate every time you use it.
- **It is not stable enough yet.** The earbuds sometimes drift, disconnect or stop sending data, and then you have to stop and calibrate again.
- **Few devices are supported.** Only one combination has been confirmed so far.

Please treat it as an experiment, and do not rely on it for shots you cannot repeat.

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
| Camera | Osmo Pocket 3, 4 or 4P | DJI Osmo Pocket 4 |
| Earbuds | Head tracking over Bluetooth HID | Sony LinkBuds S |
| Phone | Android 13 or later | vivo X300 Pro, Android 17 |

See [SUPPORTED_DEVICES.md](SUPPORTED_DEVICES.md) for the full list. Other earbuds and phones may work, but nobody has tried them yet.

> [!CAUTION]
> **The Osmo Pocket 3 and 4P are untested.** They may not work, so use them at your own risk. The app can connect to them and will remind you. The first time, stand the camera securely, clear the space around it and run **More → Gimbal test** to check that it moves the right way and stops.

> [!TIP]
> **Using an iPhone?** Buds POV is for Android only. Take a look at [OpenPocketCine](https://github.com/erik-sutton95/OpenPocketCine), an open-source monitoring app for DJI Osmo Pocket cameras. Its iPhone version can control the gimbal with AirPods head tracking, which is still experimental.

## Install

1. On your phone, open the [Releases page](https://github.com/patw0929/buds-pov/releases) and download the newest `buds-pov-….apk`.
2. Open the downloaded file. The first time, Android asks you to let your browser or file manager **install unknown apps**. Allow it, then go back and install.
3. If Google Play Protect or your phone shows a warning, that is because the app does not come from Google Play. Only continue if you downloaded it from the Releases page above.

You can turn that permission off again afterwards. To update, install the newer APK over the old one; your settings and pairing stay.

These are early test versions, so expect some rough edges.

<details>
<summary>Build it yourself</summary>

You need JDK 17, the Android SDK (platform 36) and a phone with USB debugging turned on.

```bash
git clone https://github.com/patw0929/buds-pov.git
cd buds-pov
./gradlew :app:assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

A build of your own is signed with a different key, so Android will not install it over the downloaded version, or the other way round. Uninstall the first one before you switch, then set the app up again.

</details>

## First-time setup

You only do this once. It takes a few minutes, all on the phone.

![Three app screens: pairing guide, connecting the camera and ready to calibrate](docs/images/setup_en.png)

**1. Pair your earbuds** with the phone in Bluetooth settings, as you normally would.

**2. Let the phone read head movement.** Android normally hides this data from apps. Buds POV lifts the restriction through Wireless debugging, a developer feature built into Android.

Before you start:

- Connect the phone to any Wi-Fi network.
- Check that Settings has **Developer options**. If not, open **About phone** and tap the build number 7 times.

Then pair:

1. In Buds POV, tap **Start pairing** and allow notifications. The app takes you to Developer options.
2. Find **Wireless debugging** and **tap its name to open the next page**. Turning on the switch beside it is not enough; the pairing option is inside.
3. On the Wireless debugging page, make sure the switch at the top is on, then tap **Pair device with pairing code**.
4. A window appears with a 6-digit code. **Do not close it or switch to another app.** The code stops working once the window closes.
5. After a few seconds, Buds POV shows a notification titled **Enter the 6-digit code**. Tap **Enter code** on it, type the digits from the window and send. If the notification has gone, swipe down from the top of the screen to find it.
6. When you see **Paired**, go back to Buds POV. It continues by itself.

> [!TIP]
> Missed the notification, closed the window or waited more than about 2 minutes? Go back to Buds POV and tap **Start pairing** again. The code is different each time, so type the newest one.

**3. Connect the camera.** Turn it on near the phone, close DJI Mimo and any VPN, then tap **Connect camera**. Approve the request on the camera screen, then allow the phone to join the camera's Wi-Fi. The app remembers this camera and connects only to it next time. With several cameras nearby, or to switch, open **More → Choose camera**; the four characters match the end of the camera's name.

## Every time you use it

> [!WARNING]
> The gimbal moves by itself. Stand the camera securely or hold it upright, clear the space around it, and keep your hands off the lens.

1. **Get ready.** Put the camera in its stabilized or tilt lock mode. Close DJI Mimo and any VPN.
2. **Connect.** Put on the earbuds, open Buds POV and tap **Connect camera**. The earbuds usually take about 7 seconds.
3. **Calibrate.** Wait until the app says tracking is steady; this can take up to a minute. Look straight ahead, turn right, look ahead again, look up, then look ahead once more. Hold each for about a second; a buzz means go on to the next one. If the app also asks you to tilt right, do that too. Headphones other than the LinkBuds S always need it.

   ![Three calibration screens: look straight ahead, turn right and look up](docs/images/calibrate_en.png)

4. **Check the direction.** Turn your head and watch the screen. The camera does not move yet.
5. **Start.** Tap **Start following**, look straight ahead and hold still until it buzzes. The lens first turns to the front of the camera, wherever it was pointing, and then follows you.
6. **Stop before putting the camera down.** Otherwise it may start turning when you pick it up again.

Connect the camera *before* you calibrate. The Wi-Fi prompt interrupts a calibration in progress.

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

**To realign**, look straight ahead, tap an earbud once and hold still until it buzzes. Where you are looking becomes the new front, and the lens turns back to the front of the camera. Do not tap with your head turned, or the lens will be off by that angle. If your head keeps moving, nothing changes and you can tap again. Taps do not control music while following; you can turn this off in Preferences.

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
| The earbuds never connect, or you cannot calibrate | See [Earbuds will not calibrate](#earbuds-will-not-calibrate) below |
| Camera not found, or no answer | Close DJI Mimo, turn off the VPN fully, move closer and try again |
| Calibration does not move on | Make the moves bigger, one direction at a time, and hold each one. If that does not help, see [Earbuds will not calibrate](#earbuds-will-not-calibrate) below |
| “Head tracking is drifting” | Hold your head still until it settles |
| Cannot start in an FPV mode | Switch the camera back to its stabilized mode |
| It stopped working after a restart | Turn on Wi-Fi and Wireless debugging, then open the app |
| Wireless debugging is on, but the app cannot find it | Turn Wireless debugging off, wait a few seconds and turn it on again. Then go back to the app, and tap **Start** if nothing happens |

### Earbuds will not calibrate

Hearing sound does not mean head tracking is connected too. If the app stays on **Waiting for the headphones**, or calibration ignores your moves, try these in order and stop when it works.

1. **Put them back in the case.** If there is still no data after about 10 seconds, the app asks you to do this. Put both in, close the lid, wait a few seconds, then wear them again.
2. **Tap an earbud.** Sometimes this is enough to start the data.
3. **Wait.** The app keeps trying to reconnect for about half a minute.
4. **Disconnect and reconnect.** Do this for the earbuds in the phone's Bluetooth settings.
5. **Turn “Input device” off and on.** Open the details of the earbuds in Bluetooth settings to find it. Head movement arrives through this channel, so nothing works while it is off. The name may differ between phones.
6. **Restart the phone.** Then join Wi-Fi, turn on Wireless debugging and open Buds POV once.

Calibrate again after the earbuds reconnect.

### Save a record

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

The axes differ each time the earbuds are worn, so the calibration moves work them out. The LinkBuds S needs only two moves, because which side is left and which is right was the same in every recorded calibration. If the result looks unusual, the app asks for the third move as well.

</details>

<details>
<summary>How the app controls the camera</summary>

The app recognizes the camera by a model code in its Bluetooth advertisement, so you can name it anything. It pairs over Bluetooth, joins the camera's Wi-Fi, then sends absolute gimbal angles 20 times a second. If head data is more than 0.2 seconds old, or gimbal data more than 0.3 seconds old, it sends a stop command. Targets are always kept within the range confirmed on the Pocket 4, which is also used for the Pocket 3 and 4P.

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

Tried another phone or pair of earbuds? Please [open an issue](https://github.com/patw0929/buds-pov/issues) with the model, Android version and what happened. For a Pocket 3 or 4P, read the end of [SUPPORTED_DEVICES.md](SUPPORTED_DEVICES.md) first.

## License and credits

Buds POV is licensed under [GPL-3.0-or-later](LICENSE) and comes with no warranty. `reference-python/` remains under Apache-2.0.

It builds on the work of:

- [OpenCine](https://github.com/erik-sutton95/OpenCine) and [OpenPocketCine](https://github.com/erik-sutton95/OpenPocketCine): the camera protocol
- [Sony Head Tracker](https://github.com/NicholasSlattery/sony-head-tracker): the head data format

See [NOTICE](NOTICE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for details. DJI, Osmo, Sony, LinkBuds and Insta360 are trademarks of their owners and are used here only to describe compatibility and the background of this project.
