# Breeze IPTV: guide for coding agents

Open source IPTV player for Android phones and tablets. Xtream Codes and M3U. No ads, accounts or tracking. GPL-3.0. Touch only: no Android TV work.

## Start here

- [docs/design.md](docs/design.md): what the app does and how it looks. This is the authority.
- [docs/plan.md](docs/plan.md): the 16 tasks the first version was built in. All done. The code goes before it.
- [docs/mockup.html](docs/mockup.html): the screens.
- `.superpowers/sdd/plan/progress.md`: every decision that changed the plan, and postponed small fixes. Local only, not in git. If it exists, read it before changing something it decided.

The owner often writes in Serbian: answer them in plain Serbian. Everything in the repo and the app is in English: screen text, code, comments, commits and docs.

## Never

- Never read, move, commit, upload or print anything in `signing/`. It holds the release key and is ignored by git. The only use is signing a release the owner asked for.
- Never run `git clean -x` or `git add -f`: the first deletes the key, the second can publish it. Stage files by path.
- Never put a real server address, username, password or playlist in code, tests, commits, logs, screenshots or reports. Tests use `http://example.test:8080`, `demo`, `secret`, or a local mock server.
- Never install on a physical phone unless the owner allows it. Use an emulator, and always set `ANDROID_SERIAL`.
- Never add ads, analytics, Google Play Services, or a dependency that is not compatible with GPL-3.0.

## Commands

On Windows run these in Git Bash. `local.properties` must contain `sdk.dir`. Builds need JDK 17 or newer.

```bash
./gradlew :app:testDebugUnitTest                        # unit tests
./gradlew :app:testDebugUnitTest --tests '*M3uParserTest'   # one class
./gradlew :app:assembleDebug                            # debug APK
./gradlew :app:assembleBenchmark                        # like the release, with the debug key: only for measuring

# Emulator: check the serial with `adb devices` first
export ANDROID_SERIAL=emulator-5554
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 shell am start -W -n io.github.ensarhamzic.breeze/.MainActivity

# One device test or benchmark, never the whole set by accident
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=io.github.ensarhamzic.breeze.SearchBenchmark
```

`RealListTest` takes `server`, `username` and `password` as such arguments and is skipped without them. Only the owner runs it with a real login. A connected test removes the app and its lists from the device afterwards.

Run only one Gradle build at a time in this folder.

## Layout

One module, `app`, package `io.github.ensarhamzic.breeze`.

| Path | Job |
|---|---|
| `AppContainer.kt` | creates and connects the parts by hand, no DI library |
| `data/db/` | Room database |
| `data/SearchText.kt` | turns names and queries into plain searchable text |
| `data/WatchTracker.kt` | how far movies and episodes were watched, and what to continue |
| `data/Downloads.kt` | downloads a guide or an M3U list to a file in the cache first, and deletes it after use |
| `data/VodDetails.kt`, `data/Episodes.kt` | what the server says about one movie or series, and the order of episodes |
| `data/playlist/` | saved playlists, sealed logins and stream links |
| `data/refresh/` | list import, automatic refresh and its background job |
| `data/guide/` | TV guide import, and asking about single channels that it has nothing about |
| `data/m3u/` | M3U reading |
| `data/xtream/` | Xtream Codes API |
| `playback/` | the one player: `PlayerController` decides and reconnects, `ExoStreamPlayer` carries it out; `CatchUp.kt` makes the links of past programs |
| `ui/theme/` | colors and the Onest font |
| `ui/shell/` | routes, the menu and where Back leads; `TwoPane` for two columns from 840 dp: ask `LocalIsWide`, not the window, which turns while the picture is in full screen |
| `ui/add/` | the form for adding or editing a playlist |
| `ui/playlist/` | playlists and settings, expiry, licenses |
| `ui/live/` | live TV, and the parts its list shares with movies and series: `ShelfViewModel`, `ShelfScreen`, the category sheet, and the list of a channel's programs. `VisibleGuide` is shared with search |
| `ui/search/` | one search over channels, movies and series, and the results as you type |
| `ui/vod/` | movies and series: the grid of posters and the page of each one |
| `ui/player/` | the player: picture, controls, gestures, seeking, next episode, full screen, picture in picture; `MediaButtons.kt` answers headsets and the system |
| `ui/LoadErrorText.kt` | the text for every loading error, for all screens |
| `.github/workflows/build.yml` | unit tests and a debug APK on every push and pull request. No release signing |
| `app/src/test/` | unit tests, Robolectric on SDK 35 |
| `app/src/androidTest/` | device tests and benchmarks; `PlaybackDeviceCheck` needs `server/playback_server.py` running, which also has two whole mock Xtream servers with archives (ports 8092 and 8093) |

## Rules that are easy to break

- **Lists are huge.** A real one has 28,000 channels, or 150,000 M3U entries in 40 MB. Read responses as a stream and never hold a whole one in memory.
- **The old list must survive.** A download can be cut in half, or a server can answer 200 with an empty list. Fill staging tables and swap in one transaction only when that part is complete. Writing straight into the main tables also makes the visible list reload constantly.
- **A cut guide is used, a cut list is not.** The guide and an M3U list are downloaded to a file in the cache first, at full speed, because servers cut slow readers off (`Downloads`). The file holds the login and is always deleted. An M3U list has no end mark: one that stops in the middle of a line, before the address of an entry, was cut off. A whole `#EXTINF` line at the end can be a closing line. What arrived of a cut one replaces the old programs channel by channel, and only a complete one sets `guideUpdatedAt`. With several addresses, a complete one goes before a cut one. Once complete ones cover every channel the guide is complete, and nothing more is downloaded. Programs asked for one channel are stored under `streamGuideId()`, which no import may delete.
- **Past programs only for archives.** `Item.archiveDays` says how far back each channel's programs are kept. Everything that stores or deletes programs must follow it, or the guide grows by days for 28,000 channels.
- **Times in archive links are a clock's, and it matters whose.** Xtream, and `xc` in an M3U list: the server's (`Playlist.serverZone`), or UTC if that isn't known, never the phone's. Any other M3U link with a date or hour in it: the server's if known, or else the phone's, as other players do. Seconds since 1970, as in `shift`, have no time zone. `playback/CatchUp.kt` builds these links. Test with a server in another zone, and across a change to summer time.
- **One stream at a time.** Many subscriptions allow a single connection, so the app has exactly one player and stops the old stream before opening the next.
- **Change a playlist only through `AutoRefresh.whileStopped()`.** It stops the downloads first; otherwise an old one writes into the changed or removed playlist.
- **The media session is not the player.** It presses the buttons of `PlayerViewModel`, and `PlayerController` alone has the sound focus. It lives only while the player is open and can be seen. Its metadata is the name: no link, no id.
- **A new library goes into the licenses** in `ui/playlist/Licenses.kt`; `LicensesTest` fails until it is there.
- **Servers are inconsistent.** The same field can be a number, text, empty or null. A wrong password can come back as HTTP 512.
- **Logins leak easily.** M3U stream links contain the username and password. So can `catchup-source`, which is why `Item.archiveUrl` is hidden the same way. Keep them out of stored links, displayed names, errors, exception messages and `toString()`.
- **A slow movie is not a dead one.** While bytes arrive (`Snapshot.bytes`), an opening or waiting movie or past program is given up only after `ARRIVING_LIMIT_MS`: opening it again throws away the index that took so long. Live keeps its short limits.
- **Some servers can't seek.** They ignore `Range` and send the whole file. `StreamCalls` notices, and the movie then plays from the beginning without a seek bar. The same is done for an mkv whose seek table, at its end, is missing.
- **A movie can stop without an error.** Media3 lets the time run on to the declared length when the data stops cleanly. `Snapshot.isOver` tells, and `PlayerController` treats it as a lost connection.
- **Posters are software bitmaps.** With hardware bitmaps, flinging the grid stuttered on the emulator.
- **Search is a plain scan** with `instr` over `searchName`, not a text index. On an emulator the slowest query on 100,000 items took about 23 ms. It has to walk the index in list order: by key, it takes 140 ms, because the keys of an M3U list are in mixed order. Changing `searchText()` means recomputing stored names. The search and the marking of what was found both use `searchWords()`.
- **Every table owned by a playlist** has a foreign key to `Playlist` with cascade delete.
- **Database changes** need the exported schema in `app/schemas` committed.
- **Media3 stays at 1.9.0** together with the Jellyfin FFmpeg decoder. Raise both or neither.
- **`compileSdk` is 37**, so Compose BOM stays at 2026.09.00. The next one checked, 2026.12.00, needs 37.1. So does Coil 3.7.0, which is why Coil stays at 3.6.3.
- **Screen text** goes in `res/values/strings.xml`, in English only. There are no translations. `MainActivity` is in English on every phone, so for a date or clock use `timeText()` and `dayName()`, not `DateUtils` or `DateFormat`: those follow the phone's language or, from a screen, its missing choice of 12 or 24 hours.

## Way of working

- Write the failing test first. Never weaken a test or a speed limit to make it pass.
- Every task gets a separate review before the next one starts.
- Work on a branch, not on `main`. Check new commits for real login data, then push the branch regularly.
- Merge to `main` and publish a release only after the owner has tested the app and said it is good.
- A release: raise `versionCode` and `versionName`, build `:app:assembleRelease`, sign the APK locally with `apksigner`, tag `vX.Y.Z` on `main`, and publish the APK with its SHA-256 and notes on GitHub Releases. Always the same key, or nobody can update.
- Update this file when a command, folder or rule here changes.
