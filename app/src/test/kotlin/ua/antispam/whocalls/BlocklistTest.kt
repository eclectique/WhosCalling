package ua.antispam.whocalls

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
import org.robolectric.annotation.Config

/** The user's own blocklist and how the call-screening service uses it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BlocklistTest {
    private val app get() = RuntimeEnvironment.getApplication()

    // ---- list -------------------------------------------------------------------------------

    @Test
    fun blocklistStartsEmpty() {
        assertEquals(emptyList<String>(), AppPrefs.blockedNumbers(app))
    }

    @Test
    fun aNumberIsBlockedInEverySpelling() {
        assertTrue(AppPrefs.addBlockedNumber(app, "+380 67 000 11 22"))
        assertTrue(AppPrefs.isBlocked(app, "0670001122"))
        assertTrue(AppPrefs.isBlocked(app, "+380670001122"))
        assertTrue(AppPrefs.isBlocked(app, "818380670001122")) // extra-line prefix
        assertFalse(AppPrefs.isBlocked(app, "0670001123"))
    }

    @Test
    fun duplicatesAndInvalidNumbersAreRejected() {
        assertTrue(AppPrefs.addBlockedNumber(app, "0670001122"))
        assertFalse(AppPrefs.addBlockedNumber(app, "+380670001122"))
        assertFalse(AppPrefs.addBlockedNumber(app, "112"))
        assertFalse(AppPrefs.addBlockedNumber(app, ""))
        assertEquals(1, AppPrefs.blockedNumbers(app).size)
    }

    @Test
    fun aNumberCanBeUnblocked() {
        AppPrefs.addBlockedNumber(app, "0670001122")
        AppPrefs.removeBlockedNumber(app, "380670001122")
        assertFalse(AppPrefs.isBlocked(app, "0670001122"))
    }

    @Test
    fun theBlocklistAndTheExceptionsListAreSeparate() {
        AppPrefs.addBlockedNumber(app, "0670001122")
        assertEquals(emptyList<String>(), AppPrefs.ignoredNumbers(app))
        AppPrefs.addIgnoredNumber(app, "0501110000")
        assertEquals(listOf("380670001122"), AppPrefs.blockedNumbers(app))
    }

    // ---- what the screening service does ---------------------------------------------------

    @Test
    fun hiddenNumbersAndServiceCodesCanNeverBeBlocked() {
        AppPrefs.addBlockedNumber(app, "0670001122")
        assertFalse(CallPolicy.isBlocked(app, null))
        assertFalse(CallPolicy.isBlocked(app, ""))
        assertFalse(CallPolicy.isBlocked(app, "112")) // emergency
    }

    @Test
    fun onlyBlocklistedNumbersAreTurnedAway() {
        AppPrefs.addBlockedNumber(app, "0670001122")
        assertTrue(CallPolicy.isBlocked(app, "+380670001122"))
        assertFalse(CallPolicy.isBlocked(app, "+380501110000"))
    }

    @Test
    fun aBlockedCallIsRejectedBeforeItRingsAndStaysInTheLog() {
        val response = CallPolicy.rejectResponse()
        assertTrue(response.disallowCall)
        assertTrue(response.rejectCall)
        assertTrue(response.skipNotification)
        assertFalse(response.skipCallLog)
        assertFalse(response.silenceCall)
    }

    @Test
    fun everyOtherCallIsAllowedUntouched() {
        val response = CallPolicy.allowResponse()
        assertFalse(response.disallowCall)
        assertFalse(response.rejectCall)
        assertFalse(response.silenceCall)
        assertFalse(response.skipCallLog)
    }

    // ---- history ----------------------------------------------------------------------------

    @Test
    fun aBlockedCallIsRecordedAsBlockedAndNotChecked() {
        val entry = HistoryEntry.autoBlocked(5_000, "380670001122")
        assertTrue(entry.blocked)
        assertEquals(HistoryEntry.Kind.FAILED, entry.kind) // never looked up
        HistoryStore.add(app, entry)
        val stored = HistoryStore.list(app).single()
        assertTrue(stored.blocked)
        assertEquals("380670001122", stored.number)
    }

    @Test
    fun oldHistoryFilesWithoutTheBlockedFlagStillLoad() {
        java.io.File(app.filesDir, "call_history.json").writeText(
            """[{"id":1,"t":1000,"n":"380670001122","k":"NOT_FOUND","lv":"","p":0,"c":0,"o":"","a":true}]""",
        )
        val stored = HistoryStore.list(app).single()
        assertFalse(stored.blocked)
        assertTrue(stored.answered)
    }

    private fun texts(view: View): List<String> {
        val out = ArrayList<String>()
        fun walk(v: View) {
            if (v is TextView) out += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(view)
        return out
    }

    @Test
    fun theHistoryRowSaysBlocked() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        val activity = Robolectric.buildActivity(HistoryActivity::class.java).setup().get()
        val row = activity.callRow(HistoryEntry.autoBlocked(System.currentTimeMillis(), "380670001122"), System.currentTimeMillis())
        val shown = texts(row)
        assertTrue(shown.any { it.contains("Заблоковано") })
        assertFalse(shown.any { it.contains("Без відповіді") })
    }
}
