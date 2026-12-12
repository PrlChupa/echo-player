package dev.echo.player

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Why Echo failed last time, told on the next launch: its own crash with the stack trace, or a
 * crash or freeze the system recorded (Android 11+). Ordinary exits are not reported. Without a cable and adb that is
 * the only way to tell a bug in Echo from a phone that closes background apps.
 */
object ExitReport {
    private const val PREFS = "echo"
    private const val SEEN = "seenExitAt"

    private fun crashFile(context: Context) = File(context.filesDir, "crash.log")

    /** Keeps the stack trace of an uncaught exception for the next launch. */
    fun install(context: Context) {
        val file = crashFile(context)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
                file.writeText("${stamp(System.currentTimeMillis())} в потоке «${thread.name}»\n$trace")
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** The report about the last unexpected exit, once; null if there is nothing new to tell. */
    fun consume(context: Context): String? {
        val parts = mutableListOf<String>()
        val crash = crashFile(context)
        if (crash.exists()) {
            parts += "Сбой в Echo:\n" + crash.readText().lines().take(25).joinToString("\n")
            crash.delete()
        }
        systemReason(context)?.let { parts += it }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }

    private fun systemReason(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val am = context.getSystemService(ActivityManager::class.java) ?: return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getLong(SEEN, 0L)
        // Exits from before this version was installed are the update itself, not news.
        val installed = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        val exit = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 1) }
            .getOrNull()?.firstOrNull() ?: return null
        prefs.edit().putLong(SEEN, exit.timestamp).apply()
        if (exit.timestamp <= seen || exit.timestamp <= installed + 5_000) return null
        // Only failures are news. Swiping Echo out of recents, the battery manager or "Stop" are
        // the phone doing what it was asked; those go to the journal, not to a window.
        if (exit.reason !in FAILURES) {
            Journal.log("прошлый выход: ${reasonName(exit.reason)} (${exit.description.orEmpty()})")
            return null
        }

        val wasPlaying = exit.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
        return buildString {
            append("Как закрылась: ").append(reasonName(exit.reason)).append('\n')
            append("Когда: ").append(stamp(exit.timestamp)).append('\n')
            append("Состояние: ").append(
                when {
                    exit.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "на экране"
                    wasPlaying -> "играла музыка в фоне"
                    else -> "в фоне (важность ${exit.importance})"
                },
            )
            exit.description?.takeIf { it.isNotBlank() }?.let { append("\nПодробности: ").append(it) }
            append("\nКод: ").append(exit.reason).append(" / ").append(exit.status)
        }
    }

    private val FAILURES = setOf(
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_ANR,
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
    )

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "сбой в приложении"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "сбой в системной библиотеке"
        ApplicationExitInfo.REASON_ANR -> "приложение зависло"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "системе не хватило памяти"
        ApplicationExitInfo.REASON_SIGNALED -> "система остановила процесс"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "система сочла, что тратит много батареи"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "закрыто по запросу (очистка недавних, менеджер батареи или «Остановить»)"
        ApplicationExitInfo.REASON_USER_STOPPED -> "остановлено пользователем"
        ApplicationExitInfo.REASON_FREEZER -> "система заморозила приложение в фоне"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "закрылся нужный системный сервис"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "изменились разрешения"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "не удалось запуститься"
        else -> "другое"
    }

    private fun stamp(ms: Long) = SimpleDateFormat("dd.MM HH:mm:ss", Locale("ru")).format(Date(ms))
}
