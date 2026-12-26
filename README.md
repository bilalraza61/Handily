# Handily: File Share

Hand files to the phone next to you. Pick them, show a code, and the other phone scans it. An iPhone or a computer can join in too, through its browser. The files go straight from one device to the other over Wi-Fi, without an account, a cloud or an internet connection.

## Download

**[Download Handily.apk](https://github.com/bilalraza61/Handily/releases/download/v1.3.1/Handily.apk)** (26 MB, for Android 7.0 or newer)

Tap the link on your phone, then open the downloaded file to install it. If Android doesn't allow it, tap Settings and allow your browser to install apps. The [release page](https://github.com/bilalraza61/Handily/releases/tag/v1.3.1) has every step and says what has been tested so far.

<p>
  <img src="docs/home.png" width="200" alt="Home screen with one half to receive and one to send" />
  <img src="docs/pick.png" width="200" alt="Three picked files and the button Show code" />
  <img src="docs/code.png" width="200" alt="QR code and typed code on the sending phone, with a button for iPhones and computers below" />
  <img src="docs/receiving.png" width="200" alt="The screen of the receiving phone filling up" />
  <img src="docs/saved.png" width="200" alt="List of saved files" />
  <img src="docs/history.png" width="200" alt="History with a transfer that stopped at 69% and a button to continue it" />
</p>

## What it does

- Sends any number of files of any type and size, in their original quality.
- Connects by QR code, or by a 12-character code if there is no camera.
- Sends to several phones at once.
- Reconnects by itself after the connection drops, and goes on in the middle of the file.
- Continues a transfer that stopped from History, for up to a week and even after the app was closed.
- Keeps going while you use another app or the screen is off.
- Takes files from the share menu of any other app.
- Encrypts everything on the way between two phones with Handily.
- Swaps files with an iPhone, iPad, Mac or PC through a page in its browser, without an app there. This way is not encrypted.

It runs on Android 7.0 and later, so an old phone and a new one can swap files. Both devices need to be on the same Wi-Fi. A hotspot on one of them works too.

### With an iPhone or a computer

To send, pick your files, tap **Show code** and then **Send to an iPhone or computer**. To receive, tap **Receive** and then **From an iPhone or computer**. An iPhone or iPad scans the QR code with its camera. On a computer, type the short address into the browser, and then the 6-digit code. Tap **Allow** on the phone, and the page opens.

<p>
  <img src="docs/browser-code.png" width="200" alt="QR code for an iPhone, with an address and a code for computers below it" />
  <img src="docs/browser-page.png" width="200" alt="The page on an iPhone, with files to download and a button to send some" />
  <img src="docs/browser-connected.png" width="200" alt="The Android phone, connected to an iPhone, with files that were sent and received" />
</p>

The page needs to stay open while it sends. Files that an iPhone loads end up in the Files app. Use this at home or on your own hotspot, not on public Wi-Fi.

## Run it

You need Node 22 or later, the Android SDK, and JDK 17 or 21 with `JAVA_HOME` pointing to it. Connect a phone with USB debugging turned on, or start an emulator.

```sh
npm install
npm run android
```

The app contains native code, so it doesn't run in Expo Go.

To build an APK that works without the development server:

```sh
npx expo prebuild --platform android
cd android
./gradlew assembleRelease
```

The APK ends up in `android/app/build/outputs/apk/release`. It is signed with the debug key, which is fine for your own phones but not for Google Play or for sharing it with others. Android doesn't install it over the downloaded Handily, which has a different key, so remove that one first.

The APK is about 26 MB and works on phones with 32-bit and 64-bit processors. For a single kind of phone it can be smaller: `-PreactNativeArchitectures=armeabi-v7a` makes one of 17 MB for cheap and older phones, which mostly run 32-bit versions of Android. An emulator on a PC needs `x86_64` there.

## Tests

```sh
npm test            # codes, formatting, history and every screen
npm run typecheck
npm run lint

cd android && ./gradlew :handily-transfer:testDebugUnitTest   # the transfer itself
```

## How it works

| Path | What is there |
| --- | --- |
| `src/app` | Screens. Each file is a route of [Expo Router](https://docs.expo.dev/router/introduction/). |
| `src/lib` | Codes, history, formatting, and the hooks that run a transfer. |
| `src/components` | Shared interface parts. `Vessel` is the screen that fills up with files. |
| `modules/handily-transfer` | The transfer itself, as a native module in Kotlin. |
| `plugins` | Changes to the generated `android` folder. The app builds on Windows, phones without a back camera can install it from Google Play, and phones set to Urdu or Arabic don't mirror the layout, because the text is English. |

The sending phone opens a port and shows a code that holds its local address, the port and a secret number. The receiving phone connects, shows what is on offer and downloads it once you accept. File data never passes through JavaScript, so speed depends on the Wi-Fi and large files don't slow down the interface.

For devices without Handily, `BrowserServer.kt` is a small web server. Its page is in `modules/handily-transfer/android/src/main/resources/handily-browser`.

`Wire.kt` describes the messages both phones exchange, and `src/lib/code.ts` the format of the code.

### Security

Between two phones with Handily:

- The connection uses TLS 1.3 with a certificate made for that one transfer. If one of the phones is older than Android 10, it's TLS 1.2.
- Both phones prove that they know the code before anything is shown or sent, using SPAKE2 ([RFC 9382](https://www.rfc-editor.org/rfc/rfc9382.html)). The proof is tied to the certificate, so someone on the same Wi-Fi can't sit between the phones. Nothing that the phones send can be used to work out the code.
- Anyone who sees the code can receive the files while it works, so only show it to people who may have them. It stops working after 10 minutes, or as soon as you leave that screen. A phone that used the code in time can still finish.
- After 5 wrong codes, the code stops working at once. The chance of guessing it by then is about 1 in 13 million.
- The history of transfers stays on the phone and isn't part of Android's backups. The [privacy policy](PRIVACY.md) lists everything the app uses.
- Received files can only end up in `Downloads/Handily`, whatever name the other phone gives them.

With a browser:

- The page uses plain HTTP, because browsers warn about every certificate that no authority has signed, and none signs one for a local address. Anyone who can listen in on the network can read the files.
- To connect, a device needs the 128-bit key in the QR code, or the 6-digit code. Then someone has to tap Allow on the phone, where they can compare a number with the one on the other device.
- Devices can join for 10 minutes. After 5 wrong codes, no more can. Those that have joined can go on until you disconnect them or leave the screen.
- The server only answers devices on the local network, and not under any domain name, so that other websites can't get at it.

## Good to know when you change things

- **Old versions of Android:** 7.0 is the oldest one that React Native supports. Up to Android 9, the phone asks for access to storage the first time someone saves files. Later versions don't need it.
- **Notifications:** from Android 13 on, the phone asks whether Handily may show them, before the first transfer. Transfers also run without them.
- **Phones with little memory:** Android closes the app soon after someone leaves it, sometimes even while its file picker is open. `HandilyTransferPackage.kt` and `PickFilesActivity.kt` make sure that shared files, links and picked files still arrive. To try it, press Home, run `adb shell am kill com.bilaldev61.handily` and share a photo to Handily.
- **Size of the APK:** `useLegacyPackaging` in `app.json` compresses the native libraries, which halves the download. Without it, the APK for phones also crashes at the start on devices with an Intel or AMD processor, such as a PC emulator, because React Native looks for the libraries of the wrong processor there.
- **Target SDK 37:** apps that target Android 17 need permission to use the local network. `src/lib/permissions.ts` already asks for it, but that has not been tried on an Android 17 phone.
- **iOS:** the screens would work there, but the native module exists only for Android and would have to be written in Swift.
- **Name and icon:** both are set in `app.json`. A new `package` makes it a different app for Android, so don't change that one after publishing.
