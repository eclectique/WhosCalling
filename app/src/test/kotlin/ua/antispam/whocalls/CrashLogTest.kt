package ua.antispam.whocalls

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The last crashes of the app, kept on the phone and shown in the diagnostics. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashLogTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()

    // ---- masking -------------------------------------------------------------------------------------------

    @Test
    fun longDigitRunsAreMaskedAndShortOnesStay() {
        assertEquals("call ### failed at line 42, id 123456", CrashLog.mask("call 380671234567 failed at line 42, id 123456"))
        assertEquals("+### and ###", CrashLog.mask("+380671234567 and 0671234567"))
        assertEquals("###", CrashLog.mask("1234567")) // seven digits is already masked
        assertEquals("123456", CrashLog.mask("123456"))
    }

    // ---- the log -------------------------------------------------------------------------------------------

    @Test
    fun aCrashIsRecordedWithItsTypeThreadMessageVersionAndStack() {
        CrashLog.record(app, "main", IllegalStateException("boom"), now)
        val entry = CrashLog.list(app).single()
        assertEquals("java.lang.IllegalStateException", entry.type)
        assertEquals("main", entry.thread)
        assertEquals("boom", entry.message)
        assertEquals(now, entry.time)
        assertTrue(entry.version, entry.version.matches(Regex("""\d+\.\d+\.\d+ \(\d+\)""")))
        assertTrue(entry.trace.startsWith("java.lang.IllegalStateException: boom"))
        assertTrue(entry.trace.contains("CrashLogTest"))
    }

    @Test
    fun phoneNumbersNeverReachTheLog() {
        CrashLog.record(app, "worker", RuntimeException("cannot parse 380671234567 (also 0501112233)"), now)
        val entry = CrashLog.list(app).single()
        assertEquals("cannot parse ### (also ###)", entry.message)
        assertFalse(entry.trace.contains("380671234567"))
        assertFalse(entry.trace.contains("0501112233"))
    }

    @Test
    fun theMessageAndTheStackAreShortened() {
        CrashLog.record(app, "main", RuntimeException("x".repeat(1_000)), now)
        val entry = CrashLog.list(app).single()
        assertEquals(200, entry.message.length)
        assertTrue(entry.trace.lines().size <= 14)
        assertTrue(entry.trace.length <= 2_500)
    }

    @Test
    fun onlyTheLastFiveAreKeptNewestFirst() {
        for (i in 1..7) CrashLog.record(app, "t$i", RuntimeException("crash $i"), now + i)
        val list = CrashLog.list(app)
        assertEquals(CrashLog.MAX, list.size)
        assertEquals(listOf("crash 7", "crash 6", "crash 5", "crash 4", "crash 3"), list.map { it.message })
    }

    @Test
    fun clearEmptiesTheLogAndADamagedFileIsAnEmptyLog() {
        CrashLog.record(app, "main", RuntimeException("boom"), now)
        CrashLog.clear(app)
        assertTrue(CrashLog.list(app).isEmpty())
        File(app.filesDir, "crashes.json").writeText("not json")
        assertTrue(CrashLog.list(app).isEmpty())
        CrashLog.record(app, "main", RuntimeException("again"), now) // and writing over it works
        assertEquals("again", CrashLog.list(app).single().message)
    }

    // ---- the handler ---------------------------------------------------------------------------------------

    @Test
    fun theHandlerRecordsAndThenPassesTheCrashOn() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        try {
            val seen = ArrayList<Throwable>()
            Thread.setDefaultUncaughtExceptionHandler { _, e -> seen += e }
            CrashLog.install(app)
            val error = RuntimeException("fatal 380671234567")
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), error)
            assertEquals(1, seen.size) // the system still gets to deal with it
            assertSame(error, seen.single())
            assertEquals("fatal ###", CrashLog.list(app).single().message)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    @Test
    fun installingTwiceDoesNotRecordTwice() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        try {
            val seen = ArrayList<Throwable>()
            Thread.setDefaultUncaughtExceptionHandler { _, e -> seen += e }
            CrashLog.install(app)
            CrashLog.install(app)
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), RuntimeException("once"))
            assertEquals(1, seen.size)
            assertEquals(1, CrashLog.list(app).size)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    @Test
    fun aFailureWhileRecordingNeverHidesTheCrash() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        try {
            val seen = ArrayList<Throwable>()
            Thread.setDefaultUncaughtExceptionHandler { _, e -> seen += e }
            val broken = object : android.app.Application() {
                override fun getFilesDir(): File = throw IllegalStateException("no storage")
                override fun getApplicationContext() = this
                override fun getPackageName() = "ua.antispam.whocalls"
            }
            CrashLog.install(broken)
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), RuntimeException("still reported"))
            assertEquals(1, seen.size)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    @Test
    fun theApplicationInstallsTheRecorderOnStart() {
        assertTrue(app is WhoCallsApp)
        assertEquals("ua.antispam.whocalls.CrashLog\$Recorder", Thread.getDefaultUncaughtExceptionHandler()!!.javaClass.name)
    }

    // ---- the diagnostics -----------------------------------------------------------------------------------

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun texts(root: View) = views(root).filterIsInstance<TextView>().map { it.text.toString() }

    private fun open(): DiagnosticsActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(DiagnosticsActivity::class.java).setup().get()
    }

    @Test
    fun noSectionWithoutCrashes() {
        assertFalse(texts(open().window.decorView).contains("App crashes"))
    }

    @Test
    fun theScreenListsTheLatestCrashes() {
        CrashLog.record(app, "main", IllegalStateException("broken state"), now - 60_000)
        CrashLog.record(app, "pool-1", NullPointerException(), now)
        val shown = texts(open().window.decorView)
        assertTrue(shown.contains("App crashes"))
        assertTrue(shown.contains("IllegalStateException"))
        assertTrue(shown.contains("NullPointerException"))
        assertTrue(shown.contains("broken state"))
        assertTrue(shown.any { it.endsWith(" · pool-1") })
    }

    @Test
    fun theReportCarriesTheCrashesAndTheClearButtonRemovesThem() {
        CrashLog.record(app, "main", IllegalStateException("broken state"), now - 120_000)
        val report = DiagnosticsActivity.report(app, emptyList(), Diagnostics.health(emptyList(), 0), emptyList(), now, CrashLog.list(app))
        assertTrue(report.contains("Crashes (newest first):"))
        assertTrue(report.lines().any { it.startsWith("-2min ") && it.contains("thread=main") && it.contains("java.lang.IllegalStateException: broken state") })
        assertFalse(DiagnosticsActivity.report(app, emptyList(), Diagnostics.health(emptyList(), 0), emptyList(), now).contains("Crashes"))

        val activity = open()
        views(activity.window.decorView).first { it is TextView && it.text.toString() == "Clear log" }.performClick()
        assertTrue(CrashLog.list(app).isEmpty())
        assertFalse(texts(activity.window.decorView).contains("App crashes"))
    }
}
