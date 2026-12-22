package dev.echo.player.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The themes with a colour of their own, each as a small player: its ground, its text and its accent. */
@Composable
internal fun ColorThemes(selected: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    BoxWithConstraints(Modifier.padding(horizontal = ScreenPadding).fillMaxWidth().selectableGroup()) {
        // Four across on a phone, all seven in one row where there is room.
        val columns = ((maxWidth + 10.dp) / 84.dp).toInt().coerceIn(3, ThemeMode.Coloured.size)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ThemeMode.Coloured.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { mode -> Swatch(mode, mode == selected, Modifier.weight(1f)) { onSelect(mode) } }
                    // The last row keeps the width of the others.
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun Swatch(mode: ThemeMode, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = Ink.paletteOf(mode)
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .semantics(mergeDescendants = true) {
                role = Role.RadioButton
                this.selected = chosen
            }
            .tappable(pressed = 0.95f, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(60.dp)
                .clip(shape)
                .background(p.background)
                .border(if (chosen) 2.dp else 1.dp, if (chosen) Ink.Accent else Ink.Hairline, shape),
        ) {
            // The record at the left edge, two lines of text, the time.
            Canvas(Modifier.fillMaxSize()) {
                val at = Offset(12.dp.toPx(), size.height / 2)
                drawCircle(p.accent, 18.dp.toPx(), at)
                drawCircle(p.background, 3.dp.toPx(), at)
                val from = 38.dp.toPx()
                val room = size.width - from - 10.dp.toPx()
                fun line(y: Float, share: Float, color: Color) {
                    val at = size.height / 2 + y.dp.toPx()
                    drawLine(color, Offset(from, at), Offset(from + room * share, at), 3.dp.toPx(), StrokeCap.Round)
                }
                line(-9f, 1f, p.text)
                line(-1f, 0.7f, p.textMuted)
                line(8f, 0.45f, p.accent)
            }
            if (chosen) {
                Box(
                    Modifier.align(Alignment.BottomEnd).padding(5.dp).size(18.dp).background(p.accent, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(AppIcons.Check, null, Modifier.size(12.dp), tint = p.background) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            themeName(mode),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
            color = if (chosen) Ink.Text else Ink.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
