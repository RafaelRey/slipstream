# slipstream

CarPlay for Android and Linux.

**Website and install guide: [cfraz89.github.io/slipstream](https://cfraz89.github.io/slipstream/)**

slipstream makes an Android phone or a Linux machine look like an iPhone to a wireless CarPlay
screen, such as a car stereo or a motorcycle dash. It shows its own screen there, and touch and the
dash's buttons work.

I made it to get better off-road navigation on my CFMOTO 1000MT-X. The bike's dash only works with
iPhones, and even then only allows a small set of apps. slipstream lets me use any app on it,
including a proper off-road navigation app with GPX routes.

<p>
  <img src="site/images/dash-home.webp" width="260" alt="Slipstream's home screen on the dash">
  <img src="site/images/dash-gpx.webp" width="260" alt="DMD2 following an off-road GPX route on the dash">
  <img src="site/images/dash-drawer.webp" width="260" alt="All apps on the dash">
  <img src="site/images/phone-remote.webp" width="170" alt="The phone remote">
</p>

The Android app, Slipstream, is where I'm doing most of the work now. I haven't needed the Linux app
for a while, so it hasn't been updated recently.

## Features

- **Slipstream mode:** the device becomes a second Android screen, separate from your phone's,
  so you can run any app on it. It comes with a launcher made for the dash, with large app icons,
  what's playing, the weather, and a status bar showing signal, battery and temperature.
- **Touchscreen and d-pad support:** you can choose what each button does.
- **Phone remote:** while connected, your phone shows back and home buttons and an app list for the
  dash.
- **Android Auto:** you can switch to Android Auto instead, at any time, even while connected.
- **No root needed:** it runs on a normal phone, through wireless debugging.

## Installing on Android

Tested on:
- **Phones:** Pixel 8, Pixel 10
- **Vehicles:** CFMOTO 1000MT-X

Other phones and dashes may work, but I haven't tried them.

[Download Slipstream](https://github.com/cfraz89/slipstream/releases/latest/download/Slipstream.apk)
and open the APK. Slipstream checks for updates itself and offers them on its main screen.

Slipstream starts a service of its own through Android's wireless debugging, which it pairs with
once. When you open Slipstream, it lists anything still left to set up (Developer options, wireless
debugging, pairing), then shows you how to pair with the dash. The
[website](https://cfraz89.github.io/slipstream/#install) has the full steps.

Once it's set up, Slipstream connects whenever the dash is on. At the top of the app you can choose
what the dash shows:

- **Slipstream mode** shows all your apps, the same as on your phone, with Slipstream's own home
  screen. Slipstream's service needs to be running.
- **Android Auto** shows Google's car interface, which only works with some apps. You need to start
  Android Auto's head unit server after every restart or Android Auto update. In Android Auto's
  settings, tap **Version** ten times, then tap **⋮ → Start head unit server**.

## Installing on Linux

See [`slipstream-linux/README.md`](slipstream-linux/README.md).

## What's in this repo

| | |
| --- | --- |
| [`slipstream-android/`](slipstream-android) | The Android app, **Slipstream**. Runs on a normal phone, with a shell service started over wireless debugging. |
| [`slipstream-linux/`](slipstream-linux) | The Linux app. Runs an app (such as Waydroid) or your desktop in its own compositor and sends it to the dash. Made for small boards, and packaged as a `.deb`. |
| [`libslipstream/`](libslipstream) | Code shared by both apps: Bluetooth iAP2, the CarPlay session and AirPlay screen streaming. |
| [`iap2-proto/`](iap2-proto) | iAP2 message encoding and decoding. |
| [`adb/`](adb) | A minimal adb client: wireless debugging pairing and shell commands, for the Android app to start its service. |
| [`cuda-dmabuf/`](cuda-dmabuf) | Optional NVIDIA zero-copy video encoding for the Linux app. |
| [`docs/`](docs) | Notes from working out the protocol: what each capture showed, and where things are up to. |
| [`site/`](site) | The website. |

AirPlay pairing and streaming come from [catplay](https://github.com/cfraz89/catplay).

## How it was made

slipstream was built from scratch. I recorded what real iPhones and real dashes send to each other
(Bluetooth logs, iAP2 traffic and AirPlay sessions) and worked out the protocol from that. No Apple
source code, SDKs or accessory documents were used. [`iap2.lua`](iap2.lua) is the Wireshark
dissector I wrote along the way.

## License

Licensed under either [Apache License 2.0](LICENSE-APACHE) or [MIT](LICENSE-MIT), at your option.
The exception is Slipstream's Android Auto receiver (`slipstream-android/app/aa-proto` and
`slipstream-android/app/src/io/github/cfraz89/slipstream/aa`). It's adapted from
[OpenCfMoto](https://github.com/zanderp/open-cfmoto) and
[headunit-revived](https://github.com/andreknieriem/headunit-revived), and licensed under the
[GNU AGPL v3](https://www.gnu.org/licenses/agpl-3.0.html). Because the Slipstream APK includes it,
the APK is released under the AGPL v3.

slipstream isn't affiliated with or endorsed by Apple. CarPlay and AirPlay are trademarks of Apple
Inc.
