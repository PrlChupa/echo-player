package dev.echo.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/**
 * Where Echo's dialogs are drawn. They aren't windows of their own: a separate window can't see
 * the app, so it couldn't blur it. A dialog asks this layer at the top of the app to draw it
 * instead, and the app under it blurs and dims, the way the desktop window does.
 */
@Stable
class DialogHost {
    private val stack = mutableStateListOf<Shown>()

    /** The dialog in front; the last one asked for wins, the one under it returns when it closes. */
    internal val top: Shown? get() = stack.lastOrNull()
    val isOpen: Boolean get() = stack.isNotEmpty()

    internal fun show(owner: Any, sheet: Boolean, onDismiss: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
        val shown = stack.firstOrNull { it.owner === owner }
        if (shown == null) {
            stack += Shown(owner, sheet, onDismiss, body)
        } else {
            shown.onDismiss = onDismiss
            shown.body = body
        }
    }

    internal fun hide(owner: Any) {
        stack.removeAll { it.owner === owner }
    }
}

/** One dialog on the layer. Its body is state, so the field typed into redraws in place. */
internal class Shown(
    val owner: Any,
    val sheet: Boolean,
    onDismiss: () -> Unit,
    body: @Composable ColumnScope.() -> Unit,
) {
    var onDismiss by mutableStateOf(onDismiss)
    var body by mutableStateOf(body)
}

val LocalDialogs = staticCompositionLocalOf<DialogHost?> { null }

private val DialogShape = RoundedCornerShape(24.dp)
private val SheetShape = RoundedCornerShape(28.dp)

/** How open the dialog layer is, 0..1: what the app's blur and the scrim follow. */
@Composable
private fun DialogHost.openness() =
    animateFloatAsState(if (isOpen) 1f else 0f, Motion.smooth(), label = "dialog-shade")

/**
 * The app under an open dialog goes out of focus, as the desktop window does. Only Android 12+
 * can blur a layer; older phones get just the scrim, which is enough to set the dialog apart.
 */
@Composable
fun Modifier.behindDialogs(host: DialogHost): Modifier {
    val shade by host.openness()
    val radius = 18.dp * shade
    // Without a dialog, no layer at all: blurring by zero still costs an offscreen pass.
    return if (radius > 0.dp) blur(radius, BlurredEdgeTreatment.Rectangle) else this
}

/**
 * The layer itself: scrim, then the dialog in front. A tap on the scrim or system Back closes
 * it. Drawn last in the app's root, over pages and the player alike.
 */
@Composable
fun DialogLayer(host: DialogHost) {
    val top = host.top
    val shade by host.openness()
    if (shade > 0f) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = shade }
                .background(Color.Black.copy(alpha = if (Ink.palette.light) 0.18f else 0.4f))
                // While closing the scrim lets taps through: the app is already back.
                .then(if (top != null) Modifier.pointerInput(top) { detectTapGestures { top.onDismiss() } } else Modifier),
        )
    }
    // Keyed so it registers anew with each dialog, after the handlers of whatever page is open:
    // the newest handler is the one Back reaches first.
    top?.let { shown -> key(shown) { BackHandler { shown.onDismiss() } } }
    AnimatedContent(
        targetState = top,
        transitionSpec = { EnterTransition.None togetherWith ExitTransition.None using null },
        label = "dialog",
    ) { shown ->
        if (shown != null) DialogPanel(shown.sheet, Modifier.motion(shown.sheet, this)) { shown.body(this) }
    }
}

/**
 * A card settles in from slightly smaller, as if set down on the page; a sheet rises from the
 * bottom edge, where the thumb already is.
 */
private fun Modifier.motion(sheet: Boolean, scope: AnimatedContentScope): Modifier = with(scope) {
    if (sheet) {
        animateEnterExit(
            enter = slideInVertically(Motion.sheet()) { it } + fadeIn(Motion.smooth()),
            exit = slideOutVertically(Motion.smooth()) { it } + fadeOut(Motion.quick()),
        )
    } else {
        animateEnterExit(
            enter = fadeIn(Motion.smooth()) + scaleIn(Motion.smooth(), initialScale = 0.94f),
            exit = fadeOut(Motion.quick()) + scaleOut(Motion.quick(), targetScale = 0.96f),
        )
    }
}

/** The pane of glass, placed: centered above the keyboard, or floating at the bottom. */
@Composable
private fun DialogPanel(sheet: Boolean, motion: Modifier, body: @Composable ColumnScope.() -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            // A sheet leaves the top of the screen visible, so it never reads as a new page.
            .padding(if (sheet) SheetInsets else DialogInsets),
        contentAlignment = if (sheet) Alignment.BottomCenter else Alignment.Center,
    ) {
        Column(
            motion
                .widthIn(max = if (sheet) 560.dp else 420.dp)
                .fillMaxWidth()
                .glassOverBlur(if (sheet) SheetShape else DialogShape)
                // Taps on the card stay on the card instead of reaching the scrim.
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = if (sheet) 12.dp else 20.dp),
            content = body,
        )
    }
}

private val DialogInsets = PaddingValues(24.dp)
private val SheetInsets = PaddingValues(start = 12.dp, end = 12.dp, top = 96.dp, bottom = 8.dp)

/**
 * Echo's dialog: a pane of the same glass as the tab bar over the blurred app. Title (and
 * [subtitle]), then [content], then [buttons] as capsules, the confirming one last and bright.
 * With [sheet] it floats at the bottom instead, for lists to pick from.
 *
 * Shown while composed: the caller decides when, as with any dialog, and the layer animates it
 * in and out.
 */
@Composable
fun EchoDialog(
    title: String,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    sheet: Boolean = false,
    buttons: (@Composable FlowRowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val body: @Composable ColumnScope.() -> Unit = {
        Text(title, style = MaterialTheme.typography.titleLarge, color = Ink.Text)
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Ink.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(16.dp))
        content()
        if (buttons != null) {
            Spacer(Modifier.height(20.dp))
            // Wraps instead of squeezing when a language makes the labels long.
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = buttons,
            )
        }
    }
    val host = LocalDialogs.current
    if (host == null) {
        // Outside the app's root (nothing to blur): an ordinary window with the dense glass.
        androidx.compose.ui.window.Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
            DialogPanel(sheet, Modifier, body)
        }
        return
    }
    val owner = remember { Any() }
    SideEffect { host.show(owner, sheet, onDismiss, body) }
    DisposableEffect(host) { onDispose { host.hide(owner) } }
}

/** "Cancel": the quiet capsule that closes a dialog. */
@Composable
fun CancelButton(onDismiss: () -> Unit) {
    CapsuleButton(S.cancel, null, primary = false, onClick = onDismiss)
}

/**
 * A one-line field in a dialog: a quiet well in the glass. It takes the focus as soon as it
 * shows, so the keyboard comes up with the dialog, and the keyboard's action key confirms.
 */
@Composable
fun DialogField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onSubmit: () -> Unit,
    keyboard: KeyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val border by animateColorAsState(
        if (focused) Ink.TextSecondary.copy(alpha = 0.6f) else Ink.Hairline, Motion.quick(), label = "dialog-field",
    )
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .height(50.dp)
            .background(Ink.Background.copy(alpha = 0.35f), shape)
            .border(1.dp, border, shape)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = Ink.TextMuted)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink.Text),
            cursorBrush = SolidColor(Ink.Text),
            interactionSource = source,
            keyboardOptions = keyboard,
            keyboardActions = KeyboardActions { onSubmit() },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
    }
}
