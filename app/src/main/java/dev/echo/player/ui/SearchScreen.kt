package dev.echo.player.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.echo.player.data.Track
import dev.echo.player.playback.DownloadEntry
import kotlinx.coroutines.delay

@Composable
fun SearchScreen(
    vm: SearchViewModel,
    player: PlayerUiState,
    favoriteIds: Set<String>,
    downloads: Map<String, DownloadEntry>,
    actions: TrackActions,
    onPlay: (List<Track>, Int) -> Unit,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val bottom = LocalBottomInset.current

    Column(Modifier.fillMaxSize()) {
        LargeTitle(S.navSearch)

        Row(
            Modifier
                .padding(horizontal = ScreenPadding, vertical = 4.dp)
                .fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Ink.Surface)
                .padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Search, null, Modifier.size(20.dp), tint = Ink.TextMuted)
            Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                if (s.query.isEmpty()) {
                    Text(S.searchPlaceholder, style = MaterialTheme.typography.bodyLarge, color = Ink.TextMuted)
                }
                BasicTextField(
                    value = s.query,
                    onValueChange = vm::onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink.Text),
                    cursorBrush = SolidColor(Ink.Text),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        vm.search()
                        keyboard?.hide()
                        focus.clearFocus()
                    }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (s.query.isNotEmpty()) {
                Box(Modifier.size(44.dp).tappable(pressed = 0.85f, onClick = vm::clear), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(18.dp).clip(RoundedCornerShape(50)).background(Ink.SurfaceHighest),
                        contentAlignment = Alignment.Center,
                    ) { Icon(AppIcons.Close, S.clearSearch, Modifier.size(12.dp), tint = Ink.Text) }
                }
            }
        }

        val mode = when {
            s.loading -> 0
            // While typing, completions take over; until any arrive, what was there stays.
            s.suggesting && s.suggestions.isNotEmpty() -> 5
            s.results.isEmpty() && s.error != null -> 1
            s.results.isNotEmpty() -> 2
            s.history.isNotEmpty() -> 3
            else -> 4
        }
        AnimatedContent(
            targetState = mode,
            transitionSpec = { fadeIn(Motion.smooth()) togetherWith fadeOut(Motion.quick()) },
            label = "search",
        ) { m ->
            when (m) {
                0 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp, color = Ink.TextSecondary)
                }

                1 -> Column(
                    Modifier.fillMaxSize().padding(40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(s.error.orEmpty(), textAlign = TextAlign.Center, color = Ink.TextSecondary)
                    Text(
                        S.retry,
                        color = Ink.Text,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp).tappable { vm.search() }.padding(12.dp),
                    )
                }

                2 -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = bottom + 16.dp)) {
                    itemsIndexed(s.results, key = { _, t -> t.id }) { i, track ->
                        TrackRow(
                            track = track,
                            current = track.id == player.current?.mediaId,
                            playing = player.isPlaying,
                            favorite = track.id in favoriteIds,
                            download = downloads[track.id],
                            actions = actions,
                            modifier = Modifier.animateItem(),
                            onClick = {
                                keyboard?.hide()
                                onPlay(s.results, i)
                            },
                        )
                    }
                    if (s.canLoadMore || s.loadingMore) {
                        item(key = "more") {
                            LaunchedEffect(s.results.size) { vm.loadMore() }
                            // The connection was lost: while the end of the list is on screen, the next
                            // page comes by itself once it is back.
                            LaunchedEffect(s.moreOffline, s.loadingMore) {
                                if (s.moreOffline && !s.loadingMore) {
                                    delay(OFFLINE_RETRY_MS)
                                    vm.loadMore()
                                }
                            }
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                // The words stay while it is asked for again: no blinking between the two.
                                val why = s.moreError
                                if (why != null) {
                                    Text(why, style = MaterialTheme.typography.bodyMedium, color = Ink.TextMuted, textAlign = TextAlign.Center)
                                } else {
                                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ink.TextMuted)
                                }
                            }
                        }
                    }
                }

                3 -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
                    item {
                        Text(
                            S.recentSearches,
                            style = MaterialTheme.typography.titleMedium,
                            color = Ink.Text,
                            modifier = Modifier.padding(start = ScreenPadding, top = 16.dp, bottom = 4.dp),
                        )
                    }
                    items(s.history, key = { it }) { q ->
                        Row(
                            Modifier
                                .animateItem()
                                .fillMaxWidth()
                                .tappable(pressed = 0.98f) {
                                    keyboard?.hide()
                                    vm.search(q)
                                }
                                .padding(start = ScreenPadding),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(AppIcons.History, null, Modifier.size(18.dp), tint = Ink.TextMuted)
                            Text(
                                q,
                                Modifier.weight(1f).padding(horizontal = 12.dp),
                                style = MaterialTheme.typography.bodyLarge,
                                color = Ink.Text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Box(Modifier.size(48.dp).tappable(pressed = 0.85f) { vm.forget(q) }, contentAlignment = Alignment.Center) {
                                Icon(AppIcons.Close, S.forgetSearch, Modifier.size(16.dp), tint = Ink.TextMuted)
                            }
                        }
                    }
                }

                5 -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = bottom + 16.dp)) {
                    items(s.suggestions, key = { "${it.mine}:${it.text}" }) { suggestion ->
                        SuggestionRow(suggestion, s.query.trim(), Modifier.animateItem()) {
                            keyboard?.hide()
                            focus.clearFocus()
                            vm.search(suggestion.text)
                        }
                    }
                }

                else -> EmptyNote(S.findHint)
            }
        }
    }
}

/**
 * A completion, laid out like a recent search. The part already typed stays quiet and what it
 * adds is bright, so the eye goes straight to the difference ("bl" → bl**inding lights**).
 */
@Composable
private fun SuggestionRow(s: Suggestion, typed: String, modifier: Modifier, onClick: () -> Unit) {
    val quiet = Ink.TextMuted
    val text = remember(s.text, typed, quiet) {
        buildAnnotatedString {
            if (typed.isNotEmpty() && s.text.startsWith(typed, ignoreCase = true)) {
                withStyle(SpanStyle(color = quiet)) { append(s.text.substring(0, typed.length)) }
                append(s.text.substring(typed.length))
            } else {
                append(s.text)
            }
        }
    }
    Row(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .tappable(pressed = 0.98f, onClick = onClick)
            .padding(start = ScreenPadding, end = ScreenPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Past searches keep the clock of the recent list; YouTube's own get the magnifier.
        Icon(if (s.mine) AppIcons.History else AppIcons.Search, null, Modifier.size(18.dp), tint = Ink.TextMuted)
        Text(
            text,
            Modifier.weight(1f).padding(start = 12.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = Ink.Text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** How long to wait before asking again for a page the lost connection kept away. */
private const val OFFLINE_RETRY_MS = 5_000L
