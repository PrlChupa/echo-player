package dev.echo.player.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.echo.player.data.SearchPage
import dev.echo.player.data.Track
import dev.echo.player.data.YouTube
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException

data class SearchUiState(
    val query: String = "",
    val results: List<Track> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val canLoadMore: Boolean = false,
    /** Why the next page didn't come, until it does. The results so far stay. */
    val moreError: String? = null,
    /** It didn't come because of the connection: worth asking again once that may be back. */
    val moreOffline: Boolean = false,
    val error: String? = null,
    val history: List<String> = emptyList(),
    /** The query whose results are on screen; while the text differs, suggestions show instead. */
    val searched: String? = null,
    /** Completions of what is being typed: past searches that fit first, then YouTube's. */
    val suggestions: List<Suggestion> = emptyList(),
) {
    val suggesting: Boolean get() = query.isNotBlank() && query.trim() != searched

    /** With the [next] page added; [hasMore] says whether another one follows. */
    fun withMore(next: List<Track>, hasMore: Boolean) = copy(
        results = (results + next).distinctBy(Track::id),
        loadingMore = false,
        canLoadMore = hasMore && next.isNotEmpty(),
        moreError = null,
        moreOffline = false,
    )

    /** The next page didn't come. There is still more: it is asked for again, not given up until a new search. */
    fun moreFailed(why: String, offline: Boolean) = copy(loadingMore = false, moreError = why, moreOffline = offline)
}

/** One line under the field while typing; [mine] marks a past search of this user's. */
data class Suggestion(val text: String, val mine: Boolean)

/** How past searches and YouTube's completions are put together; kept pure for tests. */
internal object Suggestions {
    const val MAX_MINE = 3
    const val MAX = 8

    /** Past searches that start like [q], newest first, without [q] itself. */
    fun mine(history: List<String>, q: String): List<String> =
        history.filter { it.startsWith(q, ignoreCase = true) && !it.equals(q, ignoreCase = true) }.take(MAX_MINE)

    /**
     * What shows the moment a letter is typed, before YouTube answers: the fitting past searches,
     * then whatever of the previous YouTube list still fits, so nothing stale lingers.
     */
    fun instant(mine: List<String>, previous: List<Suggestion>, q: String): List<Suggestion> =
        mine.map { Suggestion(it, mine = true) } +
            previous.filter { !it.mine && it.text.startsWith(q, ignoreCase = true) && mine.none { m -> m.equals(it.text, ignoreCase = true) } }

    /** Past searches first, then YouTube's without repeats of them or of the typed text. */
    fun merge(mine: List<String>, theirs: List<String>, q: String): List<Suggestion> {
        val lower = mine.map { it.lowercase() }.toSet()
        return (mine.map { Suggestion(it, mine = true) } +
            theirs.filter { it.lowercase() !in lower && !it.equals(q, ignoreCase = true) }.map { Suggestion(it, mine = false) })
            .take(MAX)
    }
}

class SearchViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("search", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(SearchUiState(history = loadHistory()))
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var page: SearchPage? = null
    private var job: Job? = null
    private var suggestJob: Job? = null

    /** Every keystroke: the text changes at once, suggestions follow a moment later. */
    fun onQueryChange(query: String) {
        if (query == _state.value.query) return
        suggestJob?.cancel()
        val q = query.trim()
        if (q.isEmpty()) {
            _state.update { it.copy(query = query, suggestions = emptyList()) }
            return
        }
        // Past searches answer instantly; YouTube's list replaces the rest when it arrives.
        val mine = Suggestions.mine(_state.value.history, q)
        _state.update { it.copy(query = query, suggestions = Suggestions.instant(mine, it.suggestions, q)) }
        suggestJob = viewModelScope.launch {
            // Fast typists don't need a request for every letter; a short pause is enough.
            delay(SUGGEST_PAUSE_MS)
            val theirs = try {
                withContext(Dispatchers.IO) { YouTube.suggestions(q) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                return@launch // No network: keep whatever is shown.
            }
            _state.update { it.copy(suggestions = Suggestions.merge(mine, theirs, q)) }
        }
    }

    fun clear() {
        job?.cancel()
        suggestJob?.cancel()
        page = null
        _state.update {
            it.copy(
                query = "", results = emptyList(), loading = false, error = null, canLoadMore = false, moreError = null, moreOffline = false,
                searched = null, suggestions = emptyList(),
            )
        }
    }

    fun search(query: String = _state.value.query) {
        val q = query.trim()
        if (q.isEmpty()) return
        job?.cancel()
        suggestJob?.cancel()
        page = null
        remember(q)
        _state.update {
            it.copy(
                query = q, results = emptyList(), loading = true, error = null, canLoadMore = false, moreError = null, moreOffline = false,
                searched = q, suggestions = emptyList(),
            )
        }
        job = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { YouTube.search(q) }
                page = result
                // The top results are the likeliest to be played: their audio links get looked
                // up now, so the one tapped starts without that wait.
                viewModelScope.launch(Dispatchers.IO) {
                    result.tracks.distinctBy(Track::id).take(PREPARED_RESULTS)
                        .forEach { runCatching { YouTube.prepare(it.id) } }
                }
                _state.update {
                    it.copy(
                        results = result.tracks.distinctBy(Track::id),
                        loading = false,
                        canLoadMore = result.hasMore,
                        error = if (result.tracks.isEmpty()) S.nothingFound else null,
                    )
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update { it.copy(loading = false, error = describe(e)) }
            }
        }
    }

    fun loadMore() {
        val current = page ?: return
        val s = _state.value
        if (!s.canLoadMore || s.loadingMore || s.loading) return
        _state.update { it.copy(loadingMore = true) }
        job = viewModelScope.launch {
            try {
                val next = withContext(Dispatchers.IO) { YouTube.more(current) }
                page = next
                _state.update { it.withMore(next.tracks, next.hasMore) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update { it.moreFailed(describe(e), offline = e is IOException) }
            }
        }
    }

    fun forget(query: String) {
        val history = _state.value.history - query
        saveHistory(history)
        _state.update { it.copy(history = history) }
    }

    private fun remember(query: String) {
        val history = (listOf(query) + (_state.value.history - query)).take(20)
        saveHistory(history)
        _state.update { it.copy(history = history) }
    }

    private fun loadHistory(): List<String> =
        prefs.getString("history", null)?.split('\n')?.filter(String::isNotBlank).orEmpty()

    private fun saveHistory(history: List<String>) {
        prefs.edit().putString("history", history.joinToString("\n")).apply()
    }

    private fun describe(e: Exception): String = when (e) {
        is ReCaptchaException -> S.youtubeLimited
        is org.schabi.newpipe.extractor.search.SearchExtractor.NothingFoundException -> S.nothingFound
        is IOException -> S.noYoutube
        else -> S.searchError(e.message ?: e.javaClass.simpleName)
    }

    private companion object {
        const val SUGGEST_PAUSE_MS = 120L
        /** How many of the top search results get their audio links looked up ahead of a tap. */
        const val PREPARED_RESULTS = 3
    }
}
