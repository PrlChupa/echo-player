package dev.echo.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.echo.player.data.AvatarPixels
import dev.echo.player.data.PlayStat
import dev.echo.player.data.initialOf
import dev.echo.player.data.listening
import dev.echo.player.data.nameInput
import dev.echo.player.sync.Account
import dev.echo.player.sync.CloudSync
import dev.echo.player.sync.LocalProfile
import dev.echo.player.sync.LocalProfileState
import dev.echo.player.sync.Login
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * You: name and avatar (a file in app storage). Kept by [dev.echo.player.Settings] through
 * [persist]; signed in, kept in the account as well (see [DeviceProfile]). Edits go through
 * [rename], [newPicture] and [removePicture], which note when they happened: the newest edit,
 * here or on another device, wins.
 */
object Me {
    var name by mutableStateOf("")
    var avatar by mutableStateOf<String?>(null)
    /** Which picture [avatar] is: new with every picture, so devices know when theirs is out of date. */
    var avatarId by mutableStateOf<String?>(null)
    /** When the profile was last edited, on any device (ms); 0: not since profiles synced. */
    var changedAt by mutableLongStateOf(0L)

    /** Every edit made here, for the account to pick up. */
    val edits = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Writes the profile down; set by Settings, so it survives a restart. */
    internal var persist: () -> Unit = {}

    fun rename(to: String) {
        if (to == name) return
        name = to
        edited()
    }

    fun newPicture(path: String) {
        Avatars.version++
        avatar = path
        avatarId = UUID.randomUUID().toString()
        edited()
    }

    fun removePicture() {
        avatar = null
        avatarId = null
        edited()
    }

    private fun edited() {
        changedAt = System.currentTimeMillis()
        persist()
        edits.tryEmit(Unit)
    }
}

/** The profile as [CloudSync] sees it: [Me], with the picture as a file in [dir]. Called off the main thread. */
class DeviceProfile(private val dir: File) : LocalProfile {
    override val edits: Flow<Any?> = Me.edits

    override fun current() = LocalProfileState(Me.name, Me.avatar?.let { Me.avatarId }, Me.changedAt)

    override fun avatarForUpload(): ByteArray? {
        val file = Me.avatar?.let(::File)?.takeIf { it.isFile } ?: return null
        val image = Avatars.decode(file) ?: return null
        return Avatars.jpeg(image)
    }

    override fun adopt(name: String, avatarId: String?, avatar: ByteArray?, changedAt: Long) {
        // The picture is made before the state changes, so the screen never shows half of it.
        val saved = if (avatarId != null && avatar != null) {
            Avatars.decode(avatar)?.let { Avatars.save(Avatars.square(it), dir) }
        } else null
        val gone = if (avatarId == null) Me.avatar else null
        // One change for the screen: name, picture and time together.
        Snapshot.withMutableSnapshot {
            Me.name = nameInput(name)
            when {
                avatarId == null -> Me.avatar = null
                saved != null -> {
                    Avatars.version++
                    Me.avatar = saved.absolutePath
                }
            }
            Me.avatarId = if (Me.avatar == null) null else avatarId
            Me.changedAt = changedAt
        }
        Me.persist()
        gone?.let(::File)?.takeIf { it.name == Avatars.FILE }?.delete()
    }

    override fun startFrom(name: String?, picture: ByteArray?) {
        if (name != null && Me.name.isBlank()) Me.rename(nameInput(name))
        val image = picture?.let(Avatars::decode)
        if (image != null && Me.avatar == null) Me.newPicture(Avatars.save(Avatars.square(image), dir).absolutePath)
    }
}

/**
 * The avatar file: any picture you choose becomes a square [AvatarPixels.SIZE]-pixel PNG in app
 * storage, so the original can move or vanish and the app never decodes a 50-megapixel photo
 * for a 30 dp button. Shrunk by area averaging (see [AvatarPixels]), so it stays sharp.
 */
internal object Avatars {
    const val FILE = "avatar.png"

    /** Bumped on every new picture, so one at the same path is read again. */
    var version by mutableIntStateOf(0)

    private val cache = ConcurrentHashMap<String, ImageBitmap>()

    fun decode(file: File): Bitmap? = decodeUpright { file.inputStream() }

    fun decode(bytes: ByteArray): Bitmap? = decodeUpright { bytes.inputStream() }

    /** The picture you picked in the gallery. */
    fun decode(context: Context, uri: Uri): Bitmap? = decodeUpright { context.contentResolver.openInputStream(uri) }

    /**
     * A picture upright (camera photos are often stored sideways, with the turn in their EXIF),
     * decoded no bigger than needed for a sharp 512 px square; null if it isn't a picture.
     */
    private fun decodeUpright(open: () -> InputStream?): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = AvatarPixels.sampleSize(minOf(bounds.outWidth, bounds.outHeight))
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = open()?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val degrees = runCatching {
            open()?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        }.getOrNull() ?: 0f
        if (degrees == 0f) bitmap
        else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
    }.getOrNull()

    /** The middle square of [src] at [size]×[size]: averaged down, or (a small picture) enlarged smoothly. */
    fun square(src: Bitmap, size: Int = AvatarPixels.SIZE): Bitmap {
        val (x0, y0, side) = AvatarPixels.middle(src.width, src.height)
        if (side < size) {
            return Bitmap.createScaledBitmap(Bitmap.createBitmap(src, x0, y0, side, side), size, size, true)
        }
        val pixels = AvatarPixels.shrink(side, size) { sy, into -> src.getPixels(into, 0, side, x0, y0 + sy, side, 1) }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    /**
     * [image] as a JPEG for the account: small enough to send (tens of KB at 512 px), sharp
     * enough to look the same. Transparent parts land on black, like the app's background.
     */
    fun jpeg(image: Bitmap, quality: Int = 90): ByteArray {
        val rgb = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        Canvas(rgb).apply {
            drawColor(android.graphics.Color.BLACK)
            drawBitmap(image, 0f, 0f, null)
        }
        return ByteArrayOutputStream().also { rgb.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    /** Writes [image] as [FILE] in [dir], replacing the old one in one step. */
    fun save(image: Bitmap, dir: File): File {
        dir.mkdirs()
        val target = File(dir, FILE)
        val tmp = File(dir, "$FILE.tmp")
        try {
            tmp.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) { "no PNG" } }
            if (!tmp.renameTo(target)) tmp.copyTo(target, overwrite = true)
        } finally {
            tmp.delete()
        }
        return target
    }

    /** The picture behind [uri] as your avatar in [dir]; null if it isn't a picture. */
    fun import(context: Context, uri: Uri, dir: File): File? {
        val image = decode(context, uri) ?: return null
        return save(square(image), dir)
    }

    /**
     * The picture at [path] ready to draw at [px]×[px] screen pixels, read once per size; null if
     * it's gone or not a picture. Bigger than [px] (the 30 dp button), it is averaged down to
     * exactly [px], so it is drawn 1:1; smaller, it's enlarged smoothly when drawn.
     */
    fun load(path: String, version: Int, px: Int): ImageBitmap? {
        val key = key(path, version, px)
        cache[key]?.let { return it }
        val file = File(path)
        if (!file.isFile) return null
        val image = decode(file) ?: return null
        val bitmap = (if (px in 1 until minOf(image.width, image.height)) square(image, px) else image).asImageBitmap()
        // One avatar at a time (at its few sizes): older ones only take memory.
        val owner = key(path, version, 0).substringBeforeLast('|')
        cache.keys.removeAll { it.substringBeforeLast('|') != owner }
        cache[key] = bitmap
        return bitmap
    }

    /** Already read, so the first frame can show it without waiting. */
    fun cached(path: String, version: Int, px: Int): ImageBitmap? = cache[key(path, version, px)]

    private fun key(path: String, version: Int, px: Int) = "$version|$path|$px"
}

/**
 * The avatar's corner: a sixth of the side when big, like the desktop's; small (the header
 * button) the same share as the desktop's 12 dp at 44 dp, so it stays a square with soft corners.
 */
internal fun avatarCorner(size: Dp): Dp = if (size >= 72.dp) size / 6 else size * (12f / 44f)

/** Your avatar, a rounded square: the picture you chose, or the first letter of your name, or a silhouette. */
@Composable
fun ProfileAvatar(size: Dp, modifier: Modifier = Modifier) {
    val path = Me.avatar
    val version = Avatars.version
    // Read at exactly the pixels it covers, so it is drawn 1:1.
    val px = with(LocalDensity.current) { size.roundToPx() }
    val picture by produceState(path?.let { Avatars.cached(it, version, px) }, path, version, px) {
        value = path?.let { withContext(Dispatchers.IO) { Avatars.load(it, version, px) } }
    }
    Box(
        modifier.size(size).clip(RoundedCornerShape(avatarCorner(size))).background(Ink.SurfaceHigh),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = picture
        val letter = initialOf(Me.name)
        when {
            bitmap != null -> Image(
                bitmap, null,
                contentScale = ContentScale.Crop,
                colorFilter = Grayscale,
                filterQuality = FilterQuality.High,
                modifier = Modifier.fillMaxSize(),
            )
            letter != null -> {
                val fontSize = with(LocalDensity.current) { (size * 0.42f).toSp() }
                Text(letter, fontSize = fontSize, fontWeight = FontWeight.Medium, color = Ink.Text, maxLines = 1)
            }
            else -> Icon(AppIcons.Person, null, Modifier.size(size * 0.5f), tint = Ink.TextMuted)
        }
    }
}

/** The profile button in the header of "Listen", beside the settings: your avatar, small. */
@Composable
fun ProfileButton(onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).tappable(onClick = onClick).semantics { contentDescription = S.profile },
        contentAlignment = Alignment.Center,
    ) {
        ProfileAvatar(30.dp)
    }
}

/** Your profile: avatar, name, what you listen to, and the account. */
@Composable
fun ProfileScreen(onBack: () -> Unit, stats: Map<String, PlayStat>, cloud: CloudSync? = null, login: Login? = null, onRecap: () -> Unit = {}) {
    Page(title = S.profile, back = S.listen, onBack = onBack) {
        Identity()

        SectionTitle(S.profileYourMusic)
        YourMusic(stats)
        Spacer(Modifier.height(12.dp))
        Group { SettingRow(S.recap, onClick = onRecap, divider = false) }
        Note(S.recapHint)

        if (cloud != null && login != null) {
            SectionTitle(S.account)
            AccountSection(cloud, login)
        }
    }
}

/** The big avatar, the photo buttons and the name, one above the other, as a phone holds them. */
@Composable
private fun Identity() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // The system photo picker: no storage permission, and the picture is copied in right away,
    // so nothing depends on keeping access to the original.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { runCatching { Avatars.import(context, uri, context.filesDir) }.getOrNull() }
                failed = saved == null
                if (saved != null) Me.newPicture(saved.absolutePath)
            } finally {
                busy = false
            }
        }
    }
    val pick = { if (!busy) launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = ScreenPadding).padding(top = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.tappable(pressed = 0.97f, onClick = pick)) { ProfileAvatar(112.dp) }
        Spacer(Modifier.height(20.dp))
        NameField()
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CapsuleButton(
                if (Me.avatar == null) S.profilePhotoChoose else S.profilePhotoChange,
                AppIcons.Image,
                primary = false,
                enabled = !busy,
                onClick = pick,
            )
            if (Me.avatar != null) {
                CapsuleButton(S.profilePhotoRemove, null, primary = false) {
                    val old = Me.avatar
                    Me.removePicture()
                    failed = false
                    // Only our own copy goes.
                    scope.launch(Dispatchers.IO) { old?.let(::File)?.takeIf { it.name == Avatars.FILE }?.delete() }
                }
            }
        }
        if (failed) {
            Spacer(Modifier.height(10.dp))
            Text(S.profilePhotoFailed, style = MaterialTheme.typography.bodySmall, color = Ink.TextMuted)
        }
    }
}

/** Your name, edited in place: a quiet well that brightens its edge while typing. */
@Composable
private fun NameField() {
    val focus = LocalFocusManager.current
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val border by animateColorAsState(if (focused) Ink.TextMuted else Ink.Hairline, Motion.quick(), label = "name-field")
    val shape = RoundedCornerShape(14.dp)
    val style = MaterialTheme.typography.titleMedium.copy(color = Ink.Text, textAlign = TextAlign.Center)
    Box(
        Modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(shape)
            .background(Ink.Raised)
            .border(1.dp, border, shape)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (Me.name.isEmpty()) {
            Text(S.profileNameHint, style = style.copy(color = Ink.TextMuted), modifier = Modifier.fillMaxWidth())
        }
        BasicTextField(
            value = Me.name,
            onValueChange = { Me.rename(nameInput(it)) },
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(Ink.Text),
            interactionSource = source,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** How much you listen, one big figure, and whom you play most. */
@Composable
private fun YourMusic(stats: Map<String, PlayStat>) {
    val summary = remember(stats) { listening(stats.values) }
    Group {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)) {
            Text(
                "${summary.listens}",
                style = MaterialTheme.typography.displaySmall.merge(Figures),
                color = Ink.Text,
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                S.profileListensWord(summary.listens),
                style = MaterialTheme.typography.bodyLarge,
                color = Ink.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.alignByBaseline(),
            )
        }
        HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = Ink.Hairline)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(S.profileTopArtists, style = MaterialTheme.typography.bodySmall, color = Ink.TextMuted)
            Spacer(Modifier.height(4.dp))
            if (summary.topArtists.isEmpty()) {
                Text(
                    S.profileNoListens,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.TextSecondary,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            } else {
                summary.topArtists.forEachIndexed { i, (artist, plays) ->
                    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${i + 1}",
                            style = MaterialTheme.typography.bodyMedium.merge(Figures),
                            color = Ink.TextMuted,
                            modifier = Modifier.width(24.dp),
                        )
                        Text(
                            artist,
                            style = MaterialTheme.typography.bodyLarge,
                            color = Ink.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                        )
                        Text(
                            "$plays ${S.profileListensWord(plays)}",
                            style = MaterialTheme.typography.bodySmall.merge(Figures),
                            color = Ink.TextMuted,
                        )
                    }
                }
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
