package ua.antispam.whocalls

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors

/**
 * The last call-log scan, kept on the phone until the next scan replaces it, so the results are still there when the
 * screen is reopened. Like the call history it holds only what the site's verdict boils down to - numbers, call
 * times, danger level, percentage, number of ratings, owner - and never any comment text (the site's terms forbid
 * collecting its data); a card opened from a restored result fetches its comments again.
 */
internal object ScanStore {
    private const val FILE = "scan_results.json"
    private const val FORMAT = 1

    /** A stored scan: the numbers found in the log, the verdict for the first [outcomes] of them, how many the filters left out. */
    class Saved(val savedAt: Long, val targets: List<CallLogScan.Target>, val outcomes: List<LookupOutcome>, val skipped: Int)

    private val lock = Any()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "scan-store").apply { isDaemon = true } }

    /** Writes in the background, in order, so the last call wins. */
    fun saveAsync(context: Context, saved: Saved) {
        val app = context.applicationContext
        io.execute { save(app, saved) }
    }

    fun clearAsync(context: Context) {
        val app = context.applicationContext
        io.execute { clear(app) }
    }

    fun save(context: Context, saved: Saved) {
        synchronized(lock) { saveLocked(context, saved) }
    }

    private fun saveLocked(context: Context, saved: Saved) {
        val outcomes = saved.outcomes.takeWhile { it !is LookupOutcome.Failure }
        if (saved.targets.isEmpty() || outcomes.isEmpty()) {
            file(context).delete() // nothing worth keeping
            return
        }
        val targets = JSONArray()
        saved.targets.forEachIndexed { i, t ->
            val calls = JSONArray()
            t.calls.forEach { calls.put(JSONArray().put(it.time).put(it.answered)) }
            val target = JSONObject().put("k", t.key).put("r", t.raw).put("c", calls)
            outcomes.getOrNull(i)?.let { target.put("o", outcomeJson(it)) }
            targets.put(target)
        }
        val root = JSONObject().put("v", FORMAT).put("at", saved.savedAt).put("skipped", saved.skipped).put("targets", targets)
        // Temp file, then an atomic swap: a crash never leaves a half-written file.
        val target = file(context)
        val temp = File(target.parentFile, "$FILE.tmp")
        try {
            temp.writeText(root.toString(), Charsets.UTF_8)
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            temp.delete() // a convenience: losing one update must not break anything
        }
    }

    fun clear(context: Context) {
        synchronized(lock) { file(context).delete() }
    }

    /** The stored scan, or null when there is none (or it cannot be read). */
    fun load(context: Context): Saved? = synchronized(lock) {
        val file = file(context)
        if (!file.exists()) return@synchronized null
        try {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            if (root.optInt("v", 0) != FORMAT) return@synchronized null
            val array = root.getJSONArray("targets")
            val targets = ArrayList<CallLogScan.Target>()
            val outcomes = ArrayList<LookupOutcome>()
            var contiguous = true
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                val key = o.getString("k")
                val calls = o.getJSONArray("c").let { c ->
                    (0 until c.length()).map { j -> c.getJSONArray(j).let { LoggedCall(o.getString("r"), key, it.getLong(0), it.getBoolean(1)) } }
                }
                if (calls.isEmpty()) return@synchronized null
                targets += CallLogScan.Target(key, o.getString("r"), calls.sortedByDescending { it.time })
                val outcome = o.optJSONObject("o")?.let(::outcomeFrom)
                if (contiguous && outcome != null) outcomes += outcome else contiguous = false
            }
            if (targets.isEmpty() || outcomes.isEmpty()) return@synchronized null
            Saved(root.getLong("at"), targets, outcomes, root.optInt("skipped", 0))
        } catch (_: Exception) {
            null // damaged file: behave as if there were no saved scan
        }
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    private fun outcomeJson(outcome: LookupOutcome): JSONObject = when (outcome) {
        is LookupOutcome.Found -> JSONObject()
            .put("s", "F")
            .put("u", outcome.info.url)
            .put("p", outcome.info.percent)
            .put("l", outcome.info.level.name)
            .put("n", outcome.info.ratingCount)
            .put("d", outcome.info.lastRatingDate ?: "")
            .put("w", outcome.info.owner ?: "")
        is LookupOutcome.NotFound -> JSONObject().put("s", "N").put("u", outcome.url)
        is LookupOutcome.Failure -> JSONObject().put("s", "X") // never written: failures are cut off before saving
    }

    private fun outcomeFrom(o: JSONObject): LookupOutcome? = when (o.optString("s")) {
        "F" -> LookupOutcome.Found(
            NumberInfo(
                url = o.optString("u"),
                percent = o.optInt("p", 0),
                level = Level.entries.firstOrNull { it.name == o.optString("l") } ?: Level.NONE,
                ratingCount = o.optInt("n", 0),
                lastRatingDate = o.optString("d", "").ifEmpty { null },
                owner = o.optString("w", "").ifEmpty { null },
                comments = emptyList(), // never stored
            ),
        )
        "N" -> LookupOutcome.NotFound(o.optString("u"))
        else -> null
    }
}
