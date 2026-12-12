package dev.echo.player

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A short diary of what the app went through (screen opened or closed, Back, player and service
 * events), kept on the phone so it can be copied from the app and sent: without a cable that is
 * the only way to see why the music stopped.
 */
object Journal {
    private const val MAX_BYTES = 48 * 1024
    private var file: File? = null
    private val time = SimpleDateFormat("dd.MM HH:mm:ss.SSS", Locale.ROOT)

    fun init(context: Context) {
        file = File(context.filesDir, "journal.log")
    }

    @Synchronized
    fun log(message: String) {
        val f = file ?: return
        runCatching {
            if (f.length() > MAX_BYTES) {
                // Keep the newer half.
                val text = f.readText()
                f.writeText(text.substring(text.length / 2).substringAfter('\n'))
            }
            f.appendText("${time.format(Date())}  $message\n")
        }
    }

    @Synchronized
    fun read(): String = runCatching { file?.readText() }.getOrNull().orEmpty()

    @Synchronized
    fun clear() {
        runCatching { file?.writeText("") }
    }
}
