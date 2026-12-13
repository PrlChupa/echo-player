package dev.echo.player.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Rows of a list that can be picked up and put somewhere else. Hold a row: it lifts with a tick
 * of the phone and follows the finger, the rows it passes make way, and near the top or bottom
 * edge the list scrolls along. Let go and it settles into its new place. A quick tap stays a tap,
 * a swipe stays a scroll.
 */
@Stable
class ReorderState internal constructor(internal val list: LazyListState) {
    /** The key of the row in hand, or null. */
    var dragged by mutableStateOf<Any?>(null)
        internal set

    /** Where the row's top was when picked up, in the list's own coordinates, plus how far it's been pulled. */
    internal var grabbedTop = 0f
    internal var pulled by mutableFloatStateOf(0f)

    /** The row that was just let go, gliding from where it was dropped into its slot. */
    var settlingKey by mutableStateOf<Any?>(null)
        internal set
    internal val settle = Animatable(0f)

    internal fun info(key: Any?): LazyListItemInfo? = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

    /** How far a row is drawn away from its slot. Read while drawing, so it costs no recomposition. */
    fun offsetOf(key: Any): Float = when (key) {
        dragged -> info(key)?.let { grabbedTop + pulled - it.offset } ?: 0f
        settlingKey -> settle.value
        else -> 0f
    }

    /** True for the row in hand and the one settling: they're drawn above the rest. */
    fun isLifted(key: Any): Boolean = key == dragged || key == settlingKey
}

/**
 * [canMove] says which rows can be picked up (not the header). [onMove] is called with the keys
 * of the row in hand and the row it now covers, each time it passes one; [onDrop] when it's let
 * go. [bottomInset] is the strip at the bottom covered by the player and the tabs: scrolling
 * starts above it.
 */
@Composable
fun rememberReorder(
    list: LazyListState,
    canMove: (Any) -> Boolean,
    onMove: (from: Any, to: Any) -> Unit,
    onDrop: (Any) -> Unit,
    bottomInset: Dp = 0.dp,
): Pair<ReorderState, Modifier> {
    val state = remember(list) { ReorderState(list) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val canMoveNow by rememberUpdatedState(canMove)
    val onMoveNow by rememberUpdatedState(onMove)
    val onDropNow by rememberUpdatedState(onDrop)
    val inset = with(LocalDensity.current) { bottomInset.toPx() }
    val edge = with(LocalDensity.current) { 64.dp.toPx() }
    val maxSpeed = with(LocalDensity.current) { 10.dp.toPx() }
    val settling = remember { arrayOfNulls<Job>(1) }

    // Swaps the row in hand with the one under its middle.
    fun follow() {
        val key = state.dragged ?: return
        val held = state.info(key) ?: return
        val middle = (state.grabbedTop + state.pulled + held.size / 2f).roundToInt()
        val target = state.list.layoutInfo.visibleItemsInfo.firstOrNull {
            it.key != key && canMoveNow(it.key) && middle in it.offset until it.offset + it.size
        } ?: return
        // The list holds on to its first visible row; moving that row would drag the scroll with it.
        if (held.index == state.list.firstVisibleItemIndex || target.index == state.list.firstVisibleItemIndex) {
            state.list.requestScrollToItem(state.list.firstVisibleItemIndex, state.list.firstVisibleItemScrollOffset)
        }
        onMoveNow(key, target.key)
    }

    // Near an edge the list scrolls along, faster the further past the edge the row is.
    fun edgeSpeed(): Float {
        val held = state.info(state.dragged) ?: return 0f
        val top = state.grabbedTop + state.pulled
        val bottom = top + held.size
        val end = state.list.layoutInfo.viewportSize.height - inset
        return when {
            top < edge -> -((edge - top) / edge).coerceAtMost(1f) * maxSpeed
            bottom > end - edge -> ((bottom - end + edge) / edge).coerceAtMost(1f) * maxSpeed
            else -> 0f
        }
    }
    // Frames are asked for only while the row is at an edge and the list can still move.
    LaunchedEffect(state.dragged) {
        if (state.dragged == null) return@LaunchedEffect
        snapshotFlow { edgeSpeed() != 0f }.collectLatest { atEdge ->
            while (atEdge) {
                withFrameNanos { }
                val speed = edgeSpeed()
                if (speed == 0f || state.list.dispatchRawDelta(speed) == 0f) break
                follow()
            }
        }
    }

    val modifier = Modifier.pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val row = state.list.layoutInfo.visibleItemsInfo.firstOrNull {
                down.position.y.toInt() in it.offset until it.offset + it.size
            } ?: return@awaitEachGesture
            if (!canMoveNow(row.key)) return@awaitEachGesture
            // A scroll or a lift before the hold is over is not a pick-up.
            val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            settling[0]?.cancel()
            state.settlingKey = null
            state.grabbedTop = row.offset.toFloat()
            state.pulled = held.position.y - down.position.y
            state.dragged = row.key
            try {
                // Taken before the row and the list see it: the row doesn't play, the list doesn't scroll.
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == held.id } ?: break
                    if (!change.pressed) {
                        change.consume()
                        break
                    }
                    state.pulled += change.positionChange().y
                    change.consume()
                    follow()
                }
            } finally {
                val key = row.key
                val left = state.offsetOf(key)
                state.dragged = null
                onDropNow(key)
                state.settlingKey = key
                settling[0] = scope.launch {
                    state.settle.snapTo(left)
                    state.settle.animateTo(0f, Motion.smooth())
                    state.settlingKey = null
                }
            }
        }
    }
    return state to modifier
}

/** The tracks in their order on screen, the drag state, and the modifier for the list. */
data class TrackOrder(val order: List<dev.echo.player.data.Track>, val reorder: ReorderState, val modifier: Modifier)

/**
 * A list of [tracks] that can be put in order by hand when [enabled]. While a row is being
 * dragged the order on screen runs ahead of the library, which hears about the move once the row
 * is let go ([onMove] with the old and new index). A change from outside starts it afresh.
 */
@Composable
fun rememberTrackOrder(
    tracks: List<dev.echo.player.data.Track>,
    list: LazyListState,
    enabled: Boolean,
    onMove: (from: Int, to: Int) -> Unit,
): TrackOrder {
    var order by remember(tracks) { mutableStateOf(tracks) }
    val enabledNow by rememberUpdatedState(enabled)
    val ids = remember(tracks) { tracks.mapTo(HashSet()) { it.id } }
    val (reorder, modifier) = rememberReorder(
        list,
        canMove = { enabledNow && it in ids },
        onMove = { from, to ->
            val a = order.indexOfFirst { it.id == from }
            val b = order.indexOfFirst { it.id == to }
            if (a >= 0 && b >= 0) order = order.toMutableList().apply { add(b, removeAt(a)) }
        },
        onDrop = { key ->
            val from = tracks.indexOfFirst { it.id == key }
            val to = order.indexOfFirst { it.id == key }
            if (from >= 0 && to >= 0 && from != to) onMove(from, to)
        },
        bottomInset = LocalBottomInset.current,
    )
    return TrackOrder(order, reorder, modifier)
}

/** A row of a reorderable list: lifted while in hand, the others glide out of its way. */
@Composable
fun androidx.compose.foundation.lazy.LazyItemScope.reorderItem(reorder: ReorderState, key: Any): Modifier {
    val held = reorder.dragged == key
    val lift by androidx.compose.animation.core.animateFloatAsState(if (held) 1f else 0f, Motion.quick(), label = "lift")
    return Modifier
        // The row in hand follows the finger itself; only the others glide.
        .animateItem(placementSpec = if (held) null else Motion.smooth())
        .zIndex(if (reorder.isLifted(key)) 1f else 0f)
        .graphicsLayer {
            translationY = reorder.offsetOf(key)
            scaleX = 1f + 0.02f * lift
            scaleY = 1f + 0.02f * lift
            shadowElevation = lift * 12.dp.toPx()
            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
            clip = false
        }
        .background(Ink.SurfaceHigh.copy(alpha = lift), androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
}
