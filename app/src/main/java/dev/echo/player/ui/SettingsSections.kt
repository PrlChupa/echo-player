package dev.echo.player.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.echo.player.LauncherIcon
import dev.echo.player.Settings
import dev.echo.player.playback.TrackFade
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal fun lookName(look: PlayerLook) = if (look == PlayerLook.Vinyl) S.playerVinyl else S.playerClassic
internal fun fadeName(seconds: Int) = if (seconds == 0) S.crossfadeOff else S.crossfadeSeconds(seconds)

/** The parts of settings one under another: what each is, what is chosen there, and that it opens. */
@Composable
internal fun SettingsList(onOpen: (SettingsSection) -> Unit) {
    val context = LocalContext.current
    Group {
        SettingsSection.entries.forEachIndexed { i, section ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .tappable(pressed = 0.98f) { onOpen(section) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Ink.SurfaceHigh), contentAlignment = Alignment.Center) {
                    Icon(section.icon, null, Modifier.size(20.dp), tint = Ink.Accent)
                }
                Spacer(Modifier.width(14.dp))
                // Under the name, not beside it: the longest of the languages fit a narrow phone this way.
                Column(Modifier.weight(1f)) {
                    Text(section.title, style = MaterialTheme.typography.bodyLarge, color = Ink.Text)
                    section.summary(context)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Icon(AppIcons.Chevron, null, Modifier.size(20.dp), tint = Ink.TextMuted)
            }
            if (i < SettingsSection.entries.lastIndex) HorizontalDivider(Modifier.padding(start = 64.dp), thickness = 0.5.dp, color = Ink.Hairline)
        }
    }
}

/** The theme, its living background and your own picture. The page itself shows what each looks like. */
@Composable
fun LookSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    Page(title = S.appearance, back = S.settings, onBack = onBack) {
        Spacer(Modifier.height(8.dp))
        Segmented(
            options = listOf(S.themeDark, S.themeLight, S.themeSystem),
            selected = if (Ink.mode in ThemeMode.Coloured) -1 else Ink.mode.ordinal,
            onSelect = { Settings.setTheme(context, ThemeMode.entries[it]) },
            modifier = Modifier.padding(horizontal = ScreenPadding),
            height = 48.dp,
        )
        Spacer(Modifier.height(16.dp))
        ColorThemes(selected = Ink.mode, onSelect = { Settings.setTheme(context, it) })

        SectionTitle(S.appIcon)
        LauncherIcons(LauncherIcon.choice) { Settings.setIcon(context, it) }
        Note(S.appIconHint)

        SectionTitle(S.liveBackground)
        Segmented(
            options = listOf(S.crossfadeOff, S.switchOn),
            selected = if (Scenery.on) 1 else 0,
            onSelect = { Settings.setLiveBackground(context, it == 1) },
            modifier = Modifier.padding(horizontal = ScreenPadding),
        )
        Note(S.liveBackgroundHint)

        SectionTitle(S.backdropTitle)
        BackdropRow()
        Note(S.backdropHint)
    }
}

/** How the full player looks: two small players to choose from. */
@Composable
fun PlayerSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    Page(title = S.playerStyle, back = S.settings, onBack = onBack) {
        Spacer(Modifier.height(8.dp))
        PlayerLooks(PlayerStyle.look) { Settings.setPlayerLook(context, it) }
        Note(S.playerStyleHint)
    }
}

/** How one track goes over into the next. */
@Composable
fun SoundSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    var fade by remember { mutableIntStateOf(Settings.crossfade(context)) }
    Page(title = S.playback, back = S.settings, onBack = onBack) {
        SectionTitle(S.crossfade)
        FadePicture(fade)
        Spacer(Modifier.height(14.dp))
        Segmented(
            options = TrackFade.choices.map { fadeName(it) },
            selected = TrackFade.choices.indexOf(fade).coerceAtLeast(0),
            onSelect = {
                fade = TrackFade.choices[it]
                // The player reads it at every track ending, so the next one already goes this way.
                Settings.setCrossfade(context, fade)
            },
            modifier = Modifier.padding(horizontal = ScreenPadding),
        )
        Note(S.crossfadeHint)
    }
}

/** The looks of the player side by side, each drawn with the theme's own record. */
@Composable
internal fun PlayerLooks(chosen: PlayerLook, onSelect: (PlayerLook) -> Unit) {
    Row(
        Modifier.padding(horizontal = ScreenPadding).widthIn(max = 440.dp).fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        for (look in PlayerLook.entries) {
            val on = look == chosen
            Column(
                Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {
                        role = Role.RadioButton
                        selected = on
                    }
                    .tappable(pressed = 0.97f) { onSelect(look) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val shape = RoundedCornerShape(22.dp)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(270.dp)
                        .clip(shape)
                        .background(Ink.Background)
                        .border(if (on) 2.dp else 1.dp, if (on) Ink.Accent else Ink.Hairline, shape),
                ) {
                    SmallPlayer(look)
                    if (on) {
                        Box(
                            Modifier.align(Alignment.BottomEnd).padding(10.dp).size(22.dp).background(Ink.Accent, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = Ink.Background) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    lookName(look),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (on) Ink.Text else Ink.TextSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** A phone with the player open, in lines: the record or the cover, the title, the time, the buttons. */
@Composable
private fun SmallPlayer(look: PlayerLook) {
    val side = 116.dp
    val vinyl = look == PlayerLook.Vinyl
    val now = LocalDensity.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        if (vinyl) {
            // The real record with everything on it as much smaller as it is.
            CompositionLocalProvider(LocalDensity provides Density(now.density * RECORD_SCALE, now.fontScale)) {
                Record({ 0f }, Modifier.padding(top = 20.dp / RECORD_SCALE).size(side / RECORD_SCALE))
            }
        } else {
            val mode = recordOf(Ink.mode, Ink.systemLight)
            Canvas(Modifier.padding(top = 24.dp).size(side).clip(RoundedCornerShape(12.dp))) {
                // The same picture without its round edge.
                recordArt(mode, size.minDimension * 0.72f)
            }
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val middle = size.width / 2
        fun line(y: Float, from: Float, to: Float, color: Color, thick: Float = 3f) =
            drawLine(color, Offset(from, y.dp.toPx()), Offset(to, y.dp.toPx()), thick.dp.toPx(), StrokeCap.Round)
        val left = 22.dp.toPx()
        val right = size.width - left
        if (vinyl) {
            val r = side.toPx() / 2 + 8.dp.toPx()
            val at = Offset(middle, 20.dp.toPx() + side.toPx() / 2)
            val box = Size(2 * r, 2 * r)
            val corner = Offset(at.x - r, at.y - r)
            val stroke = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)
            drawArc(Ink.Text.copy(alpha = 0.2f), 90 + PORTRAIT_ARC_HALF_DEG, -2 * PORTRAIT_ARC_HALF_DEG, false, corner, box, style = stroke)
            drawArc(Ink.Accent, 90 + PORTRAIT_ARC_HALF_DEG, -0.8f * PORTRAIT_ARC_HALF_DEG, false, corner, box, style = stroke)
            val a = (90 + 0.2f * PORTRAIT_ARC_HALF_DEG) * PI.toFloat() / 180f
            drawCircle(Ink.Accent, 4.dp.toPx(), Offset(at.x + r * cos(a), at.y + r * sin(a)))
        } else {
            line(190f, left, right, Ink.Text.copy(alpha = 0.2f), 2.5f)
            line(190f, left, left + (right - left) * 0.4f, Ink.Accent, 2.5f)
            drawCircle(Ink.Accent, 4.dp.toPx(), Offset(left + (right - left) * 0.4f, 190.dp.toPx()))
        }
        val title = if (vinyl) 172f else 156f
        val half = size.width * 0.22f
        line(title, middle - half, middle + half, Ink.Text)
        line(title + 11f, middle - half * 0.6f, middle + half * 0.6f, Ink.TextMuted, 2.5f)
        val buttons = Offset(middle, 228.dp.toPx())
        drawCircle(Ink.Accent, 13.dp.toPx(), buttons)
        for (dx in listOf(-2.5f, 2.5f)) drawLine(Ink.Background, buttons + Offset(dx.dp.toPx(), -4.dp.toPx()), buttons + Offset(dx.dp.toPx(), 4.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
        for (dx in listOf(-34f, 34f)) drawCircle(Ink.TextSecondary, 4.dp.toPx(), buttons + Offset(dx.dp.toPx(), 0f))
    }
}

private const val RECORD_SCALE = 0.4f

/** Two tracks as their sound: the first fades out while the next one already comes in, for [seconds]. */
@Composable
internal fun FadePicture(seconds: Int) {
    val overlap by animateFloatAsState(seconds.toFloat(), Motion.smooth(), label = "overlap")
    val shape = RoundedCornerShape(16.dp)
    Canvas(
        Modifier
            .padding(horizontal = ScreenPadding)
            .fillMaxWidth()
            .height(120.dp)
            .clip(shape)
            .background(Ink.Raised)
            .border(0.75.dp, Ink.Hairline, shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        val step = 6.dp.toPx()
        val bars = (size.width / step).toInt()
        val middle = size.height / 2
        for (i in 0..bars) {
            val x = i * step
            // The picture is this many seconds long, the change in its middle.
            val t = (x / size.width - 0.5f) * SHOWN_SECONDS
            val next = if (overlap < 0.05f) (if (t >= 0) 1f else 0f) else ((t + overlap / 2) / overlap).coerceIn(0f, 1f)
            fun bar(level: Float, seed: Int, color: Color) {
                if (level < 0.02f) return
                val h = middle * level * (0.35f + 0.65f * loud(i + seed))
                drawLine(color, Offset(x, middle - h), Offset(x, middle + h), 3.dp.toPx(), StrokeCap.Round)
            }
            bar(cos(next * PI.toFloat() / 2), 0, Ink.TextSecondary.copy(alpha = 0.55f))
            bar(sin(next * PI.toFloat() / 2), 40, Ink.Accent.copy(alpha = 0.85f))
        }
    }
}

private const val SHOWN_SECONDS = 24f

/** How loud bar [i] of the drawn sound is, 0..1: beats and what is between them. */
private fun loud(i: Int): Float = (0.5f + 0.3f * sin(i * 1.9f) + 0.2f * sin(i * 0.63f + 1f)).coerceIn(0f, 1f)
