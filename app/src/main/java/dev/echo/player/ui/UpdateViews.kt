package dev.echo.player.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.echo.player.Release
import dev.echo.player.UpdateProblem
import dev.echo.player.UpdateStatus
import dev.echo.player.Updates

/** The release a status is about, if it is about one. */
private val UpdateStatus.release: Release?
    get() = when (this) {
        is UpdateStatus.Available -> release
        is UpdateStatus.Downloading -> release
        is UpdateStatus.Failed -> release
        else -> null
    }

private val UpdateProblem.text: String
    get() = when (this) {
        UpdateProblem.Network -> S.updateDownloadFailed
        UpdateProblem.NoDigest -> S.updateNoChecksum
        UpdateProblem.Mismatch, UpdateProblem.WrongSource -> S.updateBadFile
        UpdateProblem.Launch -> S.updateLaunchFailed
    }

/**
 * A quiet card at the top of "Listen" when a new version is out: update, see what's new, or close
 * it, which is "Later" (a day, or until an even newer version).
 */
@Composable
fun UpdateNotice() {
    val status by Updates.status.collectAsStateWithLifecycle()
    val release = status.release
    // A download started from the settings shows here too, whatever "Later" said.
    val shown = release != null && (status is UpdateStatus.Downloading || !Updates.snooze.hides(release, Updates.clock))
    // Kept while it folds away, so it doesn't go blank first.
    var last by remember { mutableStateOf<UpdateStatus?>(null) }
    if (shown) last = status
    AnimatedVisibility(
        visible = shown,
        enter = expandVertically(Motion.smooth()) + fadeIn(Motion.smooth()),
        exit = shrinkVertically(Motion.smooth()) + fadeOut(Motion.quick()),
    ) {
        val s = last ?: return@AnimatedVisibility
        val r = s.release ?: return@AnimatedVisibility
        Row(
            Modifier
                .padding(start = ScreenPadding, end = ScreenPadding, bottom = 16.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Ink.Raised)
                .border(0.75.dp, Ink.Hairline, RoundedCornerShape(24.dp))
                .padding(start = 24.dp, top = 8.dp, end = 8.dp, bottom = 20.dp),
        ) {
            Column(Modifier.weight(1f).padding(top = 12.dp)) { UpdateDetails(s, r) }
            if (s !is UpdateStatus.Downloading) {
                Box(Modifier.size(44.dp).tappable { Updates.later(r) }, contentAlignment = Alignment.Center) {
                    Icon(AppIcons.Close, S.updateLater, Modifier.size(18.dp), tint = Ink.TextMuted)
                }
            } else {
                Spacer(Modifier.width(16.dp))
            }
        }
    }
}

/** What there is to say and do about [release]: offered, on its way, or what went wrong with it. */
@Composable
private fun UpdateDetails(status: UpdateStatus, release: Release) {
    val downloading = status as? UpdateStatus.Downloading
    val done = downloading?.takeIf { it.total > 0 }?.let { it.done.toFloat() / it.total } ?: 0f
    Text(
        if (downloading != null) S.updateDownloading((done * 100).toInt().coerceIn(0, 100))
        else S.updateAvailable(release.version.toString()),
        style = MaterialTheme.typography.titleMedium.merge(Figures),
        color = Ink.Text,
    )
    if (status is UpdateStatus.Failed) {
        Spacer(Modifier.height(4.dp))
        Text(status.problem.text, style = MaterialTheme.typography.bodySmall, color = Ink.Error)
    }
    Spacer(Modifier.height(16.dp))
    if (downloading != null) {
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Ink.SurfaceHighest)) {
            Box(Modifier.fillMaxWidth(done.coerceIn(0f, 1f)).height(4.dp).background(Ink.Accent))
        }
        Spacer(Modifier.height(16.dp))
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (downloading != null) {
            CapsuleButton(S.cancel, null, primary = false) { Updates.cancel() }
        } else {
            CapsuleButton(S.updateNow, null, primary = true) { Updates.install(release) }
            CapsuleButton(S.whatsNew, null, primary = false) { Updates.openPage(release) }
        }
    }
}

/** In "About": is this the latest version (tap to ask now), the update itself, and the switch. */
@Composable
internal fun UpdateRows() {
    val status by Updates.status.collectAsStateWithLifecycle()
    val release = status.release
    if (release != null) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) { UpdateDetails(status, release) }
        HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = Ink.Hairline)
    } else {
        SettingRow(
            when (status) {
                UpdateStatus.Checking -> S.updateChecking
                UpdateStatus.UpToDate -> S.updateLatest
                UpdateStatus.CheckFailed -> S.updateCheckFailed
                else -> S.checkUpdates
            },
            onClick = { if (status != UpdateStatus.Checking) Updates.checkNow() },
            trailing = if (status == UpdateStatus.UpToDate) AppIcons.Check else AppIcons.Repeat.takeIf { status != UpdateStatus.Checking },
        )
    }
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(Updates.auto, role = Role.Switch, onValueChange = Updates::setAutomatic)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(S.autoUpdates, style = MaterialTheme.typography.bodyLarge, color = Ink.Text, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = Updates.auto,
            onCheckedChange = null, // the whole row switches it
            colors = SwitchDefaults.colors(
                checkedThumbColor = Ink.Background,
                checkedTrackColor = Ink.Accent,
                checkedBorderColor = Ink.Accent,
                uncheckedThumbColor = Ink.TextMuted,
                uncheckedTrackColor = Ink.SurfaceHigh,
                uncheckedBorderColor = Ink.TextMuted,
            ),
        )
    }
}
