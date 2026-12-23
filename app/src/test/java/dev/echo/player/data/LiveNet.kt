package dev.echo.player.data

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * For the tests that ask real services: tells "the service refused" from "Echo broke".
 *
 * Every answer passes through [http], also those whose failure the app swallows. When a test fails
 * and one of its [services] had turned us away (no connection, 403, 429, 5xx, "too many requests"),
 * the test is skipped and says who refused. When everybody answered, the failure stands: then it is
 * our parsing. A refusal is forgotten once the same address answers, so a retry that went through
 * excuses nothing.
 *
 * Skipping can't tell a blocked address from requests YouTube no longer likes: with
 * ECHO_LIVE=strict (before a release, say) refusals fail too.
 */
class LiveNet(private vararg val services: String) : TestRule {

    override fun apply(base: Statement, description: Description) = object : Statement() {
        override fun evaluate() {
            refusals.clear()
            try {
                base.evaluate()
            } catch (e: AssumptionViolatedException) {
                throw e
            } catch (e: Throwable) {
                val why = excuse(e, services.toList(), refusals) ?: throw e
                if (System.getenv("ECHO_LIVE") == "strict") throw e
                println("SKIPPED ${description.methodName}: $why; the test said: $e")
                throw AssumptionViolatedException("refused, not checked: $why", e)
            }
        }
    }

    companion object {
        /** Address without the query → why it turned us away the last time it was asked. */
        private val refusals = ConcurrentHashMap<String, String>()

        val http: OkHttpClient = OkHttpClient.Builder().addInterceptor(watching(refusals)).build()

        internal fun watching(refusals: MutableMap<String, String>) = Interceptor { chain ->
            val url = chain.request().url
            // googlevideo.com has a server name of its own for every link.
            val host = if (url.host.endsWith(".googlevideo.com")) "googlevideo.com" else url.host
            val address = host + url.encodedPath
            val response = try {
                chain.proceed(chain.request())
            } catch (e: IOException) {
                refusals[address] = "$address: $e"
                throw e
            }
            val why = refusal(response)
            if (why == null) refusals.remove(address) else refusals[address] = "$address: $why"
            response
        }

        private fun refusal(response: Response): String? {
            val code = response.code
            if (code == 403 || code == 429 || code == 451 || code >= 500) return "HTTP $code"
            val host = response.request.url.host
            // These two say it with 200 OK.
            if (host.endsWith("deezer.com") || host.endsWith("music.163.com")) {
                val start = response.peekBody(300).string()
                val said = Regex("\"code\":\\s*(-?\\d+)").find(start)?.groupValues?.get(1)?.toInt()
                val busy = if (host.endsWith("deezer.com")) "\"error\"" in start && said in setOf(4, 700) else said in setOf(405, -447, -460, -462)
                if (busy) return "busy, code $said"
            }
            return null
        }

        /** Why [failure] isn't Echo's fault, null when it is. */
        internal fun excuse(failure: Throwable, services: List<String>, refusals: Map<String, String>): String? {
            val causes = generateSequence(failure) { it.cause }.take(10)
            causes.firstOrNull { it is ReCaptchaException || it.javaClass.simpleName == "SignInConfirmNotBotException" }?.let { return "$it" }
            return refusals.entries.firstOrNull { (address, _) ->
                val host = address.substringBefore('/')
                // YouTube Music isn't available everywhere, and Echo does without it.
                host != "music.youtube.com" && services.any { host == it || host.endsWith(".$it") }
            }?.value
        }

        val YOUTUBE = arrayOf("youtube.com", "googleapis.com", "googlevideo.com")
    }
}
