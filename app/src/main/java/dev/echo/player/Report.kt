package dev.echo.player

import android.content.Context
import android.os.Build
import dev.echo.player.ui.Ink
import dev.echo.player.ui.Lang
import dev.echo.player.ui.S
import java.net.URLEncoder

/** Where problem reports go: a new issue in the public repository, filled in by Echo. */
const val ISSUES_URL = "https://github.com/PrlChupa/echo-player/issues/new"

/** Every published version, with its APK. */
const val RELEASES_URL = "https://github.com/PrlChupa/echo-player/releases"

/** The developer's Telegram: reports can go straight to a chat with him. */
const val TELEGRAM_USER = "TomiRoba"

/** What a report tells about this Echo and this phone; nothing personal. */
data class Diagnostics(
    val version: String,
    val device: String,
    val android: String,
    val language: String,
    val theme: String,
    val playerError: String?,
    val log: List<String>,
    val crash: String?,
) {
    /** A short code for the report, the same for the same version and the same troubles. */
    val code: String
        get() {
            val seed = listOf(version, playerError.orEmpty(), crash?.lineSequence()?.drop(1)?.firstOrNull().orEmpty()).joinToString("|")
            return "E-" + "%06X".format(seed.hashCode() and 0xFFFFFF)
        }

    /** The facts, one per line, as shown under "what else goes into the report". */
    fun facts(): List<String> = buildList {
        add("${S.reportCode}: $code")
        add("Echo $version")
        add("$device · $android")
        add("${S.language}: $language, ${S.theme}: $theme")
        if (playerError != null) add("${S.lastError}: $playerError")
    }

    fun asText(log: List<String> = this.log, crash: String? = this.crash): String = buildString {
        facts().forEach { appendLine("- $it") }
        if (log.isNotEmpty() || crash != null) {
            appendLine()
            appendLine("```")
            log.forEach { appendLine(it) }
            if (crash != null) {
                if (log.isNotEmpty()) appendLine()
                appendLine(crash)
            }
            appendLine("```")
        }
    }.trimEnd()

    companion object {
        fun collect(context: Context, playerError: String?, crash: String?): Diagnostics = Diagnostics(
            version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty(),
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            android = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            language = Lang.current.code,
            theme = Ink.mode.name,
            playerError = playerError,
            log = Journal.read().lines().filter { it.isNotBlank() }.takeLast(30),
            crash = crash,
        )
    }
}

/** Fits the report into [maxLength] by dropping the oldest log lines first, then the crash. */
private fun fit(maxLength: Int, diagnostics: Diagnostics, build: (List<String>, String?) -> String): String {
    var log = diagnostics.log
    var crash = diagnostics.crash
    var text = build(log, crash)
    while (text.length > maxLength) {
        when {
            log.isNotEmpty() -> log = log.drop(1)
            crash != null -> crash = null
            else -> return text.take(maxLength - 1) + "…"
        }
        text = build(log, crash)
    }
    return text
}

/** The whole report, as it goes to GitHub or the clipboard. */
fun reportBody(description: String, diagnostics: Diagnostics, withScreenshot: Boolean, maxLength: Int = Int.MAX_VALUE): String =
    fit(maxLength, diagnostics) { log, crash ->
        buildString {
            appendLine("### ${S.whatHappened}")
            appendLine(description.trim().ifEmpty { "—" })
            appendLine()
            if (withScreenshot) {
                appendLine("### ${S.screenshot}")
                appendLine(S.attachHere)
                appendLine()
            }
            appendLine("### ${S.details}")
            append(diagnostics.asText(log, crash))
        }
    }

/** The title: the start of the description, or a plain one with the version. */
fun reportTitle(description: String, version: String): String {
    val first = description.trim().lineSequence().firstOrNull().orEmpty().trim()
    return when {
        first.isEmpty() -> "${S.problemIn} Echo $version (Android)"
        first.length <= 70 -> first
        else -> first.take(67).trimEnd() + "…"
    }
}

/**
 * The report as a Telegram message: plain text, no Markdown, under Telegram's 4096 characters.
 * A long log loses its oldest lines first, so the words and the newest errors stay.
 */
fun telegramText(description: String, diagnostics: Diagnostics, maxLength: Int = 3_500): String =
    fit(maxLength, diagnostics) { log, crash ->
        buildString {
            appendLine("${S.problemIn} Echo ${diagnostics.version} (Android)")
            appendLine()
            appendLine(description.trim().ifEmpty { "—" })
            appendLine()
            diagnostics.facts().forEach { appendLine(it) }
            if (log.isNotEmpty() || crash != null) {
                appendLine()
                log.forEach { appendLine(it) }
                crash?.let { if (log.isNotEmpty()) appendLine(); appendLine(it) }
            }
        }.trimEnd()
    }

private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

/** A link that opens the chat with the developer, the message already typed. */
fun telegramUrl(text: String): String = "https://t.me/$TELEGRAM_USER?text=" + encode(text)

/** A link to a new GitHub issue with the title and the report filled in. */
fun issueUrl(title: String, body: String): String = "$ISSUES_URL?title=${encode(title)}&body=${encode(body)}"
