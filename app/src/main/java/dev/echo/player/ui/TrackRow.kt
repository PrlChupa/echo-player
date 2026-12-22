package dev.echo.player.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.echo.player.data.Track
import dev.echo.player.playback.DownloadEntry

/** What can be done with a track from any list. */
class TrackActions(
    val playNext: (Track) -> Unit,
    val addToQueue: (Track) -> Unit,
    val toggleFavorite: (Track) -> Unit,
    val addToPlaylist: (Track) -> Unit,
    val download: (Track) -> Unit,
    val removeDownload: (Track) -> Unit,
    /** Plays it, then an endless run of music like it. */
    val startWave: (Track) -> Unit,
    /** Opens the page of its (first) artist. */
    val goToArtist: (Track) -> Unit,
)

@Composable
fun Artwork(url: Any?, size: Dp, modifier: Modifier = Modifier, corner: Dp = 8.dp) {
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }
    AsyncImage(
        model = when (url) {
            is String -> sizedCover(url, px)
            is android.net.Uri -> sizedCover(url.toString(), px)
            else -> url
        },
        contentDescription = null,
        contentScale = ContentScale.Crop,
        colorFilter = Grayscale,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(corner))
            .background(Ink.SurfaceHigh),
    )
}

/** The signature: three bars that move only while sound is actually playing. */
@Composable
fun LevelMeter(playing: Boolean, modifier: Modifier = Modifier, color: Color = Ink.Accent) {
    // The endless animation exists only while playing. Left running on pause it would
    // redraw every frame to draw bars that do not move, and that costs battery.
    if (playing) {
        MovingBars(color, modifier)
    } else {
        Bars(color, modifier) { Resting[it] }
    }
}

@Composable
private fun MovingBars(color: Color, modifier: Modifier) {
    val transition = rememberInfiniteTransition(label = "meter")
    val phases = listOf(520, 380, 450).mapIndexed { i, period ->
        transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(period, delayMillis = i * 90, easing = LinearEasing), RepeatMode.Reverse),
            label = "bar$i",
        )
    }
    Bars(color, modifier) { phases[it].value }
}

@Composable
private fun Bars(color: Color, modifier: Modifier, level: (Int) -> Float) {
    Canvas(modifier.size(14.dp, 12.dp)) {
        val barWidth = size.width / 5
        for (i in 0 until 3) {
            val h = size.height * level(i)
            drawRoundRect(
                color = color,
                topLeft = Offset(i * barWidth * 2, size.height - h),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2),
            )
        }
    }
}

// At rest the bars keep a shape of their own, so they never read as "⋯".
private val Resting = listOf(0.45f, 1f, 0.7f)

@Composable
fun DownloadBadge(entry: DownloadEntry?, size: Dp = 16.dp) {
    when {
        entry == null -> Unit
        entry.completed -> Icon(AppIcons.DownloadDone, S.downloadedLabel, Modifier.size(size), tint = Ink.Text)
        entry.inProgress -> if (entry.percent > 0) {
            CircularProgressIndicator(
                progress = { entry.percent / 100f },
                modifier = Modifier.size(size),
                strokeWidth = 2.dp,
                color = Ink.Accent,
                trackColor = Ink.SurfaceHighest,
            )
        } else {
            CircularProgressIndicator(Modifier.size(size), strokeWidth = 2.dp, color = Ink.Accent, trackColor = Ink.SurfaceHighest)
        }
        else -> Unit
    }
}

@Composable
fun TrackRow(
    track: Track,
    current: Boolean,
    playing: Boolean,
    favorite: Boolean,
    download: DownloadEntry?,
    actions: TrackActions,
    modifier: Modifier = Modifier,
    extraMenu: (@Composable (close: () -> Unit) -> Unit)? = null,
    onClick: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val highlight by animateColorAsState(
        if (pressed) Ink.Surface else Color.Transparent,
        Motion.quick(),
        label = "row",
    )

    Row(
        modifier
            .fillMaxWidth()
            .background(highlight)
            .clickable(source, indication = null, onClick = onClick)
            .padding(start = ScreenPadding, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Artwork(track.thumbnail, 48.dp)
            if (current) {
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Ink.palette.coverVeil),
                    contentAlignment = Alignment.Center,
                ) { LevelMeter(playing, color = Ink.palette.onCover) }
            }
        }
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                track.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (current) Ink.Accent else Ink.Text,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (favorite) {
                    Icon(AppIcons.Heart, S.inFavorites, Modifier.size(12.dp), tint = Ink.TextSecondary)
                    Spacer(Modifier.width(4.dp))
                }
                if (download?.completed == true) {
                    Icon(AppIcons.DownloadDone, S.downloadedLabel, Modifier.size(12.dp), tint = Ink.TextSecondary)
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    track.artist,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.TextSecondary,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    "  ·  " + formatTime(track.durationSec * 1000),
                    style = MaterialTheme.typography.bodyMedium.merge(Figures),
                    color = Ink.TextMuted,
                    maxLines = 1,
                )
            }
        }
        if (download?.inProgress == true) DownloadBadge(download, 18.dp)
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(AppIcons.MoreHorizontal, S.trackActions, tint = Ink.TextSecondary)
            }
            TrackMenu(
                expanded = menu,
                track = track,
                favorite = favorite,
                download = download,
                actions = actions,
                onDismiss = { menu = false },
                extra = extraMenu,
            )
        }
    }
}

@Composable
fun TrackMenu(
    expanded: Boolean,
    track: Track,
    favorite: Boolean,
    download: DownloadEntry?,
    actions: TrackActions,
    onDismiss: () -> Unit,
    extra: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(14.dp),
        containerColor = Ink.SurfaceHigh,
    ) {
        @Composable
        fun item(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) =
            DropdownMenuItem(
                text = { Text(text, color = Ink.Text) },
                leadingIcon = { Icon(icon, null, Modifier.size(18.dp), tint = Ink.TextSecondary) },
                onClick = { onDismiss(); action() },
            )

        item(S.waveFromTrack, AppIcons.Wave) { actions.startWave(track) }
        item(S.playNext, AppIcons.Next) { actions.playNext(track) }
        item(S.addToQueue, AppIcons.Queue) { actions.addToQueue(track) }
        item(S.addToPlaylist, AppIcons.PlaylistAdd) { actions.addToPlaylist(track) }
        if (track.artist.isNotBlank()) item(S.goToArtist, AppIcons.Person) { actions.goToArtist(track) }
        item(
            if (favorite) S.removeFavorite else S.addFavorite,
            if (favorite) AppIcons.Heart else AppIcons.HeartOutline,
        ) { actions.toggleFavorite(track) }
        if (download == null || download.failed) {
            item(S.download, AppIcons.Download) { actions.download(track) }
        } else {
            item(if (download.completed) S.deleteDownload else S.cancelDownload, AppIcons.Close) {
                actions.removeDownload(track)
            }
        }
        extra?.invoke(onDismiss)
    }
}

/** A large title, Apple style, that sits on the black and scrolls with the content. */
@Composable
fun LargeTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = ScreenPadding, end = 8.dp, top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.headlineLarge, color = Ink.Text, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** Primary (the accent: white in the dark theme) and secondary (raised) capsule buttons. */
@Composable
fun CapsuleButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    primary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** A primary button for something that can't be undone, like deleting: red instead of white. */
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val red = primary && danger
    Row(
        modifier
            .tappable(pressed = 0.95f, onClick = { if (enabled) onClick() })
            .clip(RoundedCornerShape(50))
            .background(if (red) Ink.Error else if (primary) Ink.Accent else Ink.SurfaceHigh)
            .padding(horizontal = 20.dp)
            .height(44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        val content = if (red) Ink.palette.onDanger else if (primary) Ink.Background else Ink.Text
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp), tint = content.copy(alpha = if (enabled) 1f else 0.4f))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = content.copy(alpha = if (enabled) 1f else 0.4f),
        )
    }
}

@Composable
fun EmptyNote(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().padding(40.dp), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.TextMuted,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/**
 * The cover at the size it's drawn. Lists show covers at 40–56 dp, but YouTube's links are for
 * 480–544 px pictures: twenty of those in a search are half a megabyte, taken from the song's
 * own download on a slow connection. A small picture is a few KB.
 */
internal fun sizedCover(url: String, px: Int): String {
    // Rounded up to a few steps, so nearby sizes share one cached picture.
    val step = when {
        px <= 180 -> 180
        px <= 360 -> 360
        else -> return url
    }
    return when {
        "i.ytimg.com/vi/" in url -> url.replace(Regex("(/vi/[^/]+/)[^/?]+\\.jpg(\\?.*)?$")) {
            it.groupValues[1] + if (step <= 180) "mqdefault.jpg" else "hqdefault.jpg"
        }
        "googleusercontent.com" in url || "ggpht.com" in url ->
            url.replace(Regex("=w\\d+-h\\d+[^/]*$"), "=w$step-h$step-l90-rj")
        // Album covers on the artist pages.
        "dzcdn.net/images/" in url -> url.replace(Regex("/\\d+x\\d+-"), "/${step}x$step-")
        else -> url
    }
}
