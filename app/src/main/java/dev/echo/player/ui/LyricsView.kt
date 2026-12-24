package dev.echo.player.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.echo.player.data.LyricLine
import dev.echo.player.data.LyricWords
import dev.echo.player.data.Lrc
import dev.echo.player.data.Lyrics
import dev.echo.player.data.LyricsState
import dev.echo.player.data.Track
import kotlinx.coroutines.delay

/** Words instead of the cover in the full player (a toggle, kept for the session). */
object LyricsView {
    var shown by mutableStateOf(false)
}

/**
 * Lines are lit this much before their time: the position reaches the screen a moment after the
 * controller read it, and a line lit a hair early reads as on time.
 */
private const val LYRIC_LEAD_MS = 150L
/** After the listener scrolls the words, they are left alone this long. */
private const val USER_SCROLL_HOLD_MS = 4000L

/** The words of [track]: asked for once shown (usually already fetched when the track started). */
@Composable
fun lyricsOf(track: Track, vm: PlayerViewModel): LyricsState {
    LaunchedEffect(track.id) { vm.requestLyrics(track) }
    val states by vm.lyrics.collectAsState()
    return states[track.id] ?: LyricsState.Loading
}

/**
 * The line sung now. The view model reports the position twice a second; between reports the
 * time runs on by the clock, and the next line is lit at its moment, not at the next report.
 */
@Composable
private fun rememberLyricIndex(lines: List<LyricLine>, s: PlayerUiState): Int {
    var index by remember(lines) { mutableIntStateOf(Lrc.currentLine(lines, s.positionMs + LYRIC_LEAD_MS)) }
    val anchor = s.positionMs
    val running = s.isPlaying && !s.isBuffering
    LaunchedEffect(lines, anchor, running) {
        val start = System.nanoTime()
        while (true) {
            val elapsed = if (running) (System.nanoTime() - start) / 1_000_000 else 0L
            // Never run on far past a report: a stalled stream doesn't sing on.
            val position = anchor + elapsed.coerceAtMost(2000) + LYRIC_LEAD_MS
            index = Lrc.currentLine(lines, position)
            if (!running) break
            val next = lines.getOrNull(index + 1)?.timeMs ?: break
            val wait = next - position
            if (wait > 2000) break // a fresher report comes long before
            delay(wait.coerceAtLeast(1))
        }
    }
    return index
}

/**
 * The words of the playing track in the full player, like Apple Music: large lines, the one sung
 * now bright, the rest dimmed; they glide along by themselves, and a tap on a line goes there.
 */
@Composable
fun LyricsPanel(track: Track, s: PlayerUiState, vm: PlayerViewModel, modifier: Modifier = Modifier) {
    val lyrics = lyricsOf(track, vm)
    AnimatedContent(
        targetState = track.id to lyrics,
        // Each side of the fade keeps its own words: they lose or gain their times while shown
        // (a sped up track being compared by sound), and the old ones mustn't turn into a note.
        contentKey = { (id, state) -> id to state.phase() },
        transitionSpec = { fadeIn(Motion.smooth()) togetherWith fadeOut(Motion.quick()) },
        contentAlignment = Alignment.CenterStart,
        label = "lyrics",
        modifier = modifier,
    ) { (_, state) ->
        val phase = state.phase()
        val ready = (state as? LyricsState.Ready)?.lyrics
        when {
            phase == Phase.Synced && ready is Lyrics.Synced -> LyricsList(ready.lines, synced = true, s, vm)
            // Nothing lit and nothing to tap: they only scroll by hand.
            phase == Phase.Plain && ready is Lyrics.Plain ->
                LyricsList(remember(ready) { ready.lines.map { LyricLine(-1, it) } }, synced = false, s, vm)
            else -> LyricsNote(
                when (phase) {
                    Phase.Loading -> S.lyricsLoading
                    Phase.Instrumental -> S.lyricsInstrumental
                    else -> S.lyricsNotFound
                },
            )
        }
    }
}

private enum class Phase { Loading, Synced, Plain, Instrumental, Missing }

private fun LyricsState.phase(): Phase = when (this) {
    LyricsState.Loading -> Phase.Loading
    is LyricsState.Failed -> Phase.Missing
    is LyricsState.Ready -> when (lyrics) {
        is Lyrics.Synced -> Phase.Synced
        is Lyrics.Plain -> Phase.Plain
        Lyrics.Instrumental -> Phase.Instrumental
        Lyrics.None -> Phase.Missing
    }
}

@Composable
private fun LyricsNote(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text,
            color = Ink.TextMuted,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun LyricsList(lines: List<LyricLine>, synced: Boolean, s: PlayerUiState, vm: PlayerViewModel) {
    val list = rememberLazyListState()
    val current = if (synced) rememberLyricIndex(lines, s) else -1
    var userAt by remember { mutableLongStateOf(0L) }
    var placed by remember { mutableStateOf(false) }

    // The listener's own drags (not the list gliding by itself): the words are left where the
    // finger put them for a while, counted from when it lets go.
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect {
            if (it is DragInteraction.Start || it is DragInteraction.Stop || it is DragInteraction.Cancel) {
                userAt = System.currentTimeMillis()
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The line sung now sits a third of the way down, as in Apple Music.
        val anchor = maxHeight * 0.3f
        LaunchedEffect(current, userAt) {
            if (!synced) return@LaunchedEffect
            val held = System.currentTimeMillis() - userAt
            if (held < USER_SCROLL_HOLD_MS) delay(USER_SCROLL_HOLD_MS - held)
            val target = current.coerceAtLeast(0)
            if (!placed) {
                list.scrollToItem(target)
                placed = true
            } else {
                list.glideTo(target)
            }
        }
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(top = anchor, bottom = maxHeight - anchor),
            modifier = Modifier
                .fillMaxSize()
                .fadeEdges(),
        ) {
            itemsIndexed(lines) { i, line ->
                LyricRow(
                    line,
                    active = !synced || i == current,
                    synced = synced,
                    nextMs = lines.getOrNull(i + 1)?.timeMs,
                    state = s.takeIf { synced && i == current },
                    onClick = if (synced) {
                        {
                            vm.seekTo(line.timeMs)
                            userAt = 0L
                        }
                    } else null,
                )
            }
            item {
                Text(
                    S.lyricsSource,
                    color = Ink.TextMuted,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(top = 24.dp),
                )
            }
        }
    }
}

/** Scrolls so that [index] sits at the anchor, gliding if it's near, jumping if it's far. */
private suspend fun LazyListState.glideTo(index: Int) {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
    if (item == null) {
        scrollToItem(index)
        return
    }
    val distance = item.offset.toFloat()
    if (kotlin.math.abs(distance) < 1f) return
    animateScrollBy(distance, Motion.smooth())
}

/**
 * Where the song is now, for a line being sung: runs on by the clock between the player's reports,
 * and only until [endMs]: then nothing in the line moves any more.
 */
@Composable
private fun rememberSungTo(state: PlayerUiState?, endMs: Long): LongState {
    val at = remember { mutableLongStateOf(Long.MIN_VALUE) }
    val anchor = (state ?: return at).positionMs + LYRIC_LEAD_MS
    val running = state.isPlaying && !state.isBuffering
    // Sung again (a jump back): not a frame of how it was left.
    remember(at) { at.longValue = anchor }
    LaunchedEffect(anchor, running, endMs) {
        val start = System.nanoTime()
        // A report a little behind the clock doesn't take back words already lit; a jump back does.
        val ahead = at.longValue - anchor
        if (ahead !in 0..REPORT_SLACK_MS) at.longValue = anchor
        var last = 0L
        while (running && at.longValue < endMs) {
            // The light is soft and slow: like the record, it gains nothing from 120 frames a second.
            val frame = withFrameNanos { it }
            if (!frameDue(last, frame)) continue
            last = frame
            val elapsed = (System.nanoTime() - start) / 1_000_000
            // Never run on far past a report: a stalled stream doesn't sing on.
            if (elapsed > 2000) break
            at.longValue = maxOf(at.longValue, anchor + elapsed)
        }
    }
    return at
}

/** How far a report may lag behind the clock without being a jump. */
private const val REPORT_SLACK_MS = 400L
/** The light crosses a word while it is sung, but not faster or slower than this. */
private const val WORD_MIN_MS = 140L
private const val WORD_MAX_MS = 700L

/** How long the light takes over word [i]. */
private fun sungFor(starts: List<Long>, i: Int): Long =
    ((starts.getOrNull(i + 1) ?: (starts[i] + 400)) - starts[i]).coerceIn(WORD_MIN_MS, WORD_MAX_MS)

@Composable
internal fun LyricRow(
    line: LyricLine,
    active: Boolean,
    synced: Boolean,
    nextMs: Long?,
    /** The player, for the line sung now; null for the others. */
    state: PlayerUiState?,
    onClick: (() -> Unit)?,
) {
    val bright = Ink.Text
    // Quieter than the muted text of the light themes, which is too near the full one to tell sung from unsung.
    val dim = bright.copy(alpha = if (Ink.palette.light) 0.5f else 0.42f)
    // The line lights up word by word and goes dark as a whole.
    val glow by animateFloatAsState(if (active) 1f else 0f, if (active) snap() else Motion.smooth(), label = "lyricGlow")
    // Bigger without reflowing: the line is scaled from its left edge.
    val scale by animateFloatAsState(if (active && synced) 1f else 0.94f, Motion.smooth(), label = "lyricScale")
    val pause = line.text.isEmpty()
    val words = remember(line.text) { LyricWords.of(line.text.ifEmpty { LyricWords.PAUSE }) }
    val starts = remember(line, nextMs) { LyricWords.starts(line, nextMs) }
    val sungTo = rememberSungTo(state, if (starts.isEmpty()) line.timeMs else starts.last() + sungFor(starts, starts.lastIndex))
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Box(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.tappable(pressed = 0.98f, onClick = onClick) else Modifier)
            .padding(vertical = if (synced) 8.dp else 3.dp),
    ) {
        if (pause && !synced) {
            Box(Modifier.height(12.dp))
        } else {
            Text(
                if (pause) LyricWords.PAUSE else line.text,
                color = if (synced) dim else bright,
                style = MaterialTheme.typography.headlineSmall,
                fontSize = if (synced) 26.sp else 20.sp,
                lineHeight = if (synced) 32.sp else 27.sp,
                fontWeight = FontWeight.Bold,
                onTextLayout = { layout = it },
                modifier = Modifier
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                    .drawWithContent {
                        drawContent()
                        val text = layout
                        if (synced && glow > 0f && text != null) sing(text, words, starts, sungTo.longValue, bright, glow)
                    },
            )
        }
    }
}

/** The words of a line sung by [at], over the dimmed ones: the light runs along each in its turn, with a soft edge. */
private fun DrawScope.sing(text: TextLayoutResult, words: List<IntRange>, starts: List<Long>, at: Long, color: Color, alpha: Float) {
    val length = text.layoutInput.text.length
    val soft = 18.dp.toPx()
    for ((i, word) in words.withIndex()) {
        if (word.last >= length || at < starts[i]) return
        val sung = ((at - starts[i]) / sungFor(starts, i).toFloat()).coerceIn(0f, 1f)
        val rows = text.getLineForOffset(word.first)..text.getLineForOffset(word.last)
        // A word longer than the line is broken: it may take several.
        for (row in rows) {
            val from = maxOf(word.first, text.getLineStart(row))
            val to = minOf(word.last, text.getLineEnd(row, visibleEnd = true) - 1)
            if (to < from) continue
            val a = text.getBoundingBox(from)
            val b = text.getBoundingBox(to)
            val left = minOf(a.left, b.left) - 1f
            val right = maxOf(a.right, b.right) + 1f
            clipRect(left, text.getLineTop(row), right, text.getLineBottom(row) + 2.dp.toPx()) {
                if (sung >= 1f) {
                    drawText(text, color, alpha = alpha)
                } else {
                    val edge = left + (right - left + soft) * sung
                    // Right-to-left scripts are sung from the other side.
                    val back = text.getBidiRunDirection(from) == ResolvedTextDirection.Rtl
                    val (x0, x1) = if (back) left + right - edge + soft to left + right - edge else edge - soft to edge
                    drawText(text, Brush.linearGradient(listOf(color, color.copy(alpha = 0f)), Offset(x0, 0f), Offset(x1, 0f)), alpha = alpha)
                }
            }
        }
    }
}

/** The words fade out at the top and bottom edges instead of being cut. */
private fun Modifier.fadeEdges(): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val edge = 0.12f
        drawRect(
            Brush.verticalGradient(
                0f to Color.Transparent,
                edge to Color.Black,
                1f - edge to Color.Black,
                1f to Color.Transparent,
                startY = 0f,
                endY = size.height,
            ),
            topLeft = Offset.Zero,
            size = size,
            blendMode = BlendMode.DstIn,
        )
    }
