package ua.antispam.whocalls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val url = "https://example.invalid/nomer/0670001122"

    private fun found(percent: Int, level: Level, ratings: Int, owner: String? = null) =
        LookupOutcome.Found(NumberInfo(url, percent, level, ratings, "01.10.2026", owner, emptyList()))

    private fun entry(time: Long, outcome: LookupOutcome = LookupOutcome.NotFound(url), answered: Boolean = false, number: String = "380670001122") =
        HistoryEntry.create(time = time, number = number, outcome = outcome, answered = answered)

    // ---- entries ---------------------------------------------------------------------------

    @Test
    fun foundOutcomeIsSummarised() {
        val e = entry(1_000, found(92, Level.DANGEROUS, 14, owner = "ТОВ «Приклад»"))
        assertEquals(HistoryEntry.Kind.FOUND, e.kind)
        assertEquals(Level.DANGEROUS, e.level)
        assertEquals(92, e.percent)
        assertEquals(14, e.ratings)
        assertEquals("ТОВ «Приклад»", e.owner)
    }

    @Test
    fun notFoundAndFailureKeepNoLevel() {
        val notFound = entry(1_000)
        assertEquals(HistoryEntry.Kind.NOT_FOUND, notFound.kind)
        assertNull(notFound.level)
        val failed = entry(1_000, LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, url))
        assertEquals(HistoryEntry.Kind.FAILED, failed.kind)
    }

    @Test
    fun hiddenNumberEntryHasNoNumber() {
        val e = HistoryEntry.hidden(5_000)
        assertEquals(HistoryEntry.Kind.HIDDEN, e.kind)
        assertEquals("", e.number)
    }

    @Test
    fun idsAreUniqueAndIncreasing() {
        val ids = List(50) { HistoryStore.nextId() }
        assertEquals(ids.sorted(), ids)
        assertEquals(50, ids.toSet().size)
    }

    // ---- store -----------------------------------------------------------------------------

    @Test
    fun storeStartsEmpty() {
        assertEquals(emptyList<HistoryEntry>(), HistoryStore.list(app))
    }

    @Test
    fun entriesComeBackNewestFirstWithAllFields() {
        val older = entry(1_000, found(40, Level.NEUTRAL, 3), answered = true)
        val newer = entry(2_000, found(92, Level.DANGEROUS, 14, owner = "Власник"))
        HistoryStore.add(app, older)
        HistoryStore.add(app, newer)
        assertEquals(listOf(newer, older), HistoryStore.list(app))
    }

    @Test
    fun hiddenEntryRoundTrips() {
        val hidden = HistoryEntry.hidden(3_000)
        HistoryStore.add(app, hidden)
        assertEquals(listOf(hidden), HistoryStore.list(app))
    }

    @Test
    fun answeredFlagAndOutcomeCanBeUpdated() {
        val e = entry(1_000, LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, url))
        HistoryStore.add(app, e)
        HistoryStore.markAnswered(app, e.id)
        HistoryStore.updateOutcome(app, e.id, found(75, Level.ANNOYING, 1))
        val stored = HistoryStore.list(app).single()
        assertTrue(stored.answered)
        assertEquals(HistoryEntry.Kind.FOUND, stored.kind)
        assertEquals(Level.ANNOYING, stored.level)
        assertEquals(e.time, stored.time)
    }

    @Test
    fun updatingAnUnknownIdChangesNothing() {
        val e = entry(1_000)
        HistoryStore.add(app, e)
        HistoryStore.markAnswered(app, e.id + 999)
        assertFalse(HistoryStore.list(app).single().answered)
    }

    @Test
    fun entryCanBeRemovedAndHistoryCleared() {
        val a = entry(1_000)
        val b = entry(2_000)
        HistoryStore.add(app, a)
        HistoryStore.add(app, b)
        HistoryStore.remove(app, a.id)
        assertEquals(listOf(b), HistoryStore.list(app))
        HistoryStore.clear(app)
        assertEquals(emptyList<HistoryEntry>(), HistoryStore.list(app))
    }

    @Test
    fun onlyTheNewestEntriesAreKept() {
        repeat(HistoryStore.MAX_ENTRIES + 25) { HistoryStore.add(app, entry(1_000L + it)) }
        val all = HistoryStore.list(app)
        assertEquals(HistoryStore.MAX_ENTRIES, all.size)
        assertEquals(1_000L + HistoryStore.MAX_ENTRIES + 24, all.first().time)
        assertEquals(1_000L + 25, all.last().time)
    }

    @Test
    fun corruptFileIsTreatedAsEmptyAndRecovers() {
        File(app.filesDir, "call_history.json").writeText("{ this is not json")
        assertEquals(emptyList<HistoryEntry>(), HistoryStore.list(app))
        val e = entry(1_000)
        HistoryStore.add(app, e)
        assertEquals(listOf(e), HistoryStore.list(app))
    }

    @Test
    fun noCommentTextIsEverWrittenToDisk() {
        val comment = PageComment(Level.DANGEROUS, "Небезпечний", "СЕКРЕТНИЙ ТЕКСТ КОМЕНТАРЯ", "01.10.2026")
        val outcome = LookupOutcome.Found(NumberInfo(url, 92, Level.DANGEROUS, 1, "01.10.2026", null, listOf(comment)))
        HistoryStore.add(app, entry(1_000, outcome))
        val text = File(app.filesDir, "call_history.json").readText()
        assertFalse(text.contains("СЕКРЕТНИЙ"))
    }

    // ---- import from the call log ----------------------------------------------------------

    @Test
    fun importAddsNewCallsAndKeepsTheOrder() {
        val live = entry(10_000_000)
        HistoryStore.add(app, live)
        val added = HistoryStore.importNew(app, listOf(entry(9_000_000, number = "48600000000"), entry(11_000_000, number = "380501110000")))
        assertEquals(2, added)
        assertEquals(listOf(11_000_000L, 10_000_000L, 9_000_000L), HistoryStore.list(app).map { it.time })
    }

    @Test
    fun aCallAlreadyCheckedLiveIsNotImportedAgain() {
        HistoryStore.add(app, entry(10_000_000))
        // The call log says the same number rang 40 s earlier: the same call.
        val added = HistoryStore.importNew(app, listOf(entry(10_000_000 - 40_000)))
        assertEquals(0, added)
        assertEquals(1, HistoryStore.list(app).size)
    }

    @Test
    fun theSameNumberHoursLaterIsADifferentCall() {
        HistoryStore.add(app, entry(10_000_000))
        val added = HistoryStore.importNew(app, listOf(entry(10_000_000 - 3_600_000)))
        assertEquals(1, added)
    }

    @Test
    fun importingTwiceAddsNothingTheSecondTime() {
        val batch = listOf(entry(5_000_000, number = "48600000000"), entry(6_000_000, number = "380501110000"))
        assertEquals(2, HistoryStore.importNew(app, batch))
        assertEquals(0, HistoryStore.importNew(app, batch))
        assertEquals(2, HistoryStore.list(app).size)
    }

    @Test
    fun importRespectsTheHistoryCap() {
        val batch = List(HistoryStore.MAX_ENTRIES + 30) { entry(1_000_000L * (it + 1), number = "48600${1000 + it}") }
        assertEquals(HistoryStore.MAX_ENTRIES, HistoryStore.importNew(app, batch))
        val stored = HistoryStore.list(app)
        assertEquals(HistoryStore.MAX_ENTRIES, stored.size)
        assertEquals(1_000_000L * (HistoryStore.MAX_ENTRIES + 30), stored.first().time) // the newest survive
        assertEquals(0, HistoryStore.importNew(app, batch))
    }

    // ---- date formatting -------------------------------------------------------------------

    private val kyiv = TimeZone.getTimeZone("Europe/Kyiv")

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance(kyiv).apply { clear(); set(year, month - 1, day, hour, minute) }.timeInMillis

    @Test
    fun todayYesterdayAndOlderDates() {
        val now = at(2026, 10, 16, 15, 0)
        assertEquals("Сьогодні, 14:32", HistoryFormat.whenText(now, at(2026, 10, 16, 14, 32), kyiv, "Сьогодні", "Вчора"))
        assertEquals("Вчора, 09:05", HistoryFormat.whenText(now, at(2026, 10, 15, 9, 5), kyiv, "Сьогодні", "Вчора"))
        assertEquals("12.10.2026, 18:05", HistoryFormat.whenText(now, at(2026, 10, 12, 18, 5), kyiv, "Сьогодні", "Вчора"))
    }

    @Test
    fun yesterdayAcrossNewYearAndMidnightBoundaries() {
        val now = at(2027, 1, 1, 0, 10)
        assertEquals("Yesterday, 23:59", HistoryFormat.whenText(now, at(2026, 12, 31, 23, 59), kyiv, "Today", "Yesterday"))
        assertEquals("Today, 00:05", HistoryFormat.whenText(now, at(2027, 1, 1, 0, 5), kyiv, "Today", "Yesterday"))
        assertEquals("30.12.2026, 12:00", HistoryFormat.whenText(now, at(2026, 12, 30, 12, 0), kyiv, "Today", "Yesterday"))
    }
}
