# Breeze IPTV: features and design

Status: **approved on 2026-12-29**, with changes made after checking a real server (marked **[after check]**).
Screens: [mockup.html](mockup.html). Build plan: [plan.md](plan.md).

Marks: **[agreed]** was asked for by the owner. **[proposed]** is a design decision that can still change.

## What we're building and why

An open source, ad-free Android IPTV player for phones and tablets, because the existing apps are outdated and stutter on large lists. People add their own subscription. The app doesn't include or offer any channels.

**Success:** a list of 100,000 items scrolls and searches without stuttering, and the app stays reliable even when the server doesn't.

**Failure, even if everything technically works:** it looks like the old IPTV apps, or a failed refresh leaves someone without their list.

## Features: first version

### 1. Playlists
- Xtream Codes: server, username, password **[agreed]**
- M3U link **[agreed]**
- Several playlists, switched with one tap **[proposed]**
- Details are checked before saving, with a clear message: wrong password, server not responding, subscription expired **[proposed]**
- Expiry date and allowed connections, when the Xtream server sends them **[proposed]**
- One screen for playlists and settings, opened with the playlist button at the top of Live, Movies, Series and Search. The active playlist is marked. Opening it closes the player.
- Switching stops what plays and changes everything at once.
- Changing or removing a playlist first stops what is loading for it. A new login keeps favorites and what was watched; for an M3U list only when the app recognizes the login in its links. Removing asks first, and takes the login, the list and its refreshing with it. Without playlists there is the add screen, and Back leaves the app.
- From 7 days before the subscription ends, Live says so quietly under its title, and "expired" after it. A missing or impossible date says nothing.

### 2. Live TV
- Channels by category, with logo and what's on now and next **[proposed]**
- Categories open in a searchable panel, because lists can have hundreds of them **[proposed]**
- **Favorites:** people add what they want and drag to reorder **[agreed]**
- **Recently watched:** the last 10 channels, each removable on its own **[agreed]**
- **Hiding categories**, and bringing them back **[agreed]**
- Favorites and hidden categories survive a refresh **[proposed]**
- **Catch-up:** on channels the provider records, play programs from past days, or the current one from its start **[agreed]**
  - A small clock marks these channels. The list of programs opens from the menu of a channel (long press) and from the player, by day and in the phone's time zone. Programs still to come are shown but can't be played.
  - A past program plays like a movie, with a seek bar, and "Back to live" is always there. At its end the next one is offered. Of a program still on, everything up to 10 s ago can be watched, and when it catches up, the channel goes on live by itself.
  - If the server can't seek, the app asks it for a later start. Most servers take only whole minutes, so it then moves to the start of a minute.
  - Past programs aren't in Continue watching. The channel is in Recently watched as usual.
  - M3U lists can have archives too: the kinds `default`, `append`, `shift`, `flussonic` and `xc`. A kind the app doesn't know means no archive.

### 3. Movies and series
- Categories, posters, description, seasons and episodes **[proposed]**
- Continue where you stopped **[proposed]**
- M3U: movies and series are separated when the link contains `/movie/` or `/series/`, and episodes are grouped into a series by their `S01 E02` mark. Everything else goes to Live TV. M3U has no movie description, so only the name and picture are shown. **[after check]**

### 4. Search
- One field for channels, movies and series **[proposed]**
- Results as you type, with or without accents: "sport" finds "Šport" **[proposed]**
- Finds parts of words too **[proposed]**

### 5. Player
- Portrait: picture on top, list below, so you can change channels without leaving **[proposed]**
- Portrait: a tap on the picture shows buttons over it: favorite, picture in picture and full screen. They disappear after 3 s or on another tap. Full screen turns the picture to landscape even when rotation is locked on the phone, and Back returns to portrait. **[agreed]**
- Landscape, full screen **[proposed]**
  - left or right: next or previous channel; for a movie, seek
  - up or down on the left half: brightness
  - up or down on the right half: volume
- Picture in picture, audio and subtitle choice, aspect ratio, touch lock **[proposed]**
- Reconnects by itself when a stream drops, and also when the picture freezes without an error, so nobody has to change channels and come back **[agreed]**
- A movie, episode or past program is not given up while its data still arrives, for at most 2 minutes: some servers take that long for the index at its end. A silent server is noticed after 15 to 20 s, and a channel that shows nothing is opened again after 15 s.
- Headset and system media buttons: play and pause, next and previous channel or episode, also in the small window. Only while the player can be seen: nothing plays in the background, and the buttons then belong to other apps. The system is told the name and nothing else.
- Built-in decoder for AC-3, E-AC-3 and DTS audio, so a movie isn't left silent **[after check]**
- Never two streams at once, because many subscriptions allow one connection **[proposed]**

### 6. Refresh
- Automatic every 24 h; can be 12 h, 48 h or manual only **[proposed]**
- TV guide every 12 h, or again after 1 h if it failed or was cut off. "Manual only" means no automatic tries here either. **[proposed]**
- The guide and an M3U list are downloaded to a temporary file first and read into the database after that, because some servers stop sending after a few seconds. The file is always deleted. **[after check]**
- An M3U list that stops in the middle of a line, before the address of an entry, was cut off, and the old one stays. One that is cut elsewhere looks complete; if it is less than half as long as before, the app asks first.
- A guide that is cut off anyway is used as far as it goes: its channels get the new programs, but keep the later ones they already had, and the other channels keep their old guide. Only a complete guide replaces everything. If a list names several guide addresses, a complete one counts more than a cut one, and the guide is complete once complete ones cover every channel. A page that isn't a guide, or one without current programs, changes nothing. **[after check]**
- Past programs are kept only for channels with an archive, and only for as many days as it has. If an M3U list doesn't say how many, 5 days are assumed. If an Xtream channel has no past programs in the guide, the server is asked for them when its list of programs is opened. **[after check]**
- With Xtream, the server is also asked about single channels that have no current program: the one that plays, and those on the screen once the list stands still for half a second. When it moves, only requests already sent are finished. At most two requests at a time, one while something plays, and the same channel again only after 30 minutes. After three failures in a row or a refused login it stops until the app is started again. **[after check]**
- Manual: pull the list down **[agreed that it exists]**, or "Refresh now" in the settings, which also loads a guide that is still fresh and shows the progress of both
- Android picks the exact moment for background work, so the interval isn't to the minute, and it waits for Wi-Fi or another network without a data limit. An outdated list also refreshes when the app opens, on any network.
- The old list keeps working until the new one has loaded completely. If a refresh fails or is cut off, the old one stays.
- With Xtream, channels, movies and series are replaced separately, each only once it has arrived in full, so channels appear first. **[after check]**
- If the new list has fewer than half as many items as the old one, the old one stays and the app asks whether to use the new one. **[after check]**

### 7. General
- Dark and light theme, following the phone or chosen in the settings, without a flash of the other one at the start **[proposed]**
- Licenses of everything in the app, and a link to the source
- English only, on any phone: also the rules for numbers and plurals, and nothing is mirrored for languages that go from right to left. The clock with 12 or 24 hours, text size and theme are those of the phone. **[agreed]**
- Layouts for phone and tablet **[agreed]**
- No ads, accounts or tracking **[proposed]**

## Later, not in the first version
Chromecast, recording, full TV guide, several channels at once, M3U files from the phone, exporting settings, parental PIN, other languages.

## Not doing
Android TV and remotes **[agreed]**, bundled lists or channels, accounts and a cloud server.

## Design

**Idea: a windsock.** A cool, calm background and a single orange, like the orange and white sock that shows the wind. Orange marks only what's happening now or what's selected: the current program, the active tab, the main button.

| | Dark | Light |
|---|---|---|
| Background | `#101A1F` | `#EEF2F2` |
| Surface | `#19272E` | `#FFFFFF` |
| Text | `#EDF3F3` | `#14232A` |
| Secondary text | `#9DB0B6` | `#51666E` |
| Accent | `#FF7A45` | `#B83F12` |

- **Font:** Onest, free to bundle, covers Latin and Cyrillic for channel names.
- **Logos stay visible:** a light logo gets the dark tile and a dark one the light tile, whatever the theme. Any other logo, also one with its own background, is on the tile of the theme. **[after check]**
- **The main controls sit at the bottom**, within thumb reach: Live, Movies, Series, Search.
- **The title is a button:** tapping "Sports" opens all categories. There's no strip of 200 chips.
- **No** purple gradients, glass, glow, or cards inside cards.
- **Motion:** short, only where it explains something. The phone's reduced motion setting is respected.
- **Accessibility:** touch targets of at least 48 dp, text follows the phone's font size, and at 200% on a screen 320 dp wide no button or message is cut or covered. In the lists of channels, search results and programs, large text gives each name two lines. A name that is still longer ends in "…", and so does one that doesn't fit on the one line it has in a title, in the player or in Continue watching. A screen reader says all of it. Everything a gesture does can be done with a screen reader too, and the controls of the player then stay.
- **Tablet, from 840 dp:** menu on the left, list in the middle, player on the right. A series has its episodes beside it, and the settings are in two columns. Turning, folding and split screen never restart the stream.

### Empty states and errors
| When | What the person sees |
|---|---|
| No playlist | the add playlist screen right away |
| First load | the number of items loaded; with Xtream, channels appear before movies and series |
| Refresh failed | the old list and a "Not updated since…" row with Retry |
| Channel doesn't work | a message over the picture, Retry and Next channel |
| Past program refused by the server | "This program isn't available anymore.", Back to live and Retry. If the server only refuses, and doesn't say that there is no such program, it is asked for about 10 s first, because it can still count the channel closed just before |
| Archive stops early in a program that is still on | "The connection was lost.", Retry and Back to live, and the place is kept |
| No guide data | just the channel name; with very large text the row keeps room for a program, so that nothing jumps |

## How it's built

| Option | For | Against |
|---|---|---|
| **Kotlin + Jetpack Compose (chosen)** | direct access to the player, database, picture in picture and background work | Android only |
| Flutter | easier to bring to iPhone later | player and background work go through plugins |
| React Native | familiar to web developers | the same, plus an extra layer with large lists |

The first is chosen because only Android is needed, and the hardest parts are the player and large lists.

- **Player:** AndroidX Media3 (ExoPlayer).
- **Database:** SQLite on the phone (Room).
- **Android 8.0 and newer.**
- **License:** GPL-3.0, already in the repo. Libraries must be compatible with it.

### Staying smooth with 100k items
1. The server's response is read piece by piece, never whole into memory.
2. Items are written to staging tables in batches. Only once a part is complete does it replace the old one in a single step, so the screen doesn't keep reloading while the list loads.
3. The screen takes from the database only what's near the visible part.
4. Search scans prepared names without accents, and each new letter cancels the previous search. Series are searched, not their episodes.

**Targets, measured on a real mid-range phone:**
- search results in under 100 ms on 100k items
- a saved list opens in under 1 s
- scrolling without visible stutter, also during a refresh

Test data: a generated list of 100k in the code, and a real list used only locally.

### Risks checked first
- **Searching parts of words in 100k items:** a plain scan of 100k names took 5 to 8 ms on a computer, so a separate index probably isn't needed. It's measured on a device before the rest is built, and an index is added only if it fails.
- **Audio on some channels:** not every phone supports AC-3 and E-AC-3. The answer is the ready-made decoder from the Jellyfin project (GPL-3.0), which keeps the player on Media3 1.9.0.
- **Unencrypted `http://`:** many providers have no `https`, so the app must allow it. The login then travels unprotected, and the app says so.

### What checking a real server showed (2026-12-29)
| | Xtream | M3U |
|---|---|---|
| Live TV | 28,019 | 28,019 |
| Movies | 20,262 | 20,262 |
| Series | 4,360 | 104,552 episodes |
| Download | about 23 MB, about 4 s | 39.5 MB, about 12 s |

- The M3U has **152,833 entries**, so it's a real test for more than 100k.
- The first M3U download was cut off at 3.2 MB of 39.5 MB. The second completed.
- The TV guide is 70 MB with 211,550 programs. Only 8,491 of 28,019 channels have a guide id, so most won't show what's on.
- The server ends the guide after about 13 s, whatever has arrived, and it looks like a normal end (2026-12-30). At full speed all of it arrives in 10.7 s. Written to the database while it loaded, it was cut at 56 MB.
- One connection is allowed.
- 61 of 28,019 channels have an archive: 26 for 1 day, 31 for 3 days and 4 for 4 days.
- For a wrong password the server returns error 512 instead of the usual message.
- The same field is sometimes a number, sometimes text, sometimes empty. 33 channels have no category.
- One checked episode has E-AC-3 audio. One checked channel is 720p with H.264 and AAC.

### Security
Logins are stored encrypted on the phone and never appear in logs. Links in an M3U list contain the username and password, so the app takes them out before storing the links and adds them back only for playback. The same goes for the links of archives. If it doesn't recognize the login, because the address of the list or a link is written in an unusual way, those links are stored unencrypted, in storage that other apps can't read. Real lists and logins never go into the repo.
