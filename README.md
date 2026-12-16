# FileShare

A simple app to send files between phones and computers on the same Wi-Fi. Any size: a 5 GB movie works the same as a photo.

## Features

- Send any files with **Share → FileShare** from any app, or with **Choose files** in the app. Then tap a nearby device.
- The other device gets an **Accept / Decline** prompt with the file names and total size. Received files are saved to **Download/FileShare**, including folders a sender shares.
- Large files are streamed straight from storage to the network, so memory use stays the same for any file size. On a good 5 GHz Wi-Fi network a 5 GB file takes a few minutes.
- Progress, speed and time left are shown in the app and in the notification. Transfers keep going with the screen off or in another app; the transfer can be cancelled from either side.
- Devices are found automatically. When a network blocks that (common with mesh, guest and some office Wi-Fi), the app also asks every address on the network directly. Tap **Search again** to repeat.
- **Pair with QR code**: one phone shows a code, the other scans it and connects directly, even when automatic discovery doesn't work.
- **Browser link**, for a phone or computer without any app: it scans a QR code (or types the address) and gets a simple web page to download the chosen files or send files to this phone. Downloads can be resumed by the browser if the Wi-Fi drops; uploads still need **Accept** on this phone.
- **Hotspot**, for when there is no shared Wi-Fi: this phone makes its own Wi-Fi network and shows a QR code that the iPhone or Android camera joins in one tap. Then use FileShare, LocalSend or the browser link over it.
- Rename this device (the name others see) from the menu.

## Works with iPhone, Mac, Windows and Linux

FileShare speaks the open [LocalSend protocol](https://github.com/localsend/protocol) (v2). Install the free [LocalSend](https://localsend.org) app on the iPhone, iPad or computer, and the two appear to each other under **Nearby devices**, in both directions, like AirDrop. If the iPhone doesn't see this phone, enter the address shown in FileShare's QR code screen in LocalSend.

Without LocalSend, use **Browser link**: Safari or any browser can download from this phone and send to it.

Real AirDrop isn't possible: it needs Apple's own Wi-Fi link (AWDL), which Android phones don't have.

## Privacy and security

No ads, no analytics, no tracking and no logging. The app never contacts any server; it only talks to devices on your local network.

- Every connection is encrypted (HTTPS). Each device has its own key and self-signed certificate, made on first start and kept only in the app's private storage. Devices are identified by the certificate's SHA-256 fingerprint, checked before any file data is sent, so another device can't pretend to be one you picked. Both sides present their certificates, as in LocalSend.
- The browser link is the exception: browsers refuse self-signed certificates, so it uses plain HTTP, like LocalSend's web share. Its address contains a random key that changes every time it is turned on, every request must carry it, and it only runs until you tap **Stop**. Uploads need **Accept**, and the page loads nothing from the internet.
- Nothing is received without your **Accept**. Offers are only shown while the app is open; otherwise they are declined.
- File names from senders are cleaned so files can't be written outside Download/FileShare.
- The device is only visible while the app is open, a transfer is running, or the browser link or hotspot is on. The notification shows when it is, with **Stop sharing**.
- Android backup and device-to-device transfer are turned off, so the device key never leaves the phone.
- Only `content://` links are accepted from other apps, never direct file paths.

Permissions: network access, Wi-Fi state and multicast (to find devices), notifications and a foreground service (to keep transfers running), camera (only for scanning a pairing QR code), nearby Wi-Fi devices (Android 13+) or location (Android 8–12, which ties hotspots to it; never used for location) only when you start a hotspot, and, on Android 9 and older, storage (to save into Download).

## Limitations

- Both devices must be on the same Wi-Fi network, or one on the other's hotspot. Bluetooth isn't used: it would take hours for a large file.
- The hotspot needs Android 8 or newer, has no internet, and some phones drop their own Wi-Fi connection while it is on. If the phone's normal hotspot is already on, use that network instead.
- In a browser, uploads to this phone and downloads use plain HTTP (see above), and a page can't send whole folders.
- An interrupted transfer starts that file again; the LocalSend protocol has no resume.
- Only one incoming transfer at a time.
- A LocalSend receiver that requires a PIN can't receive from FileShare yet; turn the PIN off in its settings.
- Sending a folder from the app isn't possible yet; folders sent from LocalSend are received with their structure.
- Some Wi-Fi networks isolate devices from each other (guest networks, "AP isolation"). Then nothing can connect; use a phone's hotspot instead.
- While a VPN covers FileShare, Android blocks incoming connections from the Wi-Fi network, so other devices can't send to this phone (and can't find it by scanning). The app shows a warning; exclude FileShare in the VPN app (in PrivacyShield or Rethink: **Apps → FileShare → Exclude**).
- On a computer, the firewall must let LocalSend receive connections. Windows asks the first time LocalSend starts; on a network marked "Public", allow it there too.

## Download / build

The app is built by GitHub Actions ([`.github/workflows/android.yml`](.github/workflows/android.yml)) on every push to `main`, or manually from the **Actions** tab (**Android Build** → **Run workflow**).
Only a signed release build is made: minified, without logging, and not debuggable. No debug or unsigned APK is ever built; the build fails if the key is missing.
It is signed with the FileShare release key, stored only as GitHub Actions secrets (`FILESHARE_KEYSTORE_BASE64`, `FILESHARE_KEYSTORE_PASSWORD`, `FILESHARE_KEY_ALIAS`), so every new build installs as an update.
Download the newest signed APK from [FileShare.apk](https://github.com/jayveerraj/FileShare/releases/latest/download/FileShare.apk).

## Credits

- [LocalSend](https://github.com/localsend/localsend) by Tien Do Nam and contributors, for the open [LocalSend protocol](https://github.com/localsend/protocol), which FileShare implements so it works with LocalSend on every platform. No LocalSend code is copied; the protocol was implemented from its documentation.
- [ZXing](https://github.com/zxing/zxing) (Apache-2.0) for making QR codes, and [ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded) by JourneyApps (Apache-2.0) for scanning them.
- [Material icons](https://github.com/google/material-design-icons) by Google (Apache-2.0) for the app and device icons.

## License

GPL-3.0, see [LICENSE](LICENSE).
