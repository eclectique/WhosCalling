package ua.antispam.whocalls

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

class SafeHttpTest {
    private class Connection(url: URL, private val code: Int, private val location: String? = null) : HttpURLConnection(url) {
        var closed = false
        override fun connect() = Unit
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode() = code
        override fun getHeaderField(name: String): String? = if (name == "Location") location else null
    }

    private fun open(connector: (URL) -> HttpURLConnection) = SafeHttp.open(
        "https://github.com/file", UpdateInstaller::hostAllowed, 5_000, 7_000, mapOf("Accept" to "application/octet-stream"), connector)

    @Test fun redirectsAreValidatedBeforeTheNextConnection() {
        for (destination in listOf("http://github.com/file", "https://evil.example/file", "https://github.com.evil.example/file",
            "https://user:pass@github.com/file", "https://github.com:444/file", "file:///private/file")) {
            val connections = mutableListOf<Connection>()
            try {
                open { url -> Connection(url, 302, destination).also { connections += it } }
                fail(destination)
            } catch (_: SafeHttp.UntrustedUrl) { }
            assertEquals("Never contact the untrusted redirect target", 1, connections.size)
            assertTrue(connections.single().closed)
            assertFalse(connections.single().instanceFollowRedirects)
        }
    }

    @Test fun relativeRedirectAndSignedGithubAssetUrlWork() {
        val connections = mutableListOf<Connection>()
        val result = open { url ->
            when (connections.size) {
                0 -> Connection(url, 302, "/next")
                1 -> Connection(url, 302, "https://release-assets.githubusercontent.com/file?signature=test")
                else -> Connection(url, 200)
            }.also { connections += it }
        }
        assertEquals("release-assets.githubusercontent.com", result.url.host)
        assertEquals(3, connections.size)
        assertTrue(connections.take(2).all { it.closed })
        assertFalse(connections.last().closed)
        assertEquals(7_000, result.readTimeout)
        result.disconnect()
    }

    @Test fun redirectLoopsAreBoundedAndAllConnectionsAreClosed() {
        val connections = mutableListOf<Connection>()
        try { open { Connection(it, 307, "/loop").also(connections::add) }; fail("loop") } catch (_: IOException) { }
        assertEquals(6, connections.size)
        assertTrue(connections.all { it.closed })
    }

    @Test fun oversizedResponsesAreRejectedInsteadOfParsingTruncatedData() {
        assertEquals("abc", SafeHttp.readText(ByteArrayInputStream("abc".toByteArray()), 3))
        try { SafeHttp.readText(ByteArrayInputStream("abcd".toByteArray()), 3); fail("size") } catch (_: IOException) { }
    }

    @Test fun slowTricklesHaveATotalReadDeadline() {
        var clock = 0L
        val trickle = object : InputStream() {
            override fun read(): Int { clock += 600_000_000; return 1 }
            override fun read(b: ByteArray, off: Int, len: Int): Int { b[off] = read().toByte(); return 1 }
        }
        try { SafeHttp.readText(trickle, 100, timeoutMs = 1_000, nanoTime = { clock }); fail("deadline") } catch (_: IOException) { }
        assertEquals(1_200_000_000, clock)
    }

    @Test fun cancellationStopsReadsWithoutClearingTheInterrupt() {
        Thread.currentThread().interrupt()
        try {
            SafeHttp.readText(ByteArrayInputStream(byteArrayOf(1)), 100)
            fail("cancel")
        } catch (_: IOException) { assertTrue(Thread.currentThread().isInterrupted) }
        finally { Thread.interrupted() }
    }
}
