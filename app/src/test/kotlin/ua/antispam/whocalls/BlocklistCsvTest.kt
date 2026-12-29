package ua.antispam.whocalls

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File

/** The own blocklist as a plain CSV file, and the two buttons that read and write it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BlocklistCsvTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val BOM = 0xFEFF.toChar()

    // ---- the format ----------------------------------------------------------------------------------------

    @Test
    fun theFileHasAHeaderAndOneInternationalNumberPerLine() {
        assertEquals("number\r\n+380670001122\r\n+48600000000\r\n", BlocklistCsv.export(listOf("380670001122", "48600000000")))
        assertEquals("number\r\n", BlocklistCsv.export(emptyList()))
    }

    @Test
    fun aNameCarriesTheDay() {
        assertTrue(BlocklistCsv.fileName().matches(Regex("""antispam-blocklist-\d{4}-\d{2}-\d{2}\.csv""")))
    }

    @Test
    fun whatWasExportedIsReadBack() {
        val numbers = listOf("380670001122", "48600000000", "380441234567")
        val parsed = BlocklistCsv.parse(BlocklistCsv.export(numbers))
        assertEquals(numbers, parsed.numbers)
        assertEquals(0, parsed.skipped)
    }

    @Test
    fun anyCommonSpellingIsAccepted() {
        val text = BOM + "number,comment\r\n" + // a header with a byte-order mark
            "+380 67 000 11 22\r\n" +
            "0501112233;spam\r\n" + // national form, a second column
            "\"+48 600 000 000\",\"a, b\"\r\n" + // quotes
            "00 49 30 123456\t\"x\"\r\n" + // tab separated, 00 prefix
            "\r\n"
        val parsed = BlocklistCsv.parse(text)
        assertEquals(listOf("380670001122", "380501112233", "48600000000", "4930123456"), parsed.numbers)
        assertEquals(0, parsed.skipped)
    }

    @Test
    fun linesThatAreNotNumbersAreCountedAndTheHeaderIsNot() {
        val parsed = BlocklistCsv.parse("phone\n+380670001122\nnot a number\n112\n+380670001122\n")
        assertEquals(listOf("380670001122"), parsed.numbers) // the repeated number is one entry
        assertEquals(2, parsed.skipped) // the words and the short service code; the header and the repeat are not counted
    }

    @Test
    fun anEmptyFileHasNothing() {
        val parsed = BlocklistCsv.parse("")
        assertTrue(parsed.numbers.isEmpty())
        assertEquals(0, parsed.skipped)
    }

    @Test
    fun aHugeFileIsCapped() {
        val text = (0 until BlocklistCsv.MAX_NUMBERS + 50).joinToString("\n") { "+38067" + it.toString().padStart(7, '0') }
        val parsed = BlocklistCsv.parse(text)
        assertEquals(BlocklistCsv.MAX_NUMBERS, parsed.numbers.size)
        assertEquals(50, parsed.skipped)
        assertTrue(parsed.limitReached)
    }

    // ---- the buttons ---------------------------------------------------------------------------------------

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        assertTrue("timed out", condition())
    }

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun screen(): MainActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.BLOCKING)).setup().get()
    }

    private fun tap(activity: Activity, text: String) =
        views(activity.window.decorView).first { it is TextView && it.text.toString() == text }.performClick()

    @Test
    fun exportOpensTheFilePickerForANewCsvFile() {
        val activity = screen()
        tap(activity, "Export CSV")
        val started = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, started.intent.action)
        assertEquals("text/csv", started.intent.type)
        assertTrue(started.intent.getStringExtra(Intent.EXTRA_TITLE)!!.startsWith("antispam-blocklist-"))
    }

    @Test
    fun importOpensTheFilePickerStraightAway() {
        val activity = screen()
        tap(activity, "Import CSV")
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, shadowOf(activity).nextStartedActivityForResult.intent.action)
    }

    @Test
    fun theChosenFileReceivesTheBlocklist() {
        AppPrefs.addBlockedNumber(app, "0670001122")
        AppPrefs.addBlockedNumber(app, "+48600000000")
        val file = File(app.cacheDir, "blocklist.csv")
        val activity = screen()
        tap(activity, "Export CSV")
        val request = shadowOf(activity).nextStartedActivityForResult
        shadowOf(activity).receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        waitFor { file.exists() && file.length() > 0 }
        val lines = file.readText().lines().filter { it.isNotEmpty() }
        assertEquals("number", lines.first())
        assertEquals(setOf("+380670001122", "+48600000000"), lines.drop(1).toSet())
    }

    @Test
    fun aChosenFileAddsItsNumbersAndSaysWhatHappened() {
        AppPrefs.addBlockedNumber(app, "0670001122") // already there
        val file = File(app.cacheDir, "in.csv")
        file.writeText("number\n+380670001122\n0501112233\n+48600000000\nnot a number\n")
        val activity = screen()
        tap(activity, "Import CSV")
        val pick = shadowOf(activity).nextStartedActivityForResult
        shadowOf(activity).receiveResult(pick.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        waitFor { AppPrefs.blockedNumbers(app).size == 3 }
        waitFor { ShadowToast.getTextOfLatestToast() == "Numbers added: 2, skipped: 2 (already there or not numbers)" }
        assertTrue(AppPrefs.isBlocked(app, "+380501112233"))
        assertTrue(AppPrefs.isBlocked(app, "+48600000000"))
    }

    @Test
    fun aFileWithoutNumbersChangesNothing() {
        val file = File(app.cacheDir, "empty.csv")
        file.writeText("number\nhello\n")
        val activity = screen()
        tap(activity, "Import CSV")
        val pick = shadowOf(activity).nextStartedActivityForResult
        shadowOf(activity).receiveResult(pick.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        waitFor { ShadowToast.getTextOfLatestToast() == "No numbers found in the file" }
        assertTrue(AppPrefs.blockedNumbers(app).isEmpty())
    }

    @Test
    fun aFileThatCannotBeOpenedIsReported() {
        val activity = screen()
        tap(activity, "Import CSV")
        val pick = shadowOf(activity).nextStartedActivityForResult
        shadowOf(activity).receiveResult(pick.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(File(app.cacheDir, "missing.csv"))))
        waitFor { ShadowToast.getTextOfLatestToast() == "Could not read the file" }
    }
}
