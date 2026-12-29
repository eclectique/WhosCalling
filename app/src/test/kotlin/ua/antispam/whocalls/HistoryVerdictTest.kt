package ua.antispam.whocalls

import android.Manifest
import android.app.AlertDialog
import android.provider.ContactsContract
import android.view.View
import android.view.ViewGroup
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import java.util.concurrent.atomic.AtomicInteger

/** A rating the phone already holds is used before asking the site; repeat dangerous callers are offered for the blocklist. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryVerdictTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val number = "+380679990000"
    private val key = "380679990000"
    private val day = 86_400_000L
    private val now = 1_800_000_000_000L

    private class Counting(val outcome: LookupOutcome) : (String) -> LookupOutcome {
        val calls = AtomicInteger()
        override fun invoke(raw: String): LookupOutcome {
            calls.incrementAndGet()
            return outcome
        }
    }

    private fun found(percent: Int, ratings: Int) = LookupOutcome.Found(
        NumberInfo("https://example.invalid/nomer/0679990000", percent, if (percent >= 60) Level.DANGEROUS else Level.NONE, ratings, "01.10.2026", null, emptyList()),
    )

    private fun entry(percent: Int, ratings: Int, ago: Long, number: String = key) =
        HistoryEntry.create(now - ago, number, found(percent, ratings), answered = false)

    private fun ratingOn() {
        Robolectric.buildContentProvider(FakeContactsProvider::class.java).create(ContactsContract.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        AppPrefs.setAutoBlockDangerous(app, true)
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(25)
        assertTrue("timed out", condition())
    }

    // ---- the verdict from the history -------------------------------------------------------------------

    @Test
    fun anEarlierDangerousRatingIsUsedWithoutAskingTheSite() {
        ratingOn()
        HistoryStore.add(app, entry(92, 14, ago = 2 * day))
        val lookup = Counting(found(10, 5))
        val decision = CallPolicy.screen(app, number, now, lookup = lookup)
        assertEquals(CallPolicy.Verdict.DANGEROUS_RATING, decision.verdict)
        assertEquals(0, lookup.calls.get())
        assertNull(decision.outcome)
        val known = decision.known!!
        assertEquals(92, known.percent)
        assertEquals(14, known.ratings)
    }

    @Test
    fun aRatingIsTrustedForThirtyDaysAndNotLonger() {
        ratingOn()
        HistoryStore.add(app, entry(92, 14, ago = CallPolicy.HISTORY_VERDICT_MAX_AGE_DAYS * day))
        assertNotNull(CallPolicy.knownDanger(app, key, now)) // exactly at the limit
        assertNull(CallPolicy.knownDanger(app, key, now + 1)) // a moment later it is stale

        val lookup = Counting(found(10, 5))
        val decision = CallPolicy.screen(app, number, now + day, lookup = lookup)
        assertEquals(CallPolicy.Verdict.ALLOW, decision.verdict) // the site's fresh answer wins
        assertEquals(1, lookup.calls.get())
    }

    @Test
    fun aLowOrThinRatingFromTheHistoryDoesNotBlockAndTheSiteIsAsked() {
        ratingOn()
        for ((percent, ratings) in listOf(79 to 40, 95 to 2)) {
            HistoryStore.clear(app)
            HistoryStore.add(app, entry(percent, ratings, ago = day))
            val lookup = Counting(found(10, 5))
            assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, number, now, lookup = lookup).verdict)
            assertEquals("$percent% / $ratings", 1, lookup.calls.get())
        }
    }

    @Test
    fun theUsersThresholdAppliesToTheHistoryToo() {
        ratingOn()
        HistoryStore.add(app, entry(65, 9, ago = day))
        assertNull(CallPolicy.knownDanger(app, key, now)) // default 80
        AppPrefs.setAutoBlockThreshold(app, 60)
        assertNotNull(CallPolicy.knownDanger(app, key, now))
    }

    @Test
    fun theNewestRatingWinsOverAnOlderOne() {
        ratingOn()
        HistoryStore.add(app, entry(92, 14, ago = 3 * day))
        HistoryStore.add(app, entry(10, 20, ago = day)) // the site changed its mind
        assertNull(CallPolicy.knownDanger(app, key, now))
    }

    @Test
    fun callsWithoutRatingsAreSkippedWhenLookingForTheLatestRating() {
        ratingOn()
        HistoryStore.add(app, entry(92, 14, ago = 3 * day))
        HistoryStore.add(app, HistoryEntry.create(now - day, key, LookupOutcome.NotFound("u"), answered = false))
        HistoryStore.add(app, HistoryEntry.autoBlocked(now - day / 2, key))
        assertEquals(92, CallPolicy.knownDanger(app, key, now)!!.percent)
    }

    @Test
    fun otherNumbersInTheHistoryDoNotCount() {
        ratingOn()
        HistoryStore.add(app, entry(92, 14, ago = day, number = "380509990000"))
        assertNull(CallPolicy.knownDanger(app, key, now))
    }

    @Test
    fun theRatingRuleBeingOffThePauseAndTrustedNumbersAllOverrideTheHistory() {
        ratingOn()
        HistoryStore.add(app, entry(92, 14, ago = day))
        AppPrefs.setAutoBlockDangerous(app, false)
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, number, now, lookup = Counting(found(10, 5))).verdict)

        AppPrefs.setAutoBlockDangerous(app, true)
        AppPrefs.pauseFor(app, now = now)
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, number, now, lookup = Counting(found(10, 5))).verdict)

        AppPrefs.resume(app)
        AppPrefs.addIgnoredNumber(app, number)
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, number, now, lookup = Counting(found(10, 5))).verdict)

        AppPrefs.removeIgnoredNumber(app, key)
        assertEquals(CallPolicy.Verdict.DANGEROUS_RATING, CallPolicy.screen(app, number, now, lookup = Counting(found(10, 5))).verdict)
    }

    @Test
    fun aCallBlockedFromTheHistoryKeepsWhatTheHistoryKnew() {
        val known = HistoryEntry.create(System.currentTimeMillis() - 29 * day, key, found(92, 14), answered = false)
        CallMonitor.onBlocked(app, number, CallPolicy.Verdict.DANGEROUS_RATING, known = known)
        waitFor { HistoryStore.list(app).any { it.blocked } && Diagnostics.list(app).isNotEmpty() }
        val saved = HistoryStore.list(app).single { it.blocked }
        assertEquals(HistoryEntry.Kind.FOUND, saved.kind)
        assertEquals(92, saved.percent)
        assertEquals(Level.DANGEROUS, saved.level)
        assertEquals(known.time, saved.ratedAt)
        assertNotNull(CallPolicy.knownDanger(app, key, saved.time))
        assertNull(CallPolicy.knownDanger(app, key, known.time + 30 * day + 1))
        assertFalse(saved.answered)
        assertEquals("92% · 14 (from history)", Diagnostics.list(app).first { it.kind == Diagnostics.Kind.BLOCKED_RATING }.detail)
    }

    @Test
    fun copiedRatingsFromOlderVersionsAreDisplayedButCannotExtendTheOriginalRating() {
        val originalTime = now - 31 * day
        val file = java.io.File(app.filesDir, "call_history.json")
        file.writeText("""[
            {"id":1,"t":$originalTime,"n":"$key","k":"FOUND","p":90,"c":5},
            {"id":2,"t":$now,"n":"$key","k":"FOUND","p":90,"c":5,"b":true}
        ]""")
        val (copy, original) = HistoryStore.list(app)
        assertEquals(90, copy.percent)
        assertEquals(originalTime, original.ratedAt)
        assertNull(CallPolicy.knownDanger(app, key, now))
    }

    @Test
    fun aFreshSafeRatingOnAnOlderHistoryRowSupersedesANewerCallWithAnOldRating() {
        val earlierCall = entry(95, 5, 10 * day)
        HistoryStore.add(app, earlierCall.withOutcome(found(20, 10), now))
        HistoryStore.add(app, entry(90, 8, 2 * day))
        assertNull(CallPolicy.knownDanger(app, key, now))
    }

    // ---- suggestions -----------------------------------------------------------------------------------------

    private fun calls(n: Int, percent: Int = 92, ratings: Int = 14, number: String = key) =
        (1..n).map { HistoryEntry.create(now - it * 60_000L, number, found(percent, ratings), answered = false) }

    @Test
    fun aNumberThatCalledThreeTimesAndIsRatedHighlyIsSuggested() {
        val s = HistoryInsights.suggestions(calls(3), emptySet(), emptySet()).single()
        assertEquals(key, s.number)
        assertEquals(3, s.calls)
        assertEquals(92, s.percent)
        assertEquals(Level.DANGEROUS, s.level)
    }

    @Test
    fun aRefreshedSafeRatingOnAnOlderCallRemovesTheBlockSuggestion() {
        val entries = calls(3).toMutableList()
        entries[2] = entries[2].withOutcome(found(10, 20), checkedAt = now)
        assertTrue(HistoryInsights.suggestions(entries, emptySet(), emptySet()).isEmpty())
    }

    @Test
    fun fewCallsOrALowRatingAreNotSuggested() {
        assertTrue(HistoryInsights.suggestions(calls(2), emptySet(), emptySet()).isEmpty())
        assertTrue(HistoryInsights.suggestions(calls(5, percent = 59), emptySet(), emptySet()).isEmpty())
        assertEquals(1, HistoryInsights.suggestions(calls(3, percent = 60), emptySet(), emptySet()).size) // exactly at the limits
    }

    @Test
    fun blockedAndExcludedNumbersAreNotSuggestedAgain() {
        assertTrue(HistoryInsights.suggestions(calls(4), setOf(key), emptySet()).isEmpty())
        assertTrue(HistoryInsights.suggestions(calls(4), emptySet(), setOf(key)).isEmpty())
    }

    @Test
    fun aNumberWithNoRatingIsNeverSuggestedHoweverOftenItCalls() {
        val unrated = (1..6).map { HistoryEntry.create(now - it * 60_000L, key, LookupOutcome.NotFound("u"), answered = false) }
        assertTrue(HistoryInsights.suggestions(unrated, emptySet(), emptySet()).isEmpty())
        val unreachable = (1..6).map { HistoryEntry.autoBlocked(now - it * 60_000L, key) }
        assertTrue(HistoryInsights.suggestions(unreachable, emptySet(), emptySet()).isEmpty())
        assertTrue(HistoryInsights.suggestions(listOf(HistoryEntry.hidden(now), HistoryEntry.hidden(now - 1), HistoryEntry.hidden(now - 2)), emptySet(), emptySet()).isEmpty())
    }

    @Test
    fun theLatestRatingDecidesAndTheMostFrequentCallerComesFirst() {
        val rated = calls(3, percent = 70) + calls(5, percent = 95, number = "380501110000") + calls(3, percent = 99, number = "380502220000") +
            calls(4, percent = 80, number = "380503330000") + calls(3, percent = 90, number = "380504440000")
        val found = HistoryInsights.suggestions(rated, emptySet(), emptySet())
        assertEquals(HistoryInsights.MAX_SUGGESTIONS, found.size)
        assertEquals(listOf("380501110000", "380503330000", "380502220000"), found.map { it.number }) // 5 calls, 4 calls, then 3 calls by percent
    }

    @Test
    fun callCountCountsTheEntriesOfOneNumber() {
        val all = calls(3) + calls(2, number = "380501110000") + HistoryEntry.hidden(now)
        assertEquals(3, HistoryInsights.callCount(all, key))
        assertEquals(2, HistoryInsights.callCount(all, "380501110000"))
        assertEquals(0, HistoryInsights.callCount(all, ""))
        assertEquals(0, HistoryInsights.callCount(all, "380509999999"))
    }

    // ---- the history screen ----------------------------------------------------------------------------------

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun texts(root: View) = views(root).filterIsInstance<TextView>().map { it.text.toString() }

    private fun open(): HistoryActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(HistoryActivity::class.java).setup().get()
    }

    @Test
    fun theScreenOffersToBlockARepeatCallerAndCountsItsCalls() {
        val t = System.currentTimeMillis()
        repeat(3) { HistoryStore.add(app, HistoryEntry.create(t - it * 60_000L, key, found(92, 14), answered = false)) }
        val activity = open()
        val shown = texts(activity.window.decorView)
        assertTrue(shown.contains("Suggested to block"))
        assertTrue(shown.contains("92% · calls: 3"))
        assertEquals(3, shown.count { it.contains("Calls from this number: 3") })

        views(activity.window.decorView).first { it is TextView && it.text.toString() == "Block" }.performClick()
        assertTrue(AppPrefs.isBlocked(app, number))
        assertFalse(texts(activity.window.decorView).contains("Suggested to block"))
    }

    @Test
    fun noSuggestionBelowThreeCalls() {
        val t = System.currentTimeMillis()
        repeat(2) { HistoryStore.add(app, HistoryEntry.create(t - it * 60_000L, key, found(92, 14), answered = false)) }
        val shown = texts(open().window.decorView)
        assertFalse(shown.contains("Suggested to block"))
        assertEquals(2, shown.count { it.contains("Calls from this number: 2") })
    }

    @Test
    fun clearingHistoryAlsoRemovesSuggestedCallersFromTheScreen() {
        calls(3).forEach { HistoryStore.add(app, it) }
        val activity = open()
        val decor = activity.window.decorView
        assertTrue(texts(decor).contains(activity.getString(R.string.history_suggest_title)))
        views(decor).filterIsInstance<TextView>().single { it.text == activity.getString(R.string.history_clear) }.performClick()
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(HistoryStore.list(app).isEmpty())
        assertTrue(texts(decor).contains(activity.getString(R.string.history_empty)))
        assertFalse(texts(decor).contains(NumberNormalizer.pretty(key)))
    }

    @Test
    fun aSingleCallShowsNoCounter() {
        HistoryStore.add(app, HistoryEntry.create(System.currentTimeMillis(), key, found(92, 14), answered = false))
        assertTrue(texts(open().window.decorView).none { it.contains("Calls from this number") })
    }
}
