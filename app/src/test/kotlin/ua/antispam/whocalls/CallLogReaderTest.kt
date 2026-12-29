package ua.antispam.whocalls

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.content.ContentResolver
import android.provider.CallLog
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

/** A call log with a few rows of every type; ignores the query, like a provider that does not filter. */
class FakeCallLogProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val cursor = MatrixCursor(arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE))
        ROWS.forEach { cursor.addRow(arrayOf<Any?>(it.first, it.second, it.third)) }
        return cursor
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        /** number, date, type */
        val ROWS = listOf(
            Triple("+380670001122", 9_000L, CallLog.Calls.INCOMING_TYPE),
            Triple("0501110000", 8_000L, CallLog.Calls.MISSED_TYPE),
            Triple("+48600000000", 7_000L, CallLog.Calls.REJECTED_TYPE),
            Triple("+380670001122", 6_000L, CallLog.Calls.OUTGOING_TYPE), // our own call: not a caller to check
            Triple("+380930002211", 5_000L, CallLog.Calls.BLOCKED_TYPE), // already blocked by the system
            Triple("", 4_000L, CallLog.Calls.MISSED_TYPE), // hidden number
            Triple("+380670009999", 100L, CallLog.Calls.MISSED_TYPE), // older than the period
        )
    }
}

/** Honors the provider-side limit: outgoing rows precede the incoming rows. */
class LimitedCallLogProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, args: Bundle?, signal: CancellationSignal?): Cursor {
        if (broken) throw IllegalStateException("Call log unavailable")
        val rows = listOf(CallLog.Calls.OUTGOING_TYPE, CallLog.Calls.OUTGOING_TYPE, CallLog.Calls.INCOMING_TYPE, CallLog.Calls.MISSED_TYPE)
        val selected = if (args?.getString(ContentResolver.QUERY_ARG_SQL_SELECTION).orEmpty().contains("${CallLog.Calls.TYPE} IN"))
            rows.filter { it != CallLog.Calls.OUTGOING_TYPE } else rows
        return MatrixCursor(arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE)).apply {
            selected.take(args?.getInt(ContentResolver.QUERY_ARG_LIMIT) ?: 100).forEachIndexed { i, type ->
                addRow(arrayOf<Any?>("+38067000112$i", 9_000L - i, type))
            }
        }
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    companion object { var broken = false }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CallLogReaderTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun withLog() {
        Robolectric.buildContentProvider(FakeCallLogProvider::class.java).create(CallLog.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALL_LOG)
    }

    @Test
    fun withoutPermissionNothingIsReadAndNothingCrashes() {
        Robolectric.buildContentProvider(FakeCallLogProvider::class.java).create(CallLog.AUTHORITY)
        assertFalse(CallLogReader.hasPermission(app))
        assertTrue(CallLogReader.read(app, sinceMillis = 0).isEmpty())
    }

    @Test
    fun onlyIncomingMissedAndDeclinedCallsInThePeriodAreReturned() {
        withLog()
        val calls = CallLogReader.read(app, sinceMillis = 1_000)
        assertEquals(listOf("+380670001122", "0501110000", "+48600000000", ""), calls.map { it.raw })
    }

    @Test
    fun answeredMeansAnIncomingCallThatWasPickedUp() {
        withLog()
        val byRaw = CallLogReader.read(app, sinceMillis = 1_000).associateBy { it.raw }
        assertTrue(byRaw.getValue("+380670001122").answered)
        assertFalse(byRaw.getValue("0501110000").answered) // missed
        assertFalse(byRaw.getValue("+48600000000").answered) // declined
    }

    @Test
    fun resultsAreNewestFirstWithCanonicalKeys() {
        withLog()
        val calls = CallLogReader.read(app, sinceMillis = 1_000)
        assertEquals(calls.map { it.time }.sortedDescending(), calls.map { it.time })
        assertEquals("380670001122", calls.first().key)
        assertNull(calls.last().key) // the hidden number has no key
    }

    @Test
    fun theLimitIsHonoured() {
        withLog()
        assertEquals(2, CallLogReader.read(app, sinceMillis = 1_000, limit = 2).size)
    }

    @Test fun outgoingCallsDoNotConsumeTheIncomingScanLimit() {
        LimitedCallLogProvider.broken = false
        Robolectric.buildContentProvider(LimitedCallLogProvider::class.java).create(CallLog.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALL_LOG)
        assertEquals(2, CallLogReader.read(app, sinceMillis = 1_000, limit = 2).size)
    }

    @Test fun aBrokenCallLogDoesNotCrashTheProcess() {
        LimitedCallLogProvider.broken = true
        Robolectric.buildContentProvider(LimitedCallLogProvider::class.java).create(CallLog.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALL_LOG)
        try { assertTrue(CallLogReader.read(app, sinceMillis = 1_000).isEmpty()) }
        finally { LimitedCallLogProvider.broken = false }
    }

    @Test
    fun theWholePipelineDropsHiddenNumbersAndMergesTheRest() {
        withLog()
        val targets = CallLogScan.group(CallLogReader.read(app, sinceMillis = 1_000))
        assertEquals(listOf("380670001122", "380501110000", "48600000000"), targets.map { it.key })
    }
}
