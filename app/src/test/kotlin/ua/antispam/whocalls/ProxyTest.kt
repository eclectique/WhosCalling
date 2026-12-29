package ua.antispam.whocalls

import android.app.job.JobScheduler
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import android.content.ComponentName
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProxyTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val source = "https://raw.githubusercontent.com/owner/repo/main/proxies.txt"
    private val a = ProxyEndpoint.parse("203.0.113.10:8080")!!
    private val b = ProxyEndpoint.parse("198.51.100.20:3128")!!

    @Before fun reset() {
        app.getSharedPreferences("lookup_proxy", 0).edit().clear().commit()
        LookupProxy.initialize(app)
    }

    private fun configure(manual: List<ProxyEndpoint> = listOf(a), auto: Boolean = true, rotate: Boolean = false) {
        LookupProxy.save(app, ProxyConfig(true, manual, rotate, auto, source))
    }

    @Test fun addressesAreStrictNumericHttpConnectEndpoints() {
        assertEquals(a, ProxyEndpoint.parse("http://203.0.113.10:8080/"))
        val ipv6 = ProxyEndpoint.parse("http://[2001:db8::12]:3128")!!
        assertEquals(ipv6, ProxyEndpoint.parse(ipv6.toString()))
        for (bad in listOf("example.com:8080", "1.2.3:80", "256.1.1.1:80", "01.2.3.4:80", "1.2.3.4:0", "1.2.3.4:65536",
            "https://1.2.3.4:80", "socks5://1.2.3.4:1080", "http://u:p@1.2.3.4:80", "http://1.2.3.4:80/path",
            "http://1.2.3.4:80?x=1", "0.0.0.0:80", "http://[fe80::1%25eth0]:80")) assertNull(bad, ProxyEndpoint.parse(bad))
        for (local in listOf("127.0.0.1:80", "192.168.2.10:8080", "10.1.2.3:80", "[::1]:80", "[fc00::1]:80", "169.254.1.1:80")) {
            assertNotNull(local, ProxyEndpoint.parse(local))
            assertNull(local, ProxyEndpoint.parse(local, publicOnly = true))
        }
        for (reserved in listOf("100.64.0.1:80", "198.18.0.1:80", "255.255.255.255:80", "[100::1]:80"))
            assertNull(reserved, ProxyEndpoint.parse(reserved, publicOnly = true))
    }

    @Test fun listIsBoundedDeduplicatedAndRejectsTheWholeBadDocument() {
        assertEquals(listOf(a), LookupProxy.parseList("\uFEFF# own proxies\n\n$a\r\n$a\n"))
        assertNull(LookupProxy.parseList("$a\nnot-a-proxy"))
        assertNull(LookupProxy.parseList((1..101).joinToString("\n") { a.toString() }))
        assertNull(LookupProxy.parseList("x".repeat(ProxyFeed.MAX_BYTES + 1)))
        assertEquals(emptyList<ProxyEndpoint>(), LookupProxy.parseList("# no entries"))
    }

    @Test fun githubUrlValidationRejectsCredentialsRedirectHostsAndTraversal() {
        assertEquals(source, ProxyFeed.sourceUrl("https://github.com/owner/repo/blob/main/proxies.txt"))
        assertEquals(source, ProxyFeed.sourceUrl(source))
        for (bad in listOf("http://raw.githubusercontent.com/owner/repo/main/p.txt", "$source?token=secret", "$source#fragment",
            "https://raw.githubusercontent.com.evil.example/o/r/main/p.txt", "https://u:p@raw.githubusercontent.com/o/r/main/p.txt",
            "https://github.com/o/r/releases/download/v1/p.txt", "https://raw.githubusercontent.com/o/r/../p.txt",
            "https://raw.githubusercontent.com/o/r/main/%2e%2e/p.txt", "https://raw.githubusercontent.com:444/o/r/main/p.txt")) assertNull(bad, ProxyFeed.sourceUrl(bad))
    }

    @Test fun enabledModeNeverFallsBackWhenThereAreNoAddresses() {
        assertNull(LookupProxy.route())
        configure(emptyList())
        try { LookupProxy.route(); fail("empty proxy mode must fail closed") } catch (_: IOException) {}
        var requests = 0
        val result = LookupClient.lookupUncached(listOf("0671234567")) { url, _ -> requests++; LookupClient.Page(404, url, "") }
        assertEquals(0, requests)
        assertTrue(result is LookupOutcome.Failure)
    }

    @Test fun newLookupsRotateButAlternateNumberFormsStayOnTheSameProxy() {
        configure(listOf(a, b), rotate = true)
        val routes = mutableListOf<Proxy?>()
        val numbers = listOf("0671234567", "380671234567")
        repeat(2) {
            assertTrue(LookupClient.lookupUncached(numbers) { url, route -> routes += route; LookupClient.Page(404, url, "") } is LookupOutcome.NotFound)
        }
        assertEquals(listOf(a.asProxy(), a.asProxy(), b.asProxy(), b.asProxy()), routes)
        configure(listOf(a, b), rotate = false)
        repeat(3) { assertEquals(a.asProxy(), LookupProxy.route()) }
    }

    @Test fun banOrRateLimitDoesNotTryTheOtherAddressOrNumberForm() {
        for ((code, body) in listOf(200 to "Your IP address is banned", 403 to "Forbidden", 429 to "Too many requests",
            403 to "ctrl-recaptcha", 429 to "ctrl-recaptcha", 503 to "ctrl-recaptcha")) {
            configure(listOf(a, b), rotate = true)
            var requests = 0
            val result = LookupClient.lookupUncached(listOf("0671234567", "380671234567")) { url, proxy ->
                requests++; assertEquals(a.asProxy(), proxy); LookupClient.Page(code, url, body)
            }
            val expected = if (code == 200) LookupOutcome.Failure.Reason.BANNED else LookupOutcome.Failure.Reason.RATE_LIMITED
            assertEquals(expected, (result as LookupOutcome.Failure).reason)
            assertEquals(1, requests)
        }
    }

    @Test fun successfulRefreshMergesAndFailedRefreshKeepsLastKnownGoodList() {
        configure()
        assertEquals(ProxyFeed.Result.UPDATED, ProxyFeed.refresh(app, now = 10_000) { url, etag ->
            assertEquals(source, url); assertEquals("", etag); ProxyFeed.Http(200, "$a\n$b", "\"v1\"")
        })
        assertEquals(listOf(a, b), LookupProxy.endpoints(app))
        assertEquals(10_000L, LookupProxy.lastSuccess(app))
        val badResponses = listOf(ProxyFeed.Http(500, "oops"), ProxyFeed.Http(200, ""), ProxyFeed.Http(200, "<html>bad</html>"),
            ProxyFeed.Http(200, "127.0.0.1:8080"), ProxyFeed.Http(302, b.toString()))
        badResponses.forEach { response ->
            assertEquals(ProxyFeed.Result.FAILED, ProxyFeed.refresh(app, force = true, now = 20_000) { _, _ -> response })
            assertEquals(listOf(a, b), LookupProxy.endpoints(app))
            assertEquals(10_000L, LookupProxy.lastSuccess(app))
        }
        assertEquals(ProxyFeed.Result.UNCHANGED, ProxyFeed.refresh(app, force = true, now = 30_000) { _, tag ->
            assertEquals("\"v1\"", tag); ProxyFeed.Http(304, "")
        })
        assertEquals("", LookupProxy.lastError(app))
    }

    @Test fun hourlyThrottleAppliesToFailuresTooAndManualRefreshStillWorks() {
        configure()
        var requests = 0
        val request = { _: String, _: String -> requests++; ProxyFeed.Http(500, "") }
        ProxyFeed.refresh(app, now = 10_000, request = request)
        assertEquals(ProxyFeed.Result.NOT_DUE, ProxyFeed.refresh(app, now = 10_001, request = request))
        ProxyFeed.refresh(app, now = 10_000 + ProxyFeed.HOUR_MS, request = request)
        assertEquals(2, requests)
        configure(auto = false)
        assertEquals(ProxyFeed.Result.NOT_DUE, ProxyFeed.refresh(app, now = 2 * ProxyFeed.HOUR_MS, request = request))
        ProxyFeed.refresh(app, force = true, request = request)
        assertEquals(3, requests)
    }

    @Test fun disabledModeMakesNoBackgroundRequest() {
        LookupProxy.save(app, ProxyConfig(false, listOf(a), false, true, source))
        assertEquals(ProxyFeed.Result.NOT_DUE, ProxyFeed.refresh(app, force = true) { _, _ -> fail("disabled"); ProxyFeed.Http(200, b.toString()) })
    }

    @Test fun changedSettingsAndCancellationCannotApplyAStaleDownload() {
        configure()
        assertEquals(ProxyFeed.Result.STALE, ProxyFeed.refresh(app) { _, _ ->
            LookupProxy.save(app, ProxyConfig(true, listOf(a), false, true, source.replace("main/", "other/")))
            ProxyFeed.Http(200, b.toString())
        })
        assertEquals(emptyList<ProxyEndpoint>(), LookupProxy.remote(app))
        val cancel = AtomicBoolean(false)
        assertEquals(ProxyFeed.Result.CANCELLED, ProxyFeed.refresh(app, cancelled = { cancel.get() }) { _, _ ->
            cancel.set(true); ProxyFeed.Http(200, b.toString())
        })
        assertEquals(emptyList<ProxyEndpoint>(), LookupProxy.remote(app))
    }

    @Test fun disablingAutoRefreshKeepsTheListButChangingSourceClearsItAndEtag() {
        configure()
        ProxyFeed.refresh(app) { _, _ -> ProxyFeed.Http(200, b.toString(), "tag") }
        configure(auto = false)
        assertEquals(listOf(b), LookupProxy.remote(app))
        LookupProxy.save(app, ProxyConfig(true, listOf(a), false, true, source.replace("main/", "other/")))
        assertTrue(LookupProxy.remote(app).isEmpty())
        ProxyFeed.refresh(app) { _, tag -> assertEquals("", tag); ProxyFeed.Http(304, "") }
        assertEquals("empty_cache", LookupProxy.lastError(app))
    }

    @Test fun oversizedAndCancelledBodyIsRejected() {
        assertEquals("ok", ProxyFeed.readBody(ByteArrayInputStream("ok".toByteArray())))
        try { ProxyFeed.readBody(ByteArrayInputStream(ByteArray(ProxyFeed.MAX_BYTES + 1))); fail("size cap") } catch (_: IOException) {}
        try { ProxyFeed.readBody(ByteArrayInputStream(byteArrayOf(1))) { true }; fail("cancellation") } catch (_: IOException) {}
    }

    @Test fun scheduleIsHourlyPersistedNetworkConstrainedAndCancelledWhenOff() {
        val scheduler = app.getSystemService(JobScheduler::class.java)
        assertNull(scheduler.getPendingJob(ProxyScheduler.JOB_ID))
        configure()
        val job = scheduler.getPendingJob(ProxyScheduler.JOB_ID)!!
        assertEquals(ProxyFeed.HOUR_MS, job.intervalMillis)
        assertTrue(job.isPersisted)
        assertEquals(android.app.job.JobInfo.NETWORK_TYPE_ANY, job.networkType)
        val info = app.packageManager.getServiceInfo(ComponentName(app, ProxyRefreshService::class.java), 0)
        assertFalse(info.exported)
        assertEquals("android.permission.BIND_JOB_SERVICE", info.permission)
        configure(auto = false)
        assertNull(scheduler.getPendingJob(ProxyScheduler.JOB_ID))
    }

    @Test fun backupRoundTripRestoresManualOptionsButNotRemoteCache() {
        configure(rotate = true)
        ProxyFeed.refresh(app) { _, _ -> ProxyFeed.Http(200, b.toString()) }
        val text = SettingsBackup.export(app, "test")
        assertFalse(JSONObject(text).getJSONObject("settings").getJSONObject("proxy").toString().contains(b.toString()))
        LookupProxy.save(app, ProxyConfig())
        SettingsBackup.import(app, text)
        assertEquals(ProxyConfig(true, listOf(a), true, true, source), LookupProxy.config(app))
        assertTrue(LookupProxy.remote(app).isEmpty())
        val root = JSONObject(text)
        root.getJSONObject("settings").getJSONObject("proxy").put("source", "https://evil.example/list")
        val imported = SettingsBackup.import(app, root.toString()) as SettingsBackup.Result.Imported
        assertTrue(imported.skipped > 0)
        assertEquals(source, LookupProxy.config(app).source)
    }

    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()

    @Test fun settingsPageSavesOnlyValidExplicitChangesAndCanBeReopened() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val controller = Robolectric.buildActivity(MainActivity::class.java, appPage()).setup()
        val activity = controller.get()
        val all = views(activity.window.decorView)
        val enabled = all.filterIsInstance<Switch>().first { it.contentDescription == "Use a proxy" }
        val manual = all.filterIsInstance<EditText>().first { it.contentDescription == "Your addresses (up to 100)" }
        enabled.isChecked = true
        manual.setText("not-an-address")
        val save = all.filterIsInstance<TextView>().first { it.text.toString() == "Save" }
        save.performClick()
        assertNotNull(manual.error)
        assertFalse(LookupProxy.config(app).enabled)
        manual.setText(a.toString())
        save.performClick()
        assertTrue(LookupProxy.config(app).enabled)
        assertEquals(listOf(a), LookupProxy.config(app).manual)
        controller.pause().stop().destroy()
        val reopened = Robolectric.buildActivity(MainActivity::class.java, appPage()).setup()
        assertTrue(views(reopened.get().window.decorView).filterIsInstance<Switch>().first { it.contentDescription == "Use a proxy" }.isChecked)
        reopened.pause().stop().destroy()
    }

    private fun appPage() = MainActivity.pageIntent(app, MainActivity.Page.APP)

    @Test fun proxyTimestampUsesTheLanguageChosenInTheApp() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        configure()
        val at = 1_700_000_000_000L
        ProxyFeed.refresh(app, force = true, now = at) { _, _ -> ProxyFeed.Http(200, b.toString()) }
        val controller = Robolectric.buildActivity(MainActivity::class.java, appPage()).setup()
        val activity = controller.get()
        val date = java.text.DateFormat.getDateTimeInstance(
            java.text.DateFormat.SHORT, java.text.DateFormat.SHORT, java.util.Locale.forLanguageTag("uk"),
        ).format(java.util.Date(at))
        val expected = activity.getString(R.string.proxy_status, LookupProxy.endpoints(app).size, date)
        assertTrue(views(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString() == expected })
        controller.pause().stop().destroy()
    }

    @Test fun proxyCardLivesOnTheAppSettingsPageOnly() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val c = Robolectric.buildActivity(MainActivity::class.java, appPage()).setup()
        assertTrue(views(c.get().window.decorView).filterIsInstance<Switch>().any { it.contentDescription == "Use a proxy" })
        c.pause().stop().destroy()
        val home = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertFalse(views(home.get().window.decorView).filterIsInstance<Switch>().any { it.contentDescription == "Use a proxy" })
        home.pause().stop().destroy()
    }

    @Test @Config(sdk = [29]) fun proxyAndPersistedHourlyScheduleWorkOnAndroid10() {
        configure(rotate = true)
        assertEquals(a.asProxy(), LookupProxy.route())
        assertTrue(app.getSystemService(JobScheduler::class.java).getPendingJob(ProxyScheduler.JOB_ID)!!.isPersisted)
        val c = Robolectric.buildActivity(MainActivity::class.java, appPage()).setup()
        assertTrue(views(c.get().window.decorView).filterIsInstance<EditText>().any { it.text.toString() == a.toString() })
        c.pause().stop().destroy()
    }

    @Test fun unsavedInputsSurviveScreenRecreationWithoutChangingTheActiveRoute() {
        val c = Robolectric.buildActivity(MainActivity::class.java, appPage()).setup()
        val fields = views(c.get().window.decorView).filterIsInstance<EditText>()
        fields.first { it.inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0 }.setText(b.toString())
        val state = android.os.Bundle()
        c.saveInstanceState(state).pause().stop().destroy()
        val next = Robolectric.buildActivity(MainActivity::class.java, appPage()).create(state).start().resume().visible()
        assertTrue(views(next.get().window.decorView).filterIsInstance<EditText>().any { it.text.toString() == b.toString() })
        assertTrue(LookupProxy.config(app).manual.isEmpty())
        next.pause().stop().destroy()
    }

    /** A local socket observes a real HTTPS CONNECT without contacting an Internet host or trusting a test CA. */
    @Test fun realHttpsTransportConnectsToConfiguredProxyAndNeverFallsBack() {
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = 5_000
            val pool = Executors.newSingleThreadExecutor()
            try {
                val received = pool.submit<String> {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val line = socket.getInputStream().bufferedReader().readLine()
                        socket.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        line
                    }
                }
                val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(server.inetAddress, server.localPort))
                val connection = LookupProxy.open(URL("https://origin.invalid/nomer/0671234567"), proxy)
                connection.connectTimeout = 5_000; connection.readTimeout = 5_000
                try { connection.responseCode; fail("proxy rejection must fail") } catch (_: IOException) {} finally { connection.disconnect() }
                assertEquals("CONNECT origin.invalid:443 HTTP/1.1", received.get(6, TimeUnit.SECONDS))
            } finally { pool.shutdownNow() }
        }
    }
}
