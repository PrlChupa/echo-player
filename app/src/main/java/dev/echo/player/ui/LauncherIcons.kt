package dev.echo.player.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.echo.player.LauncherIcon
import dev.echo.player.R

/** Which icon Echo has on the home screen: the theme's own by itself (null), or one of them for good. */
@Composable
internal fun LauncherIcons(chosen: ThemeMode?, onSelect: (ThemeMode?) -> Unit) {
    Column(Modifier.selectableGroup()) {
        Group {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .semantics(mergeDescendants = true) {
                        role = Role.RadioButton
                        selected = chosen == null
                    }
                    .tappable(pressed = 0.98f) { onSelect(null) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The icon this theme gives, whichever is chosen now.
                IconPicture(LauncherIcon.of(null, Ink.mode, Ink.systemLight), 40.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(S.appIconAuto, style = MaterialTheme.typography.bodyLarge, color = Ink.Text)
                    Text(S.appIconAutoHint, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
                }
                if (chosen == null) Chosen(22.dp)
            }
        }
        Spacer(Modifier.height(14.dp))
        BoxWithConstraints(Modifier.padding(horizontal = ScreenPadding).widthIn(max = 480.dp).fillMaxWidth()) {
            // Five and four, or three by three on a narrow phone.
            val columns = if (maxWidth >= 320.dp) 5 else 3
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LauncherIcon.all.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { icon -> IconChoice(icon, icon == chosen, Modifier.weight(1f)) { onSelect(icon) } }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun IconChoice(icon: ThemeMode, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .semantics(mergeDescendants = true) {
                role = Role.RadioButton
                selected = on
            }
            .tappable(pressed = 0.94f, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.border(2.dp, if (on) Ink.Accent else Color.Transparent, RoundedCornerShape(20.dp)).padding(5.dp),
        ) {
            IconPicture(icon, 52.dp)
            if (on) Box(Modifier.align(Alignment.BottomEnd)) { Chosen(18.dp) }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            themeName(icon),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
            color = if (on) Ink.Text else Ink.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun Chosen(size: Dp) {
    Box(Modifier.size(size).background(Ink.Accent, CircleShape), contentAlignment = Alignment.Center) {
        Icon(AppIcons.Check, null, Modifier.size(size * 0.68f), tint = Ink.Background)
    }
}

/** An icon as the home screen shows it: the phone cuts the middle 72 out of the 108 it is drawn on. */
@Composable
private fun IconPicture(icon: ThemeMode, size: Dp) {
    val shape = RoundedCornerShape(size * 0.28f)
    val (back, mark) = layersOf(icon)
    Box(
        Modifier.size(size).clip(shape).background(Color.Black).border(0.75.dp, Ink.Hairline, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (back != null) Image(painterResource(back), null, Modifier.requiredSize(size * 1.5f))
        Image(painterResource(mark), null, Modifier.requiredSize(size * 1.5f))
    }
}

/** What an icon is made of: what lies behind (plain black without one) and the mark. */
internal fun layersOf(icon: ThemeMode): Pair<Int?, Int> = when (icon) {
    ThemeMode.Dark, ThemeMode.System -> null to R.drawable.ic_launcher_foreground
    ThemeMode.Light -> R.drawable.icon_light_back to R.drawable.icon_light_mark
    ThemeMode.Forest -> R.drawable.icon_forest_back to R.drawable.icon_forest_mark
    ThemeMode.Night -> R.drawable.icon_night_back to R.drawable.icon_night_mark
    ThemeMode.Aurora -> R.drawable.icon_aurora_back to R.drawable.icon_aurora_mark
    ThemeMode.Ember -> R.drawable.icon_ember_back to R.drawable.icon_ember_mark
    ThemeMode.Ocean -> R.drawable.icon_ocean_back to R.drawable.icon_ocean_mark
    ThemeMode.Latte -> R.drawable.icon_latte_back to R.drawable.icon_latte_mark
    ThemeMode.Sakura -> R.drawable.icon_sakura_back to R.drawable.icon_sakura_mark
}
