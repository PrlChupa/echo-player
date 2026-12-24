package dev.echo.player

import android.app.Application
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import dev.echo.player.data.Artists
import dev.echo.player.data.Catalog
import dev.echo.player.data.Library
import dev.echo.player.data.MatchCache
import dev.echo.player.data.MixStore
import dev.echo.player.data.OkHttpDownloader
import dev.echo.player.playback.AudioQuality
import dev.echo.player.data.Wave
import dev.echo.player.data.YouTube
import dev.echo.player.playback.ChunkedDataSource
import dev.echo.player.playback.Downloads
import dev.echo.player.playback.LyricsBySound
import dev.echo.player.playback.Media
import dev.echo.player.playback.SleepTimer
import dev.echo.player.sync.CloudSync
import dev.echo.player.ui.DeviceProfile
import dev.echo.player.sync.Login
import dev.echo.player.sync.PendingLogin
import dev.echo.player.sync.SessionFile
import dev.echo.player.sync.Supabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** App-wide singletons, shared by the UI and the playback and download services. */
@UnstableApi
class EchoApp : Application() {

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    val database by lazy { StandaloneDatabaseProvider(this) }

    /** Recently played audio, so replays and seeking back don't hit the network. */
    val audioCache: SimpleCache by lazy {
        SimpleCache(File(cacheDir, "audio"), LeastRecentlyUsedCacheEvictor(512L * 1024 * 1024), database)
    }

    /** Opens `echo://yt/<id>` by looking up the current stream URL and reading it in ranged chunks. */
    val streamSource: DataSource.Factory by lazy {
        // A stalled read gives up after 10 s instead of 30, so the player retries a fresh connection
        // sooner: on a weak signal a dead one rarely comes back by itself.
        val streaming = http.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
        val http = OkHttpDataSource.Factory(streaming).setUserAgent(OkHttpDownloader.USER_AGENT)
        ResolvingDataSource.Factory(ChunkedDataSource.Factory(http)) { spec ->
            val id = Media.videoId(spec.uri) ?: return@Factory spec
            val url = try {
                AudioQuality.pick(this, id, best = spec.uri.getQueryParameter(AudioQuality.BEST_PARAM) != null).url
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException("Не удалось получить аудио для $id", e)
            }
            spec.withUri(android.net.Uri.parse(url))
        }
    }

    val library by lazy { Library(File(filesDir, "library.json")) }
    val wave by lazy { Wave(library) }

    /** "Your mixes": five mixes a day of what is listened to, remade at each start and every hour. */
    val mixes by lazy { MixStore(File(filesDir, "mixes.json"), library) }

    /** Stops the music by itself; here, so it goes on counting with the screen closed. */
    val sleep by lazy { SleepTimer(MainScope(), clock = SystemClock::elapsedRealtime) }
    val downloads by lazy { Downloads(this, streamSource) }

    /** Song words, remembered on disk beside the cached audio (the system may clear both). */
    val lyrics by lazy { LyricsBySound.store(this) }

    /** Lives as long as the process: sync keeps going whether the screen is open or not. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Artist and album pages: lists from Deezer's open catalog, the music found on YouTube. */
    val artists by lazy {
        Artists(appScope, Catalog(http), search = { YouTube.search(it).tracks }, known = MatchCache(File(cacheDir, "matches.json")))
    }

    private val supabase by lazy { Supabase(http) }

    /** Optional account: signed in, favorites and playlists follow the listener between devices. */
    val cloud by lazy {
        CloudSync(
            library, supabase, SessionFile(File(filesDir, "account.json")), appScope,
            // Name and avatar too: the same on every device, the newest edit wins.
            profile = DeviceProfile(filesDir),
        ).apply {
            onError = { Journal.log("синхронизация: не удалась: ${it.javaClass.simpleName}: ${it.message}") }
        }
    }

    val login by lazy {
        val prefs = getSharedPreferences("echo", MODE_PRIVATE)
        val pending = object : PendingLogin {
            override var verifier: String?
                get() = prefs.getString("loginVerifier", null)
                set(value) { prefs.edit().putString("loginVerifier", value).commit() }
        }
        Login(cloud, supabase, appScope, pending, browse = { url ->
            runCatching {
                startActivity(
                    android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.onFailure { Journal.log("вход: не открылся браузер: $it") }
        }).apply {
            onError = { Journal.log("вход: не удался: ${it.javaClass.simpleName}: ${it.message}") }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Journal.init(this)
        Settings.init(this)
        Journal.log("процесс запущен, версия ${packageManager.getPackageInfo(packageName, 0).versionName}")
        ExitReport.install(this)
        Updates.init(this, http)
        YouTube.init(OkHttpDownloader(http))
        // Where YouTube Music isn't available, an earlier launch learned it: no empty answer to wait for.
        if (Settings.musicUnavailable(this)) YouTube.skipMusic()
        YouTube.onMusicUnavailable = { Settings.setMusicUnavailable(this) }
        // Off the main thread: the library and the saved sign-in are read from disk. Signed out,
        // this costs nothing and the library just lives on this phone.
        appScope.launch { cloud.start() }
        // The mixes are started now, not when the home screen first asks: by the time it shows,
        // the fresh ones are often already there. Off the main thread, since it reads the library.
        appScope.launch { mixes.ensure() }
        // What the first search or track would otherwise wait for, asked while the screen opens.
        appScope.launch(Dispatchers.IO) { YouTube.warmUp() }
    }
}
