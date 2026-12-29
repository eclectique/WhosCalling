package ua.antispam.whocalls

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The last call-log scan survives closing the screen, until the next scan replaces it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScanStoreTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val file get() = File(app.filesDir, "scan_results.json")

    private val now = System.currentTimeMillis()

    private fun target(raw: String, vararg calls: Pair<Long, Boolean>) = CallLogScan.group(
        calls.map { (ago, answered) -> LoggedCall(raw, NumberNormalizer.key(raw), now - ago, answered) },
    ).single()

    private val targets get() = listOf(
        target("+380910000000", 3_600_000L to false, 90_000_000L to true),
        target("+48600000000", 7_200_000L to true),
        target("+380500003344", 9_000_000L to false),
    )

    private val rated = LookupOutcome.Found(
        NumberInfo(
            "https://example.invalid/nomer/0910000000", 92, Level.DANGEROUS, 14, "14.10.2026", "ТОВ «Приклад»",
            listOf(PageComment(Level.DANGEROUS, "Небезпечний", "Секретний текст коментаря", "14.10.2026")), pages = 2,
        ),
    )
    private val unknown = LookupOutcome.NotFound("https://example.invalid/nomer/48600000000")

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun texts(root: View) = views(root).filterIsInstance<TextView>().map { it.text.toString() }

    // ---- the store ---------------------------------------------------------------------------

    @Test
    fun aScanComesBackAsItWasSaved() {
        ScanStore.save(app, ScanStore.Saved(5_000L, targets, listOf(rated, unknown), skipped = 4))
        val loaded = ScanStore.load(app)!!
        assertEquals(5_000L, loaded.savedAt)
        assertEquals(4, loaded.skipped)
        assertEquals(listOf("380910000000", "48600000000", "380500003344"), loaded.targets.map { it.key })
        assertEquals(2, loaded.outcomes.size) // the third number was not checked yet
        val first = loaded.targets[0]
        assertEquals(2, first.calls.size)
        assertEquals(1, first.missedCount)
        assertEquals("+380910000000", first.raw)
        val info = (loaded.outcomes[0] as LookupOutcome.Found).info
        assertEquals(92, info.percent)
        assertEquals(Level.DANGEROUS, info.level)
        assertEquals(14, info.ratingCount)
        assertEquals("14.10.2026", info.lastRatingDate)
        assertEquals("ТОВ «Приклад»", info.owner)
        assertEquals("https://example.invalid/nomer/48600000000", (loaded.outcomes[1] as LookupOutcome.NotFound).url)
    }

    @Test
    fun noCommentTextIsEverWrittenToTheFile() {
        ScanStore.save(app, ScanStore.Saved(1L, targets, listOf(rated), skipped = 0))
        assertFalse(file.readText().contains("Секретний"))
        assertTrue((ScanStore.load(app)!!.outcomes.single() as LookupOutcome.Found).info.comments.isEmpty())
    }

    @Test
    fun aFailureAndEverythingAfterItAreNotKept() {
        val failure = LookupOutcome.Failure(LookupOutcome.Failure.Reason.RATE_LIMITED, null)
        ScanStore.save(app, ScanStore.Saved(1L, targets, listOf(rated, failure, unknown), skipped = 0))
        assertEquals(1, ScanStore.load(app)!!.outcomes.size)
    }

    @Test
    fun savingNothingRemovesTheFile() {
        ScanStore.save(app, ScanStore.Saved(1L, targets, listOf(rated), skipped = 0))
        assertTrue(file.exists())
        ScanStore.save(app, ScanStore.Saved(2L, emptyList(), emptyList(), skipped = 0))
        assertFalse(file.exists())
        assertNull(ScanStore.load(app))
    }

    @Test
    fun clearRemovesTheSavedScan() {
        ScanStore.save(app, ScanStore.Saved(1L, targets, listOf(rated), skipped = 0))
        ScanStore.clear(app)
        assertNull(ScanStore.load(app))
    }

    @Test
    fun aDamagedOrForeignFileIsTreatedAsNoSavedScan() {
        file.writeText("not json")
        assertNull(ScanStore.load(app))
        file.writeText("""{"v":99,"at":1,"targets":[]}""")
        assertNull(ScanStore.load(app))
        file.writeText("""{"v":1,"at":1,"targets":[{"k":"1","r":"1","c":[]}]}""")
        assertNull(ScanStore.load(app))
    }

    @Test
    fun aSecondSaveReplacesTheFirst() {
        ScanStore.save(app, ScanStore.Saved(1L, targets, listOf(rated), skipped = 1))
        ScanStore.save(app, ScanStore.Saved(2L, targets.take(2), listOf(unknown), skipped = 9))
        val loaded = ScanStore.load(app)!!
        assertEquals(2L, loaded.savedAt)
        assertEquals(2, loaded.targets.size)
        assertEquals(9, loaded.skipped)
    }

    @Test
    fun saveAsyncWritesInTheBackground() {
        ScanStore.saveAsync(app, ScanStore.Saved(7L, targets, listOf(rated), skipped = 0))
        val deadline = System.currentTimeMillis() + 3_000
        while (ScanStore.load(app) == null && System.currentTimeMillis() < deadline) Thread.sleep(25)
        assertNotNull(ScanStore.load(app))
    }

    // ---- the screen ----------------------------------------------------------------------------

    private fun openScan(): ScanActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        return Robolectric.buildActivity(ScanActivity::class.java).setup().get()
    }

    @Test
    fun reopeningTheScreenShowsTheSavedResults() {
        val saved = listOf(unknown, unknown, unknown)
        ScanStore.save(app, ScanStore.Saved(now - 3_600_000, targets, saved, skipped = 2))
        val shown = texts(openScan().window.decorView)
        assertTrue(shown.contains("+380 91 000 00 00"))
        assertTrue(shown.contains("+48600000000"))
        assertTrue(shown.contains("+380 50 000 33 44"))
        assertTrue(shown.any { it.startsWith("Збережене сканування:") && it.contains("лишаються до наступного сканування") })
        assertTrue(shown.contains("Очистити результати"))
        assertTrue(shown.any { it.startsWith("Готово. Перевірено 3 номери.") })
    }

    @Test
    fun aCutShortScanOffersToGoOn() {
        ScanStore.save(app, ScanStore.Saved(now, targets, listOf(unknown), skipped = 0))
        val shown = texts(openScan().window.decorView)
        assertTrue(shown.any { it.startsWith("Зупинено: перевірено 1 з 3") })
        assertTrue(shown.any { it.startsWith("Перевірити ще") || it.contains("ще 2") })
    }

    @Test
    fun withNothingSavedTheScreenStartsEmpty() {
        val shown = texts(openScan().window.decorView)
        assertFalse(shown.any { it.startsWith("Збережене сканування") })
        assertFalse(shown.contains("Очистити результати"))
    }

    @Test
    fun clearEmptiesTheScreenAndTheFile() {
        ScanStore.save(app, ScanStore.Saved(now, targets, listOf(unknown, unknown, unknown), skipped = 0))
        val activity = openScan()
        views(activity.window.decorView).first { it is TextView && it.text.toString() == "Очистити результати" }.performClick()
        val deadline = System.currentTimeMillis() + 3_000
        while (file.exists() && System.currentTimeMillis() < deadline) Thread.sleep(25)
        assertFalse(file.exists())
        val shown = texts(activity.window.decorView)
        assertFalse(shown.contains("+380 91 000 00 00"))
        assertFalse(shown.contains("Очистити результати"))
    }

    @Test
    fun aSavedNumberWithoutCommentsOpensItsCardAtOnce() {
        ScanStore.save(app, ScanStore.Saved(now, targets, listOf(unknown, unknown, unknown), skipped = 0))
        val activity = openScan()
        var row: View = views(activity.window.decorView).first { it is TextView && it.text.toString() == "+48600000000" }
        while (!row.hasOnClickListeners()) row = row.parent as View
        row.performClick()
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(texts(dialog.window!!.decorView).contains("НЕМАЄ В БАЗІ")) // no request needed
    }
}
