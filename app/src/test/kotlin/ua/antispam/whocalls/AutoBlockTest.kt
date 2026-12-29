package ua.antispam.whocalls

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.concurrent.atomic.AtomicInteger

/** A call log with just the rows a test puts in [rows]; ignores the query like a provider that does not filter. */
class FakeOutgoingProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val cursor = MatrixCursor(arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE))
        rows.forEach { cursor.addRow(arrayOf<Any?>(it.first, it.second, it.third)) }
        return cursor
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        /** number, date, type */
        var rows: List<Triple<String, Long, Int>> = emptyList()
    }
}

/** The automatic rules: pause, schedule, numbers I called, country codes and the rating rule. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoBlockTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun withPhoneBook(permission: Boolean = true) {
        Robolectric.buildContentProvider(FakeContactsProvider::class.java).create(ContactsContract.AUTHORITY)
        if (permission) shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
    }

    private fun at(hour: Int, minute: Int = 0): Long =
        Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0) }.timeInMillis

    private fun verdict(raw: String?, now: Long = System.currentTimeMillis()) = CallPolicy.verdict(app, raw, now)

    // ---- schedule window ------------------------------------------------------------------------

    @Test
    fun aWindowThatWrapsMidnight() {
        val night = { m: Int -> CallPolicy.inWindow(22 * 60, 8 * 60, m) }
        assertTrue(night(23 * 60))
        assertTrue(night(0))
        assertTrue(night(7 * 60 + 59))
        assertTrue(night(22 * 60))
        assertFalse(night(8 * 60)) // the end is not inside
        assertFalse(night(12 * 60))
        assertFalse(night(21 * 60 + 59))
    }

    @Test
    fun aDaytimeWindowAndAFullDay() {
        assertTrue(CallPolicy.inWindow(9 * 60, 18 * 60, 9 * 60))
        assertFalse(CallPolicy.inWindow(9 * 60, 18 * 60, 18 * 60))
        assertFalse(CallPolicy.inWindow(9 * 60, 18 * 60, 3 * 60))
        assertTrue(CallPolicy.inWindow(600, 600, 123)) // same start and end: the whole day
    }

    @Test
    fun theAllowListFollowsItsScheduleWhenOne_IsSet() {
        withPhoneBook()
        AppPrefs.setBlockUnknown(app, true)
        AppPrefs.setBlockUnknownScheduled(app, true) // default 22:00 - 08:00
        assertEquals(CallPolicy.Verdict.NOT_IN_CONTACTS, verdict("+380671234567", at(23)))
        assertEquals(CallPolicy.Verdict.NOT_IN_CONTACTS, verdict("+380671234567", at(3)))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+380671234567", at(12)))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+380501112233", at(23))) // a contact, even at night
        AppPrefs.setBlockUnknownScheduled(app, false) // no schedule: always
        assertEquals(CallPolicy.Verdict.NOT_IN_CONTACTS, verdict("+380671234567", at(12)))
    }

    @Test
    fun hiddenNumbersFollowTheScheduleToo() {
        withPhoneBook()
        AppPrefs.setBlockUnknown(app, true)
        AppPrefs.setBlockHidden(app, true)
        AppPrefs.setBlockUnknownScheduled(app, true)
        assertEquals(CallPolicy.Verdict.HIDDEN_NUMBER, verdict(null, at(2)))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict(null, at(14)))
    }

    @Test
    fun theScheduleCanBeChanged() {
        AppPrefs.setSchedule(app, 9 * 60, 17 * 60 + 30)
        assertEquals(9 * 60, AppPrefs.scheduleStart(app))
        assertEquals(17 * 60 + 30, AppPrefs.scheduleEnd(app))
        AppPrefs.setSchedule(app, 99_999, -5) // clamped into a day
        assertEquals(24 * 60 - 1, AppPrefs.scheduleStart(app))
        assertEquals(0, AppPrefs.scheduleEnd(app))
    }

    // ---- pause ----------------------------------------------------------------------------------

    @Test
    fun pauseSuspendsTheAutomaticRulesButNotTheBlocklist() {
        withPhoneBook()
        AppPrefs.setBlockUnknown(app, true)
        AppPrefs.addBlockedPrefix(app, "+7")
        AppPrefs.addBlockedNumber(app, "0991110000")
        val now = 1_000_000L
        assertEquals(CallPolicy.Verdict.NOT_IN_CONTACTS, verdict("+380671234567", now))
        AppPrefs.pauseFor(app, 60_000, now)
        assertTrue(AppPrefs.isPaused(app, now + 59_999))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+380671234567", now + 1))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+79161234567", now + 1))
        assertEquals(CallPolicy.Verdict.BLOCKLISTED, verdict("0991110000", now + 1)) // the own list always works
        assertFalse(AppPrefs.isPaused(app, now + 60_001)) // it ends by itself
        assertEquals(CallPolicy.Verdict.NOT_IN_CONTACTS, verdict("+380671234567", now + 60_001))
    }

    @Test
    fun resumeEndsThePauseAtOnce() {
        AppPrefs.pauseFor(app)
        assertTrue(AppPrefs.isPaused(app))
        assertTrue(AppPrefs.pausedUntil(app) > System.currentTimeMillis())
        AppPrefs.resume(app)
        assertFalse(AppPrefs.isPaused(app))
        assertEquals(0L, AppPrefs.pausedUntil(app))
    }

    @Test
    fun aPausedHiddenNumberRings() {
        AppPrefs.setBlockUnknown(app, true)
        AppPrefs.setBlockHidden(app, true)
        assertEquals(CallPolicy.Verdict.HIDDEN_NUMBER, verdict(null))
        AppPrefs.pauseFor(app)
        assertEquals(CallPolicy.Verdict.ALLOW, verdict(null))
    }

    // ---- numbers I called ------------------------------------------------------------------------

    private fun withOutgoing(vararg numbers: String, ago: Long = 3_600_000L, type: Int = CallLog.Calls.OUTGOING_TYPE) {
        FakeOutgoingProvider.rows = numbers.map { Triple(it, System.currentTimeMillis() - ago, type) }
        Robolectric.buildContentProvider(FakeOutgoingProvider::class.java).create(CallLog.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALL_LOG)
    }

    @Test
    fun theLogYieldsOnlyRecentOutgoingNumbers() {
        FakeOutgoingProvider.rows = listOf(
            Triple("+380671234567", System.currentTimeMillis() - 1_000, CallLog.Calls.OUTGOING_TYPE),
            Triple("+380501110000", System.currentTimeMillis() - 1_000, CallLog.Calls.MISSED_TYPE), // not a call of mine
            Triple("+48600000000", 5_000L, CallLog.Calls.OUTGOING_TYPE), // long ago
            Triple("", System.currentTimeMillis(), CallLog.Calls.OUTGOING_TYPE), // no number
        )
        Robolectric.buildContentProvider(FakeOutgoingProvider::class.java).create(CallLog.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALL_LOG)
        val keys = CallLogReader.outgoingKeys(app, sinceMillis = System.currentTimeMillis() - 86_400_000L)
        assertEquals(setOf("380671234567"), keys)
    }

    @Test
    fun withoutTheLogPermissionNoOutgoingNumberIsKnown() {
        FakeOutgoingProvider.rows = listOf(Triple("+380671234567", System.currentTimeMillis(), CallLog.Calls.OUTGOING_TYPE))
        Robolectric.buildContentProvider(FakeOutgoingProvider::class.java).create(CallLog.AUTHORITY)
        assertTrue(CallLogReader.outgoingKeys(app, 0).isEmpty())
    }

    @Test
    fun aCallBackFromANumberICalledGetsThroughTheAllowList() {
        withPhoneBook()
        withOutgoing("0671234567")
        AppPrefs.setBlockUnknown(app, true)
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+380671234567"))
        assertEquals(CallPolicy.Verdict.NOT_IN_CONTACTS, verdict("+380509999999")) // somebody I never called
        AppPrefs.setAllowRecentOutgoing(app, false)
        assertEquals(CallPolicy.Verdict.NOT_IN_CONTACTS, verdict("+380671234567"))
    }

    // ---- country codes ---------------------------------------------------------------------------

    @Test
    fun prefixesAreNormalisedAndTheOwnCountryIsProtected() {
        assertEquals("7", AppPrefs.normalizePrefix("+7"))
        assertEquals("375", AppPrefs.normalizePrefix(" +375 "))
        assertEquals("375", AppPrefs.normalizePrefix("00375"))
        assertEquals("38044", AppPrefs.normalizePrefix("+380 44")) // Kyiv landlines: more than the country
        assertNull(AppPrefs.normalizePrefix("+3")) // would hit Ukraine
        assertNull(AppPrefs.normalizePrefix("+38"))
        assertNull(AppPrefs.normalizePrefix("+380"))
        assertEquals("38044", AppPrefs.normalizePrefix("044")) // a Ukrainian national code: Kyiv
        assertEquals("380412", AppPrefs.normalizePrefix(" 0412 "))
        assertEquals("38044", AppPrefs.normalizePrefix("+38 044"))
        assertNull(AppPrefs.normalizePrefix("04")) // two digits would name a whole group of regions
        assertNull(AppPrefs.normalizePrefix("0"))
        assertEquals("44", AppPrefs.normalizePrefix("0044")) // 00 + 44: the United Kingdom
        assertNull(AppPrefs.normalizePrefix("7")) // needs the plus (or 00)
        assertNull(AppPrefs.normalizePrefix("+"))
        assertNull(AppPrefs.normalizePrefix("+0"))
        assertNull(AppPrefs.normalizePrefix("+1234567890")) // too long to be a prefix
    }

    @Test
    fun prefixesAreStoredSortedWithoutDuplicates() {
        assertTrue(AppPrefs.addBlockedPrefix(app, "+7"))
        assertTrue(AppPrefs.addBlockedPrefix(app, "+375"))
        assertFalse(AppPrefs.addBlockedPrefix(app, "00375"))
        assertFalse(AppPrefs.addBlockedPrefix(app, "+380"))
        assertEquals(listOf("375", "7"), AppPrefs.blockedPrefixes(app))
        AppPrefs.removeBlockedPrefix(app, "7")
        assertEquals(listOf("375"), AppPrefs.blockedPrefixes(app))
    }

    @Test
    fun aBlockedPrefixRejectsOnlyStrangers() {
        withPhoneBook()
        AppPrefs.addBlockedPrefix(app, "+7")
        AppPrefs.addIgnoredNumber(app, "+7 916 000 00 00")
        assertEquals(CallPolicy.Verdict.PREFIX, verdict("+79161234567"))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+79160000000")) // on the exceptions list
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+380671234567")) // another country
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("0671234567"))
    }

    @Test
    fun aBlockedPrefixLetsThroughANumberICalled() {
        withPhoneBook()
        withOutgoing("+79161234567")
        AppPrefs.addBlockedPrefix(app, "+7")
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+79161234567"))
        assertEquals(CallPolicy.Verdict.PREFIX, verdict("+79169999999"))
    }

    @Test
    fun aPrefixDoesNothingWithoutTheContactsPermission() {
        withPhoneBook(permission = false)
        AppPrefs.addBlockedPrefix(app, "+7")
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+79161234567")) // cannot tell who is a contact: fails open
    }

    @Test
    fun theOwnBlocklistStillBeatsEverythingElse() {
        withPhoneBook()
        AppPrefs.addBlockedNumber(app, "+380501112233") // a contact
        assertEquals(CallPolicy.Verdict.BLOCKLISTED, verdict("+380501112233"))
    }

    // ---- the rating rule -------------------------------------------------------------------------

    private fun found(percent: Int, ratings: Int) = LookupOutcome.Found(
        NumberInfo("https://example.invalid/nomer/0679990000", percent, Level.DANGEROUS, ratings, "01.10.2026", null, emptyList()),
    )

    private class Counting(val outcome: LookupOutcome, val delayMs: Long = 0) : (String) -> LookupOutcome {
        val calls = AtomicInteger()
        override fun invoke(raw: String): LookupOutcome {
            calls.incrementAndGet()
            if (delayMs > 0) Thread.sleep(delayMs)
            return outcome
        }
    }

    private fun ratingOn(threshold: Int = 80) {
        withPhoneBook()
        AppPrefs.setAutoBlockDangerous(app, true)
        AppPrefs.setAutoBlockThreshold(app, threshold)
    }

    @Test
    fun aNumberRatedDangerousIsRejectedBeforeItRings() {
        ratingOn()
        val lookup = Counting(found(92, 14))
        val decision = CallPolicy.screen(app, "+380679990000", lookup = lookup)
        assertEquals(CallPolicy.Verdict.DANGEROUS_RATING, decision.verdict)
        assertEquals(92, ((decision.outcome as LookupOutcome.Found).info).percent)
        assertEquals(1, lookup.calls.get())
    }

    @Test
    fun fewRatingsOrALowPercentageDoNotCount() {
        ratingOn()
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, "+380679990000", lookup = Counting(found(95, 2))).verdict) // a single angry person
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, "+380679990000", lookup = Counting(found(79, 40))).verdict)
        assertEquals(CallPolicy.Verdict.DANGEROUS_RATING, CallPolicy.screen(app, "+380679990000", lookup = Counting(found(80, 3))).verdict) // exactly at the limits
    }

    @Test
    fun theThresholdIsTheUsers() {
        ratingOn(threshold = 60)
        assertEquals(CallPolicy.Verdict.DANGEROUS_RATING, CallPolicy.screen(app, "+380679990000", lookup = Counting(found(65, 9))).verdict)
        AppPrefs.setAutoBlockThreshold(app, 90)
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, "+380679990000", lookup = Counting(found(65, 9))).verdict)
        AppPrefs.setAutoBlockThreshold(app, 5) // clamped to the lowest allowed
        assertEquals(AppPrefs.MIN_AUTO_BLOCK_THRESHOLD, AppPrefs.autoBlockThreshold(app))
    }

    @Test
    fun noAnswerFromTheSiteMeansTheCallRings() {
        ratingOn()
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, "+380679990000", lookup = Counting(LookupOutcome.NotFound("u"))).verdict)
        val failure = LookupOutcome.Failure(LookupOutcome.Failure.Reason.RATE_LIMITED, null)
        val decision = CallPolicy.screen(app, "+380679990000", lookup = Counting(failure))
        assertEquals(CallPolicy.Verdict.ALLOW, decision.verdict)
        assertEquals(failure, decision.outcome) // kept for the diagnostics
    }

    @Test
    fun aSlowSiteIsNotWaitedFor() {
        ratingOn()
        val started = System.currentTimeMillis()
        val decision = CallPolicy.screen(app, "+380679990000", timeoutMs = 80, lookup = Counting(found(99, 50), delayMs = 1_500))
        assertEquals(CallPolicy.Verdict.ALLOW, decision.verdict)
        assertNull(decision.outcome)
        assertTrue("answered in time", System.currentTimeMillis() - started < 1_000)
    }

    @Test
    fun theWholeDecisionKeepsToOneBudget() {
        ratingOn()
        // The phone book and the call log already used the budget: the site is not asked at all.
        val lookup = Counting(found(99, 50))
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, "+380679990000", lookup = lookup, budgetMs = 0).verdict)
        assertEquals(0, lookup.calls.get())
        // What is left of the budget caps the wait, even when the site's own timeout would be longer.
        val started = System.currentTimeMillis()
        val slow = Counting(found(99, 50), delayMs = 1_500)
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, "+380679990000", timeoutMs = 3_000, lookup = slow, budgetMs = 500).verdict)
        assertTrue("answered within the budget", System.currentTimeMillis() - started < 1_200)
    }

    @Test
    fun trustedNumbersAreNeverLookedUp() {
        ratingOn()
        AppPrefs.addIgnoredNumber(app, "0679990000")
        val lookup = Counting(found(99, 50))
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, "+380679990000", lookup = lookup).verdict) // an exception
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, "+380501112233", lookup = lookup).verdict) // a contact
        assertEquals(0, lookup.calls.get())
    }

    @Test
    fun theRatingRuleIsOffByDefaultAndNeedsContactsAndNoPause() {
        withPhoneBook()
        val lookup = Counting(found(99, 50))
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, "+380679990000", lookup = lookup).verdict)
        assertEquals(0, lookup.calls.get()) // off: not even a request

        AppPrefs.setAutoBlockDangerous(app, true)
        AppPrefs.pauseFor(app)
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, "+380679990000", lookup = lookup).verdict)
        assertEquals(0, lookup.calls.get()) // paused
    }

    @Test
    fun withoutTheContactsPermissionTheRatingRuleFailsOpen() {
        withPhoneBook(permission = false)
        AppPrefs.setAutoBlockDangerous(app, true)
        val lookup = Counting(found(99, 50))
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, "+380679990000", lookup = lookup).verdict)
        assertEquals(0, lookup.calls.get())
    }

    @Test
    fun theBlocklistAndTheOtherRulesComeBeforeTheLookup() {
        ratingOn()
        AppPrefs.addBlockedNumber(app, "0679990000")
        val lookup = Counting(found(10, 50))
        assertEquals(CallPolicy.Verdict.BLOCKLISTED, CallPolicy.screen(app, "+380679990000", lookup = lookup).verdict)
        assertEquals(0, lookup.calls.get())
        AppPrefs.setBlockUnknown(app, true)
        assertEquals(CallPolicy.Verdict.NOT_IN_CONTACTS, CallPolicy.screen(app, "+380671234567", lookup = lookup).verdict)
        assertEquals(0, lookup.calls.get())
    }

    @Test
    fun hiddenNumbersAndServiceCodesAreNeverLookedUp() {
        ratingOn()
        val lookup = Counting(found(99, 50))
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, null, lookup = lookup).verdict)
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.screen(app, "112", lookup = lookup).verdict)
        assertEquals(0, lookup.calls.get())
    }
}
