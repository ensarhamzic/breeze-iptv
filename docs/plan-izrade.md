# Breeze IPTV: plan izrade

> **Za agente:** OBAVEZAN SKILL: superpowers:subagent-driven-development ili superpowers:executing-plans, zadatak po zadatak. Koraci imaju kućice (`- [ ]`) za praćenje.

**Cilj:** Android IPTV plejer za telefone i tablete, sa Xtream i M3U listama, koji ne koči ni na 150.000 stavki.

**Arhitektura:** Jedan Android modul. Uvoz čita odgovor servera kao tok i puni pomoćne tabele, pa ih jednom transakcijom prebacuje u glavne. Ekrani čitaju samo iz baze. Jedan jedini plejer postoji u celoj app, pa nikad nema dva strima.

**Tehnologije:** Kotlin, Jetpack Compose (Material 3), Room, Paging, Media3, OkHttp, Moshi `JsonReader`, WorkManager, DataStore, Coil.

**Spec:** [features-i-dizajn.md](features-i-dizajn.md), izgled: [mockup.html](mockup.html)

## Redosled i šta dobijaš

| Faza | Zadaci | Kad se završi |
|---|---|---|
| A. Temelj | 1, 2 | prazna app na telefonu i izmerena pretraga na 100k |
| B. Podaci | 3 do 8 | liste i program se učitavaju, bez ekrana |
| C. Gledanje | 9 do 12 | **prva verzija koju možeš da koristiš**: TV uživo |
| D. Ostalo | 13 do 15 | filmovi, serije, pretraga, podešavanja, tablet |
| E. Objava | 16 | izmereno na pravoj listi, README i APK |

## Global Constraints

- Paket `io.github.ensarhamzic.breeze`. `minSdk 26`, `targetSdk 36`, `compileSdk 37`.
- Verzije: AGP 9.5.3, Gradle 9.9.4, Kotlin 2.5.0, KSP 2.3.16, Compose BOM 2026.12.00, Room 2.8.5, Paging 3.5.3, WorkManager 2.12.0, DataStore 1.3.0, Navigation 2.10.2, Lifecycle 2.11.1, Activity 1.13.1, OkHttp 5.5.1, Moshi 1.15.2, Coil 3.7.0, Coroutines 1.11.0, Serialization 1.13.0, Robolectric 4.18.1, JUnit 4.13.2.
- **Media3 je tačno 1.9.0**, jer `org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1` traži tu verziju. Podižu se samo zajedno.
- Zavisnosti moraju biti kompatibilne sa GPL-3.0. Bez reklama, analitike i Google Play Services.
- Pravi nalog, server i lista nikad ne idu u kod, testove, commit, log ili poruku greške. U testovima je server `http://example.test:8080`, ime `demo`, lozinka `secret`.
- Ceo odgovor servera se nikad ne drži u memoriji.
- Tekstovi na ekranu su u `res/values` (engleski) i `res/values-b+sr+Latn` (srpski).
- Boje i font tačno iz speca. Dodirne površine najmanje 48 dp.
- Ciljevi: pretraga ispod 100 ms na 100k i otvaranje sačuvane liste ispod 1 s na telefonu srednje klase. Priključeni telefon je jači od toga (Android 17, 11,5 GB RAM), pa na njemu tražimo **pretragu ispod 30 ms i otvaranje ispod 400 ms**.
- Test naredba: `./gradlew :app:testDebugUnitTest`. Robolectric radi na `sdk=35`.
- Instalacija na priključeni telefon samo uz Ensarovu dozvolu, inače emulator `Medium_Phone`.

## Review Focus

1. **M3U se prekine na pola** (desilo se u proveri): stara lista ostaje, vidi se „Not updated since…". Test u zadatku 6.
2. **Server vrati 200 i praznu ili mnogo kraću listu**, na primer kad istekne pretplata: stara ostaje i app pita. Test u zadatku 6.
3. **Brzo menjanje 10 kanala:** otvara se samo poslednji. Test u zadatku 11.
4. **Stara konekcija još zauzeta** posle promene kanala, a dozvoljena je jedna: app pokušava ponovo, bez trenutne greške. Test u zadatku 11.
5. **Omiljeni kanal nestane sa servera:** ne prikazuje se i ne ruši app, a vraća se kad se kanal vrati. Test u zadatku 10.

## Raspored fajlova

Sve je u `app/src/main/java/io/github/ensarhamzic/breeze/`. Testovi su na istoj putanji u `app/src/test/java/`, merenja u `app/src/androidTest/java/`.

| Fajl | Posao |
|---|---|
| `BreezeApp.kt`, `AppContainer.kt`, `MainActivity.kt` | start i ručno povezivanje delova, bez DI biblioteke |
| `data/db/Entities.kt`, `BreezeDb.kt`, `CatalogDao.kt`, `LibraryDao.kt`, `GuideDao.kt` | baza |
| `data/SearchText.kt` | ime bez kvačica |
| `data/m3u/M3uParser.kt` | M3U |
| `data/xtream/XtreamClient.kt`, `XtreamModels.kt` | Xtream |
| `data/playlist/SecretBox.kt`, `StreamUrls.kt`, `PlaylistRepository.kt` | nalozi i linkovi |
| `data/refresh/CatalogImporter.kt`, `RefreshService.kt`, `RefreshWorker.kt` | osvežavanje |
| `data/guide/XmltvParser.kt`, `GuideImporter.kt` | TV program |
| `data/SettingsStore.kt` | podešavanja |
| `playback/PlayerController.kt`, `RetryPolicy.kt` | plejer |
| `ui/theme/`, `ui/shell/`, `ui/add/`, `ui/live/`, `ui/player/`, `ui/vod/`, `ui/search/`, `ui/playlist/` | po jedan ekran sa svojim ViewModel-om |

---

## Faza A: temelj

### Zadatak 1: prazna app sa našim izgledom

**Fajlovi:** Create: `.gitignore`, `settings.gradle.kts`, `build.gradle.kts`, `gradle/libs.versions.toml`, Gradle wrapper, `app/build.gradle.kts`, `AndroidManifest.xml`, `res/xml/network_security_config.xml`, `res/font/onest.ttf`, `licenses/Onest-OFL.txt`, `BreezeApp.kt`, `AppContainer.kt`, `MainActivity.kt`, `ui/theme/Theme.kt`. Test: `ui/theme/ThemeTest.kt`

**Interfaces:** Produces: `@Composable fun BreezeTheme(dark: Boolean, content: @Composable () -> Unit)`, `val DarkColors: ColorScheme`, `val LightColors: ColorScheme`, `class AppContainer(context: Context)`

- [ ] **1.** Gradle nije instaliran: skini zvanični 9.9.4, proveri SHA-256 i napravi wrapper. U `.gitignore`: `.gradle/`, `build/`, `local.properties`, `.idea/`, `*.jks`, `*.keystore`, `*.m3u`, `*.m3u8`.
- [ ] **2.** Napiši test koji pada:
```kotlin
@Test fun colors_match_spec() {
    assertEquals(Color(0xFF101A1F), DarkColors.background)
    assertEquals(Color(0xFF19272E), DarkColors.surface)
    assertEquals(Color(0xFFFF7A45), DarkColors.primary)
    assertEquals(Color(0xFFEEF2F2), LightColors.background)
    assertEquals(Color(0xFFB83F12), LightColors.primary)
}
```
- [ ] **3.** Napravi temu iz tabele boja u specu. `dynamicColor` se ne koristi.
- [ ] **4.** Manifest: `INTERNET`, `ACCESS_NETWORK_STATE`, `allowBackup=false`, dozvoljen `http`, `supportsPictureInPicture=true`. Ikonica je znak iz mockupa.
- [ ] **5.** Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`. Očekivano: `BUILD SUCCESSFUL`, app se otvara na emulatoru.
- [ ] **6.** Commit: `Set up project and theme`

### Zadatak 2: baza i merenje pretrage

**Fajlovi:** Create: `data/db/Entities.kt`, `BreezeDb.kt`, `CatalogDao.kt`, `data/SearchText.kt`. Test: `data/SearchTextTest.kt`, `data/db/SearchTest.kt`, `androidTest/SearchBenchmark.kt`, `androidTest/FakeCatalog.kt`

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
Indeksi: `Item(playlistId, type, position)`, `Item(playlistId, type, categoryKey, position)`, `Episode(playlistId, seriesKey, season, number)`. `url` je popunjen samo za M3U.

- [ ] **1.** Napiši testove koji padaju:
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
- [ ] **2.** `searchText`: NFD, bez kombinujućih znakova, mala slova sa `Locale.ROOT`, `đ` u `d`, `ł` u `l`, `ø` u `o`.
- [ ] **3.** Pretraga: razdvoji upit na najviše 6 reči i za svaku dodaj `instr(searchName, ?) > 0`. Redosled: prvo imena koja počinju prvom rečju, pa kraća, pa po `position`. Sakrivene kategorije se izostavljaju od zadatka 10.
- [ ] **4.** Run: testovi. Očekivano: PASS.
- [ ] **5.** `FakeCatalog.items(count: Int): Sequence<Item>` pravi ista imena svaki put. `SearchBenchmark` ubaci 100.000 stavki, svaku od reči `a`, `hr`, `sport`, `the`, `hrt 1`, `zzzqqq` traži 20 puta i ispiše najsporiju medijanu.
- [ ] **6.** **Kapija:** na telefonu mora biti ispod 30 ms. Ako nije, stani i dodaj FTS5 `trigram` tabelu preko `androidx.sqlite:sqlite-bundled:2.7.1` za upite od 3 i više slova, pa izmeri ponovo.
- [ ] **7.** Commit: `Add catalog database and search`

---

## Faza B: podaci

### Zadatak 3: čitanje M3U liste

**Fajlovi:** Create: `data/m3u/M3uParser.kt`. Test: `data/m3u/M3uParserTest.kt`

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

- [ ] **1.** Napiši testove koji padaju. Svaki je slučaj viđen na pravoj listi ili čest kod drugih:
```kotlin
@Test fun name_with_comma_and_uppercase_attribute()   // tvg-ID="a.b", ime "Red, White" → epgId "a.b", name "Red, White"
@Test fun splits_types_by_url()                       // /movie/ → MOVIE, /series/ → SERIES, ostalo → LIVE
@Test fun groups_episode()                            // "Dark (2017) S01 E02" → SeriesPart("Dark (2017)", 1, 2)
@Test fun series_url_without_number_is_a_movie()      // /series/ bez SxxExx → MOVIE, series = null
@Test fun accepts_crlf_bom_and_missing_header()       // 1 stavka u sva tri slučaja
@Test fun skips_entry_without_url()                   // EXTINF pa EXTINF → samo druga stavka
@Test fun drops_embedded_image_logo()                 // tvg-logo="data:image/png;base64,..." → logo = null
@Test fun reads_guide_url_from_header()               // url-tvg i x-tvg-url
@Test fun missing_group_becomes_empty()               // group = ""
@Test fun rejects_html_page()                         // "<html>" → NotAPlaylistException
```
- [ ] **2.** Napiši parser, red po red. Ime je tekst posle prvog zareza van navodnika. Nazivi atributa ne razlikuju velika i mala slova.
- [ ] **3.** Run: `./gradlew :app:testDebugUnitTest --tests '*M3uParserTest'`. Očekivano: 10 PASS.
- [ ] **4.** Commit: `Add M3U parser`

### Zadatak 4: Xtream

**Fajlovi:** Create: `data/xtream/XtreamClient.kt`, `XtreamModels.kt`. Test: `data/xtream/XtreamClientTest.kt`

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

- [ ] **1.** Napiši testove sa MockWebServer koji padaju:
```kotlin
@Test fun number_or_text_or_null_field()      // stream_id 7 i "7" → key "7"; category_id null → null
@Test fun bad_login()                         // auth:0, HTTP 401, 403 i 512 → BAD_LOGIN
@Test fun expired_login()                     // status "Expired" → EXPIRED
@Test fun cut_response()                      // Content-Length veći od tela → INTERRUPTED
@Test fun html_instead_of_json()              // → NOT_A_PLAYLIST
@Test fun live_ext_prefers_ts()               // ["m3u8","ts"] → "ts"; ["m3u8"] → "m3u8"
@Test fun episodes_as_map_or_list()           // {"1":[..]} i [[..]] → iste epizode
@Test fun error_text_has_no_login()           // toString() ne sadrži "demo" ni "secret"
@Test fun normalizes_server()                 // " example.test:8080/ " → "http://example.test:8080"
```
- [ ] **2.** Napiši klijenta. `JsonReader` čita direktno iz odgovora, nepoznata polja se preskaču. Vremena: povezivanje 15 s, čekanje podataka 60 s.
- [ ] **3.** Run: `--tests '*XtreamClientTest'`. Očekivano: 9 PASS.
- [ ] **4.** Commit: `Add Xtream client`

### Zadatak 5: čuvanje naloga i linkova

**Fajlovi:** Create: `data/playlist/SecretBox.kt`, `StreamUrls.kt`, `PlaylistRepository.kt`. Test: `data/playlist/StreamUrlsTest.kt`, `PlaylistRepositoryTest.kt`, `androidTest/SecretBoxTest.kt`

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
class PlaylistRepository {
    val playlists: Flow<List<Playlist>>; val active: Flow<Playlist?>
    suspend fun add(name: String, source: Source): Long     // baca LoadException, tada ništa ne upisuje
    suspend fun edit(id: Long, name: String, source: Source)
    suspend fun remove(id: Long)
    suspend fun select(id: Long)
    suspend fun source(id: Long): Source
}
```

- [ ] **1.** Napiši testove koji padaju:
```kotlin
@Test fun hides_login_in_stream_url() {
    val urls = StreamUrls(Source.M3u("http://example.test:8080/get.php?username=demo&password=secret&type=m3u_plus"))
    val stored = urls.hide("http://example.test:8080/movie/demo/secret/12.mp4")
    assertFalse("secret" in stored); assertFalse("demo" in stored)
    assertEquals("http://example.test:8080/movie/demo/secret/12.mp4", urls.reveal(stored))
}
@Test fun builds_xtream_urls()               // /live/demo/secret/7.ts, /movie/demo/secret/7.mkv, /series/demo/secret/7.mkv
@Test fun escapes_special_characters()       // lozinka "a/b c" → "a%2Fb%20c"
@Test fun failed_check_saves_nothing()       // BAD_LOGIN → playlists prazna
@Test fun remove_deletes_everything()        // Item, Category, Episode, Favorite, Watch, Programme → 0 redova
```
- [ ] **2.** `SecretBox`: AES-GCM sa ključem iz Android Keystore, nov IV za svaki upis. U testovima je lažna verzija. `hide` menja samo cele delove putanje i vrednosti u upitu.
- [ ] **3.** Provera M3U linka pre čuvanja čita samo do prve stavke, pa prekida vezu.
- [ ] **4.** Run: testovi. Očekivano: PASS.
- [ ] **5.** Commit: `Store playlists with encrypted login`

### Zadatak 6: osvežavanje liste

**Fajlovi:** Create: `data/refresh/CatalogImporter.kt`, `RefreshService.kt`. Modify: `BreezeDb.kt` (pomoćne tabele `Staged*`). Test: `data/refresh/RefreshServiceTest.kt`, `androidTest/ImportBenchmark.kt`

**Interfaces:** Consumes: zadaci 2 do 5. Produces:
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

- [ ] **1.** Napiši testove koji padaju:
```kotlin
@Test fun cut_m3u_keeps_old_list()               // 100 starih; prekid posle 10 → i dalje 100, Failed(INTERRUPTED)
@Test fun less_than_half_asks_first()              // 100 starih, novih 49 → 100 ostaje, MuchSmaller(100, 49)
@Test fun empty_ok_response_keeps_old_list()     // 100 starih, [] → 100 ostaje
@Test fun accept_smaller_replaces()              // acceptSmaller = true → 49
@Test fun live_is_ready_before_movies()          // Xtream: filmovi padnu → novi kanali, stari filmovi, Failed
@Test fun one_table_change_per_type()            // tokom uvoza 5.000 stavki Item se objavi najviše jednom po tipu
@Test fun second_call_joins_first()              // dva poziva odjednom → jedan zahtev serveru
@Test fun leftover_staging_is_cleared()          // ostatak od ubijene app → briše se na početku
@Test fun missing_category_goes_to_other()       // categoryKey "" → kategorija "Other" na kraju
@Test fun m3u_series_become_one_item()           // 3 epizode iste serije → 1 Item SERIES i 3 Episode
```
- [ ] **2.** Uvoz: grupe od 1.000 u `Staged*`, pa u jednoj transakciji brisanje starog i `INSERT ... SELECT`. Room javlja izmenu po tabeli, pa bi direktan upis u `Item` stalno osvežavao listu na ekranu. M3U menja sve tipove odjednom.
- [ ] **3.** Ključ za M3U: prvih 16 hex znakova SHA-256 od `hide(url)`. Za seriju: SHA-256 od `searchText(naslov)` i grupe. Dupli ključ: ostaje prva stavka.
- [ ] **4.** Run: `--tests '*RefreshServiceTest'`. Očekivano: 10 PASS.
- [ ] **5.** `ImportBenchmark`: izmišljena M3U lista od 150.000 stavki sa lokalnog servera. Očekivano na telefonu: ispod 30 s i dodatna memorija ispod 100 MB.
- [ ] **6.** Commit: `Refresh catalog without losing old list`

### Zadatak 7: TV program

**Fajlovi:** Create: `data/guide/XmltvParser.kt`, `GuideImporter.kt`, `data/db/GuideDao.kt`. Test: `data/guide/GuideTest.kt`

**Interfaces:** Produces:
```kotlin
@Entity(primaryKeys = ["playlistId", "epgId", "start"]) data class Programme(val playlistId: Long,
    val epgId: String, val start: Long, val stop: Long, val title: String)
data class NowNext(val now: Programme?, val next: Programme?)
fun GuideDao.nowNext(playlistId: Long, epgIds: List<String>, at: Long): Flow<Map<String, NowNext>>
suspend fun GuideImporter.refresh(playlistId: Long)
```

- [ ] **1.** Napiši testove koji padaju:
```kotlin
@Test fun respects_time_offset()          // "20261229150000 +0100" → 2026-12-29T14:00:00Z
@Test fun no_offset_means_utc()
@Test fun imports_only_known_channels()   // emisija za nepoznat epgId se preskače
@Test fun keeps_two_days()                // samo od sada -3 h do sada +48 h
@Test fun ids_ignore_case()               // "HRT1.hr" = "hrt1.hr"
@Test fun reads_gzip()                    // .xml.gz bez Content-Encoding
@Test fun cut_guide_keeps_old()
@Test fun gap_has_no_now()                // između emisija: now = null, next popunjen
```
- [ ] **2.** `XmlPullParser` čita iz toka, uz iste pomoćne tabele kao u zadatku 6. Adresa: Xtream `xmltv.php`, M3U iz zaglavlja. M3U link oblika `get.php?username=…&password=…` bez zaglavlja koristi `xmltv.php` na istom serveru.
- [ ] **3.** Run: `--tests '*GuideTest'`. Očekivano: 8 PASS.
- [ ] **4.** Commit: `Import TV guide`

### Zadatak 8: podešavanja i rad u pozadini

**Fajlovi:** Create: `data/SettingsStore.kt`, `data/refresh/RefreshWorker.kt`. Test: `data/refresh/RefreshScheduleTest.kt`

**Interfaces:** Produces:
```kotlin
enum class RefreshEvery(val hours: Int?) { H12(12), H24(24), H48(48), MANUAL(null) }
enum class ThemeMode { SYSTEM, LIGHT, DARK }
data class Settings(val refreshEvery: RefreshEvery = H24, val theme: ThemeMode = SYSTEM, val activePlaylist: Long? = null)
class SettingsStore { val settings: Flow<Settings>; suspend fun update(change: (Settings) -> Settings) }
fun isStale(updatedAt: Long?, every: RefreshEvery, now: Long): Boolean
```

- [ ] **1.** Napiši testove koji padaju:
```kotlin
@Test fun stale_rules() {
    assertTrue(isStale(null, H24, now)); assertTrue(isStale(now - 25.hours, H24, now))
    assertFalse(isStale(now - 23.hours, H24, now)); assertFalse(isStale(now - 999.hours, MANUAL, now))
}
@Test fun manual_cancels_background_work()
@Test fun changing_interval_replaces_work()   // tačno jedan posao "refresh"
```
- [ ] **2.** Jedan periodični posao, samo kad ima interneta. Program se osvežava kad je stariji od 12 h, osim kad je izabrano ručno. Provera i pri svakom otvaranju app.
- [ ] **3.** Run: testovi. Očekivano: PASS.
- [ ] **4.** Commit: `Schedule background refresh`

---

## Faza C: gledanje

### Zadatak 9: okvir app i dodavanje liste

**Fajlovi:** Create: `ui/shell/BreezeShell.kt`, `ui/add/AddPlaylistScreen.kt`, `AddPlaylistViewModel.kt`, oba `strings.xml`. Test: `ui/add/AddPlaylistViewModelTest.kt`

**Interfaces:** Produces: rute `@Serializable Live, Movies, Series, Search, AddPlaylist(editId: Long?), PlaylistSettings, MovieDetail(key: String), SeriesDetail(key: String)`

- [ ] **1.** Napiši testove koji padaju:
```kotlin
@Test fun button_needs_all_fields()
@Test fun shows_reason()           // svaki LoadError → svoj tekst iz tabele
@Test fun keeps_input_on_error()
@Test fun empty_name_uses_host()   // "example.test"
```

| Greška | Engleski tekst |
|---|---|
| `BAD_LOGIN` | Wrong username or password. |
| `EXPIRED` | This subscription has expired. |
| `UNREACHABLE` | The server isn't responding. Check the address and your connection. |
| `NOT_A_PLAYLIST` | This link isn't a playlist. |
| `INTERRUPTED` | The connection dropped before the list finished loading. |

- [ ] **2.** Napravi ekran po mockupu. Bez liste app otvara ovaj ekran. Za `http` ispod polja piše „This server isn't encrypted, so your login travels unprotected."
- [ ] **3.** Donji meni: Live, Movies, Series, Search. Na širini od 840 dp prelazi u levi meni.
- [ ] **4.** Run: testovi, pa slika ekrana na emulatoru pored mockupa.
- [ ] **5.** Commit: `Add app shell and playlist form`

### Zadatak 10: TV uživo

**Fajlovi:** Create: `ui/live/LiveScreen.kt`, `LiveViewModel.kt`, `CategorySheet.kt`, `ui/shell/ChannelRow.kt`, `data/db/LibraryDao.kt`. Test: `data/db/LibraryTest.kt`, `ui/live/LiveViewModelTest.kt`

**Interfaces:** Produces:
```kotlin
@Entity data class Favorite(playlistId: Long, type: ItemType, key: String, position: Int)
@Entity data class HiddenCategory(playlistId: Long, type: ItemType, key: String)
@Entity data class Watch(playlistId: Long, type: ItemType, key: String, episodeKey: String = "",
    positionMs: Long, durationMs: Long, watchedAt: Long)      // ključ: prva četiri polja
sealed interface Shelf { data object All : Shelf; data object Favorites : Shelf
    data object Recent : Shelf; data class Of(val categoryKey: String) : Shelf }
fun LibraryDao.items(playlistId: Long, type: ItemType, shelf: Shelf): PagingSource<Int, Item>
suspend fun LibraryDao.setFavorite(playlistId: Long, type: ItemType, key: String, on: Boolean)
suspend fun LibraryDao.reorderFavorites(playlistId: Long, type: ItemType, visibleKeys: List<String>)
suspend fun LibraryDao.removeRecent(playlistId: Long, type: ItemType, key: String)
suspend fun LibraryDao.setHidden(playlistId: Long, type: ItemType, categoryKey: String, hidden: Boolean)
```

- [ ] **1.** Napiši testove koji padaju:
```kotlin
@Test fun favorite_survives_refresh()
@Test fun missing_favorite_is_skipped_and_returns()
@Test fun hidden_category_leaves_all_and_search()
@Test fun hidden_category_keeps_favorites()       // omiljeni iz sakrivene se i dalje vide
@Test fun unhidden_category_comes_back()
@Test fun new_favorite_goes_last()
@Test fun favorites_keep_custom_order_after_refresh()
@Test fun reorder_keeps_missing_favorites()       // kanal koji trenutno ne postoji ostaje u omiljenima
@Test fun recent_is_newest_first_max_10()         // 12 različitih gledanih → 10 najnovijih; isti kanal je samo jednom
@Test fun remove_one_recent_keeps_others()
@Test fun reopens_last_shelf()
```
- [ ] **2.** Napravi ekran po mockupu: naslov otvara kategorije sa pretragom, a Favorites i Recently watched su na vrhu. Dugi pritisak na kategoriju nudi „Hide category". Na dnu panela je „Hidden categories ({count})", gde se svaka vraća. Dugi pritisak na kanal nudi „Add to favorites" ili „Remove from favorites". Povlačenje nadole osvežava.
- [ ] **2a.** Favorites: dugme „Reorder" uključuje ručke za prevlačenje, a „Done" čuva. Za TalkBack postoje radnje „Move up" i „Move down". Recently watched: svaki red ima dugme X (opis „Remove from recently watched") i posle brisanja „Undo". Prazno: „No favorites yet. Touch and hold a channel to add one." i „Nothing watched yet."
- [ ] **2b.** U Recently watched ulazi kanal koji se stvarno puštao najmanje 10 s, pa brzo menjanje ne puni listu (povezuje se u zadatku 12).
- [ ] **3.** Program se traži samo za vidljive redove i osvežava jednom u minutu. Bez programa red prikazuje samo ime.
- [ ] **4.** Neuspelo osvežavanje: red „Not updated since {time}" i Retry. Za `MuchSmaller`: „The new list has {after} items instead of {before}." i dugme „Use new list".
- [ ] **5.** Run: testovi, pa skrolovanje kroz 100k izmišljenih kanala tokom osvežavanja. Očekivano: lista ostaje na istom mestu.
- [ ] **6.** Commit: `Add live channels`

### Zadatak 11: motor plejera

**Fajlovi:** Create: `playback/PlayerController.kt`, `RetryPolicy.kt`. Test: `playback/PlayerControllerTest.kt`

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
fun retryDelayMs(attempt: Int): Long?     // 1000, 2000, 4000, 8000, 15000, pa null
```

- [ ] **1.** Napiši testove koji padaju, sa lažnim plejerom i virtuelnim vremenom:
```kotlin
@Test fun fast_zapping_opens_only_last()       // 10 kanala za 1 s → otvoren samo deseti
@Test fun stops_old_before_opening_new()       // redosled: stop, prepare
@Test fun busy_connection_retries()            // HTTP 403 dva puta pa uspeh → Playing, nikad Failed
@Test fun gives_up_after_five()                // → Failed
@Test fun ten_good_seconds_reset_attempts()
@Test fun movie_retries_from_same_position()
@Test fun leaving_app_stops_live_and_pauses_movie()   // osim u slici u slici
```
- [ ] **2.** Jedan `ExoPlayer` u celoj app, OkHttp kao izvor. Promena kanala čeka 300 ms od poslednjeg dodira. `DefaultRenderersFactory` sa `EXTENSION_RENDERER_MODE_ON`, pa Jellyfin dekoder radi samo kad telefon nema svoj. Uključen audio focus i pauza kad se izvuku slušalice.
- [ ] **3.** Run: `--tests '*PlayerControllerTest'`. Očekivano: 7 PASS.
- [ ] **4.** Na uređaju pusti kratak slobodan snimak sa E-AC-3 zvukom, napravljen pomoću `ffmpeg`. Očekivano: čuje se zvuk.
- [ ] **5.** Commit: `Add playback engine`

### Zadatak 12: ekran plejera

**Fajlovi:** Create: `ui/player/PlayerScreen.kt`, `PlayerGestures.kt`, `PlayerControls.kt`, `TrackSheet.kt`. Modify: `MainActivity.kt`, `BreezeShell.kt`. Test: `ui/player/PlayerGesturesTest.kt`

**Interfaces:** Produces: `enum class DragAction { BRIGHTNESS, VOLUME, CHANNEL, SEEK, NONE }`, `fun dragAction(startX: Float, width: Float, dx: Float, dy: Float, live: Boolean, locked: Boolean): DragAction`

- [ ] **1.** Napiši test koji pada:
```kotlin
@Test fun gestures() {
    assertEquals(BRIGHTNESS, dragAction(100f, 1000f, 5f, 80f, live = true, locked = false))
    assertEquals(VOLUME, dragAction(900f, 1000f, 5f, 80f, live = true, locked = false))
    assertEquals(CHANNEL, dragAction(500f, 1000f, 120f, 5f, live = true, locked = false))
    assertEquals(SEEK, dragAction(500f, 1000f, 120f, 5f, live = false, locked = false))
    assertEquals(NONE, dragAction(500f, 1000f, 120f, 5f, live = true, locked = true))
}
```
- [ ] **2.** Uspravno: slika gore, lista iste police ispod. Dodir na sliku prikazuje dugmad preko nje: omiljeni (puna ili prazna zvezda), slika u slici i ceo ekran; nestaju posle 3 s ili na novi dodir. Ceo ekran prelazi položeno i kad je rotacija telefona zaključana; sistemsko nazad ili isto dugme vraća uspravno bez prekida slike. Ista zvezda postoji i preko celog ekrana. Preko celog ekrana: kontrole iz mockupa, nestaju posle 3 s. Prevlačenje uz samu ivicu od 24 dp ostaje sistemu. Prevlačenje ulevo otvara sledeći kanal iz iste police.
- [ ] **3.** Audio, Subtitles, Aspect ratio (Fit, Fill, Zoom), Picture in picture, Lock. Od Androida 12 slika u slici se uključuje sama pri izlasku. Ekran ne gasi dok se gleda.
- [ ] **4.** Greška: „This channel isn't working.", Retry i Next channel.
- [ ] **5.** Run: testovi, pa na uređaju: rotacija bez prekida slike, slika u slici, zaključavanje, povratak.
- [ ] **6.** Commit: `Add player screen`. **Ovde Ensar isproba prvu verziju.**

---

## Faza D: ostalo

### Zadatak 13: filmovi i serije

**Fajlovi:** Create: `ui/vod/PosterGridScreen.kt`, `MovieDetailScreen.kt`, `SeriesDetailScreen.kt`, `VodViewModel.kt`, `data/WatchTracker.kt`. Test: `data/WatchTrackerTest.kt`, `ui/vod/VodViewModelTest.kt`

**Interfaces:** Produces: `suspend fun WatchTracker.resumeAt(item: Playable): Long`, `fun continueWatching(playlistId: Long, type: ItemType): Flow<List<Item>>`, `suspend fun VodViewModel.episodes(seriesKey: String): Map<Int, List<Episode>>`

- [ ] **1.** Napiši testove koji padaju:
```kotlin
@Test fun resumes_five_seconds_earlier()      // stao na 600 s → 595 s
@Test fun ignores_first_minute()              // 40 s → 0 i nije u „Continue watching"
@Test fun finished_after_95_percent()         // → 0 i nije u „Continue watching"
@Test fun series_continues_with_next_episode()
@Test fun m3u_and_xtream_episodes_look_same() // sezona → epizode po broju
@Test fun detail_works_when_info_fails()      // bez opisa, Play i dalje radi
```
- [ ] **2.** Mreža postera po mockupu, najmanje 104 dp po koloni. Pozicija se čuva na 10 s i pri izlasku. Bez slike se prikazuje ime na boji.
- [ ] **3.** Run: testovi, pa film i epizoda na uređaju.
- [ ] **4.** Commit: `Add movies and series`

### Zadatak 14: ekran pretrage

**Fajlovi:** Create: `ui/search/SearchScreen.kt`, `SearchViewModel.kt`. Test: `ui/search/SearchViewModelTest.kt`

**Interfaces:** Consumes: `CatalogDao.search`. Produces: `data class SearchResults(val query: String, val live: List<Item>, val movies: List<Item>, val series: List<Item>)`

- [ ] **1.** Napiši testove koji padaju:
```kotlin
@Test fun new_letter_cancels_old_search()   // rezultat za "sp" ne stiže posle "spo"
@Test fun blank_query_shows_nothing()
@Test fun two_hundred_shows_plus()          // "Channels · 200+"
@Test fun highlights_original_text()        // "sport" u "Šport Klub" → označeno "Šport"
```
- [ ] **2.** Napravi ekran po mockupu. Čekanje posle slova je 80 ms, tastatura se otvara sama. Bez rezultata: „Nothing found for “{query}”."
- [ ] **3.** Run: testovi. Očekivano: PASS.
- [ ] **4.** Commit: `Add search screen`

### Zadatak 15: podešavanja, srpski i tablet

**Fajlovi:** Create: `ui/playlist/PlaylistScreen.kt`, `PlaylistViewModel.kt`, `ui/shell/TwoPane.kt`, `res/xml/locales_config.xml`. Modify: `BreezeShell.kt`, `LiveScreen.kt`. Test: `ui/playlist/PlaylistViewModelTest.kt`, `StringsTest.kt`

- [ ] **1.** Napiši testove koji padaju:
```kotlin
@Test fun every_string_has_serbian()        // isti ključevi u oba strings.xml
@Test fun warns_seven_days_before_expiry()  // 7 dana → upozorenje, 8 dana → bez
@Test fun removing_active_selects_another() // a bez drugih otvara dodavanje
```
- [ ] **2.** Napravi ekran po mockupu: promena, dodavanje, izmena i brisanje liste, osvežavanje, sakrivene kategorije, tema, jezik, licence. Brisanje traži potvrdu.
- [ ] **3.** Od 840 dp širine: meni, lista i plejer jedno pored drugog. Ručno proveri i podeljen ekran.
- [ ] **4.** Proveri obe teme, font telefona na 200% i TalkBack na svim ekranima.
- [ ] **5.** Commit: `Add playlist settings, Serbian and tablet layout`

---

## Faza E: objava

### Zadatak 16: završna merenja i objava

**Fajlovi:** Create: `README.md`, `.github/workflows/build.yml`, `androidTest/RealListTest.kt`

- [ ] **1.** `RealListTest` dobija server, ime i lozinku samo kao argumente pri pokretanju, a bez njih se preskače. Proverava Xtream i M3U: više od 20.000 kanala, filmovi i serije postoje, pretraga ispod 30 ms. Ne ispisuje adresu ni nalog.
- [ ] **2.** Izmeri na `release` verziji sa pravom listom: otvaranje ispod 400 ms, skrolovanje sa najviše 1% zakasnelih slika (`dumpsys gfxinfo`), sat vremena TV-a bez prekida zbog app.
- [ ] **3.** Dizajn prođi sa Mobile Design Skills, ako je do tada uključen.
- [ ] **4.** README na engleskom: opis iz repoa, slike sa izmišljenom listom, „For phones and tablets. Android TV isn't supported.", „Breeze doesn't include or provide any channels.", instalacija, pravljenje iz koda, licenca.
- [ ] **5.** GitHub Actions: testovi i debug APK na svaki push. Potpisani APK zahteva ključ koji Ensar napravi i čuva, jer se bez njega kasnije ne može izdati nova verzija preko stare.
- [ ] **6.** Pre objave: `git log -p` i APK ne sadrže pravu adresu, ime ni lozinku.
- [ ] **7.** Commit: `Add README and CI`. Objava na GitHub Releases samo uz Ensarovu dozvolu.
