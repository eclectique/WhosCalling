package ua.antispam.whocalls

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.CallLog

/** One row of the phone's call log that the scan cares about. */
internal data class LoggedCall(
    /** The number exactly as the log stores it. */
    val raw: String,
    /** Canonical key ([NumberNormalizer.key]); null for hidden numbers and service codes. */
    val key: String?,
    val time: Long,
    val answered: Boolean,
)

/** Reads incoming, missed and declined calls from the system call log. Needs READ_CALL_LOG. */
internal object CallLogReader {
    fun hasPermission(context: Context) =
        context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    /**
     * Calls since [sinceMillis], newest first, at most [limit]. Answered = an incoming call that was picked up;
     * missed and declined calls are "not answered". The type / date filter is applied in code as well, so it
     * does not depend on the provider honouring the query.
     */
    fun read(context: Context, sinceMillis: Long, limit: Int = 1000): List<LoggedCall> {
        if (!hasPermission(context) || limit <= 0) return emptyList()
        val args = Bundle().apply {
            // Filter before the provider applies LIMIT, otherwise outgoing calls consume the scan's whole budget.
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${CallLog.Calls.DATE} >= ? AND ${CallLog.Calls.TYPE} IN (?, ?, ?)")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(sinceMillis.toString(),
                CallLog.Calls.INCOMING_TYPE.toString(), CallLog.Calls.MISSED_TYPE.toString(), CallLog.Calls.REJECTED_TYPE.toString()))
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${CallLog.Calls.DATE} DESC")
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
        }
        val columns = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE)
        val calls = ArrayList<LoggedCall>()
        try {
            context.contentResolver.query(CallLog.Calls.CONTENT_URI, columns, args, null)?.use { cursor ->
                val number = cursor.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
                val date = cursor.getColumnIndexOrThrow(CallLog.Calls.DATE)
                val type = cursor.getColumnIndexOrThrow(CallLog.Calls.TYPE)
                while (cursor.moveToNext() && calls.size < limit) {
                    val kind = cursor.getInt(type)
                    val time = cursor.getLong(date)
                    if (time < sinceMillis) continue
                    if (kind != CallLog.Calls.INCOMING_TYPE && kind != CallLog.Calls.MISSED_TYPE && kind != CallLog.Calls.REJECTED_TYPE) continue
                    val raw = cursor.getString(number).orEmpty()
                    calls += LoggedCall(raw, NumberNormalizer.key(raw), time, answered = kind == CallLog.Calls.INCOMING_TYPE)
                }
            }
        } catch (_: Exception) {
            return emptyList() // permission revoked or provider failure: never crash the scan worker/process
        }
        return calls.sortedByDescending { it.time }
    }
}

/** Numbers the user has called lately: a call back from one of them is expected, so it is let through. */
internal fun CallLogReader.outgoingKeys(context: Context, sinceMillis: Long, limit: Int = 500): Set<String> {
    if (!hasPermission(context)) return emptySet()
    val args = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${CallLog.Calls.DATE} >= ? AND ${CallLog.Calls.TYPE} = ?")
        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(sinceMillis.toString(), CallLog.Calls.OUTGOING_TYPE.toString()))
        putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${CallLog.Calls.DATE} DESC")
        putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
    }
    val keys = HashSet<String>()
    try {
        context.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE), args, null)?.use { cursor ->
            val number = cursor.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
            val date = cursor.getColumnIndexOrThrow(CallLog.Calls.DATE)
            val type = cursor.getColumnIndexOrThrow(CallLog.Calls.TYPE)
            var seen = 0
            while (cursor.moveToNext() && seen++ < limit) {
                // Checked in code as well, so it does not depend on the provider honouring the query.
                if (cursor.getInt(type) != CallLog.Calls.OUTGOING_TYPE || cursor.getLong(date) < sinceMillis) continue
                NumberNormalizer.key(cursor.getString(number))?.let { keys += it }
            }
        }
    } catch (_: Exception) {
        return emptySet() // permission revoked or provider trouble: treat as "no recent calls"
    }
    return keys
}

/** Pure logic of the scan: group the calls by number and drop what the user does not want checked. */
internal object CallLogScan {
    /** All the calls of one number. */
    class Target(val key: String, val raw: String, val calls: List<LoggedCall>) {
        val last: LoggedCall get() = calls.first()
        val missedCount: Int get() = calls.count { !it.answered }
    }

    /** One target per number (any spelling), most recently called first. Hidden numbers and service codes are left out. */
    fun group(calls: List<LoggedCall>): List<Target> =
        calls.filter { it.key != null }
            .groupBy { it.key!! }
            .map { (key, group) ->
                val sorted = group.sortedByDescending { it.time }
                Target(key, sorted.first().raw, sorted)
            }
            .sortedByDescending { it.last.time }

    /**
     * Applies the user's choice: [skipFilter] drops numbers on the exceptions list ([ignored], canonical keys),
     * [skipContacts] drops numbers for which [isContact] is true. With both off every number stays.
     */
    fun filter(
        targets: List<Target>,
        ignored: Set<String>,
        skipFilter: Boolean,
        skipContacts: Boolean,
        isContact: (Target) -> Boolean,
    ): List<Target> = targets.filter { target ->
        !(skipFilter && target.key in ignored) && !(skipContacts && isContact(target))
    }
}
