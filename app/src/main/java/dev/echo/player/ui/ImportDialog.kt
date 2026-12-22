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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** How many of the songs not found are named in the summary; the rest are counted. */
private const val MISSING_SHOWN = 5

/**
 * The glass dialog of [PlaylistImporter]: a field for the link, then "Найдено 37 из 52" with a
 * line filling up, then what came of it and "Открыть". Drawn from [step] alone, so after the
 * phone turns it picks up wherever the import is.
 */
@Composable
fun ImportDialog(
    step: ImportStep,
    onStart: (link: String) -> Unit,
    onOpen: (playlistId: String) -> Unit,
    onClose: () -> Unit,
) {
    if (step == ImportStep.Closed) return
    // Typed text lives here rather than in the importer: a field fed back from a flow lags
    // a frame behind the keyboard. Starts over from the last link tried after a failure.
    val input = step as? ImportStep.Input
    var link by rememberSaveable(input?.link) { mutableStateOf(input?.link.orEmpty()) }
    var error by rememberSaveable(input) { mutableStateOf(input?.error) }
    val submit = { if (link.isNotBlank()) onStart(link.trim()) }

    EchoDialog(
        title = if (step is ImportStep.Finished) S.importDone else S.importTitle,
        onDismiss = onClose,
        buttons = {
            when (step) {
                is ImportStep.Finished -> {
                    CapsuleButton(S.importClose, null, primary = false, onClick = onClose)
                    CapsuleButton(S.importOpen, null, primary = true) { onOpen(step.playlistId) }
                }
                is ImportStep.Input -> {
                    CancelButton(onClose)
                    CapsuleButton(S.importStart, null, primary = true, enabled = link.isNotBlank(), onClick = submit)
                }
                // Cancelling stops the searches; nothing is created.
                else -> CancelButton(onClose)
            }
        },
    ) {
        when (step) {
            is ImportStep.Input -> {
                Text(S.importHint, style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
                Spacer(Modifier.height(14.dp))
                DialogField(
                    value = link,
                    onValueChange = {
                        // A pasted link may come with a line break or a note around it: one line is enough.
                        link = it.replace('\n', ' ')
                        error = null
                    },
                    placeholder = "open.spotify.com/playlist/…",
                    onSubmit = submit,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                )
                error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it.text, style = MaterialTheme.typography.bodySmall, color = Ink.Error)
                }
            }
            ImportStep.Opening -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Ink.TextSecondary)
                Spacer(Modifier.width(12.dp))
                Text(S.importOpening, style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
            }
            is ImportStep.Matching -> {
                Text(step.name, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text(S.importFound(step.found, step.total), style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
                Spacer(Modifier.height(14.dp))
                ProgressLine(if (step.total == 0) 0f else step.done.toFloat() / step.total)
            }
            is ImportStep.Finished -> {
                Text(step.name, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text(S.importFound(step.found, step.total), style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
                if (step.sourceTotal > step.total) {
                    Spacer(Modifier.height(8.dp))
                    Text(S.importPartial(step.total, step.sourceTotal), style = MaterialTheme.typography.bodySmall, color = Ink.TextMuted)
                }
                if (step.missing.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Text(S.importMissing(step.missing.size), style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                    Spacer(Modifier.height(4.dp))
                    for (track in step.missing.take(MISSING_SHOWN)) {
                        Text(track.label, style = MaterialTheme.typography.bodySmall, color = Ink.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (step.missing.size > MISSING_SHOWN) {
                        Text(S.importAndMore(step.missing.size - MISSING_SHOWN), style = MaterialTheme.typography.bodySmall, color = Ink.TextMuted)
                    }
                }
            }
            ImportStep.Closed -> Unit
        }
    }
}

private val ImportError.text: String
    get() = when (this) {
        ImportError.BadLink -> S.importBadLink
        ImportError.NotFound -> S.importNotFound
        ImportError.Unavailable -> S.importUnavailable
        ImportError.Empty -> S.importEmpty
        ImportError.NothingFound -> S.importNothingFound
        ImportError.Limited -> S.youtubeLimited
    }

/** A thin bright line filling a hairline track, gliding to each new value. */
@Composable
private fun ProgressLine(fraction: Float) {
    val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), Motion.smooth(), label = "import-progress")
    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Ink.Hairline)) {
        Box(Modifier.fillMaxWidth(shown).height(4.dp).clip(CircleShape).background(Ink.Accent))
    }
}

/** "Импорт по ссылке" under the name of a new playlist: the way to the import dialog. */
@Composable
fun ImportLinkRow(onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .tappable(pressed = 0.98f, onClick = onClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AppIcons.Link, null, Modifier.size(20.dp), tint = Ink.TextSecondary)
        Spacer(Modifier.width(12.dp))
        Text(S.importFromLink, style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
    }
}
