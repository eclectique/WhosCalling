package ua.antispam.whocalls

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors

/**
 * A short log of what the app did with the last calls - which source reported a call, what the policy decided, how
 * the site answered and how fast - so odd behaviour on a real phone can be explained instead of guessed, and so the
 * state of the site (answering, slow, limiting us) is visible. The last [MAX] events live in a small private file;
 * like the history it holds numbers and times, never comment text.
 */
internal object Diagnostics {
    enum class Kind {
        /** A call was reported by [Event.source]. */
        RINGING,
        ALLOWED,
        BLOCKED_LIST,
        BLOCKED_CONTACTS,
        BLOCKED_HIDDEN,
        BLOCKED_PREFIX,
        BLOCKED_REGIONAL,
        BLOCKED_RATING,
        /** A contact or exceptions-list number: no lookup, no card. */
        IGNORED,
        LOOKUP_OK,
        LOOKUP_NOT_FOUND,
        LOOKUP_FAILED,
    }

    /** [number]: canonical key, empty for a hidden number. [detail]: a short fact (e.g. "92% · 14", or a failure reason). */
    data class Event(val time: Long, val kind: Kind, val source: String, val number: String, val detail: String, val ms: Long)

    const val MAX = 100
    const val SOURCE_SERVICE = "service"
    const val SOURCE_PHONE = "phone"

    private const val FILE = "diagnostics.json"
    private val lock = Any()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "diagnostics").apply { isDaemon = true } }

    fun kindFor(verdict: CallPolicy.Verdict): Kind = when (verdict) {
        CallPolicy.Verdict.ALLOW -> Kind.ALLOWED
        CallPolicy.Verdict.BLOCKLISTED -> Kind.BLOCKED_LIST
        CallPolicy.Verdict.NOT_IN_CONTACTS -> Kind.BLOCKED_CONTACTS
        CallPolicy.Verdict.HIDDEN_NUMBER -> Kind.BLOCKED_HIDDEN
        CallPolicy.Verdict.PREFIX -> Kind.BLOCKED_PREFIX
        CallPolicy.Verdict.REGIONAL -> Kind.BLOCKED_REGIONAL
        CallPolicy.Verdict.DANGEROUS_RATING -> Kind.BLOCKED_RATING
    }

    /** What a lookup came to, as an event (kind + short detail). */
    fun lookupEvent(outcome: LookupOutcome): Pair<Kind, String> = when (outcome) {
        is LookupOutcome.Found -> Kind.LOOKUP_OK to
            (if (outcome.info.ratingCount > 0) "${outcome.info.percent}% · ${outcome.info.ratingCount}" else "0")
        is LookupOutcome.NotFound -> Kind.LOOKUP_NOT_FOUND to ""
        is LookupOutcome.Failure -> Kind.LOOKUP_FAILED to outcome.reason.name
    }

    /** Writes in the background, in order. Never throws: a diagnostics problem must not touch a call. */
    fun record(context: Context, kind: Kind, source: String, number: String, detail: String = "", ms: Long = 0, now: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        val event = Event(now, kind, source, number, detail, ms)
        io.execute {
            try {
                synchronized(lock) { write(app, (listOf(event) + read(app)).take(MAX)) }
            } catch (_: Exception) {
                // best effort
            }
        }
    }

    /** Newest first. */
    fun list(context: Context): List<Event> = synchronized(lock) { read(context) }

    fun clear(context: Context) {
        synchronized(lock) { file(context).delete() }
    }

    class Health(val answered: Int, val notFound: Int, val failed: Int, val limited: Int, val averageMs: Long) {
        val total: Int get() = answered + notFound + failed
    }

    /** How the site has been answering since [since]: counts, failures that look like limiting, average speed. */
    fun health(events: List<Event>, since: Long): Health {
        val lookups = events.filter { it.time >= since && it.kind in LOOKUP_KINDS }
        val failed = lookups.filter { it.kind == Kind.LOOKUP_FAILED }
        val timed = lookups.filter { it.ms > 0 }
        return Health(
            answered = lookups.count { it.kind == Kind.LOOKUP_OK },
            notFound = lookups.count { it.kind == Kind.LOOKUP_NOT_FOUND },
            failed = failed.size,
            limited = failed.count {
                it.detail in setOf(LookupOutcome.Failure.Reason.RATE_LIMITED.name, LookupOutcome.Failure.Reason.HTTP_ERROR.name, LookupOutcome.Failure.Reason.BANNED.name)
            },
            averageMs = if (timed.isEmpty()) 0 else timed.sumOf { it.ms } / timed.size,
        )
    }

    private val LOOKUP_KINDS = setOf(Kind.LOOKUP_OK, Kind.LOOKUP_NOT_FOUND, Kind.LOOKUP_FAILED)

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    private fun read(context: Context): List<Event> {
        val file = file(context)
        if (!file.exists()) return emptyList()
        return try {
            val array = JSONArray(file.readText(Charsets.UTF_8))
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val kind = Kind.entries.firstOrNull { it.name == o.optString("k") } ?: return@mapNotNull null
                Event(o.optLong("t"), kind, o.optString("s"), o.optString("n"), o.optString("d"), o.optLong("m"))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun write(context: Context, events: List<Event>) {
        val array = JSONArray()
        events.forEach { array.put(JSONObject().put("t", it.time).put("k", it.kind.name).put("s", it.source).put("n", it.number).put("d", it.detail).put("m", it.ms)) }
        val target = file(context)
        val temp = File(target.parentFile, "$FILE.tmp")
        try {
            temp.writeText(array.toString(), Charsets.UTF_8)
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            temp.delete()
        }
    }
}
