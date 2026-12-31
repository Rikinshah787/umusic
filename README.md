<p align="center"><img src="docs/logo.svg" width="120" alt="umusic logo"></p>

# umusic

A free music player for iPhone, Wear OS and Android, with no account. Search for a song on your wrist, and carry on listening on your phone.

| App | Folder | Built with | Plays |
| --- | --- | --- | --- |
| **iPhone** | [`ios/`](ios) | SwiftUI, AVFoundation, [YouTubeKit](https://github.com/alexeichhorn/YouTubeKit) | YouTube audio and music videos, your own files |
| **Wear OS** | [`wear/`](wear) | Kotlin, Compose for Wear OS, Media3, [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) | YouTube audio, your own files |
| **Android phone** | [`phone/`](phone) | Kotlin, Compose, Media3 | YouTube links in YouTube's own player (with its ads), your own files |

## Features

**On iPhone**

- Search for songs and artists, or browse by mood on Discover.
- Switch any YouTube song between **Song** and **Video**. Video plays the official music video when there is one, and otherwise the song's own video, which is often just the cover.
- Watch in full screen, in picture in picture or over AirPlay. Videos up to 10 minutes play in up to 720p, longer ones in 360p.
- Keep listening in the background, with lock screen and headphone controls.
- Queue songs, keep favourites, and add your own audio files to play offline.

**On Wear OS**

- Search by voice or keyboard, and play without a phone nearby.
- Keep favourites, and play music files stored on the watch offline.

**Together**

- Favourites stay in sync, and a song can move between the watch and the iPhone. See [below](#sync-between-watch-and-iphone).

The Android phone app is at an earlier stage: it has no search, favourites or sync yet.

## Sync between watch and iPhone

Wear OS watches can't pair with an iPhone the usual way, so the two apps talk directly, over Bluetooth or your Wi-Fi:

- Favourites added or removed on one appear on the other.
- When one is playing, the other offers to continue the song from the same place.

To connect them, open **Yours** on the iPhone and tap **Connect a watch**. On the watch, open **Connect iPhone** and enter the code.
Allow Bluetooth on both when asked, and keep them close together. Without Bluetooth, both need the same Wi-Fi. umusic must be open on the iPhone when they first connect.
Messages are encrypted with a key made from the code, and nothing goes through a server.

The Bluetooth connection is new and hasn't been tested on real devices yet. If it doesn't work for you, use the same Wi-Fi.

## Install

There are no ready-made downloads. You build the apps yourself.

### iPhone

You need Xcode 27 and iOS 18 or later. A free Apple ID is enough.

1. Connect the iPhone, and turn on **Settings > Privacy & Security > Developer Mode** on it.
2. In Xcode, add your Apple ID under **Settings > Accounts**.
3. Open `ios/umusic.xcodeproj`, pick your team under Signing & Capabilities, select your iPhone and press Run.
4. If iOS blocks the app the first time, trust your Apple ID on the iPhone under **Settings > General > VPN & Device Management**.

With a free Apple ID the app must be reinstalled every 7 days.

### Wear OS

You need JDK 21, the Android SDK and a watch with Wear OS 3 or later. On the watch, turn on Developer options, then Wireless debugging, and choose "Pair new device".

```sh
adb pair WATCH_IP:PAIRING_PORT      # asks for the code shown on the watch
adb connect WATCH_IP:DEBUG_PORT     # the port on the main Wireless debugging screen
cd wear && ./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
adb push song.mp3 /sdcard/Music/    # optional: your own music for offline play
```

### Android phone

Turn on USB debugging and connect the phone.

```sh
cd phone && ./gradlew :app:installDebug
```

## Rules the code must keep

- Streamed audio is never saved to disk.
- Favourites store song IDs only. Titles and artwork are looked up again when needed.
- umusic has its own name, logo and colours. It does not use the branding or screen layouts of any other music service.

## Good to know

- umusic is not connected to YouTube or Google. The iPhone and Wear OS apps read YouTube without its official player, which YouTube's [Terms of Service](https://www.youtube.com/t/terms) do not allow. You use them at your own risk, and they are not suitable for the App Store or Google Play.
- YouTube changes often, and playback can stop working until NewPipe Extractor or YouTubeKit is updated.

## Licence

[GPLv3](LICENSE), as NewPipe Extractor requires. YouTubeKit is MIT.
