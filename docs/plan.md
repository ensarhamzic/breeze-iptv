# Breeze IPTV: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task by task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An Android IPTV player for phones and tablets, with Xtream and M3U playlists, that doesn't stutter even with 150,000 items.

**Architecture:** One Android module. The import reads the server's response as a stream into staging tables, then moves them to the main tables in one transaction. Screens read only from the database. There is exactly one player in the whole app, so there are never two streams.

**Tech Stack:** Kotlin, Jetpack Compose (Material 3), Room, Paging, Media3, OkHttp, Moshi `JsonReader`, WorkManager, DataStore, Coil.

**Spec:** [design.md](design.md), look: [mockup.html](mockup.html)

## Order and results

| Phase | Tasks | Done when |
|---|---|---|
| A. Foundation | 1, 2 | an empty app runs and search is measured on 100k items |
| B. Data | 3 to 8 | playlists and guide load, without screens |
| C. Watching | 9 to 12 | **first usable version**: live TV |
| D. The rest | 13 to 15 | movies, series, search, catch-up, settings, tablet |
| E. Release | 16 | measured on a real list, README and APK |

## Global Constraints

- Package `io.github.ensarhamzic.breeze`. `minSdk 26`, `targetSdk 36`, `compileSdk 37`.
- Versions: AGP 9.5.3, Gradle 9.9.4, Kotlin 2.5.0, KSP 2.3.16, Compose BOM 2026.09.00, Room 2.8.5, Paging 3.5.3, WorkManager 2.12.0, DataStore 1.3.0, Navigation 2.10.2, Lifecycle 2.11.1, Activity 1.13.1, OkHttp 5.5.1, Moshi 1.15.2, Coil 3.6.3 (3.7.0 needs `compileSdk` 37.1), Coroutines 1.11.0, Serialization 1.13.0, Robolectric 4.18.1, JUnit 4.13.2.
- **Media3 is exactly 1.9.0**, because `org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1` needs that version. They are only raised together.
- Dependencies must be compatible with GPL-3.0. No ads, analytics or Google Play Services.
- A real login, server or list never goes into code, tests, commits, logs or error messages. Tests use the server `http://example.test:8080`, username `demo`, password `secret`.
- A whole server response is never held in memory.
- The app is in English only. Screen text lives in `res/values/strings.xml`. Code, comments, commits and docs are in English.
- Colors and font exactly as in the spec. Touch targets of at least 48 dp.
- Targets: search under 100 ms on 100k items and a saved list open in under 1 s on a mid-range phone. The available test phone is stronger than that (Android 17, 11.5 GB RAM), so on it the limits are **search under 30 ms and opening under 400 ms**. The emulator is checked against the mid-range limits and proves nothing about a phone.
- Every table owned by a playlist has a foreign key to `Playlist` with `ON DELETE CASCADE`.
- Test command: `./gradlew :app:testDebugUnitTest`. Robolectric runs on `sdk=35`.
- Installing on a physical phone needs the owner's permission. Otherwise use the emulator `Medium_Phone_API_37.0`.

## Review Focus

1. **The M3U is cut off halfway** (this happened during the check): the old list stays, with "Not updated since…". Test in Task 6.
2. **The server answers 200 with an empty or much shorter list**, for example after the subscription expires: the old one stays and the app asks. Test in Task 6.
3. **Quickly changing 10 channels:** only the last one is opened. Test in Task 11.
4. **The old connection is still counted** after changing channels, and only one is allowed: the app tries again without an instant error. Test in Task 11.
5. **A favorite channel disappears from the server:** it isn't shown and doesn't crash the app, and it returns when the channel does. Test in Task 10.

## File layout

Everything is in `app/src/main/java/io/github/ensarhamzic/breeze/`. Tests use the same path in `app/src/test/java/`, measurements are in `app/src/androidTest/java/`.

| File | Job |
|---|---|
| `BreezeApp.kt`, `AppContainer.kt`, `MainActivity.kt` | start-up and manual wiring, no DI library |
| `data/db/Entities.kt`, `BreezeDb.kt`, `CatalogDao.kt`, `LibraryDao.kt`, `GuideDao.kt` | database |
| `data/SearchText.kt` | names without accents |
| `data/m3u/M3uParser.kt`, `M3uClient.kt` | M3U |
| `data/xtream/XtreamClient.kt`, `XtreamModels.kt` | Xtream |
| `data/playlist/SecretBox.kt`, `StreamUrls.kt`, `PlaylistRepository.kt` | logins and links |
| `data/refresh/CatalogImporter.kt`, `RefreshService.kt`, `RefreshWorker.kt` | refresh |
| `data/guide/XmltvParser.kt`, `GuideImporter.kt` | TV guide |
| `data/SettingsStore.kt` | settings |
| `playback/PlayerController.kt`, `RetryPolicy.kt` | player |
| `ui/theme/`, `ui/shell/`, `ui/add/`, `ui/live/`, `ui/player/`, `ui/vod/`, `ui/search/`, `ui/playlist/` | one screen each, with its ViewModel |

---

## Phase A: foundation

### Task 1: empty app with our look

**Files:** Create: `.gitignore`, `settings.gradle.kts`, `build.gradle.kts`, `gradle/libs.versions.toml`, Gradle wrapper, `app/build.gradle.kts`, `AndroidManifest.xml`, `res/xml/network_security_config.xml`, `res/font/onest.ttf`, `licenses/Onest-OFL.txt`, `BreezeApp.kt`, `AppContainer.kt`, `MainActivity.kt`, `ui/theme/Theme.kt`. Test: `ui/theme/ThemeTest.kt`

**Interfaces:** Produces: `@Composable fun BreezeTheme(dark: Boolean, content: @Composable () -> Unit)`, `val DarkColors: ColorScheme`, `val LightColors: ColorScheme`, `class AppContainer(context: Context)`

- [x] **1.** Gradle isn't installed: download the official 9.9.4, check its SHA-256 and create the wrapper. In `.gitignore`: `.gradle/`, `build/`, `local.properties`, `.idea/`, `*.jks`, `*.keystore`, `*.m3u`, `*.m3u8`.
- [x] **2.** Write the failing test:
```kotlin
@Test fun colors_match_spec() {
    assertEquals(Color(0xFF101A1F), DarkColors.background)
    assertEquals(Color(0xFF19272E), DarkColors.surface)
    assertEquals(Color(0xFFFF7A45), DarkColors.primary)
    assertEquals(Color(0xFFEEF2F2), LightColors.background)
    assertEquals(Color(0xFFB83F12), LightColors.primary)
}
```
- [x] **3.** Build the theme from the color table in the spec. `dynamicColor` isn't used.
- [x] **4.** Manifest: `INTERNET`, `ACCESS_NETWORK_STATE`, `allowBackup=false`, `http` allowed, `supportsPictureInPicture=true`. The icon is the mark from the mockup.
- [x] **5.** Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`. Expected: `BUILD SUCCESSFUL`, the app opens on the emulator.
- [x] **6.** Commit: `Set up project and theme`

### Task 2: database and search measurement

**Files:** Create: `data/db/Entities.kt`, `BreezeDb.kt`, `CatalogDao.kt`, `data/SearchText.kt`. Test: `data/SearchTextTest.kt`, `data/db/SearchTest.kt`, `androidTest/SearchBenchmark.kt`, `androidTest/FakeCatalog.kt`

**Interfaces:** Produces:
```kotlin
enum class ItemType { LIVE, MOVIE, SERIES }
enum class PlaylistKind { XTREAM, M3U }

@Entity data class Playlist(@PrimaryKey(autoGenerate = true) val id: Long, val name: String,
    val kind: PlaylistKind, val secret: ByteArray, val expiresAt: Long?, val maxConnections: Int?,
    val updatedAt: Long?, val guideUpdatedAt: Long?, val lastError: String?)
@Entity(primaryKeys = ["playlistId", "type", "key"]) data class Item(val playlistId: Long,
    val type: ItemType, val key: String, val name: String, val searchName: String, val logo: String?,
    val categoryKey: String, val position: Int, val epgId: String?, val ext: String?, val url: String?)
@Entity(primaryKeys = ["playlistId", "type", "key"]) data class Category(val playlistId: Long,
    val type: ItemType, val key: String, val name: String, val position: Int)
@Entity(primaryKeys = ["playlistId", "key"]) data class Episode(val playlistId: Long, val seriesKey: String,
    val key: String, val season: Int, val number: Int, val name: String, val ext: String?, val url: String?)

fun searchText(name: String): String
suspend fun CatalogDao.search(playlistId: Long, type: ItemType, query: String, limit: Int = 200): List<Item>
```
Indexes: `Item(playlistId, type, position)`, `Item(playlistId, type, categoryKey, position)`, `Episode(playlistId, seriesKey, season, number)`. `url` is filled only for M3U.

- [x] **1.** Write the failing tests:
```kotlin
@Test fun strips_marks() {
    assertEquals("sport", searchText("Šport"))
    assertEquals("dakovo", searchText("Đakovo"))
    assertEquals("lodz", searchText("Łódź"))
}
@Test fun finds_part_of_word_and_all_words() = runTest {
    insertLive("Šport Klub 1 HD", "Eurosport 2", "HRT 1 HD")
    assertEquals(listOf("Šport Klub 1 HD", "Eurosport 2"), names(search("sport")))
    assertEquals(listOf("Šport Klub 1 HD"), names(search("hd šport")))
    assertEquals(emptyList<String>(), names(search("100%_")))
}
```
- [x] **2.** `searchText`: NFKD, without combining marks, lower case with `Locale.ROOT`, `đ` to `d`, `ł` to `l`, `ø` to `o`, `ς` to `σ`.
- [x] **3.** Search: split the query into at most 6 words and add `instr(searchName, ?) > 0` for each. Order: names starting with the first word, then shorter ones, then by `position`. Hidden categories are left out from Task 10 on.
- [x] **4.** Run the tests. Expected: PASS.
- [x] **5.** `FakeCatalog.items(count: Int): Sequence<Item>` makes the same names every time. `SearchBenchmark` inserts 100,000 items, searches each of `a`, `hr`, `sport`, `the`, `hrt 1`, `zzzqqq` 20 times and prints the slowest median.
- [x] **6.** **Gate:** under 100 ms on the emulator, under 30 ms on the test phone once allowed. If it fails, stop and add an FTS5 `trigram` table through `androidx.sqlite:sqlite-bundled:2.7.1` for queries of 3 or more letters, then measure again. Emulator result: about 19 ms.
- [x] **7.** Commit: `Add catalog database and search`

---

## Phase B: data

### Task 3: reading an M3U playlist

**Files:** Create: `data/m3u/M3uParser.kt`. Test: `data/m3u/M3uParserTest.kt`

**Interfaces:** Produces:
```kotlin
sealed interface M3uEntry {
    data class Header(val guideUrl: String?) : M3uEntry
    data class Media(val type: ItemType, val name: String, val group: String, val logo: String?,
        val epgId: String?, val url: String, val series: SeriesPart?) : M3uEntry
}
data class SeriesPart(val title: String, val season: Int, val number: Int)
fun parseM3u(source: BufferedSource): Sequence<M3uEntry>
```

- [x] **1.** Write the failing tests. Each is a case seen in a real list or common in others:
```kotlin
@Test fun name_with_comma_and_uppercase_attribute()   // tvg-ID="a.b", name "Red, White" → epgId "a.b", name "Red, White"
@Test fun splits_types_by_url()                       // /movie/ → MOVIE, /series/ → SERIES, the rest → LIVE
@Test fun groups_episode()                            // "Dark (2017) S01 E02" → SeriesPart("Dark (2017)", 1, 2)
@Test fun series_url_without_number_is_a_movie()      // /series/ without SxxExx → MOVIE, series = null
@Test fun accepts_crlf_bom_and_missing_header()       // 1 entry in all three cases
@Test fun skips_entry_without_url()                   // EXTINF then EXTINF → only the second entry
@Test fun drops_embedded_image_logo()                 // tvg-logo="data:image/png;base64,..." → logo = null
@Test fun reads_guide_url_from_header()               // url-tvg and x-tvg-url
@Test fun missing_group_becomes_empty()               // group = ""
@Test fun rejects_html_page()                         // "<html>" → NotAPlaylistException
```
- [x] **2.** Write the parser, line by line. The name is the text after the first comma outside quotes. Attribute names ignore case. Series titles lose trailing separators. A login never reaches a displayed name.
- [x] **3.** Run: `./gradlew :app:testDebugUnitTest --tests '*M3uParserTest'`. Expected: PASS.
- [x] **4.** Commit: `Add M3U parser`

### Task 4: Xtream

**Files:** Create: `data/xtream/XtreamClient.kt`, `XtreamModels.kt`. Test: `data/xtream/XtreamClientTest.kt`

**Interfaces:** Produces:
```kotlin
data class XtreamLogin(val server: String, val username: String, val password: String)
data class Account(val expiresAt: Long?, val maxConnections: Int?, val liveExt: String)
data class XtreamItem(val key: String, val name: String, val logo: String?, val categoryKey: String?,
    val epgId: String?, val ext: String?)
data class XtreamCategory(val key: String, val name: String)
data class MovieInfo(val plot: String?, val genre: String?, val year: String?, val durationSec: Int?, val backdrop: String?)
data class SeriesInfo(val plot: String?, val genre: String?, val episodes: List<XtreamEpisode>)
data class XtreamEpisode(val key: String, val season: Int, val number: Int, val name: String, val ext: String?)
enum class LoadError { BAD_LOGIN, EXPIRED, UNREACHABLE, NOT_A_PLAYLIST, INTERRUPTED }
class LoadException(val error: LoadError) : IOException()

fun normalizeServer(input: String): String
class XtreamClient(http: OkHttpClient) {
    suspend fun account(login: XtreamLogin): Account
    suspend fun categories(login: XtreamLogin, type: ItemType): List<XtreamCategory>
    suspend fun items(login: XtreamLogin, type: ItemType, onItem: suspend (XtreamItem) -> Unit)
    suspend fun movie(login: XtreamLogin, key: String): MovieInfo
    suspend fun series(login: XtreamLogin, key: String): SeriesInfo
}
```

- [x] **1.** Write the failing tests with MockWebServer:
```kotlin
@Test fun number_or_text_or_null_field()      // stream_id 7 and "7" → key "7"; category_id null → null
@Test fun bad_login()                         // auth:0, HTTP 401, 403 and 512 → BAD_LOGIN
@Test fun expired_login()                     // status "Expired" → EXPIRED
@Test fun cut_response()                      // Content-Length longer than the body → INTERRUPTED
@Test fun html_instead_of_json()              // → NOT_A_PLAYLIST
@Test fun live_ext_prefers_ts()               // ["m3u8","ts"] → "ts"; ["m3u8"] → "m3u8"
@Test fun episodes_as_map_or_list()           // {"1":[..]} and [[..]] → the same episodes
@Test fun error_text_has_no_login()           // toString() contains neither "demo" nor "secret"
@Test fun normalizes_server()                 // " example.test:8080/ " → "http://example.test:8080"
```
- [x] **2.** Write the client. `JsonReader` reads straight from the response, unknown fields are skipped. Timeouts: 15 s to connect, 60 s waiting for data.
- [x] **3.** Run: `--tests '*XtreamClientTest'`. Expected: PASS.
- [x] **4.** Commit: `Add Xtream client`

### Task 5: storing logins and links

**Files:** Create: `data/playlist/SecretBox.kt`, `StreamUrls.kt`, `PlaylistRepository.kt`, `data/m3u/M3uClient.kt`, `data/SettingsStore.kt` (only the active playlist). Test: `data/playlist/StreamUrlsTest.kt`, `PlaylistRepositoryTest.kt`, `data/m3u/M3uClientTest.kt`, `androidTest/SecretBoxTest.kt`

**Interfaces:** Consumes: `XtreamClient.account`, `parseM3u`. Produces:
```kotlin
interface SecretBox { fun seal(text: String): ByteArray; fun open(data: ByteArray): String }
sealed interface Source { data class Xtream(val login: XtreamLogin) : Source; data class M3u(val url: String) : Source }
class StreamUrls(source: Source) {
    fun hide(url: String): String
    fun reveal(stored: String): String
    fun xtream(type: ItemType, key: String, ext: String): String
    fun xtreamEpisode(key: String, ext: String): String
}
class M3uClient(http: OkHttpClient) {
    suspend fun check(url: String)
    suspend fun read(url: String, onEntry: suspend (M3uEntry) -> Unit)
}
class PlaylistRepository {
    val playlists: Flow<List<Playlist>>; val active: Flow<Playlist?>
    suspend fun add(name: String, source: Source): Long     // throws LoadException and then writes nothing
    suspend fun edit(id: Long, name: String, source: Source)
    suspend fun remove(id: Long)
    suspend fun select(id: Long)
    suspend fun source(id: Long): Source
}
```

- [x] **1.** Write the failing tests:
```kotlin
@Test fun hides_login_in_stream_url() {
    val urls = StreamUrls(Source.M3u("http://example.test:8080/get.php?username=demo&password=secret&type=m3u_plus"))
    val stored = urls.hide("http://example.test:8080/movie/demo/secret/12.mp4")
    assertFalse("secret" in stored); assertFalse("demo" in stored)
    assertEquals("http://example.test:8080/movie/demo/secret/12.mp4", urls.reveal(stored))
}
@Test fun builds_xtream_urls()               // /live/demo/secret/7.ts, /movie/demo/secret/7.mkv, /series/demo/secret/7.mkv
@Test fun escapes_special_characters()       // password "a/b c" → "a%2Fb%20c"
@Test fun failed_check_saves_nothing()       // BAD_LOGIN → playlists is empty
@Test fun remove_deletes_everything()        // 0 rows left in every playlist table; Tasks 7 and 10 add theirs
```
- [x] **2.** `SecretBox`: AES-GCM with a key from Android Keystore, a new IV for every write. Tests use a fake. `hide` replaces only whole path segments and query values. Adding a playlist makes it active.
- [x] **3.** Checking an M3U link before saving reads only up to the first entry, then drops the connection.
- [x] **4.** Run the tests. Expected: PASS.
- [x] **5.** Commit: `Store playlists with encrypted login`

### Task 6: refreshing a playlist

**Files:** Create: `data/refresh/CatalogImporter.kt`, `RefreshService.kt`. Modify: `BreezeDb.kt` (staging tables `Staged*`). Test: `data/refresh/RefreshServiceTest.kt`, `androidTest/ImportBenchmark.kt`

**Interfaces:** Consumes: Tasks 2 to 5. Produces:
```kotlin
sealed interface RefreshState { data object Idle : RefreshState
    data class Loading(val count: Int) : RefreshState
    data class Failed(val error: LoadError) : RefreshState
    data class MuchSmaller(val before: Int, val after: Int) : RefreshState }
class RefreshService {
    fun state(playlistId: Long): StateFlow<RefreshState>
    suspend fun refresh(playlistId: Long, acceptSmaller: Boolean = false): RefreshState
}
```

- [x] **1.** Write the failing tests:
```kotlin
@Test fun cut_m3u_keeps_old_list()               // 100 old; cut off after 10 → still 100, Failed(INTERRUPTED)
@Test fun less_than_half_asks_first()            // 100 old, 49 new → 100 stay, MuchSmaller(100, 49)
@Test fun empty_ok_response_keeps_old_list()     // 100 old, [] → 100 stay
@Test fun accept_smaller_replaces()              // acceptSmaller = true → 49
@Test fun live_is_ready_before_movies()          // Xtream: movies fail → new channels, old movies, Failed
@Test fun one_table_change_per_type()            // while importing 5,000 items, Item is announced at most once per type
@Test fun second_call_joins_first()              // two calls at once → one request to the server
@Test fun leftover_staging_is_cleared()          // leftovers from a killed app → removed at the start
@Test fun missing_category_goes_to_other()       // categoryKey "" → category "Other" at the end
@Test fun m3u_series_become_one_item()           // 3 episodes of one series → 1 SERIES Item and 3 Episode
```
- [x] **2.** Import: batches of 1,000 into `Staged*`, then one transaction deletes the old rows and runs `INSERT ... SELECT`. Room announces changes per table, so writing straight into `Item` would keep reloading the visible list. M3U replaces all types at once.
- [x] **3.** M3U key: the first 16 hex characters of SHA-256 of `withoutSpelling(hide(url))`, so a new password does not change it. Series key: SHA-256 of `searchText(title)` and the group. On a duplicate key, the first entry stays. An entry without a name is labeled "Untitled".
- [x] **4.** Run: `--tests '*RefreshServiceTest'`. Expected: PASS.
- [x] **5.** `ImportBenchmark`: a generated M3U of 150,000 entries from a local server. Expected on the device: under 30 s and less than 100 MB of extra memory.
- [x] **6.** Commit: `Refresh catalog without losing old list`

### Task 7: TV guide

**Files:** Create: `data/guide/XmltvParser.kt`, `GuideImporter.kt`, `data/db/GuideDao.kt`. Test: `data/guide/GuideTest.kt`

**Interfaces:** Produces:
```kotlin
@Entity(primaryKeys = ["playlistId", "epgId", "start"]) data class Programme(val playlistId: Long,
    val epgId: String, val start: Long, val stop: Long, val title: String)
data class NowNext(val now: Programme?, val next: Programme?)
fun GuideDao.nowNext(playlistId: Long, epgIds: List<String>, at: Long): Flow<Map<String, NowNext>>
suspend fun GuideImporter.refresh(playlistId: Long)
```

- [x] **1.** Write the failing tests:
```kotlin
@Test fun respects_time_offset()          // "20261229150000 +0100" → 2026-12-29T14:00:00Z
@Test fun no_offset_means_utc()
@Test fun imports_only_known_channels()   // a program for an unknown epgId is skipped
@Test fun keeps_two_days()                // only from now -3 h to now +48 h
@Test fun ids_ignore_case()               // "HRT1.hr" = "hrt1.hr"
@Test fun reads_gzip()                    // .xml.gz without Content-Encoding
@Test fun cut_guide_keeps_old()
@Test fun gap_has_no_now()                // between programs: now = null, next is filled
```
- [x] **2.** `XmlPullParser` reads from the stream, with staging tables as in Task 6. Address: `xmltv.php` for Xtream, the header for M3U. The header can hold several addresses separated by commas; each is read. An M3U link like `get.php?username=…&password=…` without one uses `xmltv.php` on the same server.
- [x] **3.** Run: `--tests '*GuideTest'`. Expected: PASS.
- [x] **4.** Commit: `Import TV guide`

### Task 8: settings and background work

**Files:** Create: `data/refresh/RefreshWorker.kt`. Modify: `data/SettingsStore.kt`. Test: `data/refresh/RefreshScheduleTest.kt`

**Interfaces:** Produces:
```kotlin
enum class RefreshEvery(val hours: Int?) { H12(12), H24(24), H48(48), MANUAL(null) }
enum class ThemeMode { SYSTEM, LIGHT, DARK }
data class Settings(val refreshEvery: RefreshEvery = H24, val theme: ThemeMode = SYSTEM, val activePlaylist: Long? = null)
class SettingsStore { val settings: Flow<Settings>; suspend fun update(change: (Settings) -> Settings) }
fun isStale(updatedAt: Long?, every: RefreshEvery, now: Long): Boolean
```

- [x] **1.** Write the failing tests:
```kotlin
@Test fun stale_rules() {
    assertTrue(isStale(null, H24, now)); assertTrue(isStale(now - 25.hours, H24, now))
    assertFalse(isStale(now - 23.hours, H24, now)); assertFalse(isStale(now - 999.hours, MANUAL, now))
}
@Test fun manual_cancels_background_work()
@Test fun changing_interval_replaces_work()   // exactly one work item, "refresh"
```
- [x] **2.** One periodic job, only when online. The guide refreshes when it's older than 12 h, unless manual is chosen. The same check runs every time the app opens.
- [x] **3.** Run the tests. Expected: PASS.
- [x] **4.** Commit: `Schedule background refresh`

---

## Phase C: watching

### Task 9: app shell and adding a playlist

**Files:** Create: `ui/shell/BreezeShell.kt`, `ui/add/AddPlaylistScreen.kt`, `AddPlaylistViewModel.kt`. Modify: `strings.xml`, `ui/theme/Theme.kt` (error colors). Test: `ui/add/AddPlaylistViewModelTest.kt`

**Interfaces:** Produces: routes `@Serializable Live, Movies, Series, Search, AddPlaylist(editId: Long?), PlaylistSettings, MovieDetail(key: String), SeriesDetail(key: String)`

- [x] **1.** Write the failing tests:
```kotlin
@Test fun button_needs_all_fields()
@Test fun shows_reason()           // every LoadError → its text from the table
@Test fun keeps_input_on_error()
@Test fun empty_name_uses_host()   // "example.test"
```

| Error | Text |
|---|---|
| `BAD_LOGIN` | Wrong username or password. |
| `EXPIRED` | This subscription has expired. |
| `UNREACHABLE` | The server isn't responding. Check the address and your connection. |
| `NOT_A_PLAYLIST` | This link isn't a playlist. |
| `INTERRUPTED` | The connection dropped before the list finished loading. |
| `STORAGE` | There isn't enough space on this device to save the list. |

- [x] **2.** Build the screen from the mockup. Without a playlist the app opens this screen. For `http`, the text below the field is "This server isn't encrypted, so your login travels unprotected."
- [x] **3.** Bottom menu: Live, Movies, Series, Search. From 840 dp wide it becomes a menu on the left. Until Tasks 13 and 14, Movies, Series and Search show "Not ready yet."
- [x] **4.** Run the tests, then compare an emulator screenshot with the mockup.
- [x] **5.** Commit: `Add app shell and playlist form`

### Task 10: live TV

**Files:** Create: `ui/live/LiveScreen.kt`, `LiveViewModel.kt`, `CategorySheet.kt`, `ui/shell/ChannelRow.kt`, `data/db/LibraryDao.kt`. Test: `data/db/LibraryTest.kt`, `ui/live/LiveViewModelTest.kt`

**Interfaces:** Produces:
```kotlin
@Entity data class Favorite(playlistId: Long, type: ItemType, key: String, position: Int)   // key: first three fields
@Entity data class HiddenCategory(playlistId: Long, type: ItemType, key: String)            // key: all three fields
@Entity data class Watch(playlistId: Long, type: ItemType, key: String, episodeKey: String = "",
    positionMs: Long, durationMs: Long, watchedAt: Long)                                    // key: first four fields
sealed interface Shelf { data object All : Shelf; data object Favorites : Shelf
    data object Recent : Shelf; data class Of(val categoryKey: String) : Shelf }
fun LibraryDao.items(playlistId: Long, type: ItemType, shelf: Shelf): PagingSource<Int, Item>
suspend fun LibraryDao.setFavorite(playlistId: Long, type: ItemType, key: String, on: Boolean)
suspend fun LibraryDao.reorderFavorites(playlistId: Long, type: ItemType, visibleKeys: List<String>)
suspend fun LibraryDao.recordWatch(watch: Watch)
suspend fun LibraryDao.removeRecent(playlistId: Long, type: ItemType, key: String)
suspend fun LibraryDao.setHidden(playlistId: Long, type: ItemType, categoryKey: String, hidden: Boolean)
```

- [x] **1.** Write the failing tests:
```kotlin
@Test fun favorite_survives_refresh()
@Test fun missing_favorite_is_skipped_and_returns()
@Test fun hidden_category_leaves_all_and_search()
@Test fun hidden_category_keeps_favorites()       // favorites from a hidden category are still shown
@Test fun unhidden_category_comes_back()
@Test fun new_favorite_goes_last()
@Test fun favorites_keep_custom_order_after_refresh()
@Test fun reorder_keeps_missing_favorites()       // a channel that doesn't exist right now stays a favorite
@Test fun recent_is_newest_first_max_10()         // 12 different channels watched → the 10 newest; each appears once
@Test fun remove_one_recent_keeps_others()
@Test fun reopens_last_shelf()
```
- [x] **2.** Build the screen from the mockup: the title opens categories with search, with Favorites and Recently watched on top. Long press on a category offers "Hide category". At the bottom of the panel is "Hidden categories ({count})", where each can be brought back. Long press on a channel offers "Add to favorites" or "Remove from favorites". Pulling down refreshes.
- [x] **3.** Favorites: a "Reorder" button shows drag handles, "Done" saves. TalkBack gets "Move up" and "Move down" actions. Recently watched: every row has an X button (description "Remove from recently watched") and "Undo" after removal. Empty: "No favorites yet. Touch and hold a channel to add one." and "Nothing watched yet."
- [x] **4.** A channel enters Recently watched only after it has really played for at least 10 s, so quick zapping doesn't fill the list (connected in Task 12).
- [x] **5.** Guide data is requested only for visible rows and refreshed once a minute. Without it, a row shows just the name.
- [x] **6.** Failed refresh: a "Not updated since {time}" row with Retry. For `MuchSmaller`: "The new list has {after} items instead of {before}." with a "Use new list" button.
- [x] **7.** Run the tests, then scroll through 100k generated channels during a refresh. Expected: the list stays in place.
- [x] **8.** Commit: `Add live channels`

### Task 11: playback engine

**Files:** Create: `playback/PlayerController.kt`, `RetryPolicy.kt`. Test: `playback/PlayerControllerTest.kt`

**Interfaces:** Produces:
```kotlin
data class Playable(val playlistId: Long, val type: ItemType, val key: String, val episodeKey: String = "",
    val title: String, val url: String)
sealed interface PlayState { data object Idle : PlayState; data class Opening(val attempt: Int) : PlayState
    data object Playing : PlayState; data object Paused : PlayState; data object Failed : PlayState }
class PlayerController {
    val current: StateFlow<Playable?>; val state: StateFlow<PlayState>
    fun play(item: Playable, startMs: Long = 0); fun retry(); fun pause(); fun resume(); fun stop()
}
fun retryDelayMs(attempt: Int): Long?     // 1000, 2000, 4000, 8000, 15000, then null
```

- [x] **1.** Write the failing tests, with a fake player and virtual time:
```kotlin
@Test fun fast_zapping_opens_only_last()       // 10 channels in 1 s → only the tenth is opened
@Test fun stops_old_before_opening_new()       // order: stop, prepare
@Test fun busy_connection_retries()            // HTTP 403 twice, then success → Playing, never Failed
@Test fun gives_up_after_five()                // → Failed
@Test fun ten_good_seconds_reset_attempts()
@Test fun movie_retries_from_same_position()
@Test fun leaving_app_stops_live_and_pauses_movie()   // except in picture in picture
@Test fun endless_buffering_reopens_live()     // 8 s without progress → stop, then a fresh open
@Test fun frozen_picture_reopens_live()        // sound continues, no new video frames for 8 s
@Test fun paused_or_audio_only_is_not_a_stall()
@Test fun ended_live_stream_reconnects()
@Test fun network_return_retries_at_once()     // also from Failed
@Test fun stalled_movie_keeps_position()       // 20 s limit
```
- [x] **2.** One `ExoPlayer` in the whole app, with OkHttp as the source. Changing channels waits 300 ms after the last tap. `DefaultRenderersFactory` with `EXTENSION_RENDERER_MODE_ON`, so the Jellyfin decoder works only when the phone has none of its own. Audio focus is on, and unplugging headphones pauses. A stall is watched for, because some servers go silent without an error: no playback progress or no new video frames for 8 s (a movie 20 s, the first opening 15 s) reopens the stream with the same delays and attempts as an error.
- [x] **3.** Run: `--tests '*PlayerControllerTest'`. Expected: PASS.
- [x] **4.** On the device, play a short free clip with E-AC-3 audio made with `ffmpeg`. Expected: the sound is heard.
- [x] **5.** Commit: `Add playback engine`

### Task 12: player screen

**Files:** Create: `ui/player/PlayerScreen.kt`, `PlayerGestures.kt`, `PlayerControls.kt`, `TrackSheet.kt`. Modify: `MainActivity.kt`, `BreezeShell.kt`. Test: `ui/player/PlayerGesturesTest.kt`

**Interfaces:** Produces: `enum class DragAction { BRIGHTNESS, VOLUME, CHANNEL, SEEK, NONE }`, `fun dragAction(startX: Float, width: Float, dx: Float, dy: Float, live: Boolean, locked: Boolean): DragAction`

- [x] **1.** Write the failing test:
```kotlin
@Test fun gestures() {
    assertEquals(BRIGHTNESS, dragAction(100f, 1000f, 5f, 80f, live = true, locked = false))
    assertEquals(VOLUME, dragAction(900f, 1000f, 5f, 80f, live = true, locked = false))
    assertEquals(CHANNEL, dragAction(500f, 1000f, 120f, 5f, live = true, locked = false))
    assertEquals(SEEK, dragAction(500f, 1000f, 120f, 5f, live = false, locked = false))
    assertEquals(NONE, dragAction(500f, 1000f, 120f, 5f, live = true, locked = true))
}
```
- [x] **2.** Portrait: picture on top, list of the same shelf below. A tap on the picture shows buttons over it: favorite (filled or empty star), picture in picture and full screen; they disappear after 3 s or on another tap. Full screen switches to landscape even when the phone's rotation is locked; system Back or the same button returns to portrait without interrupting the picture. The same star exists in full screen.
- [x] **3.** Full screen: the controls from the mockup, gone after 3 s. Swipes within 24 dp of the edge stay with the system. Swiping left opens the next channel from the same shelf.
- [x] **4.** Audio, Subtitles, Aspect ratio (Fit, Fill, Zoom), Picture in picture, Lock. From Android 12, picture in picture starts by itself when leaving the app. The screen stays on while watching. After 10 s of playback, call `recordWatch`.
- [x] **5.** Error: "This channel isn't working.", Retry and Next channel.
- [x] **6.** Run the tests, then on the device: rotation without interrupting the picture, picture in picture, lock, going back.
- [x] **7.** Commit: `Add player screen`. **The owner tries the first version here.**

---

## Phase D: the rest

### Task 13: movies and series

**Files:** Create: `ui/vod/PosterGridScreen.kt`, `MovieDetailScreen.kt`, `SeriesDetailScreen.kt`, `VodViewModel.kt`, `data/WatchTracker.kt`. Test: `data/WatchTrackerTest.kt`, `ui/vod/VodViewModelTest.kt`

**Interfaces:** Produces: `suspend fun WatchTracker.resumeAt(item: Playable): Long`, `fun continueWatching(playlistId: Long, type: ItemType): Flow<List<Item>>`, `suspend fun VodViewModel.episodes(seriesKey: String): Map<Int, List<Episode>>`

- [x] **1.** Write the failing tests:
```kotlin
@Test fun resumes_five_seconds_earlier()      // stopped at 600 s → 595 s
@Test fun ignores_first_minute()              // 40 s → 0 and not in "Continue watching"
@Test fun finished_after_95_percent()         // → 0 and not in "Continue watching"
@Test fun series_continues_with_next_episode()
@Test fun m3u_and_xtream_episodes_look_same() // season → episodes by number
@Test fun detail_works_when_info_fails()      // without a description, Play still works
```
- [x] **2.** Poster grid from the mockup, at least 104 dp per column. The position is saved every 10 s and on leaving. Without a picture, the name is shown on a color.
- [x] **3.** Run the tests, then a movie and an episode on the device.
- [x] **4.** Commit: `Add movies and series`

### Task 14: search screen

**Files:** Create: `ui/search/SearchScreen.kt`, `SearchViewModel.kt`. Test: `ui/search/SearchViewModelTest.kt`

**Interfaces:** Consumes: `CatalogDao.search`. Produces: `data class SearchResults(val query: String, val live: List<Item>, val movies: List<Item>, val series: List<Item>)`

- [x] **1.** Write the failing tests:
```kotlin
@Test fun new_letter_cancels_old_search()   // the result for "sp" doesn't arrive after "spo"
@Test fun blank_query_shows_nothing()
@Test fun two_hundred_shows_plus()          // "Channels · 200+"
@Test fun highlights_original_text()        // "sport" in "Šport Klub" → "Šport" is highlighted
```
- [x] **2.** Build the screen from the mockup. It waits 80 ms after a letter, and the keyboard opens by itself. No results: "Nothing found for “{query}”."
- [x] **3.** Run the tests. Expected: PASS.
- [x] **4.** Commit: `Add search screen`

### Task 14A: catch-up

Asked for by the owner. Built after they have tried live TV.

**Files:** Create: `playback/CatchUp.kt`, `ui/live/ProgramSheet.kt`. Modify: `XtreamClient.kt`, `M3uParser.kt`, `Entities.kt`, `GuideImporter.kt`, `ChannelRow.kt`, the player screen. Test: `playback/CatchUpTest.kt`, `data/guide/GuideTest.kt`

- [x] **1.** Write the failing tests: links for Xtream and for every M3U type, the server's time zone, the guide window per channel, no login in stored links.
- [x] **2.** Read which channels have an archive and for how many days: `tv_archive` and `tv_archive_duration` for Xtream; `catchup`, `catchup-days` and `catchup-source` for M3U.
- [x] **3.** Keep past programs only for those channels, for as many days as the archive has. Measure the guide import and the database size again.
- [x] **4.** A clock marks a channel with an archive. Its programs are listed by day; a tap plays a past one, and the current one offers "Watch from start". It seeks like a movie and has "Back to live".
- [x] **5.** Run the tests. Expected: PASS.
- [x] **6.** Commit: `Add catch-up`

### Task 15: settings and tablet

**Files:** Create: `ui/playlist/PlaylistScreen.kt`, `PlaylistViewModel.kt`, `ui/shell/TwoPane.kt`. Modify: `BreezeShell.kt`, `LiveScreen.kt`. Test: `ui/playlist/PlaylistViewModelTest.kt`

- [ ] **1.** Write the failing tests:
```kotlin
@Test fun warns_seven_days_before_expiry()  // 7 days → warning, 8 days → none
@Test fun removing_active_selects_another() // without another, opens the add screen
```
- [ ] **2.** Build the screen from the mockup: switching, adding, editing and removing a playlist, refresh, hidden categories, theme, licenses. Removing asks for confirmation.
- [ ] **3.** From 840 dp wide: menu, list and player side by side. Check split screen by hand too.
- [ ] **4.** Check both themes, the phone's font at 200% and TalkBack on every screen.
- [ ] **5.** Commit: `Add playlist settings and tablet layout`

---

## Phase E: release

### Task 16: final measurements and release

**Files:** Create: `README.md`, `.github/workflows/build.yml`, `androidTest/RealListTest.kt`

- [ ] **1.** `RealListTest` gets the server, username and password only as run arguments and is skipped without them. It checks Xtream and M3U: more than 20,000 channels, movies and series exist, search under 30 ms. It prints neither the address nor the login.
- [ ] **2.** Measure a `release` build with the real list: opening under 400 ms, scrolling with at most 1% late frames (`dumpsys gfxinfo`), an hour of TV without an interruption caused by the app.
- [ ] **3.** Go over the design with Mobile Design Skills, if it's enabled by then.
- [ ] **4.** README in English: the repo description, screenshots with a generated list, "For phones and tablets. Android TV isn't supported.", "Breeze doesn't include or provide any channels.", installing, building from source, license.
- [ ] **5.** GitHub Actions: tests and a debug APK on every push. The release APK is signed locally with the key in `signing/`, which never leaves that folder.
- [ ] **6.** Before release: `git log -p` and the APK contain no real address, username or password.
- [ ] **7.** Commit: `Add README and CI`. Merging to `main` and publishing v1 on GitHub Releases, with notes and the APK, only after the owner has tested the app and approved it.
