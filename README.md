<div align="center">

<img src="docs/icon.png" alt="Echo" width="96" />

# Echo

**A black-and-white music player for Android: YouTube search, My wave, playlists and offline music.**

[![Release](https://img.shields.io/github/v/release/TomiRoba/echo-player?style=flat-square&labelColor=0b0b0b&color=f2f2f2&label=release)](https://github.com/TomiRoba/echo-player/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/TomiRoba/echo-player/total?style=flat-square&labelColor=0b0b0b&color=f2f2f2&label=downloads)](https://github.com/TomiRoba/echo-player/releases)
[![Platform](https://img.shields.io/badge/platform-Android%208%2B-f2f2f2?style=flat-square&labelColor=0b0b0b&logo=android&logoColor=white)](https://github.com/TomiRoba/echo-player/releases/latest)
[![Windows](https://img.shields.io/badge/Windows-echo--desktop-f2f2f2?style=flat-square&labelColor=0b0b0b&logo=windows&logoColor=white)](https://github.com/TomiRoba/echo-desktop)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-f2f2f2?style=flat-square&labelColor=0b0b0b&logo=kotlin&logoColor=white)](#how-it-works)
[![License](https://img.shields.io/github/license/TomiRoba/echo-player?style=flat-square&labelColor=0b0b0b&color=f2f2f2&label=license)](LICENSE)
[![Telegram](https://img.shields.io/badge/Telegram-%40TomiRoba-f2f2f2?style=flat-square&labelColor=0b0b0b&logo=telegram&logoColor=white)](https://t.me/TomiRoba)

[Download](#download) • [How it looks](#how-it-looks) • [Features](#features) • [How it works](#how-it-works) • [Building](#building) • [Tests](#tests)

[![Watch the Echo for Android film on YouTube](docs/film.jpg)](https://www.youtube.com/watch?v=B_-e1d5Qdac)

**[Watch the film on YouTube](https://www.youtube.com/watch?v=B_-e1d5Qdac)** (1:22) • [Short version](https://www.youtube.com/shorts/7mbXPJEpm2g) • [Echo for Windows](https://www.youtube.com/watch?v=cdc_V56UAKE) • [Channel](https://www.youtube.com/@GetEchoPlayer)

<sub>The first film: [MP4, 41 seconds, 9 MB](docs/promo.mp4?raw=true). Music: ["Future Bass - Stellar Echo"](https://freemusicarchive.org/music/aurosonmusic/single/future-bass-stellar-echo/) by AurosonMusic, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), excerpt, edited and mixed with sound effects. The interface is redrawn from the app's code; the songs and artists are invented.</sub>

</div>

---

No ads, and an account is optional. The Windows version lives in a separate repository, [echo-desktop](https://github.com/TomiRoba/echo-desktop).

## Download

**[Echo for Android, latest version](https://github.com/TomiRoba/echo-player/releases/latest)**: download `Echo.apk` to your phone and open it. Android will ask you to allow installation from this source. A new version installs over the previous one, and your favorites and playlists stay.

## How it looks

Black and white by default: on pure black or, in the light theme, on white. The mini player and the tab bar are frosted glass over the content (blur works on Android 12+, older versions get a translucent fill). Dialogs are a glass panel over the blurred app. All motion uses springs with iOS-like parameters. The full player follows your finger up and down and settles where you throw it. On launch, the Echo sign sends a pulse along its arcs and dissolves into the app. Covers are shown in black and white (in the color themes, in the theme's shades), and the current track has three live bars on its cover (they move only while music is playing).

## Features

- Search: YouTube Music first, and regular YouTube if it is not available in your region. It loads more results as you scroll, by itself again after a lost connection, and remembers recent queries. It suggests as you type: your past queries first, then YouTube Music suggestions. If YouTube hides the results behind an age check, the search repeats itself with the word "music". Videos longer than 9 minutes (films, streams, hour-long mixes) are left out of search, mixes and the wave.
- Fast start: the audio link takes a single request (~0.3 s), links for the next tracks and the first search results are prepared in advance, and the next track is downloaded to the cache. Where YouTube Music is not available, search goes straight to regular YouTube.
- Tap a track to play it, and the rest of the results become the queue. Lists (favorites, a playlist, search, mixes) loop by default, and the repeat mode you choose is remembered. The settings have a crossfade between tracks (off / 3 / 6 / 10 s). The "⋯" menu has "Start a wave from this", "Play next", "Add to queue" and "Add to playlist".
- A mini player at the bottom and a full-screen player: seek, shuffle, repeat, queue (jump, remove, clear). While you drag the time bar, the cover blurs and the position you will land on is shown large in its place ("+2:15 · of 4:08").
- The full-screen player is a turntable: a picture record spins, a different one for each theme, the track time is an arc around it that you can drag, the lyrics run beside it, and smoke drifts behind. The plain cover is one tap away, in the player or in the settings. Turn the phone on its side (with auto-rotate on), and the record moves to the left with the lyrics on the right.
- Lyrics (LRCLIB and NetEase Cloud Music): the "Lyrics" button in the full-screen player gives the text the whole screen. The words of the current line light up one by one as they are sung (when the exact time of each word is not known, Echo works it out from the line), and tapping a line jumps to it. For sped up and slowed versions, Echo finds the original, compares the two by sound and moves every line to where it is sung. To save mobile data, recordings missing for the comparison are downloaded only on Wi-Fi.
- Sleep timer, the moon in the player: 15, 30 or 60 minutes, or the end of the track. The music fades out gently at the end.
- Artist and album pages: a photo, popular songs, albums and singles. Open them from the "⋯" menu ("Go to artist") or by tapping the name in the player. The lists come from Deezer's open catalogue (only the artist's name is sent there), and the music plays from YouTube.
- Plays in the background. Controls work from the notification shade, the lock screen and headphone buttons. Disconnecting headphones pauses the music.
- The last ~512 MB of what you listened to is cached, so replaying a track doesn't download it again.
- Favorites: the heart in the player or "Add to favorites" in the track menu. In favorites and playlists you can hold a track and drag it to another place.
- Playlists: the "Library" tab → "New playlist". Swipe sideways to go between playlists, favorites and downloads. Add tracks from the track menu or with a button in the player. You can bring a playlist over from Spotify or Yandex Music: choose "Import from link" in the new playlist window, and Echo will find each song on YouTube Music by title, artist and duration and tell you what it could not find. Inside a playlist you can play, shuffle, rename, download everything, delete the playlist or remove a track.
- Offline downloads: from the track menu, with a button in the player, or all favorites at once. Downloaded tracks play without internet and are never deleted by themselves.
- "My wave" on the home screen: an endless stream of similar tracks (YouTube recommendations) based on your favorites and what you listen to the end. Anything you skip in the first 30 seconds is not offered again. When 3 tracks are left in the queue, or you scroll the queue almost to the end, the wave loads more by itself (up to 300 ahead). The card shows the Echo sign in motion: a dot sending out arcs of sound. When music plays, the sign crumbles into dust and an equalizer of 40 bars rises from below to the sound of the track (no microphone permission needed). On pause, the dust gathers back into the sign.
- A wave from any track: "Start a wave from this" in its "⋯" menu plays it right away and goes on endlessly with music like it. It starts from that track's own mix, then also follows what you listen to and don't skip. The player and the queue show "Wave: <track>".
- "Your mixes" below "My wave": up to five daily mixes based on your favorite artists, with your tracks mixed with similar ones and black-and-white dotted covers labeled MIX 1…5. They are rebuilt on launch and once an hour, and an open mix doesn't change.
- Profile, the avatar in the "Listen" header: your photo, name, how many times you listened, your favorite artists, and sign-in. With an account, the name and avatar are the same on all devices. "Month in review" is there too: how much you listened, and your top artists and songs, with earlier months to look back on. It stays on the phone.
- Settings, the fader icon in the "Listen" header, a short list of parts (appearance, player look, playback, problem report), each on its own page: theme (dark, light, same as the system, or one of seven in color: Forest, Night, Aurora, Amber, Ocean, Latte, Sakura), the app icon (one for each theme, picked by hand or following the theme by itself), the living background of the color themes (fireflies, stars, northern lights, sparks, waves, steam, petals; it rests in battery saver mode), the player's look, your own background (any picture behind the app), crossfade, language, and the version with a link to all releases.
- An optional account: sign in with GitHub or email in the profile, and your favorites and playlists sync with the Windows version. Everything works without signing in.
- 13 languages: Russian, English, Ukrainian, German, French, Spanish, Portuguese, Italian, Polish, Turkish, Japanese, Korean and Chinese. The phone's language is used by default.
- Updates: on launch and every 6 hours while it is open, Echo asks GitHub for a new version. If there is one, a quiet card appears on "Listen": update, see what's new, or close it for a day. "Update" always goes straight to the newest version, however many you missed: it downloads the APK, checks its SHA-256 against the one GitHub lists and opens the Android installer. You can turn automatic checks off or check by hand in the settings.
- "Report a problem" (in the settings and in the window after a crash): a description, a screenshot from the gallery, and details that Echo adds itself (version, phone, Android, the last log lines). The report goes to the developer in Telegram or through GitHub, or you can copy it.

## How it works

- Kotlin + Jetpack Compose. The player is Media3 ExoPlayer in a `MediaSessionService`.
- Search and audio links come from the [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) library.
- Audio is loaded in 2 MB chunks, because googlevideo.com serves a whole file more slowly than it plays.

```
app/src/main/java/dev/echo/player/
├── data/        YouTube.kt: search, suggestions, recommendations, audio links; Library.kt: favorites,
│                history, playlists; Wave.kt: My wave; LibraryDoc.kt: merging the libraries
│                of two devices; OkHttpDownloader.kt
├── sync/        Supabase.kt: sign-in and the cloud copy of the library; CloudSync.kt: when to sync;
│                Login.kt: sign-in through the browser, returning to Echo
├── playback/    PlaybackService.kt: background player; Downloads.kt: offline downloads;
│                Levels.kt, LevelsAudioSink.kt: sound analysis for the equalizer; ChunkedDataSource.kt
└── ui/          screens and ViewModels; Theme.kt: palette and springs; Glass.kt: glass;
                 Dialogs.kt: glass dialogs; Reorder.kt: dragging tracks;
                 strings/: interface texts, one file per language
```

## Building

You need JDK 21 and the Android SDK (the path to the SDK goes in `local.properties`).

```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot"
.\gradlew.bat :app:assembleRelease
```

APK: `app/build/outputs/apk/release/app-release.apk`. It is signed with a debug key: fine for your own phone, not for app stores.

## Tests

```powershell
.\gradlew.bat :app:testDebugUnitTest
```

Without a phone, they check the library and how it merges between devices, sync and sign-in, search suggestions, the wave and its queue, the update check, splitting sound into frequencies, the texts in all 13 languages and the problem report. On live YouTube they check search, suggestions, audio loading and the wave.

## Installing over USB

With USB debugging turned on:

```powershell
adb install -r app\build\outputs\apk\release\app-release.apk
```

## License

[GPL-3.0](LICENSE). Search is powered by [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor), which is distributed under GPL-3.0.
