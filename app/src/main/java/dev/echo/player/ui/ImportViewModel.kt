package dev.echo.player.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import dev.echo.player.EchoApp
import dev.echo.player.Journal
import dev.echo.player.data.ImportException
import dev.echo.player.data.ImportLink
import dev.echo.player.data.ImportSources
import dev.echo.player.data.SourcePlaylist
import dev.echo.player.data.SourceTrack
import dev.echo.player.data.Track
import dev.echo.player.data.YouTube
import dev.echo.player.data.matchTracks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

/** Where the import is: the dialog shows one of these at a time, and none while [Closed]. */
sealed interface ImportStep {
    data object Closed : ImportStep
    /** Waiting for a link; [link] is what was last tried, [error] why it didn't work. */
    data class Input(val link: String = "", val error: ImportError? = null) : ImportStep
    data object Opening : ImportStep
    data class Matching(val name: String, val total: Int, val done: Int, val found: Int) : ImportStep
    data class Finished(
        val playlistId: String,
        val name: String,
        val found: Int,
        val total: Int,
        val missing: List<SourceTrack>,
        /** How many the source playlist really has: more than [total] when it showed only part. */
        val sourceTotal: Int,
    ) : ImportStep
}

/** Why an import stopped. Kept as a reason, not a text, so it follows a change of language. */
enum class ImportError { BadLink, NotFound, Unavailable, Empty, NothingFound, Limited }

/**
 * Copies a playlist from Spotify or Yandex Music: a link goes in, the songs are looked up on
 * YouTube Music ("Найдено 37 из 52"), and a playlist of the same name comes out. Closing midway
 * stops the import and creates nothing.
 *
 * Runs in [scope], not in the dialog: the import outlives recomposition and a turned screen.
 * [load] and [search] block on the network; they run off the main thread here.
 */
class PlaylistImporter(
    private val scope: CoroutineScope,
    private val load: (ImportLink) -> SourcePlaylist,
    private val search: (String) -> List<Track>,
    private val create: (name: String, tracks: List<Track>) -> String,
    private val log: (String) -> Unit = {},
) {
    private val _step = MutableStateFlow<ImportStep>(ImportStep.Closed)
    val step: StateFlow<ImportStep> = _step.asStateFlow()
    private var job: Job? = null

    /** Shows the dialog waiting for a link, [link] already in the field. */
    fun open(link: String = "") {
        if (job?.isActive == true) return
        _step.value = ImportStep.Input(link)
    }

    fun start(link: String) {
        if (job?.isActive == true) return
        val parsed = ImportLink.parse(link)
        if (parsed == null) {
            _step.value = ImportStep.Input(link, ImportError.BadLink)
            return
        }
        _step.value = ImportStep.Opening
        job = scope.launch {
            try {
                val source = withContext(Dispatchers.IO) { runInterruptible { load(parsed) } }
                val name = source.name.ifBlank { S.importTitle }
                _step.value = ImportStep.Matching(name, source.tracks.size, 0, 0)
                val matches = matchTracks(source.tracks, search) { done, found ->
                    // Progress comes from the search threads, out of order: never step back.
                    _step.update { s -> if (s is ImportStep.Matching && done > s.done) s.copy(done = done, found = found) else s }
                }
                ensureActive()
                val tracks = matches.filterNotNull()
                if (tracks.isEmpty()) {
                    _step.value = ImportStep.Input(link, ImportError.NothingFound)
                    return@launch
                }
                val id = create(name, tracks)
                log("импорт: ${tracks.size} из ${source.tracks.size} (${parsed.javaClass.simpleName})")
                _step.value = ImportStep.Finished(
                    playlistId = id,
                    name = name,
                    found = tracks.size,
                    total = source.tracks.size,
                    missing = source.tracks.filterIndexed { i, _ -> matches[i] == null },
                    sourceTotal = source.total,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("импорт: не удался: ${e.javaClass.simpleName}: ${e.message}")
                _step.value = ImportStep.Input(link, errorOf(e))
            }
        }
    }

    /** Closes the dialog; an import still running is stopped and leaves nothing behind. */
    fun close() {
        job?.cancel()
        job = null
        _step.value = ImportStep.Closed
    }

    private fun errorOf(e: Exception): ImportError = when {
        e is ReCaptchaException -> ImportError.Limited
        e is ImportException && e.reason == ImportException.Reason.NotFound -> ImportError.NotFound
        e is ImportException && e.reason == ImportException.Reason.Empty -> ImportError.Empty
        else -> ImportError.Unavailable
    }
}

/** Holds the import for the screen, so it keeps going while the phone turns. */
@UnstableApi
class ImportViewModel(app: Application) : AndroidViewModel(app) {
    private val echo = app as EchoApp

    val importer = PlaylistImporter(
        scope = viewModelScope,
        load = { link -> ImportSources.load(link, echo.http) },
        search = { query -> YouTube.search(query).tracks },
        // Through the library like any other playlist, so it syncs with the account too.
        create = { name, tracks -> echo.library.createPlaylist(name, tracks) },
        log = Journal::log,
    )
}
