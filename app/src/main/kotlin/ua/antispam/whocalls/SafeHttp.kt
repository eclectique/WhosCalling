package ua.antispam.whocalls

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Validate every hop before opening it, including HTTPS redirects from an otherwise trusted server. */
internal object SafeHttp {
    class UntrustedUrl : IOException("Untrusted download address")

    fun allowed(url: URL, hostAllowed: (String) -> Boolean): Boolean =
        url.protocol == "https" && url.port in listOf(-1, 443) && url.userInfo == null &&
            url.ref == null && hostAllowed(url.host.lowercase(java.util.Locale.ROOT))

    fun open(
        address: String,
        hostAllowed: (String) -> Boolean,
        connectTimeout: Int,
        readTimeout: Int,
        headers: Map<String, String>,
        connector: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    ): HttpURLConnection {
        var url = URL(address)
        repeat(6) { hop ->
            if (Thread.currentThread().isInterrupted) throw IOException("Request cancelled")
            if (!allowed(url, hostAllowed)) throw UntrustedUrl()
            val conn = connector(url)
            try {
                conn.connectTimeout = connectTimeout
                conn.readTimeout = readTimeout
                conn.instanceFollowRedirects = false
                headers.forEach { (key, value) -> conn.setRequestProperty(key, value) }
                if (conn.responseCode !in listOf(301, 302, 303, 307, 308)) return conn
                val location = conn.getHeaderField("Location") ?: throw IOException("Redirect without location")
                if (hop == 5) throw IOException("Too many redirects")
                url = URL(url, location)
            } catch (e: Exception) {
                conn.disconnect()
                throw e
            }
            conn.disconnect()
        }
        throw IOException("Too many redirects")
    }

    /** Read timeouts alone do not stop a server sending one byte just before each timeout. */
    fun readText(input: InputStream, maxBytes: Int, timeoutMs: Long = 20_000, nanoTime: () -> Long = System::nanoTime): String {
        val started = nanoTime()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        fun checkDeadline() {
            if (Thread.currentThread().isInterrupted || nanoTime() - started >= timeoutMs * 1_000_000)
                throw IOException("Request cancelled or timed out")
        }
        while (true) {
            checkDeadline()
            val n = input.read(buffer)
            checkDeadline()
            if (n < 0) break
            if (n > maxBytes - out.size()) throw IOException("Response too large")
            out.write(buffer, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
