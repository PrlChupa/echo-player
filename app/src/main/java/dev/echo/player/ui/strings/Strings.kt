package dev.echo.player.ui

/** Every text Echo shows, in one language. Generated from the desktop texts plus the phone's own. */
abstract class Strings {
    abstract val settings: String
    abstract val appearance: String
    abstract val theme: String
    abstract val themeDark: String
    abstract val themeLight: String
    abstract val language: String
    abstract val about: String
    abstract fun version(v: String): String
    abstract val allVersions: String
    abstract val navSearch: String
    abstract val navMine: String
    abstract val myWave: String
    abstract val waveHint: String
    abstract val waveNeedsHistory: String
    abstract val waveFailed: String
    abstract val listen: String
    abstract val picking: String
    abstract val pause: String
    abstract val again: String
    abstract val resume: String
    abstract val recently: String
    /** The row of mixes made from what is listened to, under the wave card. */
    abstract val yourMixes: String
    /** A mix's name: "Mix 1"…"Mix 5". */
    abstract fun mixTitle(n: Int): String
    abstract val playNext: String
    abstract val willPlayNext: String
    abstract val addToQueue: String
    abstract val addedToQueue: String
    abstract val addFavorite: String
    abstract val removeFavorite: String
    abstract val addToPlaylist: String
    abstract val removeFromPlaylist: String
    abstract val rename: String
    abstract val deletePlaylist: String
    abstract val favorites: String
    abstract val newPlaylist: String
    abstract val create: String
    abstract val save: String
    abstract val cancel: String
    abstract val delete: String
    abstract val playlistCreated: String
    abstract val playlistName: String
    abstract val back: String
    abstract val shuffle: String
    abstract val empty: String
    abstract val queue: String
    abstract val clear: String
    abstract val removeFromQueue: String
    abstract val myWaveOnTheGo: String
    abstract val previous: String
    abstract val next: String
    abstract val repeat: String
    abstract val play: String
    abstract val cantPlay: String
    abstract val nothingFound: String
    abstract val youtubeLimited: String
    abstract val noYoutube: String
    abstract val recentSearches: String
    abstract val forgetSearch: String
    abstract val clearSearch: String
    abstract val searchPlaceholder: String
    abstract fun alreadyIn(name: String): String
    abstract fun addedTo(name: String): String
    abstract fun deleteQuestion(name: String): String
    abstract fun ofLength(time: String): String
    abstract fun searchError(message: String): String
    abstract fun tracks(n: Int): String
    abstract val help: String
    abstract val reportProblem: String
    abstract val reportHint: String
    abstract val reportPlaceholder: String
    abstract val screenshotAttached: String
    abstract val removeScreenshot: String
    abstract val showDetails: String
    abstract val hideDetails: String
    abstract val sendOnGitHub: String
    abstract val sendOnTelegram: String
    abstract val copyReport: String
    abstract val copied: String
    abstract val sent: String
    abstract val reportCode: String
    abstract val lastError: String
    abstract val whatHappened: String
    abstract val screenshot: String
    abstract val details: String
    abstract val problemIn: String
    abstract val themeSystem: String
    abstract val removedFavorite: String
    abstract val inFavorites: String
    abstract val downloading: String
    abstract val allDownloaded: String
    abstract val downloadRemoved: String
    abstract val playlistCreatedWithTrack: String
    abstract val playlistDeleted: String
    abstract val tracksStay: String
    abstract val echoClosed: String
    abstract val close: String
    abstract val playlists: String
    abstract val downloaded: String
    abstract val playlistsHint: String
    abstract val favoritesHint: String
    abstract val downloadsHint: String
    abstract val downloadAll: String
    abstract val playlistMenu: String
    abstract val playlistEmptyHint: String
    abstract val alreadyHere: String
    abstract val download: String
    abstract val retry: String
    abstract val findHint: String
    abstract val downloadedLabel: String
    abstract val trackActions: String
    abstract val deleteDownload: String
    abstract val cancelDownload: String
    abstract val attachScreenshot: String
    abstract val sentTelegram: String
    abstract val sentTelegramShot: String
    abstract val sentGitHubShot: String
    abstract val attachHere: String
    abstract val chooseLanguageHint: String
    abstract fun downloadingN(n: Int): String
    abstract fun duration(minutes: Long): String
    abstract val account: String
    abstract val accountHint: String
    abstract val accountExpired: String
    abstract val signInGitHub: String
    abstract val signInEmail: String
    abstract val emailPlaceholder: String
    abstract val sendLink: String
    abstract val finishInBrowser: String
    abstract val signingIn: String
    abstract val noConnection: String
    abstract val syncNow: String
    abstract val signOut: String
    abstract val syncing: String
    abstract val syncWaiting: String
    abstract val syncFailed: String
    abstract val signedIn: String
    abstract val loginStale: String
    abstract fun linkSent(email: String): String
    abstract fun loginFailed(reason: String): String
    abstract fun syncedAt(time: String): String
    /** "Lyrics": the button that shows a song's words in the full player. */
    abstract val lyrics: String
    abstract val lyricsLoading: String
    abstract val lyricsNotFound: String
    /** Shown instead of words for a track without singing. */
    abstract val lyricsInstrumental: String
    /** Credit under the words: where they come from. */
    abstract val lyricsSource: String
    // region import
    /** Copying a playlist from Spotify or Yandex Music by its link (see data/PlaylistImport.kt). */
    abstract val importFromLink: String
    abstract val importTitle: String
    abstract val importHint: String
    abstract val importStart: String
    abstract val importBadLink: String
    abstract val importOpening: String
    abstract val importNotFound: String
    abstract val importUnavailable: String
    abstract val importEmpty: String
    abstract val importNothingFound: String
    abstract fun importFound(found: Int, total: Int): String
    abstract val importDone: String
    abstract fun importMissing(n: Int): String
    abstract fun importAndMore(n: Int): String
    abstract fun importPartial(shown: Int, total: Int): String
    abstract val importOpen: String
    abstract val importClose: String
    // endregion import
    // region backdrop
    abstract val appIcon: String
    abstract val appIconAuto: String
    abstract val appIconAutoHint: String
    abstract val appIconHint: String
    abstract val liveBackground: String
    abstract val liveBackgroundHint: String
    /** The other side of [crossfadeOff]. */
    abstract val switchOn: String
    abstract val backdropTitle: String
    abstract val backdropHint: String
    abstract val backdropChoose: String
    abstract val backdropRemove: String
    // endregion backdrop
    // region profile
    abstract val profile: String
    abstract val profilePhotoChoose: String
    abstract val profilePhotoChange: String
    abstract val profilePhotoRemove: String
    abstract val profilePhotoFailed: String
    abstract val profileNameHint: String
    abstract val profileYourMusic: String
    abstract val profileTopArtists: String
    abstract val profileNoListens: String
    /** The word under a count: "listens" under 5. */
    abstract fun profileListensWord(n: Int): String
    // endregion profile
    // region crossfade
    abstract val playback: String
    abstract val crossfade: String
    abstract val crossfadeHint: String
    abstract val crossfadeOff: String
    abstract fun crossfadeSeconds(n: Int): String
    // endregion crossfade
    // region track wave
    /** Track menu: an endless mix of music like that track. */
    abstract val waveFromTrack: String
    /** A track's wave, where "My wave" would be shown. */
    abstract fun trackWave(title: String): String
    // endregion track wave
    // region updates
    abstract fun updateAvailable(v: String): String
    abstract val updateNow: String
    abstract val whatsNew: String
    abstract val updateLater: String
    abstract val checkUpdates: String
    abstract val updateChecking: String
    abstract val updateLatest: String
    abstract val updateCheckFailed: String
    abstract fun updateDownloading(percent: Int): String
    abstract val updateDownloadFailed: String
    abstract val updateNoChecksum: String
    abstract val updateBadFile: String
    abstract val updateLaunchFailed: String
    abstract val autoUpdates: String
    abstract val autoUpdatesHint: String
    // endregion updates

    // region player looks, sleep timer, artists, month
    abstract val playerStyle: String
    abstract val playerStyleHint: String
    abstract val playerClassic: String
    abstract val playerVinyl: String
    abstract val sleepTimer: String
    abstract val sleepEndOfTrack: String
    abstract val sleepOff: String
    abstract val goToArtist: String
    abstract val artistPopular: String
    abstract val artistAlbums: String
    abstract val artistSingles: String
    abstract val artistNotFound: String
    abstract val artistSearching: String
    abstract val recap: String
    abstract val recapHint: String
    abstract val recapEmpty: String
    abstract val recapTopArtists: String
    abstract val recapTopSongs: String
    abstract val recapNow: String
    /** "15 min": a choice of the sleep timer. */
    abstract fun sleepMinutes(n: Int): String
    /** "12 h 34 min": time listened. */
    abstract fun hoursMinutes(h: Long, m: Long): String
    /** Under a month that began before Echo counted: "Counted since 22.12". */
    abstract fun recapSince(date: String): String
    // endregion player looks
}
