package ua.antispam.whocalls

import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/**
 * Fetches `/nomer/<number>` from telefonnyjdovidnyk.com.ua.
 *
 * Deliberately low-footprint, because the site's terms forbid bulk automated collection:
 *  - one request per incoming call (a second only for the alternative Ukrainian number form,
 *    and only when the first one has no page, and one retry on a network error);
 *  - an honest User-Agent;
 *  - results are kept in memory for a few minutes only - nothing is written to disk;
 *  - the reCAPTCHA page the site serves for unknown numbers is never solved or bypassed.
 */
object LookupClient {
    private const val BASE = "https://www.telefonnyjdovidnyk.com.ua"
    private const val USER_AGENT = "AntiSpamAndroid/0.1 (personal caller-id app; one lookup per call)"
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 7_000
    private const val MAX_BODY_BYTES = 2_000_000
    private const val CACHE_TTL_MS = 10 * 60_000L

    internal class Page(val code: Int, val finalUrl: String, val body: String)

    private class Cached(val at: Long, val outcome: LookupOutcome)

    private val cache = HashMap<String, Cached>()

    /** Requests that are under way, by number (guarded by [cache]); a second asker joins the first one's answer. */
    private val inFlight = HashMap<String, CompletableFuture<LookupOutcome>>()

    fun urlFor(candidate: String) = "$BASE/nomer/$candidate"

    private fun hostAllowed(host: String) = host == "www.telefonnyjdovidnyk.com.ua" || host == "telefonnyjdovidnyk.com.ua"

    /**
     * Comments of page [page] (2, 3, ...) of a number that has several pages, or null when that page cannot be
     * read (network trouble, captcha, anything unexpected). One request; the caller paces the requests.
     */
    fun fetchCommentsPage(info: NumberInfo, page: Int): List<PageComment>? = fetchCommentsPage(info, page, ::fetchWithRetry)

    internal fun fetchCommentsPage(info: NumberInfo, page: Int, request: (String, Proxy?) -> Page): List<PageComment>? {
        if (page < 2 || info.url.isBlank()) return null
        val url = "${info.url}/p/$page"
        val fetched = try {
            request(url, LookupProxy.route())
        } catch (_: IOException) {
            return null
        }
        if (fetched.code != 200 || fetched.finalUrl.contains("/recaptcha/") || fetched.body.contains("ctrl-recaptcha")) return null
        return PageParser.parseComments(fetched.body)
    }

    /** True when [raw] was looked up moments ago and the answer is still in memory (no request will be made). */
    fun isCached(raw: String?): Boolean {
        val key = NumberNormalizer.candidates(raw).firstOrNull() ?: return false
        synchronized(cache) {
            val hit = cache[key] ?: return false
            return System.currentTimeMillis() - hit.at < CACHE_TTL_MS
        }
    }

    /**
     * Blocking; call from a background thread. A lookup of a number that is already being asked for (the screening
     * service gave up waiting, then the call card asks too) waits for that request instead of sending a second one.
     */
    fun lookup(raw: String?): LookupOutcome = lookup(raw) { lookupUncached(it) }

    internal fun lookup(raw: String?, fetchAll: (List<String>) -> LookupOutcome): LookupOutcome {
        val candidates = NumberNormalizer.candidates(raw)
        if (candidates.isEmpty()) return LookupOutcome.Failure(LookupOutcome.Failure.Reason.BAD_NUMBER, null)

        val key = candidates.first()
        val mine = CompletableFuture<LookupOutcome>()
        val running = synchronized(cache) {
            cache[key]?.let { if (System.currentTimeMillis() - it.at < CACHE_TTL_MS) return it.outcome }
            val other = inFlight[key]
            if (other == null) inFlight[key] = mine
            other
        }
        if (running != null) {
            return try {
                running.get()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, urlFor(key))
            } catch (_: ExecutionException) {
                LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, urlFor(key))
            }
        }

        try {
            val outcome = fetchAll(candidates)
            synchronized(cache) {
                if (outcome !is LookupOutcome.Failure) {
                    val now = System.currentTimeMillis()
                    cache.entries.removeAll { now - it.value.at >= CACHE_TTL_MS }
                    cache[key] = Cached(now, outcome)
                }
                inFlight.remove(key)
            }
            mine.complete(outcome)
            return outcome
        } catch (t: Throwable) {
            synchronized(cache) { inFlight.remove(key) }
            mine.completeExceptionally(t)
            throw t
        }
    }

    /** Forgets every remembered answer (tests). */
    internal fun clearCache() {
        synchronized(cache) { cache.clear() }
    }

    internal fun lookupUncached(candidates: List<String>, request: (String, Proxy?) -> Page = ::fetchWithRetry): LookupOutcome {
        val proxy = try { LookupProxy.route() } catch (_: IOException) {
            return LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, urlFor(candidates.first()))
        }
        for (candidate in candidates) {
            val url = urlFor(candidate)
            val page = try {
                request(url, proxy)
            } catch (e: IOException) {
                return LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, url)
            }
            when {
                // The site has banned this address: say so plainly and stop (never try to get round it).
                isBanPage(page.body) -> return LookupOutcome.Failure(LookupOutcome.Failure.Reason.BANNED, url, page.code)
                page.code == 403 || page.code == 429 || page.code == 503 ->
                    return LookupOutcome.Failure(LookupOutcome.Failure.Reason.RATE_LIMITED, url, page.code)
                // Unknown number: the site redirects to a reCAPTCHA form. We do not touch it.
                page.code == 200 && (page.finalUrl.contains("/recaptcha/") || page.body.contains("ctrl-recaptcha")) -> continue
                page.code == 200 -> {
                    val info = PageParser.parse(page.body, url)
                        ?: return LookupOutcome.Failure(LookupOutcome.Failure.Reason.PARSE_ERROR, url)
                    return LookupOutcome.Found(info)
                }
                page.code == 404 -> continue
                else -> return LookupOutcome.Failure(LookupOutcome.Failure.Reason.HTTP_ERROR, url, page.code)
            }
        }
        return LookupOutcome.NotFound(urlFor(candidates.first()))
    }

    /** The site's "Your IP address is banned" page (served with any status code). */
    internal fun isBanPage(body: String): Boolean = body.contains("IP address is banned", ignoreCase = true)

    private fun fetchWithRetry(url: String, proxy: Proxy?): Page {
        if (UpdateChecker.networkBlocked) throw IOException("Network is blocked in unit tests")
        return fetchNetworkWithRetry(url, proxy)
    }

    /** Also used explicitly by the live integration tests, without enabling the network for other tests. */
    internal fun fetchNetworkWithRetry(url: String, proxy: Proxy?): Page {
        return try {
            fetch(url, proxy)
        } catch (e: IOException) {
            if (e is SafeHttp.UntrustedUrl || Thread.currentThread().isInterrupted) throw e
            try { Thread.sleep(400) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Lookup cancelled")
            }
            fetch(url, proxy)
        }
    }

    private fun fetch(url: String, proxy: Proxy?): Page {
        val conn = SafeHttp.open(url, ::hostAllowed, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS,
            mapOf("User-Agent" to USER_AGENT, "Accept" to "text/html", "Accept-Language" to "uk-UA,uk;q=0.9"),
            connector = { LookupProxy.open(it, proxy) })
        try {
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = stream?.use { SafeHttp.readText(it, MAX_BODY_BYTES) }.orEmpty()
            return Page(code, conn.url.toString(), body)
        } finally {
            conn.disconnect()
        }
    }

}
