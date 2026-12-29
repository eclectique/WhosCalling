package ua.antispam.whocalls

import android.app.Application
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The last few crashes of the app, kept in a small private file so a failure on a real phone can be explained from the
 * diagnostics report instead of guessed. Only the exception type, a shortened message and the top of the stack are kept;
 * long digit runs (phone numbers) are masked. Nothing is sent anywhere.
 */
internal object CrashLog {
    data class Entry(val time: Long, val thread: String, val type: String, val message: String, val trace: String, val version: String)

    const val MAX = 5
    private const val FILE = "crashes.json"
    private const val MAX_TRACE_LINES = 14
    private val lock = Any()
    private val DIGITS = Regex("""\d{7,}""")

    /** Phone-number-like digit runs never reach the log. */
    fun mask(text: String): String = DIGITS.replace(text, "###")

    /** Puts a recording handler in front of the existing one (the system still gets to kill the process as usual). */
    fun install(app: Application) {
        val current = Thread.getDefaultUncaughtExceptionHandler()
        val previous = if (current is Recorder) current.previous else current
        Thread.setDefaultUncaughtExceptionHandler(Recorder(app, previous))
    }

    private class Recorder(private val app: Context, val previous: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            try {
                record(app, thread.name, error)
            } catch (_: Throwable) {
                // recording must never hide the original crash
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Synchronous on purpose: the process is about to die. */
    fun record(context: Context, thread: String, error: Throwable, now: Long = System.currentTimeMillis()) {
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).let { "${it.versionName} (${it.longVersionCode})" }
        } catch (_: Exception) {
            "?"
        }
        val trace = mask(error.stackTraceToString().lines().take(MAX_TRACE_LINES).joinToString("\n") { it.trimEnd() }).take(2_500)
        val entry = Entry(now, thread, error.javaClass.name, mask(error.message.orEmpty()).take(200), trace, version)
        synchronized(lock) { write(context, (listOf(entry) + read(context)).take(MAX)) }
    }

    fun list(context: Context): List<Entry> = synchronized(lock) { read(context) }

    fun clear(context: Context) {
        synchronized(lock) { file(context).delete() }
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    private fun read(context: Context): List<Entry> {
        val f = file(context)
        if (!f.exists()) return emptyList()
        return try {
            val array = JSONArray(f.readText(Charsets.UTF_8))
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                Entry(o.optLong("t"), o.optString("th"), o.optString("ty"), o.optString("m"), o.optString("tr"), o.optString("v"))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun write(context: Context, entries: List<Entry>) {
        val array = JSONArray()
        entries.forEach { array.put(JSONObject().put("t", it.time).put("th", it.thread).put("ty", it.type).put("m", it.message).put("tr", it.trace).put("v", it.version)) }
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

/** Installs the crash recorder as early as possible. */
class WhoCallsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        AppPrefs.migrateLanguage(this)
        AppPrefs.migrateLandlineRule(this) // the old city-number switch becomes city codes in the code list, once
        LookupProxy.initialize(this)
        ProxyScheduler.sync(this)
    }
}
