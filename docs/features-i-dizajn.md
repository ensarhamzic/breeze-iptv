# Breeze IPTV: features i dizajn

Status: **potvrđeno 29.12.2026**, uz izmene posle provere pravog servera (označene sa **[posle provere]**). App još nije započet.
Plan izrade: [plan-izrade.md](plan-izrade.md)
Izgled ekrana: [mockup.html](mockup.html)

Oznake: **[dogovoreno]** je ono što je Ensar tražio, **[predlog]** je moja odluka koja može da se promeni.

## Šta pravimo i zašto

Android IPTV plejer za telefone i tablete, bez reklama i otvorenog koda, jer su postojeće aplikacije zastarele i koče na velikim listama. Korisnik ubacuje svoju pretplatu. App ne sadrži niti nudi kanale.

**Uspeh:** lista od 100.000 stavki se skroluje i pretražuje bez kočenja, a app radi pouzdano i kad server ne radi.

**Promašaj, čak i ako sve tehnički radi:** izgleda kao stare IPTV aplikacije, ili korisnik ostane bez liste zbog neuspelog osvežavanja.

## Features: prva verzija

### 1. Liste
- Xtream Codes: server, korisničko ime, lozinka **[dogovoreno]**
- M3U link **[dogovoreno]**
- Više lista, prebacivanje jednim dodirom **[predlog]**
- Provera podataka pre čuvanja, uz jasnu poruku: pogrešna lozinka, server ne odgovara, pretplata istekla **[predlog]**
- Prikaz datuma isteka i broja dozvoljenih konekcija, ako ih Xtream server šalje **[predlog]**

### 2. TV uživo
- Kanali po kategorijama, sa logoom i onim što ide sada i sledeće **[predlog]**
- Biranje kategorije u panelu sa pretragom, jer liste umeju da imaju stotine kategorija **[predlog]**
- **Omiljeni:** korisnik dodaje šta hoće i sam menja redosled prevlačenjem **[dogovoreno]**
- **Nedavno gledano:** poslednjih 10 kanala, a svaki može pojedinačno da se obriše **[dogovoreno]**
- **Sakrivanje kategorija** i vraćanje sakrivenih **[dogovoreno]**
- Omiljeni i sakrivene kategorije ostaju posle osvežavanja **[predlog]**

### 3. Filmovi i serije
- Kategorije, posteri, opis, sezone i epizode **[predlog]**
- Nastavi gde si stao **[predlog]**
- M3U: filmovi i serije se razdvajaju kad link sadrži `/movie/` ili `/series/`, a epizode se spajaju u seriju po oznaci `S01 E02`. Ostalo ide u TV uživo. M3U nema opis filma, pa se vide samo ime i slika. **[posle provere]**

### 4. Pretraga
- Jedno polje za kanale, filmove i serije **[predlog]**
- Rezultati dok kucaš, sa ili bez kvačica: „sport" nalazi „Šport" **[predlog]**
- Nalazi i deo reči **[predlog]**

### 5. Plejer
- Uspravno: slika gore, lista ispod, pa menjaš kanal bez izlaska **[predlog]**
- Uspravno: dodir na sliku prikaže dugmad preko nje: omiljeni, slika u slici i ceo ekran. Nestaju posle 3 s ili na novi dodir. Ceo ekran okreće sliku položeno i kad je rotacija na telefonu zaključana, a nazad vraća uspravno. **[dogovoreno]**
- Položeno, preko celog ekrana **[predlog]**
  - levo ili desno: prethodni ili sledeći kanal; kod filma premotavanje
  - gore ili dole po levoj polovini: osvetljenje
  - gore ili dole po desnoj polovini: zvuk
- Slika u slici, izbor zvuka i titla, razmera slike, zaključavanje dodira **[predlog]**
- Kad strim pukne, sam se ponovo povezuje **[predlog]**
- Ugrađen dekoder za AC-3, E-AC-3 i DTS zvuk, da film ne ostane bez zvuka **[posle provere]**
- Nikad dva strima odjednom, jer mnoge pretplate dozvoljavaju jednu konekciju **[predlog]**

### 6. Osvežavanje
- Automatski na 24 h; može 12 h, 48 h ili samo ručno **[predlog]**
- TV program na 12 h **[predlog]**
- Ručno: povlačenje liste nadole **[dogovoreno da postoji]**
- Android bira tačan trenutak rada u pozadini, pa interval nije u minut. Ako je lista zastarela, osvežava se i pri otvaranju app.
- Stara lista radi dok se nova cela ne učita. Ako osvežavanje ne uspe ili se prekine na pola, stara ostaje.
- Kod Xtreama se kanali, filmovi i serije menjaju odvojeno, svaki deo tek kad stigne ceo, pa se kanali vide prvi. **[posle provere]**
- Ako nova lista ima manje od pola starih stavki, stara ostaje, a app pita da li da uzme novu. **[posle provere]**

### 7. Opšte
- Tamna i svetla tema, prati telefon **[predlog]**
- Engleski i srpski **[predlog]**
- Raspored za telefon i za tablet **[dogovoreno]**
- Bez reklama, naloga i praćenja **[predlog]**

## Kasnije, ne u prvoj verziji
Chromecast, snimanje, ceo TV vodič, gledanje unazad (catch-up), više kanala odjednom, M3U fajl sa telefona, izvoz podešavanja, roditeljski PIN.

## Ne radimo
Android TV i daljinski **[dogovoreno]**, ugrađene liste ili kanali, nalog i server u oblaku.

## Dizajn

**Ideja: vetrokaz.** Hladna, mirna pozadina i jedna narandžasta, kao narandžasto-bela kesa koja pokazuje vetar. Narandžasta označava samo ono što se sada dešava ili je izabrano: program u toku, aktivni tab, glavno dugme.

| | Tamna | Svetla |
|---|---|---|
| Pozadina | `#101A1F` | `#EEF2F2` |
| Površina | `#19272E` | `#FFFFFF` |
| Tekst | `#EDF3F3` | `#14232A` |
| Sporedni tekst | `#9DB0B6` | `#51666E` |
| Naglasak | `#FF7A45` | `#B83F12` |

- **Font:** Onest, besplatan za ugradnju, podržava latinicu i ćirilicu.
- **Glavno je pri dnu**, na dohvat palca: Live, Movies, Series, Search.
- **Naslov je dugme:** dodir na „Sports" otvara sve kategorije. Nema trake sa 200 čipova.
- **Bez** ljubičastih preliva, stakla, sjaja i kartica u karticama.
- **Pokreti:** kratki, samo kad nešto objašnjavaju. Poštuje se isključena animacija na telefonu.
- **Pristupačnost:** dodirne površine najmanje 48 dp, tekst prati veličinu fonta telefona.
- **Tablet:** meni levo, lista u sredini, plejer desno.

### Prazna stanja i greške
| Kad | Šta korisnik vidi |
|---|---|
| Nema liste | odmah ekran za dodavanje |
| Prvo učitavanje | broj učitanih stavki; kod Xtreama se kanali vide pre filmova i serija |
| Osvežavanje nije uspelo | stara lista i red „Not updated since…" sa dugmetom Retry |
| Kanal ne radi | poruka preko slike, Retry i sledeći kanal |
| Nema programa | samo ime kanala, bez praznog mesta |

## Kako se pravi

| Način | Za | Protiv |
|---|---|---|
| **Kotlin + Jetpack Compose (predlog)** | direktan pristup plejeru, bazi, slici u slici i radu u pozadini | samo Android |
| Flutter | kasnije lakše na iPhone | plejer i rad u pozadini idu kroz dodatke |
| React Native | poznato web programerima | isto, uz dodatni sloj kod velikih lista |

Predlog je prvi, jer nam treba samo Android, a najteži delovi su baš plejer i velike liste.

- **Plejer:** AndroidX Media3 (ExoPlayer).
- **Baza:** SQLite na telefonu (Room).
- **Android 8.0 i noviji.**
- **Licenca:** GPL-3.0, već je u repou. Biblioteke moraju biti kompatibilne sa njom.

### Da ne koči sa 100k
1. Odgovor servera se čita deo po deo, nikad ceo u memoriju.
2. Upisuje se u pomoćne tabele, u grupama. Tek kad je deo ceo, zamenjuje stari u jednom potezu, pa se ekran ne osvežava stalno tokom učitavanja.
3. Ekran iz baze uzima samo ono što je blizu prikazanog.
4. Pretraga prolazi kroz pripremljena imena bez kvačica, a svako novo slovo prekida prethodnu. Epizode se ne pretražuju, nego serije.

**Ciljevi, mere se na pravom telefonu srednje klase:**
- rezultat pretrage za manje od 100 ms na 100k stavki
- otvaranje sačuvane liste za manje od 1 s
- skrolovanje bez vidljivog zastoja, i tokom osvežavanja

Test: izmišljena lista od 100k u kodu i prava od 20k samo lokalno.

### Rizici koje proveravamo prve
- **Pretraga po delu reči na 100k:** na računaru je običan prolaz kroz 100k imena trajao 5 do 8 ms, pa poseban indeks verovatno ne treba. Merimo na telefonu pre ostatka, a indeks dodajemo samo ako ne prođe.
- **Zvuk na nekim kanalima:** AC-3 i E-AC-3 ne podržava svaki telefon. Rešenje je gotov dekoder iz Jellyfin projekta (GPL-3.0), zbog kog plejer ostaje na Media3 1.9.0.
- **Nešifrovan `http://`:** mnogi provajderi nemaju `https`, pa app mora da ga dozvoli. Tada podaci za prijavu putuju nezaštićeno, i to ćemo reći korisniku.

### Šta je pokazala provera pravog servera (29.12.2026)
| | Xtream | M3U |
|---|---|---|
| TV uživo | 28.019 | 28.019 |
| Filmovi | 20.262 | 20.262 |
| Serije | 4.360 | 104.552 epizode |
| Preuzimanje | oko 23 MB, oko 4 s | 39,5 MB, oko 12 s |

- M3U ima **152.833 stavke**, pa je to pravi test za više od 100k.
- Prvo M3U preuzimanje se prekinulo na 3,2 MB od 39,5 MB. Drugo je prošlo celo.
- TV program je 70 MB i ima 211.550 emisija. Oznaku za program ima 8.491 od 28.019 kanala, pa većina neće prikazivati šta ide.
- Dozvoljena je jedna konekcija.
- Za pogrešnu lozinku server vraća grešku 512, a ne uobičajenu poruku.
- Isto polje je nekad broj, nekad tekst, nekad prazno. 33 kanala nemaju kategoriju.
- Jedna proverena epizoda ima E-AC-3 zvuk. Jedan provereni kanal je 720p, H.264 i AAC.

### Bezbednost
Podaci za prijavu se na telefonu čuvaju šifrovano i ne pojavljuju se u logovima. Linkovi iz M3U liste sadrže ime i lozinku, pa se u bazi čuvaju bez njih, a app ih doda tek pri puštanju. Prava lista i nalozi nikad ne idu u repo.
