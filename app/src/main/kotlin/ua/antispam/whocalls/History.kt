package ua.antispam.whocalls

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * One incoming call the app looked up. Deliberately small: the number, when it rang and a short
 * summary of what the site said. Comment texts are not stored - open the entry to fetch them again.
 */
data class HistoryEntry(
    val id: Long,
    val time: Long,
    /** Canonical digits ([NumberNormalizer.key]); empty for a hidden number. */
    val number: String,
    val kind: Kind,
    val level: Level?,
    val percent: Int,
    val ratings: Int,
    val owner: String?,
    val answered: Boolean,
    /** Rejected by the screening service. */
    val blocked: Boolean = false,
    /** Time of the rating observation, retained when a later call reuses it; zero if unknown. */
    val ratedAt: Long = 0,
) {
    enum class Kind { FOUND, NOT_FOUND, FAILED, HIDDEN }

    /** The same call with a (new) lookup result. */
    fun withOutcome(outcome: LookupOutcome, checkedAt: Long = System.currentTimeMillis()): HistoryEntry = when (outcome) {
        is LookupOutcome.Found -> copy(
            kind = Kind.FOUND, level = outcome.info.level, percent = outcome.info.percent,
            ratings = outcome.info.ratingCount, owner = outcome.info.owner, ratedAt = checkedAt,
        )
        is LookupOutcome.NotFound -> copy(kind = Kind.NOT_FOUND, level = null, percent = 0, ratings = 0, owner = null, ratedAt = 0)
        is LookupOutcome.Failure -> copy(kind = Kind.FAILED, level = null, percent = 0, ratings = 0, owner = null, ratedAt = 0)
    }

    companion object {
        fun create(
            time: Long,
            number: String,
            outcome: LookupOutcome,
            answered: Boolean,
            id: Long = HistoryStore.nextId(),
            /** When the site was asked; differs from [time] when an old call is checked later (the call-log scan). */
            checkedAt: Long = time,
        ) = HistoryEntry(id, time, number, Kind.FAILED, null, 0, 0, null, answered).withOutcome(outcome, checkedAt)

        fun hidden(time: Long, id: Long = HistoryStore.nextId()) =
            HistoryEntry(id, time, "", Kind.HIDDEN, null, 0, 0, null, false)

        /** A call without a number that the "only contacts and exceptions" mode turned away. */
        fun hiddenBlocked(time: Long, id: Long = HistoryStore.nextId()) =
            HistoryEntry(id, time, "", Kind.HIDDEN, null, 0, 0, null, answered = false, blocked = true)

        /** A call the blocklist turned away: nothing was looked up, so the summary stays "not checked". */
        fun autoBlocked(time: Long, number: String, id: Long = HistoryStore.nextId()) =
            HistoryEntry(id, time, number, Kind.FAILED, null, 0, 0, null, answered = false, blocked = true)
    }
}

/** Last [MAX_ENTRIES] calls, newest first, in a small JSON file in the app's private storage. */
object HistoryStore {
    const val MAX_ENTRIES = 100
    private const val DUPLICATE_WINDOW_MS = 120_000L
    private const val FILE = "call_history.json"

    private val lock = Any()
    private var lastId = 0L

    /** Unique, increasing id (milliseconds, bumped on collisions). */
    fun nextId(): Long = synchronized(lock) {
        lastId = maxOf(System.currentTimeMillis(), lastId + 1)
        lastId
    }

    fun list(context: Context): List<HistoryEntry> = synchronized(lock) { read(context) }

    fun add(context: Context, entry: HistoryEntry): Unit = synchronized(lock) {
        write(context, (listOf(entry) + read(context).filter { it.id != entry.id }).sortedByDescending { it.time }.take(MAX_ENTRIES))
    }

    /**
     * Adds calls found by the call-log scan, skipping any that is already in the history (same number within
     * two minutes - e.g. a call that was checked live). Returns how many were really added.
     */
    fun importNew(context: Context, incoming: List<HistoryEntry>): Int = synchronized(lock) {
        val existing = read(context)
        val fresh = incoming.filter { e ->
            existing.none { it.number == e.number && kotlin.math.abs(it.time - e.time) <= DUPLICATE_WINDOW_MS }
        }
        if (fresh.isEmpty()) return@synchronized 0
        val retained = (fresh + existing).sortedByDescending { it.time }.take(MAX_ENTRIES)
        val existingIds = existing.mapTo(hashSetOf()) { it.id }
        val added = retained.count { it.id !in existingIds }
        if (added > 0 && write(context, retained)) added else 0
    }

    fun markAnswered(context: Context, id: Long) = change(context, id) { it.copy(answered = true) }

    fun updateOutcome(context: Context, id: Long, outcome: LookupOutcome) = change(context, id) { it.withOutcome(outcome) }

    fun remove(context: Context, id: Long): Unit = synchronized(lock) {
        write(context, read(context).filter { it.id != id })
    }

    fun clear(context: Context): Unit = synchronized(lock) { write(context, emptyList()) }

    private fun change(context: Context, id: Long, transform: (HistoryEntry) -> HistoryEntry) = synchronized(lock) {
        val all = read(context)
        if (all.any { it.id == id }) write(context, all.map { if (it.id == id) transform(it) else it })
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    private fun read(context: Context): List<HistoryEntry> {
        val file = file(context)
        if (!file.exists()) return emptyList()
        return try {
            val array = JSONArray(file.readText(Charsets.UTF_8))
            (0 until array.length())
                .mapNotNull { index -> array.optJSONObject(index)?.let(::parse) }
                .sortedByDescending { it.time }
        } catch (_: Exception) {
            emptyList() // unreadable file: start over rather than crash during a call
        }
    }

    private fun write(context: Context, entries: List<HistoryEntry>): Boolean {
        val array = JSONArray()
        entries.forEach { array.put(serialize(it)) }
        // Write a sibling temp file, then swap it in atomically, so a crash never leaves a half-written history.
        val target = file(context)
        val temp = File(target.parentFile, "$FILE.tmp")
        return try {
            temp.writeText(array.toString(), Charsets.UTF_8)
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (_: Exception) {
            temp.delete() // history is a convenience; losing one update must not break a call
            false
        }
    }

    private fun serialize(e: HistoryEntry) = JSONObject()
        .put("id", e.id)
        .put("t", e.time)
        .put("n", e.number)
        .put("k", e.kind.name)
        .put("lv", e.level?.name ?: "")
        .put("p", e.percent)
        .put("c", e.ratings)
        .put("o", e.owner ?: "")
        .put("a", e.answered)
        .put("b", e.blocked)
        .put("ratedAt", e.ratedAt)

    private fun parse(o: JSONObject): HistoryEntry? = try {
        val time = o.getLong("t")
        val kind = HistoryEntry.Kind.entries.firstOrNull { it.name == o.optString("k") } ?: HistoryEntry.Kind.FAILED
        val blocked = o.optBoolean("b", false)
        // Earlier blocked entries can be copies of a much older rating. Keep them for display.
        val legacyRatingTime = if (kind == HistoryEntry.Kind.FOUND && !blocked) time else 0L
        HistoryEntry(
            id = o.getLong("id"),
            time = time,
            number = o.optString("n", ""),
            kind = kind,
            level = Level.entries.firstOrNull { it.name == o.optString("lv") },
            percent = o.optInt("p", 0),
            ratings = o.optInt("c", 0),
            owner = o.optString("o", "").ifEmpty { null },
            answered = o.optBoolean("a", false),
            blocked = blocked,
            ratedAt = o.optLong("ratedAt", legacyRatingTime),
        )
    } catch (_: Exception) {
        null
    }
}

/** Language-neutral date formatting for the history list (numbers only, no month names). */
object HistoryFormat {
    private const val DAY_MS = 86_400_000L

    /** "Today, 14:32" / "Yesterday, 09:10" / "12.10.2026, 18:05". [today] and [yesterday] are the translated words. */
    fun whenText(now: Long, time: Long, zone: TimeZone, today: String, yesterday: String): String {
        val cal = Calendar.getInstance(zone, Locale.ROOT).apply { timeInMillis = time }
        val clock = String.format(Locale.ROOT, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
        return when (localDay(now, zone) - localDay(time, zone)) {
            0L -> "$today, $clock"
            1L -> "$yesterday, $clock"
            else -> String.format(
                Locale.ROOT, "%02d.%02d.%04d, %s",
                cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.YEAR), clock,
            )
        }
    }

    private fun localDay(millis: Long, zone: TimeZone): Long = Math.floorDiv(millis + zone.getOffset(millis), DAY_MS)
}
