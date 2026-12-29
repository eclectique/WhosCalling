package ua.antispam.whocalls

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** Settings export / import: the JSON file, what it validates, and the buttons on the main screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsBackupTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun customise() {
        AppPrefs.setOpacityPercent(app, 55)
        AppPrefs.setTextScalePercent(app, 120)
        AppPrefs.setPositionPercent(app, 40)
        AppPrefs.setCommentsLimit(app, 3)
        AppPrefs.setCompactStyle(app, AppPrefs.COMPACT_STRIP)
        AppPrefs.setCompactWhileInUse(app, false)
        AppPrefs.setMissedNotifications(app, false)
        AppPrefs.setBlockedNotifications(app, false)
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        AppPrefs.setThemeMode(app, AppPrefs.THEME_DARK)
        AppPrefs.setScanDays(app, 90)
        AppPrefs.setScanSkipContacts(app, false)
        AppPrefs.setScanSkipFilter(app, false)
        AppPrefs.setIgnoreContacts(app, false)
        AppPrefs.addIgnoredNumber(app, "+380 50 111 22 33")
        AppPrefs.addBlockedNumber(app, "0670001122")
        AppPrefs.addBlockedNumber(app, "+48 600 000 000")
    }

    private fun wipe() {
        app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        AppPrefs.setLanguage(app, AppPrefs.LANG_SYSTEM)
    }

    private fun settings(json: String) = JSONObject(json).getJSONObject("settings")

    // ---- the file ----------------------------------------------------------------------------

    @Test
    fun exportWritesEverythingThatIsASetting() {
        customise()
        val text = SettingsBackup.export(app, "0.7.1", now = 1_760_000_000_000)
        val root = JSONObject(text)
        assertEquals("ua.antispam.whocalls", root.getString("app"))
        assertEquals(1, root.getInt("format"))
        assertEquals("0.7.1", root.getString("appVersion"))
        val s = root.getJSONObject("settings")
        assertEquals(55, s.getInt("opacity"))
        assertEquals(120, s.getInt("text_scale"))
        assertEquals(40, s.getInt("position"))
        assertEquals(3, s.getInt("comments_limit"))
        assertEquals("strip", s.getString("compact_style"))
        assertFalse(s.getBoolean("compact_in_use"))
        assertFalse(s.getBoolean("missed_notifications"))
        assertFalse(s.getBoolean("blocked_notifications"))
        assertEquals("en", s.getString("language"))
        assertEquals("dark", s.getString("theme"))
        assertEquals(90, s.getInt("scan_days"))
        assertEquals("380501112233", s.getJSONArray("ignored_numbers").getString(0))
        assertEquals(2, s.getJSONArray("blocked_numbers").length())
    }

    @Test
    fun theFileNameCarriesTheDate() {
        assertTrue(Regex("antispam-settings-\\d{4}-\\d{2}-\\d{2}\\.json").matches(SettingsBackup.fileName()))
    }

    @Test
    fun theHistoryAndTheDemoNumberAreNotInTheFile() {
        AppPrefs.setDemoNumber(app, "0501234567")
        HistoryStore.add(app, HistoryEntry.autoBlocked(1_000, "380670001122"))
        val text = SettingsBackup.export(app, "0.7.1")
        assertFalse(text.contains("0501234567"))
        assertFalse(text.contains("demo"))
        assertFalse(settings(text).has("history"))
    }

    // ---- round trip ----------------------------------------------------------------------------

    @Test
    fun anExportImportsBackIntoAnEmptyApp() {
        customise()
        val text = SettingsBackup.export(app, "0.7.1")
        wipe()
        assertEquals(100, AppPrefs.opacityPercent(app)) // defaults again
        assertEquals(AppPrefs.LANG_SYSTEM, AppPrefs.language(app))

        val result = SettingsBackup.import(app, text) as SettingsBackup.Result.Imported
        assertEquals(2, result.blocked)
        assertEquals(1, result.exceptions)
        assertEquals(0, result.skipped)
        assertEquals(55, AppPrefs.opacityPercent(app))
        assertEquals(120, AppPrefs.textScalePercent(app))
        assertEquals(40, AppPrefs.positionPercent(app))
        assertEquals(3, AppPrefs.commentsLimit(app))
        assertEquals(AppPrefs.COMPACT_STRIP, AppPrefs.compactStyle(app))
        assertFalse(AppPrefs.compactWhileInUse(app))
        assertFalse(AppPrefs.missedNotifications(app))
        assertFalse(AppPrefs.blockedNotifications(app))
        assertEquals(AppPrefs.LANG_EN, AppPrefs.language(app))
        assertEquals(AppPrefs.THEME_DARK, AppPrefs.themeMode(app))
        assertEquals(90, AppPrefs.scanDays(app))
        assertFalse(AppPrefs.scanSkipContacts(app))
        assertFalse(AppPrefs.scanSkipFilter(app))
        assertFalse(AppPrefs.ignoreContacts(app))
        assertEquals(listOf("380501112233"), AppPrefs.ignoredNumbers(app))
        assertTrue(AppPrefs.isBlocked(app, "0670001122"))
        assertTrue(AppPrefs.isBlocked(app, "+48600000000"))
    }

    @Test
    fun importReplacesTheListsInsteadOfMergingThem() {
        AppPrefs.addBlockedNumber(app, "0991110000")
        val file = """{"app":"ua.antispam.whocalls","format":1,"settings":{"blocked_numbers":["0670001122"]}}"""
        SettingsBackup.import(app, file)
        assertEquals(listOf("380670001122"), AppPrefs.blockedNumbers(app))
    }

    @Test
    fun aBackupRestoresAllNumbersAcrossMultipleCsvImports() {
        val blocked = List(2_300) { "38067" + it.toString().padStart(7, '0') }
        val ignored = List(2_100) { "38050" + it.toString().padStart(7, '0') }
        AppPrefs.setBlockedNumbers(app, blocked)
        AppPrefs.setIgnoredNumbers(app, ignored)
        val exported = SettingsBackup.export(app, "test")
        wipe()
        val result = SettingsBackup.import(app, exported) as SettingsBackup.Result.Imported
        assertEquals(0, result.skipped)
        assertEquals(blocked, AppPrefs.blockedNumbers(app))
        assertEquals(ignored, AppPrefs.ignoredNumbers(app))
    }

    @Test
    fun whatTheFileDoesNotMentionStaysAsItWas() {
        AppPrefs.setOpacityPercent(app, 60)
        AppPrefs.addBlockedNumber(app, "0991110000")
        SettingsBackup.import(app, """{"app":"ua.antispam.whocalls","format":1,"settings":{"text_scale":90}}""")
        assertEquals(90, AppPrefs.textScalePercent(app))
        assertEquals(60, AppPrefs.opacityPercent(app))
        assertEquals(listOf("380991110000"), AppPrefs.blockedNumbers(app))
    }

    @Test
    fun aMalformedNumberListCannotClearExistingEntriesButAnExplicitEmptyListCan() {
        AppPrefs.addBlockedNumber(app, "0670001122")
        val settings = JSONObject(SettingsBackup.export(app, "test"))
        settings.getJSONObject("settings").put("blocked_numbers", org.json.JSONArray().put("invalid").put(5))
        val result = SettingsBackup.import(app, settings.toString()) as SettingsBackup.Result.Imported
        assertEquals(2, result.skipped)
        assertEquals(listOf("380670001122"), AppPrefs.blockedNumbers(app))
        settings.getJSONObject("settings").put("blocked_numbers", org.json.JSONArray())
        SettingsBackup.import(app, settings.toString())
        assertTrue(AppPrefs.blockedNumbers(app).isEmpty())
    }

    // ---- validation ----------------------------------------------------------------------------

    @Test
    fun valuesAreClampedAndBadOnesAreSkipped() {
        val file = """
            {"app":"ua.antispam.whocalls","format":1,"settings":{
              "opacity": 5, "text_scale": 900, "position": "high", "comments_limit": 2.5,
              "language": "klingon", "theme": "dark", "compact_style": 3, "scan_days": 45,
              "missed_notifications": "yes", "ignore_contacts": false,
              "blocked_numbers": ["0670001122", "112", 7, "abc", "+380 67 000 11 22"]
            }}
        """.trimIndent()
        val result = SettingsBackup.import(app, file) as SettingsBackup.Result.Imported
        assertEquals(AppPrefs.MIN_OPACITY, AppPrefs.opacityPercent(app)) // clamped, not rejected
        assertEquals(AppPrefs.MAX_TEXT_SCALE, AppPrefs.textScalePercent(app))
        assertEquals(AppPrefs.DEFAULT_POSITION, AppPrefs.positionPercent(app)) // wrong type: untouched
        assertEquals(AppPrefs.DEFAULT_COMMENTS, AppPrefs.commentsLimit(app))
        assertEquals(AppPrefs.LANG_SYSTEM, AppPrefs.language(app)) // not an allowed value: untouched
        assertEquals(AppPrefs.THEME_DARK, AppPrefs.themeMode(app))
        assertEquals(AppPrefs.COMPACT_LINE, AppPrefs.compactStyle(app))
        assertEquals(30, AppPrefs.scanDays(app))
        assertTrue(AppPrefs.missedNotifications(app)) // wrong type: untouched
        assertFalse(AppPrefs.ignoreContacts(app))
        assertEquals(listOf("380670001122"), AppPrefs.blockedNumbers(app)) // the invalid and duplicate entries are dropped
        assertEquals(1, result.blocked)
        assertEquals(9, result.skipped) // position, comments_limit, language, compact_style, scan_days, missed + "112", 7, "abc"
    }

    @Test
    fun anythingThatIsNotOurFileIsRefusedAndChangesNothing() {
        AppPrefs.setOpacityPercent(app, 60)
        val notOurs = listOf(
            "",
            "not json at all",
            "[1,2,3]",
            """{"app":"com.other.app","format":1,"settings":{"opacity":40}}""",
            """{"app":"ua.antispam.whocalls","settings":{"opacity":40}}""",
            """{"app":"ua.antispam.whocalls","format":1}""",
        )
        for (text in notOurs) assertTrue(text, SettingsBackup.import(app, text) === SettingsBackup.Result.NotABackup)
        assertEquals(60, AppPrefs.opacityPercent(app))
    }

    @Test
    fun aFileFromANewerVersionIsRefusedAsTooNew() {
        val text = """{"app":"ua.antispam.whocalls","format":2,"settings":{"opacity":40}}"""
        assertTrue(SettingsBackup.import(app, text) === SettingsBackup.Result.TooNew)
        assertEquals(100, AppPrefs.opacityPercent(app))
    }

    @Test
    fun anOversizedFileIsNotRead() {
        val big = "x".repeat(SettingsBackup.MAX_BYTES + 10)
        assertThrows(SettingsBackup.FileTooLarge::class.java) { SettingsBackup.readText(big.byteInputStream()) }
        assertEquals("{}", SettingsBackup.readText("{}".byteInputStream()))
    }

    // ---- the buttons ---------------------------------------------------------------------------

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun screen(): MainActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.APP)).setup().get()
    }

    private fun tap(activity: Activity, text: String) =
        views(activity.window.decorView).first { it is TextView && it.text.toString() == text }.performClick()

    @Test
    fun exportOpensTheSystemFilePickerForANewJsonFile() {
        val activity = screen()
        assertTrue(tap(activity, "Export"))
        val started = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, started.intent.action)
        assertEquals("application/json", started.intent.type)
        assertTrue(started.intent.getStringExtra(Intent.EXTRA_TITLE)!!.startsWith("antispam-settings-"))
    }

    @Test
    fun importAsksForConfirmationBeforeOpeningThePicker() {
        val activity = screen()
        tap(activity, "Import")
        assertEquals(null, shadowOf(activity).nextStartedActivityForResult) // nothing yet
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick().also { idle() }
        val started = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, started.intent.action)
    }

    @Test
    fun cancellingTheConfirmationOpensNothing() {
        val activity = screen()
        tap(activity, "Import")
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_NEGATIVE).performClick().also { idle() }
        assertEquals(null, shadowOf(activity).nextStartedActivityForResult)
    }

    @Test
    fun aChosenFileIsWrittenAndReadBack() {
        customise()
        val file = File(app.cacheDir, "backup.json")
        val activity = screen()
        tap(activity, "Export")
        val request = shadowOf(activity).nextStartedActivityForResult
        shadowOf(activity).receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        waitFor { file.exists() && file.length() > 0 }
        assertEquals(55, JSONObject(file.readText()).getJSONObject("settings").getInt("opacity"))

        wipe()
        AppPrefs.addBlockedNumber(app, "0991110000")
        val backup = """{"app":"ua.antispam.whocalls","format":1,"settings":{"opacity":45,"blocked_numbers":["0670001122"]}}"""
        file.writeText(backup)
        val again = screen()
        tap(again, "Import")
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick().also { idle() }
        val pick = shadowOf(again).nextStartedActivityForResult
        shadowOf(again).receiveResult(pick.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        // The import writes the values one after another on a worker: wait for the last of them, not just the first.
        waitFor { AppPrefs.opacityPercent(app) == 45 && AppPrefs.blockedNumbers(app) == listOf("380670001122") }
        assertEquals(45, AppPrefs.opacityPercent(app))
        assertEquals(listOf("380670001122"), AppPrefs.blockedNumbers(app))
    }

    @Test
    fun theAutomaticBlockingRulesTravelInTheFileButThePauseDoesNot() {
        AppPrefs.setBlockUnknownScheduled(app, true)
        AppPrefs.setSchedule(app, 23 * 60 + 30, 6 * 60)
        AppPrefs.setAllowRecentOutgoing(app, false)
        AppPrefs.setAutoBlockDangerous(app, true)
        AppPrefs.setAutoBlockThreshold(app, 70)
        AppPrefs.addBlockedPrefix(app, "+7")
        AppPrefs.addBlockedPrefix(app, "+375")
        AppPrefs.pauseFor(app)
        val text = SettingsBackup.export(app, "0.8.0")
        assertFalse(settings(text).has("paused_until")) // a pause is not a setting

        wipe()
        SettingsBackup.import(app, text)
        assertTrue(AppPrefs.blockUnknownScheduled(app))
        assertEquals(23 * 60 + 30, AppPrefs.scheduleStart(app))
        assertEquals(6 * 60, AppPrefs.scheduleEnd(app))
        assertFalse(AppPrefs.allowRecentOutgoing(app))
        assertTrue(AppPrefs.autoBlockDangerous(app))
        assertEquals(70, AppPrefs.autoBlockThreshold(app))
        assertEquals(listOf("375", "7"), AppPrefs.blockedPrefixes(app))
        assertFalse(AppPrefs.isPaused(app))
    }

    @Test
    fun badPrefixesAndScheduleValuesInAFileAreDropped() {
        val file = """
            {"app":"ua.antispam.whocalls","format":1,"settings":{
              "blocked_prefixes": ["7", "380", "3", "abc", 5, "375"],
              "schedule_start": 99999, "schedule_end": 420,
              "auto_block_threshold": 10
            }}
        """.trimIndent()
        val result = SettingsBackup.import(app, file) as SettingsBackup.Result.Imported
        assertEquals(listOf("375", "7"), AppPrefs.blockedPrefixes(app)) // the country, a fragment of it and junk are refused
        assertEquals(22 * 60, AppPrefs.scheduleStart(app)) // invalid start: kept
        assertEquals(7 * 60, AppPrefs.scheduleEnd(app)) // valid end: taken
        assertEquals(AppPrefs.MIN_AUTO_BLOCK_THRESHOLD, AppPrefs.autoBlockThreshold(app)) // clamped
        assertEquals(5, result.skipped) // "380", "3", "abc", 5 and schedule_start
    }

    /** Dialog buttons deliver their click through the main looper. */
    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        assertTrue("timed out", condition())
    }
}
