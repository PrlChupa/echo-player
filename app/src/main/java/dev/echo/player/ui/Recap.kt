package dev.echo.player.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.echo.player.data.MonthStats
import dev.echo.player.data.MonthTrack
import dev.echo.player.data.Track
import dev.echo.player.playback.DownloadEntry
import java.time.YearMonth
import java.time.format.DateTimeFormatter

/** One artist of the month: time together, times heard out, and a cover to know them by. */
internal data class RecapArtist(val name: String, val heardMs: Long, val plays: Int, val cover: String?)

/** A month as the page tells it. */
internal data class Recap(
    val month: YearMonth,
    val heardMs: Long,
    val songs: Int,
    val artists: Int,
    val topArtists: List<RecapArtist>,
    val topSongs: List<Track>,
)

/** Time decides, not the number of plays: a long song heard once is more listening than a short one. */
internal fun recapOf(stats: MonthStats, top: Int = 5): Recap {
    // A few seconds on the way to the next track is not listening to a song.
    val heard = stats.tracks.values.filter { it.plays > 0 || it.heardMs >= RECAP_MIN_MS }
    val byArtist = heard.filter { it.track.artist.isNotBlank() }.groupBy { it.track.artist.trim().lowercase() }.map { (_, list) ->
        val most = list.maxBy { it.heardMs }
        RecapArtist(most.track.artist.trim(), list.sumOf { it.heardMs }, list.sumOf { it.plays }, most.track.thumbnail)
    }
    return Recap(
        month = stats.month,
        heardMs = stats.heardMs,
        songs = heard.size,
        artists = byArtist.size,
        topArtists = byArtist.sortedWith(compareByDescending<RecapArtist> { it.heardMs }.thenByDescending { it.plays }.thenBy { it.name }).take(top),
        topSongs = heard.sortedWith(compareByDescending<MonthTrack> { it.heardMs }.thenByDescending { it.plays }).take(top).map { it.track },
    )
}

private const val RECAP_MIN_MS = 30_000L

/**
 * Month names by language code, the same as on the desktop: a name standing alone, capitalized,
 * whatever language data the phone itself has.
 */
private val MonthNames = mapOf(
    "ru" to "Январь Февраль Март Апрель Май Июнь Июль Август Сентябрь Октябрь Ноябрь Декабрь",
    "en" to "January February March April May June July August September October November December",
    "uk" to "Січень Лютий Березень Квітень Травень Червень Липень Серпень Вересень Жовтень Листопад Грудень",
    "de" to "Januar Februar März April Mai Juni Juli August September Oktober November Dezember",
    "fr" to "Janvier Février Mars Avril Mai Juin Juillet Août Septembre Octobre Novembre Décembre",
    "es" to "Enero Febrero Marzo Abril Mayo Junio Julio Agosto Septiembre Octubre Noviembre Diciembre",
    "pt" to "Janeiro Fevereiro Março Abril Maio Junho Julho Agosto Setembro Outubro Novembro Dezembro",
    "it" to "Gennaio Febbraio Marzo Aprile Maggio Giugno Luglio Agosto Settembre Ottobre Novembre Dicembre",
    "pl" to "Styczeń Luty Marzec Kwiecień Maj Czerwiec Lipiec Sierpień Wrzesień Październik Listopad Grudzień",
    "tr" to "Ocak Şubat Mart Nisan Mayıs Haziran Temmuz Ağustos Eylül Ekim Kasım Aralık",
).mapValues { it.value.split(" ") }

/** "December 2026", in the language of the moment. */
internal fun monthTitle(month: YearMonth, language: String = Lang.current.code): String = when (language) {
    "ja", "zh" -> "${month.year}年${month.monthValue}月"
    "ko" -> "${month.year}년 ${month.monthValue}월"
    else -> "${(MonthNames[language] ?: MonthNames.getValue("en"))[month.monthValue - 1]} ${month.year}"
}

private fun heardLabel(ms: Long): String = S.hoursMinutes(ms / 3_600_000, ms / 60_000 % 60)

/** The month in numbers: how long you listened, whom and what the most. Older months behind the arrows. */
@Composable
fun RecapScreen(
    /** Newest first. */
    months: List<MonthStats>,
    player: PlayerUiState,
    favorites: List<Track>,
    downloads: Map<String, DownloadEntry>,
    actions: TrackActions,
    onBack: () -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
    /** Opens an artist's page; null: their rows aren't tappable. */
    onArtist: ((String) -> Unit)? = null,
) {
    Page(title = S.recap, back = S.profile, onBack = onBack) {
        var picked by rememberSaveable { mutableIntStateOf(0) }
        val at = picked.coerceIn(0, months.lastIndex.coerceAtLeast(0))
        val stats = months.getOrNull(at)
        if (stats == null) {
            Text(
                S.recapEmpty,
                style = MaterialTheme.typography.bodyLarge,
                color = Ink.TextSecondary,
                modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp),
            )
            return@Page
        }
        val recap = remember(stats) { recapOf(stats) }

        Row(Modifier.fillMaxWidth().height(44.dp).padding(start = ScreenPadding, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                monthTitle(stats.month),
                style = MaterialTheme.typography.titleLarge,
                color = Ink.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (months.size > 1) {
                MonthArrow(S.previous, turn = 180f, enabled = at < months.lastIndex) { picked = at + 1 }
                MonthArrow(S.next, turn = 0f, enabled = at > 0) { picked = at - 1 }
            }
        }
        // As large as fits on one line: "123 Std. 45 Min." is long on a narrow phone.
        BasicText(
            heardLabel(recap.heardMs),
            style = MaterialTheme.typography.displayLarge.merge(Figures)
                .copy(color = Ink.Text, fontWeight = FontWeight.SemiBold, lineHeight = 1.1.em, letterSpacing = (-0.03).em),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = 60.sp, stepSize = 1.sp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 4.dp),
        )
        val since = stats.since.takeIf { it.dayOfMonth > 1 }?.format(DateTimeFormatter.ofPattern("dd.MM"))
        val now = stats.month == YearMonth.now()
        Text(
            listOfNotNull(tracksCount(recap.songs), since?.let(S::recapSince), S.recapNow.takeIf { now }).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.TextSecondary,
            modifier = Modifier.padding(horizontal = ScreenPadding),
        )

        if (recap.topArtists.isNotEmpty()) {
            SectionTitle(S.recapTopArtists)
            val most = recap.topArtists.first().heardMs.coerceAtLeast(1)
            recap.topArtists.forEachIndexed { i, artist ->
                ArtistLine(i, artist, artist.heardMs.toFloat() / most, onArtist?.let { open -> { open(artist.name) } })
            }
        }
        if (recap.topSongs.isNotEmpty()) {
            SectionTitle(S.recapTopSongs)
            recap.topSongs.forEachIndexed { i, track ->
                TrackRow(
                    track = track,
                    current = track.id == player.current?.mediaId,
                    playing = player.isPlaying,
                    favorite = favorites.any { it.id == track.id },
                    download = downloads[track.id],
                    actions = actions,
                    onClick = { onPlay(recap.topSongs, i) },
                )
            }
        }
    }
}

@Composable
private fun MonthArrow(label: String, turn: Float, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).tappable(pressed = 0.85f) { if (enabled) onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(AppIcons.Chevron, label, Modifier.size(24.dp).rotate(turn), tint = if (enabled) Ink.Text else Ink.TextMuted.copy(alpha = 0.4f))
    }
}

/** An artist with a bar as long as the time they took; the first one in full ink. */
@Composable
private fun ArtistLine(place: Int, artist: RecapArtist, share: Float, onClick: (() -> Unit)?) {
    // Grows from nothing when the page opens; from month to month it moves from where it was.
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val length by animateFloatAsState(if (shown) share else 0f, Motion.smooth(), label = "share")
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.tappable(pressed = 0.98f, onClick = onClick) else Modifier)
            .padding(horizontal = ScreenPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${place + 1}",
            style = MaterialTheme.typography.titleMedium.merge(Figures),
            color = Ink.TextMuted,
            modifier = Modifier.width(24.dp),
        )
        Artwork(artist.cover, 48.dp, corner = 24.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    artist.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = Ink.Text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                )
                Text(heardLabel(artist.heardMs), style = MaterialTheme.typography.bodySmall.merge(Figures), color = Ink.TextSecondary, maxLines = 1)
            }
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Ink.Text.copy(alpha = 0.08f))) {
                Box(
                    Modifier.fillMaxWidth(length.coerceIn(0f, 1f)).height(4.dp).clip(RoundedCornerShape(2.dp))
                        .background(if (place == 0) Ink.Accent else Ink.Text.copy(alpha = 0.45f)),
                )
            }
        }
    }
}
