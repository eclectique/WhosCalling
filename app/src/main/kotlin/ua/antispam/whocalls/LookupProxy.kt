package ua.antispam.whocalls

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL

/** HTTP CONNECT proxies. Numeric addresses only: parsing never resolves an untrusted hostname. */
internal data class ProxyEndpoint(val host: String, val port: Int) {
    override fun toString(): String = if (':' in host) "http://[$host]:$port" else "http://$host:$port"
    fun asProxy(): Proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))

    companion object {
        fun parse(raw: String, publicOnly: Boolean = false): ProxyEndpoint? {
            val text = raw.trim()
            if (text.length > 100 || text.any { it.isWhitespace() || it == '%' }) return null
            val uri = try { URI(if ("://" in text) text else "http://$text") } catch (_: Exception) { return null }
            if (uri.scheme != "http" || uri.userInfo != null || uri.query != null || uri.fragment != null ||
                uri.path.orEmpty() !in listOf("", "/") || uri.port !in 1..65535) return null
            val host = uri.host?.removeSurrounding("[", "]") ?: return null
            if (':' in host) {
                if (host.any { it !in "0123456789abcdefABCDEF:" }) return null
            } else {
                val parts = host.split('.')
                if (parts.size != 4 || parts.any { p -> p.isEmpty() || p.any { it !in '0'..'9' } ||
                        (p.length > 1 && p[0] == '0') || p.toIntOrNull() !in 0..255 }) return null
            }
            val address = try { InetAddress.getByName(host) } catch (_: Exception) { return null }
            if (address.isAnyLocalAddress || address.isMulticastAddress) return null
            val bytes = address.address.map { it.toInt() and 0xff }
            if (publicOnly && (address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress ||
                    (bytes.size == 16 && (bytes[0] and 0xe0) != 0x20) ||
                    (bytes.size == 4 && (bytes[0] == 0 || bytes[0] >= 224 ||
                        (bytes[0] == 100 && bytes[1] in 64..127) || (bytes[0] == 198 && bytes[1] in 18..19))))) return null
            return ProxyEndpoint(address.hostAddress ?: return null, uri.port)
        }
    }
}

internal data class ProxyConfig(
    val enabled: Boolean = false,
    val manual: List<ProxyEndpoint> = emptyList(),
    val rotate: Boolean = false,
    val autoRefresh: Boolean = false,
    val source: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("enabled", enabled).put("manual", JSONArray(manual.map { it.toString() }))
        .put("rotate", rotate).put("autoRefresh", autoRefresh).put("source", source)

    companion object {
        fun fromJson(o: JSONObject): ProxyConfig? {
            if (listOf("enabled", "rotate", "autoRefresh").any { o.opt(it) !is Boolean } || o.opt("source") !is String) return null
            val entries = o.optJSONArray("manual") ?: return null
            if (entries.length() > LookupProxy.MAX_ENTRIES) return null
            val manual = (0 until entries.length()).map { i ->
                ProxyEndpoint.parse(entries.opt(i) as? String ?: return null) ?: return null
            }.distinct()
            val source = o.getString("source")
            val normalized = if (source.isBlank()) "" else ProxyFeed.sourceUrl(source) ?: return null
            if (o.getBoolean("autoRefresh") && normalized.isEmpty()) return null
            return ProxyConfig(o.getBoolean("enabled"), manual, o.getBoolean("rotate"), o.getBoolean("autoRefresh"), normalized)
        }
    }
}

/** No global ProxySelector / JVM properties: only caller-ID requests use this route. */
internal object LookupProxy {
    const val MAX_ENTRIES = 100
    private const val PREFS = "lookup_proxy"
    private val lock = Any()
    private var storedPrefs: SharedPreferences? = null
    private var cursor = 0

    fun initialize(context: Context) = synchronized(lock) { storedPrefs = prefs(context) }
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun config(context: Context): ProxyConfig = config(prefs(context))
    private fun config(prefs: SharedPreferences): ProxyConfig = try {
        ProxyConfig.fromJson(JSONObject(prefs.getString("config", "{}").orEmpty())) ?: ProxyConfig()
    } catch (_: Exception) { ProxyConfig() }

    fun save(context: Context, config: ProxyConfig) {
        require(ProxyConfig.fromJson(config.toJson()) == config)
        synchronized(lock) {
            val p = prefs(context)
            val old = this.config(context)
            val edit = p.edit().putString("config", config.toJson().toString())
                .putLong("generation", p.getLong("generation", 0) + 1)
            if (old.source != config.source) edit.remove("remote").remove("etag").remove("attempt").remove("success").remove("error")
            edit.apply()
            storedPrefs = p
            cursor = 0
        }
        ProxyScheduler.sync(context)
    }

    /** Strict, bounded list: a malformed download never silently replaces a good list. */
    fun parseList(text: String, publicOnly: Boolean = false): List<ProxyEndpoint>? {
        if (text.length > ProxyFeed.MAX_BYTES) return null
        val result = linkedSetOf<ProxyEndpoint>()
        var count = 0
        for (raw in text.removePrefix(0xFEFF.toChar().toString()).lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith('#')) continue
            if (++count > MAX_ENTRIES) return null
            result += ProxyEndpoint.parse(line, publicOnly) ?: return null
        }
        return result.toList()
    }

    fun remote(context: Context): List<ProxyEndpoint> = remote(prefs(context))
    private fun remote(prefs: SharedPreferences): List<ProxyEndpoint> =
        parseList(prefs.getString("remote", "").orEmpty(), publicOnly = true).orEmpty()

    fun endpoints(context: Context): List<ProxyEndpoint> = (config(context).manual + remote(context)).distinct()

    /** Snapshot once per lookup; retries and alternative number forms stay on this same address. */
    fun route(): Proxy? = synchronized(lock) {
        val prefs = storedPrefs ?: return null
        val c = config(prefs)
        if (!c.enabled) return null
        val entries = (c.manual + remote(prefs)).distinct()
        if (entries.isEmpty()) throw IOException("No proxy configured")
        val index = if (c.rotate) cursor++.mod(entries.size) else 0
        entries[index].asProxy()
    }

    fun open(url: URL, proxy: Proxy?): HttpURLConnection =
        (if (proxy == null) url.openConnection() else url.openConnection(proxy)) as HttpURLConnection

    data class FeedState(val config: ProxyConfig, val generation: Long, val etag: String)

    fun beginRefresh(context: Context, now: Long, force: Boolean): FeedState? = synchronized(lock) {
        val c = config(context)
        if (!c.enabled || (!c.autoRefresh && !force) || c.source.isEmpty()) return null
        val p = prefs(context)
        val last = p.getLong("attempt", 0)
        if (!force && last != 0L && now >= last && now - last < ProxyFeed.HOUR_MS) return null
        p.edit().putLong("attempt", now).apply()
        FeedState(c, p.getLong("generation", 0), p.getString("etag", "").orEmpty())
    }

    fun finishRefresh(context: Context, state: FeedState, now: Long, entries: List<ProxyEndpoint>?, etag: String?, error: String): Boolean = synchronized(lock) {
        val p = prefs(context)
        if (state.generation != p.getLong("generation", 0)) return false
        val edit = p.edit().putString("error", error)
        if (error.isEmpty()) {
            edit.putLong("success", now)
            if (entries != null) edit.putString("remote", entries.joinToString("\n"))
            if (etag != null) edit.putString("etag", etag)
        }
        edit.apply()
        true
    }

    fun lastSuccess(context: Context): Long = prefs(context).getLong("success", 0)
    fun lastError(context: Context): String = prefs(context).getString("error", "").orEmpty()
}
