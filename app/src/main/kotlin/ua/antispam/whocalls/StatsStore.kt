package ua.antispam.whocalls

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors

/**
 * What the automatic rules and the blocklist did: one small event per call turned away or silenced (time, reason, number),
 * kept for [RETENTION_DAYS] days in a private file, for the statistics screen and the weekly summary. Like the history it
 * holds numbers and times only - no comments, nothing about the people who called.
 */
internal object StatsStore {
    data class Event(val time: Long, val reason: CallPolicy.Verdict, val silenced: Boolean, val number: String)

    /** [byReason] counts every event; [top] are the most frequent numbers with their counts. */
    class Summary(val total: Int, val rejected: Int, val silenced: Int, val byReason: Map<CallPolicy.Verdict, Int>, val top: List<Pair<String, Int>>)

    const val MAX = 2_000
    const val RETENTION_DAYS = 60
    private const val FILE = "stats.json"
    private val lock = Any()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "stats").apply { isDaemon = true } }

    /** Written in the background, in order. Never throws: statistics must not touch a call. */
    fun record(context: Context, reason: CallPolicy.Verdict, silenced: Boolean, number: String, now: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        val event = Event(now, reason, silenced, number)
        io.execute {
            try {
                synchronized(lock) {
                    val keep = now - RETENTION_DAYS * 86_400_000L
                    write(app, (listOf(event) + read(app)).filter { it.time >= keep }.take(MAX))
                }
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

    fun summarize(events: List<Event>, since: Long, topN: Int = 5): Summary {
        val inPeriod = events.filter { it.time >= since }
        val top = inPeriod.filter { it.number.isNotEmpty() }.groupingBy { it.number }.eachCount()
            .entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(topN).map { it.key to it.value }
        return Summary(
            total = inPeriod.size,
            rejected = inPeriod.count { !it.silenced },
            silenced = inPeriod.count { it.silenced },
            byReason = inPeriod.groupingBy { it.reason }.eachCount(),
            top = top,
        )
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    private fun read(context: Context): List<Event> {
        val f = file(context)
        if (!f.exists()) return emptyList()
        return try {
            val array = JSONArray(f.readText(Charsets.UTF_8))
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val reason = CallPolicy.Verdict.entries.firstOrNull { it.name == o.optString("r") } ?: return@mapNotNull null
                Event(o.optLong("t"), reason, o.optBoolean("s"), o.optString("n"))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun write(context: Context, events: List<Event>) {
        val array = JSONArray()
        events.forEach { array.put(JSONObject().put("t", it.time).put("r", it.reason.name).put("s", it.silenced).put("n", it.number)) }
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
