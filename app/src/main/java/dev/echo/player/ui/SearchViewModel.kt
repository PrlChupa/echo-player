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
    val error: String? = null,
    val history: List<String> = emptyList(),
)

class SearchViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("search", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(SearchUiState(history = loadHistory()))
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var page: SearchPage? = null
    private var job: Job? = null

    fun onQueryChange(query: String) = _state.update { it.copy(query = query) }

    fun clear() {
        job?.cancel()
        page = null
        _state.update { it.copy(query = "", results = emptyList(), loading = false, error = null, canLoadMore = false) }
    }

    fun search(query: String = _state.value.query) {
        val q = query.trim()
        if (q.isEmpty()) return
        job?.cancel()
        page = null
        remember(q)
        _state.update { it.copy(query = q, results = emptyList(), loading = true, error = null, canLoadMore = false) }
        job = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { YouTube.search(q) }
                page = result
                _state.update {
                    it.copy(
                        results = result.tracks.distinctBy(Track::id),
                        loading = false,
                        canLoadMore = result.hasMore,
                        error = if (result.tracks.isEmpty()) "Ничего не нашлось" else null,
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
                _state.update {
                    it.copy(
                        results = (it.results + next.tracks).distinctBy(Track::id),
                        loadingMore = false,
                        canLoadMore = next.hasMore && next.tracks.isNotEmpty(),
                    )
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update { it.copy(loadingMore = false, canLoadMore = false) }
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
        is ReCaptchaException -> "YouTube временно ограничил запросы. Попробуй позже"
        is org.schabi.newpipe.extractor.search.SearchExtractor.NothingFoundException -> "Ничего не нашлось"
        is IOException -> "Нет соединения с YouTube"
        else -> "Ошибка поиска: ${e.message ?: e.javaClass.simpleName}"
    }
}
