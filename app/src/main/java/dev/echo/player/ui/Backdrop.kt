package dev.echo.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.echo.player.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** The picture behind the app: a file in app storage, or null for plain. Saved by [Settings]. */
object BackdropImage {
    var path by mutableStateOf<String?>(null)

    /** Bumped when a new picture replaces one with the same name (backdrop.jpg over backdrop.jpg). */
    internal var revision by mutableIntStateOf(0)
}

/** Keeping the chosen picture in app storage, as backdrop.jpg, one at a time. */
internal object BackdropFiles {
    /**
     * Writes a new backdrop into [dir] with [write], removing the previous one. Returns the file.
     * Through a temporary file first: if writing fails, the current picture is left as it was.
     */
    fun install(dir: File, ext: String = "jpg", write: (OutputStream) -> Unit): File {
        dir.mkdirs()
        val temp = File(dir, "backdrop.tmp")
        try {
            temp.outputStream().use(write)
            clear(dir)
            val target = File(dir, "backdrop.$ext")
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
            }
            return target
        } finally {
            temp.delete()
        }
    }

    /** Deletes every backdrop.* in [dir]. */
    fun clear(dir: File) {
        dir.listFiles { f -> f.isFile && f.nameWithoutExtension == "backdrop" && f.extension != "tmp" }
            ?.forEach { it.delete() }
    }
}

/** How big a picture is kept: pure arithmetic, so it can be checked without a phone. */
internal object BackdropSize {
    /**
     * Long side, in pixels: a little more than a phone screen's, so a center crop stays sharp;
     * a 48 MP photo would be twenty times the memory for nothing.
     */
    const val MAX_SIDE = 2560

    /** [w]×[h] shrunk to fit [maxSide] on the long side, keeping the shape; small pictures stay as they are. */
    fun fit(w: Int, h: Int, maxSide: Int = MAX_SIDE): Pair<Int, Int> {
        val scale = minOf(1f, maxSide.toFloat() / max(w, h))
        return max(1, (w * scale).roundToInt()) to max(1, (h * scale).roundToInt())
    }

    /** The largest power of two that still decodes at least [maxSide] on the long side: cheap first step down. */
    fun sampleSize(w: Int, h: Int, maxSide: Int = MAX_SIDE): Int {
        var sample = 1
        while (max(w, h) / (sample * 2) >= maxSide) sample *= 2
        return sample
    }
}

/** Decoded pictures, once per file: only the last one is kept, it's a few megabytes. */
internal object BackdropDecoder {
    private var cached: Pair<String, ImageBitmap>? = null

    private fun keyOf(file: File) = "${file.absolutePath}|${file.lastModified()}|${file.length()}"

    /** What's already decoded for [path], without waiting. */
    @Synchronized
    fun peek(path: String?): ImageBitmap? {
        if (path == null) return null
        val c = cached ?: return null
        return c.second.takeIf { c.first == keyOf(File(path)) }
    }

    /** Decodes [path], or gives the copy from last time. Slow: call off the main thread. */
    fun load(path: String?): ImageBitmap? {
        if (path == null) return null
        peek(path)?.let { return it }
        val file = File(path)
        if (!file.isFile) return null
        // Stored already shrunk and upright (see [prepare]), so a plain decode is enough.
        val bitmap = runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull() ?: return null
        bitmap.prepareToDraw()
        return bitmap.asImageBitmap().also { remember(file, it) }
    }

    @Synchronized
    fun remember(file: File, bitmap: ImageBitmap) {
        cached = keyOf(file) to bitmap
    }

    @Synchronized
    fun forget() {
        cached = null
    }

    /**
     * The picture behind [uri], upright and no larger than [BackdropSize.MAX_SIDE]; null if it
     * can't be read or isn't a picture. Slow: call off the main thread.
     */
    fun prepare(context: Context, uri: Uri): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ImageDecoder turns camera photos upright by their EXIF by itself.
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val (w, h) = BackdropSize.fit(info.size.width, info.size.height)
                decoder.setTargetSize(w, h)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            prepareOld(context, uri)
        }
    }.getOrNull()

    /** Android 8 and 8.1: sampled decode, exact scale, then the EXIF turn by hand. */
    private fun prepareOld(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply { inSampleSize = BackdropSize.sampleSize(bounds.outWidth, bounds.outHeight) }
        var bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val (w, h) = BackdropSize.fit(bitmap.width, bitmap.height)
        if (w != bitmap.width || h != bitmap.height) bitmap = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val degrees = runCatching {
            resolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        }.getOrNull() ?: 0f
        if (degrees != 0f) {
            bitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
        }
        return bitmap
    }
}

/** The decoded picture for the current choice; null while decoding, when plain, or if the file is gone. */
@Composable
private fun backdropBitmap(): State<ImageBitmap?> {
    val path = BackdropImage.path
    val revision = BackdropImage.revision
    return produceState(BackdropDecoder.peek(path), path, revision) {
        value = BackdropDecoder.peek(path) ?: withContext(Dispatchers.IO) { BackdropDecoder.load(path) }
    }
}

/**
 * Your own picture, if you chose one in Settings, filling the space center-cropped, with a veil in
 * the theme's color so text reads on any photo. Its own layer: drawn once, then scrolling over it
 * reuses the drawing instead of scaling a big bitmap every frame. Without a picture, the living scene
 * of a colour theme (see Scenery.kt), unless something opaque hides this [layer]. Nothing at all when plain.
 */
@Composable
fun Backdrop(layer: SceneLayer, modifier: Modifier = Modifier) {
    Scene(layer, modifier.fillMaxSize())
    val bitmap by backdropBitmap()
    val veil = Ink.palette.pictureVeil
    Crossfade(bitmap, modifier.fillMaxSize(), animationSpec = tween(450), label = "backdrop") { picture ->
        if (picture != null) {
            Box(Modifier.fillMaxSize().graphicsLayer()) {
                // In color, as on the desktop: the picture is yours; the veil keeps Echo's own colours.
                Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(veil))
            }
        }
    }
}

/** The Settings row: choose a picture from the gallery, or go back to plain. */
@Composable
fun BackdropRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val bitmap by backdropBitmap()
    val path = BackdropImage.path
    // The system photo picker: no storage permission, and the picture is copied in right away,
    // so nothing depends on keeping access to the original.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                val installed = withContext(Dispatchers.IO) {
                    // Decode first: something that isn't a picture leaves the current one alone.
                    val picture = BackdropDecoder.prepare(context, uri) ?: return@withContext null
                    val dir = File(context.filesDir, "backdrop")
                    BackdropFiles.install(dir) { out -> picture.compress(Bitmap.CompressFormat.JPEG, 90, out) }
                        .also { BackdropDecoder.remember(it, picture.asImageBitmap()) }
                }
                if (installed != null) {
                    BackdropImage.revision++
                    Settings.setBackdrop(context, installed.absolutePath)
                }
            } catch (_: Exception) {
                // Couldn't copy (storage full): nothing changes.
            } finally {
                busy = false
            }
        }
    }
    Row(
        Modifier.padding(horizontal = ScreenPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        bitmap?.let {
            val shape = RoundedCornerShape(8.dp)
            // Shaped like the phone, since that's how it will be cropped.
            Image(
                it,
                null,
                Modifier.size(40.dp, 64.dp).clip(shape).border(0.75.dp, Ink.Hairline, shape),
                contentScale = ContentScale.Crop,
            )
        }
        CapsuleButton(S.backdropChoose, if (path == null) AppIcons.Image else null, primary = false, enabled = !busy) {
            pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        if (path != null) {
            CapsuleButton(S.backdropRemove, null, primary = false) {
                Settings.setBackdrop(context, null)
                BackdropDecoder.forget()
                scope.launch(Dispatchers.IO) {
                    try {
                        BackdropFiles.clear(File(context.filesDir, "backdrop"))
                    } catch (_: Exception) {
                        // Left on disk: harmless, the next picture replaces it.
                    }
                }
            }
        }
    }
}
