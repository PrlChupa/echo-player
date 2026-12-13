package dev.echo.player

import android.app.Application
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import dev.echo.player.data.Library
import dev.echo.player.data.OkHttpDownloader
import dev.echo.player.data.Wave
import dev.echo.player.data.YouTube
import dev.echo.player.playback.ChunkedDataSource
import dev.echo.player.playback.Downloads
import dev.echo.player.playback.Media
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
        val http = OkHttpDataSource.Factory(http).setUserAgent(OkHttpDownloader.USER_AGENT)
        ResolvingDataSource.Factory(ChunkedDataSource.Factory(http)) { spec ->
            val id = Media.videoId(spec.uri) ?: return@Factory spec
            val url = try {
                YouTube.audioUrl(id)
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
    val downloads by lazy { Downloads(this, streamSource) }

    override fun onCreate() {
        super.onCreate()
        Journal.init(this)
        Settings.init(this)
        Journal.log("процесс запущен, версия ${packageManager.getPackageInfo(packageName, 0).versionName}")
        ExitReport.install(this)
        YouTube.init(OkHttpDownloader(http))
    }
}
