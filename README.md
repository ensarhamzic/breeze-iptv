# Breeze IPTV

An open source IPTV player for Android phones and tablets, made to stay smooth with very large lists. You add your own playlist, with an Xtream Codes login or an M3U link.

**Breeze doesn't include or provide any channels.**

For phones and tablets. Android TV isn't supported.

<p>
  <img src="docs/screenshots/live-dark.png" width="24%" alt="Live TV with the current programs, dark theme">
  <img src="docs/screenshots/live-light.png" width="24%" alt="Live TV with the current programs, light theme">
  <img src="docs/screenshots/movie.png" width="24%" alt="The page of a movie">
  <img src="docs/screenshots/player.png" width="24%" alt="The player with the list of channels below it">
</p>
<p>
  <img src="docs/screenshots/tablet.png" width="97%" alt="A tablet with the menu, the channels and the picture side by side">
</p>

The channels, movies and pictures in the screenshots are invented.

## What it does

- **Live TV** with categories, favorites in your own order, recently watched channels, and what's on now
- **Past programs** on channels your provider records
- **Movies and series** that continue where you stopped
- **Search** over everything as you type, with or without accents
- **Player** with gestures, picture in picture, audio and subtitle choice, and reconnecting by itself
- **Several playlists**, refreshed automatically, in the background only on Wi-Fi. If a refresh fails, the old list stays.
- Dark and light theme, and a layout for tablets

The app is in English only. Casting, recording and M3U files from the phone aren't supported.

## Privacy

- No ads, accounts, analytics or tracking.
- Your login is stored encrypted on your device. Breeze sends it only to your provider and to the addresses in your playlist.
- Channel links in an M3U list usually contain the login too. Breeze takes it out before storing them. If it doesn't recognize the login, because the list's address or a link is written in an unusual way, those links are stored unencrypted, in storage that other apps can't read.
- Many providers use addresses that start with `http://`. The login then travels to them unencrypted, and the app says so when you add the playlist.

## Install

Breeze needs Android 8.0 or newer.

Download the APK from the [latest release](https://github.com/ensarhamzic/breeze-iptv/releases/latest) and open it on your phone or tablet. There is one file for all devices. Android asks once to allow installing apps from your browser or file manager.

## Build

You need JDK 17 or newer and the Android SDK. Set `ANDROID_HOME`, or write the path of the SDK as `sdk.dir` in `local.properties`.

```bash
git clone https://github.com/ensarhamzic/breeze-iptv.git
cd breeze-iptv
./gradlew :app:assembleDebug
```

The APK is then in `app/build/outputs/apk/debug/`.

Unit tests:

```bash
./gradlew :app:testDebugUnitTest
```

[AGENTS.md](AGENTS.md) has the device tests and benchmarks, the layout of the code, and the rules that are easy to break. [docs/design.md](docs/design.md) says what the app does and how it looks.

## License

[GPL-3.0](LICENSE). The app lists the licenses of the libraries and the font it uses.
