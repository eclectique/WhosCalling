package ua.antispam.whocalls

import android.app.job.JobScheduler
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** What the rules did: the store, its summary, and the statistics screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StatsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()
    private val day = 86_400_000L

    private fun event(reason: CallPolicy.Verdict, ago: Long = 1_000, silenced: Boolean = false, number: String = "380679990000") =
        StatsStore.Event(now - ago, reason, silenced, number)

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(25)
        assertTrue("timed out", condition())
    }

    private fun record(e: StatsStore.Event) = StatsStore.record(app, e.reason, e.silenced, e.number, e.time)

    // ---- the store -----------------------------------------------------------------------------------------

    @Test
    fun eventsComeBackNewestFirstWithAllTheirFields() {
        record(event(CallPolicy.Verdict.PREFIX, ago = 5_000, number = "79161234567"))
        record(event(CallPolicy.Verdict.REGIONAL, ago = 1_000, silenced = true, number = "380441234567"))
        waitFor { StatsStore.list(app).size == 2 }
        val list = StatsStore.list(app)
        assertEquals(CallPolicy.Verdict.REGIONAL, list[0].reason)
        assertTrue(list[0].silenced)
        assertEquals("380441234567", list[0].number)
        assertEquals(now - 1_000, list[0].time)
        assertEquals(CallPolicy.Verdict.PREFIX, list[1].reason)
        assertFalse(list[1].silenced)
    }

    @Test
    fun eventsOlderThanTheRetentionAreDroppedWhenSomethingNewIsRecorded() {
        record(event(CallPolicy.Verdict.PREFIX, ago = (StatsStore.RETENTION_DAYS + 1) * day, number = "380501110000")) // too old by today's standard
        waitFor { StatsStore.list(app).size == 1 }
        record(event(CallPolicy.Verdict.PREFIX, ago = (StatsStore.RETENTION_DAYS - 1) * day, number = "380502220000")) // still young enough
        waitFor { StatsStore.list(app).size == 2 }
        record(event(CallPolicy.Verdict.REGIONAL, number = "380503330000"))
        waitFor { StatsStore.list(app).any { it.reason == CallPolicy.Verdict.REGIONAL } }
        // one write both added the new event and dropped the stale one
        assertEquals(listOf("380503330000", "380502220000"), StatsStore.list(app).map { it.number })
    }

    @Test
    fun theStoreIsBounded() {
        assertEquals(2_000, StatsStore.MAX)
        assertEquals(60, StatsStore.RETENTION_DAYS)
    }

    @Test
    fun clearEmptiesTheStore() {
        record(event(CallPolicy.Verdict.PREFIX))
        waitFor { StatsStore.list(app).size == 1 }
        StatsStore.clear(app)
        assertTrue(StatsStore.list(app).isEmpty())
    }

    @Test
    fun aDamagedFileIsAnEmptyStoreAndAnUnknownReasonIsSkipped() {
        val file = File(app.filesDir, "stats.json")
        file.writeText("not json")
        assertTrue(StatsStore.list(app).isEmpty())
        file.writeText("""[{"t":1,"r":"NOPE","s":false,"n":"1"},{"t":2,"r":"PREFIX","s":true,"n":"380679990000"}]""")
        val list = StatsStore.list(app)
        assertEquals(1, list.size)
        assertEquals(CallPolicy.Verdict.PREFIX, list.single().reason)
        assertTrue(list.single().silenced)
    }

    // ---- the summary ---------------------------------------------------------------------------------------

    @Test
    fun theSummaryCountsRejectedSilencedAndReasonsWithinThePeriod() {
        val events = listOf(
            event(CallPolicy.Verdict.PREFIX),
            event(CallPolicy.Verdict.PREFIX, ago = 2 * day, silenced = true),
            event(CallPolicy.Verdict.REGIONAL, ago = 3 * day),
            event(CallPolicy.Verdict.BLOCKLISTED, ago = 10 * day), // outside a week
        )
        val week = StatsStore.summarize(events, now - 7 * day)
        assertEquals(3, week.total)
        assertEquals(2, week.rejected)
        assertEquals(1, week.silenced)
        assertEquals(mapOf(CallPolicy.Verdict.PREFIX to 2, CallPolicy.Verdict.REGIONAL to 1), week.byReason)
        assertEquals(4, StatsStore.summarize(events, now - 30 * day).total)
    }

    @Test
    fun theMostFrequentNumbersComeFirstTiesByNumberAndHiddenCallsAreLeftOut() {
        val events = listOf(
            event(CallPolicy.Verdict.PREFIX, number = "380502222222"), event(CallPolicy.Verdict.PREFIX, number = "380502222222"),
            event(CallPolicy.Verdict.PREFIX, number = "380501111111"), event(CallPolicy.Verdict.PREFIX, number = "380501111111"),
            event(CallPolicy.Verdict.PREFIX, number = "380503333333"),
            event(CallPolicy.Verdict.HIDDEN_NUMBER, number = ""), event(CallPolicy.Verdict.HIDDEN_NUMBER, number = ""),
            event(CallPolicy.Verdict.HIDDEN_NUMBER, number = ""),
        )
        val summary = StatsStore.summarize(events, now - day, topN = 2)
        assertEquals(listOf("380501111111" to 2, "380502222222" to 2), summary.top)
        assertEquals(8, summary.total)
        assertEquals(3, summary.byReason[CallPolicy.Verdict.HIDDEN_NUMBER])
    }

    @Test
    fun anEmptyPeriodHasZeroes() {
        val summary = StatsStore.summarize(emptyList(), now - day)
        assertEquals(0, summary.total)
        assertTrue(summary.top.isEmpty())
        assertTrue(summary.byReason.isEmpty())
    }

    // ---- the screen ----------------------------------------------------------------------------------------

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun texts(root: View) = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    private fun open(): StatsActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(StatsActivity::class.java).setup().get()
    }

    private fun tap(activity: StatsActivity, text: String) =
        views(activity.window.decorView).first { it is TextView && it.isShown && it.text.toString() == text }.performClick()

    private fun fill() {
        record(event(CallPolicy.Verdict.PREFIX, ago = 1_000, number = "79161234567"))
        record(event(CallPolicy.Verdict.PREFIX, ago = 2_000, number = "79161234567"))
        record(event(CallPolicy.Verdict.PREFIX, ago = 3_000, number = "79161234567"))
        record(event(CallPolicy.Verdict.REGIONAL, ago = 4_000, silenced = true, number = "380441234567"))
        record(event(CallPolicy.Verdict.BLOCKLISTED, ago = 10 * day, number = "380509990000")) // only in the 30-day view
        waitFor { StatsStore.list(app).size == 5 }
    }

    @Test
    fun anEmptyScreenSaysNothingHappenedYet() {
        val shown = texts(open().window.decorView)
        assertTrue(shown.contains("Statistics"))
        assertTrue(shown.contains("The rules have not rejected or silenced anything in this period."))
        assertTrue(shown.contains("Weekly summary"))
    }

    @Test
    fun theScreenShowsTotalsRulesAndTheMostFrequentNumbers() {
        fill()
        val shown = texts(open().window.decorView)
        for (label in listOf("Rejected", "Silenced", "Total", "By rule", "Most frequent numbers")) assertTrue(label, shown.contains(label))
        assertTrue(shown.contains("3")) // rejected
        assertTrue(shown.contains("1")) // silenced
        assertTrue(shown.contains("4")) // total in the last 7 days
        assertTrue(shown.contains("Blocked: country code"))
        assertTrue(shown.contains("Blocked: Ukrainian city number"))
        assertFalse(shown.contains("Blocked: blocklist")) // 10 days ago: not in the week
        assertTrue(shown.contains("+79161234567"))
        assertTrue(shown.contains("×3 · Foreign · Russia / Kazakhstan"))
    }

    @Test
    fun theLongerPeriodAddsOlderEvents() {
        fill()
        val activity = open()
        tap(activity, "30 d")
        val shown = texts(activity.window.decorView)
        assertTrue(shown.contains("Blocked: blocklist"))
        assertTrue(shown.contains("5"))
    }

    @Test
    fun theBlockButtonPutsTheNumberOnTheBlocklistAndIsGoneAfterwards() {
        fill()
        val activity = open()
        tap(activity, "Block")
        assertTrue(AppPrefs.isBlocked(app, "+79161234567"))
        // the other frequent number can still be blocked: one Block button fewer
        assertEquals(1, views(activity.window.decorView).count { it is TextView && it.isShown && it.text.toString() == "Block" })
    }

    @Test
    fun clearingEmptiesTheStoreAndTheScreen() {
        fill()
        val activity = open()
        tap(activity, "Clear statistics")
        assertTrue(StatsStore.list(app).isEmpty())
        assertTrue(texts(activity.window.decorView).contains("The rules have not rejected or silenced anything in this period."))
    }

    @Test
    fun theWeeklySummarySwitchIsStoredAndSchedulesTheDailyJob() {
        AppPrefs.setAutoUpdateCheck(app, false)
        MaintenanceScheduler.sync(app)
        val scheduler = app.getSystemService(JobScheduler::class.java)
        assertNull(scheduler.getPendingJob(MaintenanceScheduler.JOB_ID))

        val activity = open()
        val sw = views(activity.window.decorView).filterIsInstance<Switch>().first { it.contentDescription == "Weekly summary" }
        assertFalse(sw.isChecked)
        sw.performClick()
        assertTrue(AppPrefs.weeklySummary(app))
        assertTrue(AppPrefs.lastSummaryAt(app) >= now) // the first summary comes a week later, not at once
        assertNotNull(scheduler.getPendingJob(MaintenanceScheduler.JOB_ID))

        sw.performClick()
        assertFalse(AppPrefs.weeklySummary(app))
        assertNull(scheduler.getPendingJob(MaintenanceScheduler.JOB_ID))
    }
}
