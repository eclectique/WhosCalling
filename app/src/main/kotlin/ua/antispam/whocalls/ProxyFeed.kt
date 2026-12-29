package ua.antispam.whocalls

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

internal object ProxyFeed {
    const val HOUR_MS = 60 * 60_000L
    const val MAX_BYTES = 64 * 1024
    private val refreshLock = Any()
    data class Http(val code: Int, val body: String, val etag: String = "")
    enum class Result { UPDATED, UNCHANGED, NOT_DUE, FAILED, CANCELLED, STALE }

    /** Public GitHub files only. No credentials, query strings, redirects, or arbitrary download hosts. */
    fun sourceUrl(raw: String): String? {
        val uri = try { URI(raw.trim()) } catch (_: Exception) { return null }
        if (uri.scheme != "https" || uri.port !in listOf(-1, 443) || uri.userInfo != null || uri.query != null || uri.fragment != null) return null
        val path = uri.rawPath.orEmpty()
        if (path.any { it !in "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._-/" }) return null
        val parts = path.removePrefix("/").split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return when (uri.host) {
            "raw.githubusercontent.com" -> if (parts.size >= 4) "https://raw.githubusercontent.com/${parts.joinToString("/")}" else null
            "github.com" -> if (parts.size >= 5 && parts[2] in listOf("blob", "raw"))
                "https://raw.githubusercontent.com/${(parts.take(2) + parts.drop(3)).joinToString("/")}" else null
            else -> null
        }
    }

    fun readBody(input: InputStream, cancelled: () -> Boolean = { false }): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        val deadline = System.nanoTime() + 15_000_000_000L
        while (true) {
            if (cancelled() || Thread.currentThread().isInterrupted || System.nanoTime() > deadline) throw IOException("Cancelled or timed out")
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > MAX_BYTES) throw IOException("Proxy list too large")
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun fetch(url: String, etag: String, cancelled: () -> Boolean): Http {
        if (UpdateChecker.networkBlocked) throw IOException("Network is blocked in unit tests")
        val conn = URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            conn.connectTimeout = 5_000
            conn.readTimeout = 5_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "AntiSpamAndroid (proxy list update)")
            conn.setRequestProperty("Accept", "text/plain")
            if (etag.isNotEmpty()) conn.setRequestProperty("If-None-Match", etag)
            val code = conn.responseCode
            val body = if (code == 200) conn.inputStream.use { readBody(it, cancelled) } else ""
            return Http(code, body, conn.getHeaderField("ETag").orEmpty().take(256))
        } finally { conn.disconnect() }
    }

    /** Old addresses survive all errors. A changed setting or stopped job cannot accept an old response. */
    fun refresh(
        context: Context,
        force: Boolean = false,
        now: Long = System.currentTimeMillis(),
        cancelled: () -> Boolean = { false },
        request: (String, String) -> Http = { url, etag -> fetch(url, etag, cancelled) },
    ): Result = synchronized(refreshLock) {
        if (cancelled()) return Result.CANCELLED
        val state = LookupProxy.beginRefresh(context, now, force) ?: return Result.NOT_DUE
        var entries: List<ProxyEndpoint>? = null
        var etag: String? = null
        var error = ""
        var result = Result.FAILED
        try {
            val http = request(state.config.source, state.etag)
            when (http.code) {
                200 -> {
                    entries = LookupProxy.parseList(http.body, publicOnly = true)?.takeIf { it.isNotEmpty() }
                    if (entries == null) error = "invalid_list" else { etag = http.etag; result = Result.UPDATED }
                }
                304 -> if (LookupProxy.remote(context).isNotEmpty()) result = Result.UNCHANGED else error = "empty_cache"
                else -> error = "http_${http.code}"
            }
        } catch (_: Exception) { error = "connection" }
        if (cancelled() || Thread.currentThread().isInterrupted) return Result.CANCELLED
        if (!LookupProxy.finishRefresh(context, state, now, entries, etag, error)) return Result.STALE
        result
    }
}

internal object ProxyScheduler {
    const val JOB_ID = 4_712
    fun sync(context: Context) {
        val app = context.applicationContext
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        val c = LookupProxy.config(app)
        if (!c.enabled || !c.autoRefresh || c.source.isEmpty()) { scheduler.cancel(JOB_ID); return }
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(app, ProxyRefreshService::class.java))
            .setPeriodic(ProxyFeed.HOUR_MS)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true).build()
        try { scheduler.schedule(job) } catch (_: Exception) { /* Try again when the app opens. */ }
    }
}

/** Inexact hourly job; Android may defer it in Doze or while offline. */
class ProxyRefreshService : JobService() {
    private class Work(val stopped: AtomicBoolean = AtomicBoolean(false), var thread: Thread? = null)
    private val jobs = HashMap<Int, Work>()
    override fun onStartJob(params: JobParameters): Boolean {
        val work = Work()
        jobs.put(params.jobId, work)?.let { it.stopped.set(true); it.thread?.interrupt() }
        work.thread = Thread {
            try { ProxyFeed.refresh(applicationContext, cancelled = { work.stopped.get() }) }
            finally { android.os.Handler(mainLooper).post {
                if (jobs[params.jobId] === work) { jobs.remove(params.jobId); jobFinished(params, false) }
            } }
        }.apply { isDaemon = true; start() }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.let { it.stopped.set(true); it.thread?.interrupt() }
        return true
    }
}
