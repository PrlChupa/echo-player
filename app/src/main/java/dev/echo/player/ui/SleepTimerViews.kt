package dev.echo.player.ui

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import dev.echo.player.EchoApp
import dev.echo.player.playback.SleepState
import dev.echo.player.playback.SleepTimer

/**
 * The moon in the full player: opens the timer's choices, and shows the time left under it while it
 * runs. Always the same 44 dp, so turning the timer on moves nothing around it.
 */
@OptIn(UnstableApi::class)
@Composable
fun SleepButton(modifier: Modifier = Modifier) {
    val timer = (LocalContext.current.applicationContext as EchoApp).sleep
    val state by timer.state.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val on = state != SleepState.Off
    Column(
        modifier.size(44.dp).tappable(pressed = 0.82f) { open = true },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(AppIcons.Moon, S.sleepTimer, Modifier.size(22.dp), tint = if (on) Ink.Accent else Ink.TextSecondary)
        (state as? SleepState.In)?.let {
            Text(
                formatTime(it.leftMs),
                style = MaterialTheme.typography.labelSmall.merge(Figures),
                color = Ink.TextSecondary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
    if (open) SleepSheet(state, timer) { open = false }
}

@Composable
private fun SleepSheet(state: SleepState, timer: SleepTimer, onClose: () -> Unit) {
    EchoDialog(title = S.sleepTimer, onDismiss = onClose, sheet = true) {
        // Scrolls when the phone lies on its side and the sheet has little height.
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SleepTimer.choices.forEach { minutes ->
                    Choice(S.sleepMinutes(minutes), Modifier.weight(1f)) { timer.start(minutes); onClose() }
                }
            }
            Spacer(Modifier.height(8.dp))
            Choice(S.sleepEndOfTrack, Modifier.fillMaxWidth(), chosen = state == SleepState.EndOfTrack) {
                timer.atEndOfTrack()
                onClose()
            }
            if (state != SleepState.Off) {
                Box(
                    Modifier.fillMaxWidth().height(52.dp).tappable { timer.cancel(); onClose() },
                    contentAlignment = Alignment.Center,
                ) { Text(S.sleepOff, style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary) }
            } else {
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun Choice(text: String, modifier: Modifier, chosen: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier
            .tappable(onClick = onClick)
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (chosen) Ink.Text else Ink.Text.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            color = if (chosen) Ink.Background else Ink.Text,
            maxLines = 1,
        )
    }
}
