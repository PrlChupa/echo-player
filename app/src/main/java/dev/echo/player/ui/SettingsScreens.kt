package dev.echo.player.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.echo.player.Diagnostics
import dev.echo.player.RELEASES_URL
import dev.echo.player.Settings
import dev.echo.player.issueUrl
import dev.echo.player.reportBody
import dev.echo.player.reportTitle
import dev.echo.player.telegramText
import dev.echo.player.telegramUrl
import dev.echo.player.sync.Account
import dev.echo.player.sync.CloudSync
import dev.echo.player.sync.Login
import kotlinx.coroutines.launch

/** The settings button in the header of "Listen": three mixer faders, the way a music app says "settings". */
@Composable
fun SettingsButton(onClick: () -> Unit) {
    Box(Modifier.size(44.dp).tappable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(AppIcons.Tune, S.settings, Modifier.size(22.dp).rotate(90f), tint = Ink.Text)
    }
}

/** A page pushed over the tabs: a back link, a large title, then [content] that scrolls. */
@Composable
private fun Page(title: String, back: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    // Opaque over the tabs, yet your own picture shows here too: the same one, cropped the same way.
    Box(Modifier.fillMaxSize().background(Ink.Background)) {
        Backdrop()
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                Modifier
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .tappable(onClick = onBack)
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.Back, null, tint = Ink.Text)
                Text(back, style = MaterialTheme.typography.bodyLarge, color = Ink.Text)
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                LargeTitle(title)
                content()
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}

/** Rows grouped on one raised card, separated by hairlines, like iOS settings. */
@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .padding(horizontal = ScreenPadding)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Ink.Raised)
            .border(0.75.dp, Ink.Hairline, RoundedCornerShape(16.dp)),
        content = content,
    )
}

@Composable
private fun SettingRow(text: String, onClick: () -> Unit, detail: String? = null, trailing: ImageVector? = AppIcons.Chevron, divider: Boolean = true) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .tappable(pressed = 0.98f, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = Ink.Text, modifier = Modifier.weight(1f))
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            Icon(trailing, null, Modifier.size(20.dp), tint = if (trailing == AppIcons.Check) Ink.Text else Ink.TextMuted)
        }
    }
    if (divider) HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = Ink.Hairline)
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = Ink.TextMuted,
        modifier = Modifier.padding(start = ScreenPadding + 16.dp, end = ScreenPadding + 16.dp, top = 8.dp),
    )
}

/** Settings: the account, the theme, your own background, the language, help, and which Echo this is. */
@Composable
fun SettingsScreen(onBack: () -> Unit, onReport: () -> Unit, cloud: CloudSync? = null, login: Login? = null) {
    val context = LocalContext.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    }
    Page(title = S.settings, back = S.listen, onBack = onBack) {
        if (cloud != null && login != null) {
            SectionTitle(S.account)
            AccountSection(cloud, login)
        }

        SectionTitle(S.theme)
        Segmented(
            options = listOf(S.themeDark, S.themeLight, S.themeSystem),
            selected = Ink.mode.ordinal,
            onSelect = { Settings.setTheme(context, ThemeMode.entries[it]) },
            modifier = Modifier.padding(horizontal = ScreenPadding),
        )

        SectionTitle(S.backdropTitle)
        BackdropRow()
        Note(S.backdropHint)

        SectionTitle(S.language)
        // One field with the current language. Tapped, it opens downward right where the finger
        // is, full width with full-height rows, and the page scrolls so the whole list is in view.
        var choosing by remember { mutableStateOf(false) }
        val arrow by androidx.compose.animation.core.animateFloatAsState(if (choosing) 180f else 0f, Motion.smooth(), label = "arrow")
        val reveal = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
        androidx.compose.runtime.LaunchedEffect(choosing) {
            if (choosing) {
                kotlinx.coroutines.delay(260) // once the list has mostly opened
                reveal.bringIntoView()
            }
        }
        Group {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .tappable(pressed = 0.98f) { choosing = !choosing }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(Lang.current.nativeName, style = MaterialTheme.typography.bodyLarge, color = Ink.Text, modifier = Modifier.weight(1f))
                Icon(AppIcons.ArrowDown, null, Modifier.size(22.dp).rotate(arrow), tint = Ink.TextSecondary)
            }
            AnimatedVisibility(
                visible = choosing,
                enter = androidx.compose.animation.expandVertically(Motion.smooth()) + androidx.compose.animation.fadeIn(Motion.quick()),
                exit = androidx.compose.animation.shrinkVertically(Motion.smooth()) + androidx.compose.animation.fadeOut(Motion.quick()),
            ) {
                Column(Modifier.bringIntoViewRequester(reveal)) {
                    HorizontalDivider(thickness = 0.5.dp, color = Ink.Hairline)
                    Language.entries.forEachIndexed { i, language ->
                        SettingRow(
                            text = language.nativeName,
                            onClick = {
                                Settings.setLanguage(context, language)
                                choosing = false
                            },
                            trailing = if (language == Lang.current) AppIcons.Check else null,
                            divider = i < Language.entries.lastIndex,
                        )
                    }
                }
            }
        }
        if (!Settings.languageChosen(context)) Note(S.chooseLanguageHint)

        SectionTitle(S.help)
        Group { SettingRow(S.reportProblem, onClick = onReport, divider = false) }

        SectionTitle(S.about)
        Group {
            SettingRow("Echo", onClick = {}, detail = S.version(version), trailing = null)
            SettingRow(S.allVersions, onClick = { open(context, RELEASES_URL) }, divider = false)
        }
    }
}

private fun open(context: android.content.Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun copy(context: android.content.Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Echo", text))
}

/**
 * Tell the developer what went wrong: a few words, a screenshot if there is one, and the facts
 * Echo adds by itself (version, phone, the latest lines of its journal, [crash] if it fell).
 * It goes out through Telegram or GitHub, or onto the clipboard; Echo has no server of its own.
 */
@Composable
fun ReportScreen(onBack: () -> Unit, playerError: String?, crash: String?, say: (String) -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    var details by rememberSaveable { mutableStateOf(false) }
    val diagnostics = remember(playerError, crash, Lang.current, Ink.mode) { Diagnostics.collect(context, playerError, crash) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) shot = uri.toString()
    }

    Page(title = S.reportProblem, back = S.settings, onBack = onBack) {
        Text(
            S.reportHint,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.TextSecondary,
            modifier = Modifier.padding(horizontal = ScreenPadding),
        )
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text(S.reportPlaceholder, color = Ink.TextMuted) },
            minLines = 5,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Ink.TextSecondary,
                unfocusedBorderColor = Ink.SurfaceHighest,
                focusedContainerColor = Ink.Raised,
                unfocusedContainerColor = Ink.Raised,
                cursorColor = Ink.Text,
                focusedTextColor = Ink.Text,
                unfocusedTextColor = Ink.Text,
            ),
            modifier = Modifier.padding(horizontal = ScreenPadding).fillMaxWidth(),
        )

        Spacer(Modifier.height(12.dp))
        val attached = shot
        if (attached == null) {
            Row(Modifier.padding(horizontal = ScreenPadding)) {
                CapsuleButton(S.attachScreenshot, AppIcons.Image, primary = false) {
                    pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            }
        } else {
            Row(
                Modifier.padding(horizontal = ScreenPadding).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = attached,
                    contentDescription = S.screenshot,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Ink.Surface)
                        .border(0.75.dp, Ink.Hairline, RoundedCornerShape(10.dp)),
                )
                Spacer(Modifier.width(12.dp))
                Text(S.screenshotAttached, style = MaterialTheme.typography.bodyMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                Box(Modifier.size(44.dp).tappable { shot = null }, contentAlignment = Alignment.Center) {
                    Icon(AppIcons.Close, S.removeScreenshot, Modifier.size(18.dp), tint = Ink.TextSecondary)
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        Text(
            if (details) S.hideDetails else S.showDetails,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.TextSecondary,
            modifier = Modifier
                .padding(horizontal = ScreenPadding)
                .tappable { details = !details }
                .padding(vertical = 8.dp),
        )
        AnimatedVisibility(details) {
            Text(
                diagnostics.asText(),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = Ink.TextSecondary,
                modifier = Modifier
                    .padding(horizontal = ScreenPadding)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Ink.Raised)
                    .padding(12.dp),
            )
        }

        Spacer(Modifier.height(24.dp))
        Column(
            Modifier.padding(horizontal = ScreenPadding).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CapsuleButton(S.sendOnTelegram, AppIcons.Send, primary = true, modifier = Modifier.fillMaxWidth()) {
                val message = telegramText(text, diagnostics)
                // If Telegram doesn't fill the field from the link, the text is one paste away.
                copy(context, message)
                open(context, telegramUrl(message))
                say(if (attached != null) S.sentTelegramShot else S.sentTelegram)
            }
            CapsuleButton(S.sendOnGitHub, null, primary = false, modifier = Modifier.fillMaxWidth()) {
                // A link carries a few thousand characters at most; the oldest log lines go first.
                val body = reportBody(text, diagnostics, withScreenshot = attached != null, maxLength = 5_000)
                open(context, issueUrl(reportTitle(text, diagnostics.version), body))
                say(if (attached != null) S.sentGitHubShot else S.sent)
            }
            CapsuleButton(S.copyReport, AppIcons.Copy, primary = false, modifier = Modifier.fillMaxWidth()) {
                copy(context, reportBody(text, diagnostics, withScreenshot = false))
                say(S.copied)
            }
        }
    }
}

/**
 * Optional sign-in. Signed out: two ways in, GitHub or a link by mail. Signed in: who, how the
 * sync is going, and a way out (the library stays on the phone either way).
 */
@Composable
private fun AccountSection(cloud: CloudSync, login: Login) {
    val account by cloud.account.collectAsState()
    val step by login.step.collectAsState()
    val scope = rememberCoroutineScope()
    var askEmail by rememberSaveable { mutableStateOf(false) }
    when (val a = account) {
        is Account.SignedIn -> {
            Group {
                // Who it is stays on this screen only: never in the journal or a report.
                SettingRow(a.email ?: S.signedIn, onClick = {}, trailing = null)
                SettingRow(S.syncNow, onClick = { if (!a.syncing) scope.launch { cloud.syncNow() } }, trailing = null)
                SettingRow(S.signOut, onClick = { login.cancel(); scope.launch { cloud.signOut() } }, trailing = null, divider = false)
            }
            Note(
                when {
                    a.syncing -> S.syncing
                    a.failed -> S.syncFailed
                    a.syncedAt != null -> S.syncedAt(clockTime(a.syncedAt))
                    else -> S.syncWaiting
                },
            )
        }
        is Account.SignedOut -> {
            when (val s = step) {
                is Login.Step.InBrowser, is Login.Step.LinkSent, is Login.Step.Finishing -> Group {
                    Text(
                        when (s) {
                            is Login.Step.LinkSent -> S.linkSent(s.email)
                            is Login.Step.Finishing -> S.signingIn
                            else -> S.finishInBrowser
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = Ink.TextSecondary,
                        modifier = Modifier.padding(16.dp),
                    )
                    if (s !is Login.Step.Finishing) {
                        HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = Ink.Hairline)
                        SettingRow(S.cancel, onClick = login::cancel, trailing = null, divider = false)
                    }
                }
                else -> Group {
                    SettingRow(S.signInGitHub, onClick = login::withGitHub)
                    SettingRow(S.signInEmail, onClick = { askEmail = true }, divider = false)
                }
            }
            Note(
                when {
                    step is Login.Step.Failed -> S.loginFailed((step as Login.Step.Failed).reason)
                    a.expired -> S.accountExpired
                    else -> S.accountHint
                },
            )
        }
    }
    if (askEmail) {
        EmailDialog(
            onSend = { email -> askEmail = false; login.withEmail(email) },
            onDismiss = { askEmail = false },
        )
    }
}

/** Asks for the address the sign-in link goes to. */
@Composable
private fun EmailDialog(onSend: (String) -> Unit, onDismiss: () -> Unit) {
    var email by rememberSaveable { mutableStateOf("") }
    val valid = email.contains('@')
    val send = { if (valid) onSend(email) }
    EchoDialog(
        title = S.signInEmail,
        onDismiss = onDismiss,
        buttons = {
            CancelButton(onDismiss)
            CapsuleButton(S.sendLink, null, primary = true, enabled = valid, onClick = send)
        },
    ) {
        DialogField(
            value = email,
            onValueChange = { email = it.trim() },
            placeholder = S.emailPlaceholder,
            onSubmit = send,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Send),
        )
    }
}

/** "21:40": the time of day, as the phone shows it. */
private fun clockTime(millis: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        .format(java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()))
