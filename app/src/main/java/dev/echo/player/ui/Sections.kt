package dev.echo.player.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** iOS-style segmented control: the thumb slides with a spring. */
@Composable
fun Segmented(
    options: List<String>,
    /** Outside the options (-1) when none of them is the choice: then there is no thumb. */
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 36.dp,
    /** Where the thumb is right now, in options, when something else moves it (pages under a finger). */
    position: (() -> Float)? = null,
) {
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(10.dp))
            .background(Ink.Surface)
            .padding(2.dp)
            .selectableGroup(),
    ) {
        val width = maxWidth / options.size
        val thumbX by animateDpAsState(width * selected.coerceAtLeast(0), Motion.sheet(), label = "segment")
        if (selected in options.indices) Box(
            Modifier
                .offset { IntOffset((position?.let { width * it() } ?: thumbX).roundToPx(), 0) }
                .width(width)
                .fillMaxSize()
                .clip(RoundedCornerShape(8.dp))
                .background(Ink.SurfaceHighest),
        )
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, label ->
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .semantics(mergeDescendants = true) {
                            role = Role.RadioButton
                            this.selected = i == selected
                        }
                        .tappable(pressed = 0.97f) { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (i == selected) Ink.Text else Ink.TextSecondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Sections side by side under a [Segmented]: swipe anywhere on the page to reach the next one, or
 * tap its name. The thumb goes along with the finger.
 */
@Composable
fun SwipeSections(titles: List<String>, modifier: Modifier = Modifier, page: @Composable (Int) -> Unit) {
    val pager = rememberPagerState { titles.size }
    val scope = rememberCoroutineScope()
    Column(modifier.fillMaxSize()) {
        Segmented(
            options = titles,
            selected = pager.currentPage,
            onSelect = { scope.launch { pager.animateScrollToPage(it, animationSpec = Motion.smooth()) } },
            modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp),
            position = { (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, titles.lastIndex.toFloat()) },
        )
        HorizontalPager(pager, Modifier.fillMaxSize(), verticalAlignment = Alignment.Top) { i ->
            Box(Modifier.fillMaxSize()) { page(i) }
        }
    }
}
