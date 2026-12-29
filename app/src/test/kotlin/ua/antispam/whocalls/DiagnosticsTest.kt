package ua.antispam.whocalls

import android.Manifest
import android.content.ClipboardManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The diagnostics log, the site's health and the screen that shows them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DiagnosticsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()

    private fun ev(kind: Diagnostics.Kind, ago: Long = 1_000, detail: String = "", ms: Long = 0, number: String = "380679990000", source: String = Diagnostics.SOURCE_SERVICE) =
        Diagnostics.Event(now - ago, kind, source, number, detail, ms)

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(25)
        assertTrue("timed out", condition())
    }

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun texts(root: View) = views(root).filterIsInstance<TextView>().map { it.text.toString() }

    // ---- the log -------------------------------------------------------------------------------

    @Test
    fun eventsComeBackNewestFirst() {
        Diagnostics.record(app, Diagnostics.Kind.RINGING, Diagnostics.SOURCE_SERVICE, "380679990000", now = now - 5_000)
        Diagnostics.record(app, Diagnostics.Kind.BLOCKED_RATING, Diagnostics.SOURCE_SERVICE, "380679990000", "92% · 14", ms = 640, now = now)
        waitFor { Diagnostics.list(app).size == 2 }
        val list = Diagnostics.list(app)
        assertEquals(Diagnostics.Kind.BLOCKED_RATING, list[0].kind)
        assertEquals("92% · 14", list[0].detail)
        assertEquals(640L, list[0].ms)
        assertEquals(Diagnostics.Kind.RINGING, list[1].kind)
    }

    @Test
    fun onlyTheLastHundredAreKept() {
        repeat(Diagnostics.MAX + 15) { i ->
            Diagnostics.record(app, Diagnostics.Kind.ALLOWED, Diagnostics.SOURCE_PHONE, "380679990000", "n$i", now = now + i)
        }
        waitFor { Diagnostics.list(app).size == Diagnostics.MAX && Diagnostics.list(app).first().detail == "n${Diagnostics.MAX + 14}" }
        assertEquals("n${Diagnostics.MAX + 14}", Diagnostics.list(app).first().detail) // newest kept
        assertEquals("n15", Diagnostics.list(app).last().detail) // the oldest 15 dropped
    }

    @Test
    fun aDamagedFileIsAnEmptyLogAndClearEmptiesIt() {
        File(app.filesDir, "diagnostics.json").writeText("garbage")
        assertTrue(Diagnostics.list(app).isEmpty())
        Diagnostics.record(app, Diagnostics.Kind.ALLOWED, Diagnostics.SOURCE_PHONE, "1")
        waitFor { Diagnostics.list(app).size == 1 }
        Diagnostics.clear(app)
        assertTrue(Diagnostics.list(app).isEmpty())
    }

    @Test
    fun everyVerdictAndEveryOutcomeHasAKind() {
        assertEquals(Diagnostics.Kind.ALLOWED, Diagnostics.kindFor(CallPolicy.Verdict.ALLOW))
        assertEquals(Diagnostics.Kind.BLOCKED_LIST, Diagnostics.kindFor(CallPolicy.Verdict.BLOCKLISTED))
        assertEquals(Diagnostics.Kind.BLOCKED_CONTACTS, Diagnostics.kindFor(CallPolicy.Verdict.NOT_IN_CONTACTS))
        assertEquals(Diagnostics.Kind.BLOCKED_HIDDEN, Diagnostics.kindFor(CallPolicy.Verdict.HIDDEN_NUMBER))
        assertEquals(Diagnostics.Kind.BLOCKED_PREFIX, Diagnostics.kindFor(CallPolicy.Verdict.PREFIX))
        assertEquals(Diagnostics.Kind.BLOCKED_RATING, Diagnostics.kindFor(CallPolicy.Verdict.DANGEROUS_RATING))

        val info = NumberInfo("u", 92, Level.DANGEROUS, 14, null, null, emptyList())
        assertEquals(Diagnostics.Kind.LOOKUP_OK to "92% · 14", Diagnostics.lookupEvent(LookupOutcome.Found(info)))
        assertEquals(Diagnostics.Kind.LOOKUP_NOT_FOUND to "", Diagnostics.lookupEvent(LookupOutcome.NotFound("u")))
        assertEquals(
            Diagnostics.Kind.LOOKUP_FAILED to "NO_CONNECTION",
            Diagnostics.lookupEvent(LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, null)),
        )
    }

    // ---- the site's health ---------------------------------------------------------------------------

    @Test
    fun healthCountsTheLastDayOnly() {
        val events = listOf(
            ev(Diagnostics.Kind.LOOKUP_OK, ms = 400),
            ev(Diagnostics.Kind.LOOKUP_OK, ms = 800),
            ev(Diagnostics.Kind.LOOKUP_NOT_FOUND, ms = 600),
            ev(Diagnostics.Kind.LOOKUP_FAILED, detail = "NO_CONNECTION"),
            ev(Diagnostics.Kind.LOOKUP_FAILED, detail = "RATE_LIMITED"),
            ev(Diagnostics.Kind.LOOKUP_FAILED, detail = "HTTP_ERROR"),
            ev(Diagnostics.Kind.BLOCKED_LIST), // not a lookup
            ev(Diagnostics.Kind.LOOKUP_OK, ago = 3 * 86_400_000L, ms = 9_000), // too old
        )
        val h = Diagnostics.health(events, now - 86_400_000L)
        assertEquals(2, h.answered)
        assertEquals(1, h.notFound)
        assertEquals(3, h.failed)
        assertEquals(2, h.limited) // 429/403/5xx look like limiting; a lost connection does not
        assertEquals(6, h.total)
        assertEquals(600L, h.averageMs)
    }

    @Test
    fun healthOfAnEmptyLog() {
        val h = Diagnostics.health(emptyList(), 0)
        assertEquals(0, h.total)
        assertEquals(0L, h.averageMs)
    }

    // ---- the screen ----------------------------------------------------------------------------------

    private fun open(): DiagnosticsActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(DiagnosticsActivity::class.java).setup().get()
    }

    @Test
    fun theScreenListsTheStatusTheSiteAndTheEvents() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        AppPrefs.setBlockUnknown(app, true)
        AppPrefs.addBlockedPrefix(app, "+7")
        Diagnostics.record(app, Diagnostics.Kind.BLOCKED_RATING, Diagnostics.SOURCE_SERVICE, "380679990000", "92% · 14", 640)
        Diagnostics.record(app, Diagnostics.Kind.LOOKUP_OK, Diagnostics.SOURCE_PHONE, "380509990000", "10% · 3", 300)
        waitFor { Diagnostics.list(app).size == 2 }
        val shown = texts(open().window.decorView)

        assertTrue(shown.contains("Diagnostics"))
        assertTrue(shown.contains("\"Caller ID app\" role"))
        assertTrue(shown.any { it.startsWith("Missing: blocking does not work") }) // no role in a unit test
        assertTrue(shown.contains("Contacts"))
        assertTrue(shown.any { it.contains("contacts and exceptions only") && it.contains("country codes: 1") })
        assertTrue(shown.contains("The site is answering normally."))
        assertTrue(shown.contains("Found: 1 · not in the database: 0 · errors: 0"))
        assertTrue(shown.contains("Blocked: rated dangerous"))
        assertTrue(shown.contains("+380 67 999 00 00"))
        assertTrue(shown.any { it.contains("blocking service") && it.contains("92% · 14") && it.contains("640 ms") })
        assertTrue(shown.contains("Site: found"))
    }

    @Test
    fun anEmptyLogSaysSo() {
        val shown = texts(open().window.decorView)
        assertTrue(shown.contains("No events yet. They appear after the first call."))
        assertTrue(shown.contains("No requests to the site in the last 24 hours."))
    }

    @Test
    fun limitingBySiteIsFlagged() {
        Diagnostics.record(app, Diagnostics.Kind.LOOKUP_FAILED, Diagnostics.SOURCE_PHONE, "380679990000", "RATE_LIMITED")
        waitFor { Diagnostics.list(app).size == 1 }
        assertTrue(texts(open().window.decorView).contains("The site is limiting requests (1) — check less often."))
    }

    @Test
    fun aPausedStateIsShownInTheStatus() {
        AppPrefs.pauseFor(app)
        assertTrue(texts(open().window.decorView).any { it.startsWith("Paused until ") })
    }

    @Test
    fun theReportIsCopiedAndTheLogCanBeCleared() {
        Diagnostics.record(app, Diagnostics.Kind.BLOCKED_PREFIX, Diagnostics.SOURCE_SERVICE, "79161234567", "", 0)
        waitFor { Diagnostics.list(app).size == 1 }
        val activity = open()
        views(activity.window.decorView).first { it is TextView && it.text.toString() == "Copy report" }.performClick()
        val report = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(report.startsWith("AntiSpam "))
        assertTrue(report.contains("BLOCKED_PREFIX service 79161234567"))
        assertTrue(report.contains("Site (24 h):"))
        assertTrue(report.lines().any { it.startsWith("WARN") && it.contains("role") })

        views(activity.window.decorView).first { it is TextView && it.text.toString() == "Clear log" }.performClick()
        assertTrue(Diagnostics.list(app).isEmpty())
        assertFalse(texts(activity.window.decorView).contains("Blocked: country code"))
    }

    // ---- what the monitor records ---------------------------------------------------------------------

    @Test
    fun aRejectedCallIsLoggedAndItsRingingIsNotShownAsACard() {
        val info = NumberInfo("u", 92, Level.DANGEROUS, 14, "01.10.2026", null, emptyList())
        CallMonitor.onBlocked(app, "+380679990000", CallPolicy.Verdict.DANGEROUS_RATING, LookupOutcome.Found(info), 640)
        waitFor { Diagnostics.list(app).any { it.kind == Diagnostics.Kind.BLOCKED_RATING } }
        val logged = Diagnostics.list(app).first { it.kind == Diagnostics.Kind.BLOCKED_RATING }
        assertEquals("92% · 14", logged.detail)
        assertEquals(640L, logged.ms)

        waitFor { HistoryStore.list(app).isNotEmpty() }
        val entry = HistoryStore.list(app).single()
        assertTrue(entry.blocked)
        assertEquals(Level.DANGEROUS, entry.level) // the rating the rule saw is kept
        assertEquals(92, entry.percent)

        // The phone-state broadcast for the same call arrives afterwards: it must not start a card or a lookup.
        CallMonitor.onRinging(app, "+380679990000")
        shadowOf(android.os.Looper.getMainLooper()).idle()
        Thread.sleep(300)
        assertTrue(Diagnostics.list(app).none { it.kind == Diagnostics.Kind.RINGING })
    }
}
