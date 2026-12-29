package ua.antispam.whocalls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure part of the call-log scan: grouping the calls by number and applying the user's filters. */
class CallLogScanTest {
    private fun call(raw: String, time: Long, answered: Boolean = false) =
        LoggedCall(raw, NumberNormalizer.key(raw), time, answered)

    private val calls = listOf(
        call("+380670001122", 5_000, answered = true),
        call("0501110000", 4_000),
        call("0670001122", 3_000), // same person as the first one, another spelling
        call("", 2_500), // hidden number
        call("112", 2_400), // service code
        call("+48600000000", 2_000),
        call("818380501110000", 1_000), // extra-line prefix, same number as the second one
    )

    // ---- grouping --------------------------------------------------------------------------

    @Test
    fun callsOfTheSameNumberAreMergedWhateverTheSpelling() {
        val targets = CallLogScan.group(calls)
        assertEquals(listOf("380670001122", "380501110000", "48600000000"), targets.map { it.key })
        assertEquals(2, targets.first { it.key == "380670001122" }.calls.size)
        assertEquals(2, targets.first { it.key == "380501110000" }.calls.size)
    }

    @Test
    fun hiddenNumbersAndServiceCodesAreLeftOut() {
        val keys = CallLogScan.group(calls).map { it.key }
        assertTrue(keys.none { it.isEmpty() || it == "112" })
    }

    @Test
    fun targetsAreOrderedByTheirLatestCall() {
        val targets = CallLogScan.group(calls)
        assertEquals(listOf(5_000L, 4_000L, 2_000L), targets.map { it.last.time })
    }

    @Test
    fun missedCountCoversMissedAndDeclined() {
        val target = CallLogScan.group(calls).first { it.key == "380670001122" }
        assertEquals(1, target.missedCount)
        assertTrue(target.last.answered)
    }

    @Test
    fun theRawNumberOfATargetIsTheNewestSpelling() {
        val target = CallLogScan.group(calls).first { it.key == "380670001122" }
        assertEquals("+380670001122", target.raw)
    }

    // ---- filters ---------------------------------------------------------------------------

    private val targets = CallLogScan.group(calls)
    private val ignored = setOf("380501110000")
    private val contact: (CallLogScan.Target) -> Boolean = { it.key == "380670001122" }

    private fun keys(skipFilter: Boolean, skipContacts: Boolean) =
        CallLogScan.filter(targets, ignored, skipFilter, skipContacts, contact).map { it.key }.toSet()

    @Test
    fun withBothFiltersOffEveryNumberStays() {
        assertEquals(setOf("380670001122", "380501110000", "48600000000"), keys(skipFilter = false, skipContacts = false))
    }

    @Test
    fun ignoringThePhoneBookDropsOnlyContacts() {
        assertEquals(setOf("380501110000", "48600000000"), keys(skipFilter = false, skipContacts = true))
    }

    @Test
    fun ignoringTheOwnFilterDropsOnlyTheListedNumbers() {
        assertEquals(setOf("380670001122", "48600000000"), keys(skipFilter = true, skipContacts = false))
    }

    @Test
    fun bothFiltersCombine() {
        assertEquals(setOf("48600000000"), keys(skipFilter = true, skipContacts = true))
    }

    @Test
    fun theContactCheckIsOnlyUsedWhenAskedFor() {
        var asked = 0
        CallLogScan.filter(targets, ignored, skipFilter = false, skipContacts = false) { asked++; false }
        assertEquals(0, asked) // no contact lookups at all when the phone book is not being ignored
    }
}
