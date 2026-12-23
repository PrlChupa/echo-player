package dev.echo.player.sync

import dev.echo.player.ui.S
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.net.URLDecoder

/**
 * Where a sign-in waits for the browser: the PKCE verifier made before it went. Kept outside the
 * process, because the phone may close Echo while the listener is on GitHub's page or in the mail.
 */
interface PendingLogin {
    var verifier: String?
}

/**
 * Signing in on the phone: the browser does the signing in (GitHub's page, or the link in the
 * mail), then opens [REDIRECT], which brings Echo back with the code. That address must be listed
 * in Supabase → Authentication → URL Configuration.
 */
class Login(
    private val cloud: CloudSync,
    private val supabase: Supabase,
    private val scope: CoroutineScope,
    private val pending: PendingLogin,
    private val browse: (String) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    sealed interface Step {
        data object Idle : Step
        /** Waiting for the listener to finish on GitHub's page. */
        data object InBrowser : Step
        /** The link is in the mail, waiting for it to be opened. */
        data class LinkSent(val email: String) : Step
        data object Finishing : Step
        data class Failed(val reason: String) : Step
    }

    private val _step = MutableStateFlow<Step>(Step.Idle)
    val step: StateFlow<Step> = _step.asStateFlow()
    private var job: Job? = null

    fun withGitHub() = begin { challenge ->
        browse(supabase.authorizeUrl("github", REDIRECT, challenge))
        Step.InBrowser
    }

    fun withEmail(email: String) = begin { challenge ->
        supabase.sendMagicLink(email, REDIRECT, challenge)
        Step.LinkSent(email.trim())
    }

    fun cancel() {
        job?.cancel()
        job = null
        pending.verifier = null
        _step.value = Step.Idle
    }

    /**
     * Finishes a sign-in when [uri] is the browser coming back to [REDIRECT]. Returns false for
     * any other address, so the caller can leave it alone.
     */
    fun handle(uri: String): Boolean {
        val answer = callbackParams(uri) ?: return false
        run {
            val verifier = pending.verifier
            // One answer per sign-in, whatever it says: a code works once, so does a link.
            pending.verifier = null
            answer["error_description"]?.let { throw LoginRefused(it) }
            val code = answer["code"] ?: throw LoginRefused(answer["error"] ?: "no code")
            // An old link, or one already used: the sign-in it belonged to is over.
            if (verifier == null) throw LoginRefused(S.loginStale)
            _step.value = Step.Finishing
            cloud.signIn(code, verifier)
        }
        return true
    }

    private fun begin(first: suspend (challenge: String) -> Step) {
        run {
            val verifier = Pkce.verifier()
            // Kept before the browser opens, so the answer can't come back to nobody.
            pending.verifier = verifier
            val next = first(Pkce.challenge(verifier))
            // The request can't be interrupted: another sign-in may have started while it was running.
            currentCoroutineContext().ensureActive()
            _step.value = next
        }
    }

    /** Runs [block] in the background; whatever goes wrong ends up as [Step.Failed], never as a crash. */
    private fun run(block: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch(io) {
            try {
                block()
                if (_step.value == Step.Finishing) _step.value = Step.Idle
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Failed after it was cancelled: what is on screen belongs to the next sign-in.
                ensureActive()
                onError(e)
                _step.value = Step.Failed(
                    when (e) {
                        is LoginRefused -> e.message ?: ""
                        is CloudException -> e.message ?: ""
                        is java.io.IOException -> S.noConnection
                        else -> e.message ?: e.toString()
                    },
                )
            }
        }
    }

    /** Called with every failure, for the problem report's log. */
    var onError: (Throwable) -> Unit = {}

    private class LoginRefused(message: String) : Exception(message)

    companion object {
        /** Where the browser sends the listener back: opens Echo (see the manifest). */
        const val REDIRECT = "dev.echo.player://auth-callback"

        /**
         * The answer in a return address: `?code=…` after a sign-in, or `error`/`error_description`
         * after a refusal (in the query or after `#`, depending on where Supabase stopped).
         * Null if [uri] isn't Echo's return address at all.
         */
        fun callbackParams(uri: String): Map<String, String>? {
            val target = uri.substringBefore('?').substringBefore('#')
            if (!target.trimEnd('/').equals(REDIRECT, ignoreCase = true)) return null
            val query = uri.substringAfter('?', "").substringBefore('#')
            val fragment = uri.substringAfter('#', "")
            return (fragment.split('&') + query.split('&')) // the query wins a tie
                .filter { '=' in it }
                .associate { decode(it.substringBefore('=')) to decode(it.substringAfter('=')) }
        }

        // The (String, Charset) overload needs Android 13; this one works everywhere.
        // Any page can open this address, so a broken "%" in it is taken as it is instead of crashing.
        private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
    }
}
