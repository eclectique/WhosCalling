package ua.antispam.whocalls

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.provider.CallLog
import android.provider.ContactsContract
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Ukrainian city numbers: which numbers count as landlines (the number type on the card), how a region is blocked with
 * a code such as 044, and how the removed "block city numbers" switch turns into city codes in the code list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LandlineFilterTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun key(raw: String) = NumberNormalizer.key(raw)

    // ---- which numbers are landlines ---------------------------------------------------------------------

    @Test
    fun cityNumbersOfEveryRegionAreLandlines() {
        for (raw in listOf(
            "0441234567", "+380441234567", "044 123 45 67", // Kyiv
            "0322345678", "0482345678", "0562345678", "0572345678", "0612345678", // Lviv, Odesa, Dnipro, Kharkiv, Zaporizhzhia
            "0412345678", "0432345678", "0462345678", "0472345678", "0512345678", "0522345678", "0532345678",
            "0542345678", "0552345678", "0622345678", "0642345678", "0652345678", "0692345678", // other oblast centres
            "0312345678", "0332345678", "0342345678", "0352345678", "0362345678", "0372345678", "0382345678",
            "0452345678", "0492345678", "0592345678",
        )) assertTrue(raw, NumberNormalizer.isUkrainianLandline(key(raw)))
    }

    @Test
    fun mobileTollFreeAndForeignNumbersAreNot() {
        for (raw in listOf(
            "0501234567", "0631234567", "0661234567", "0671234567", "0681234567", "0391234567", // 3x-6x mobile operator codes
            "0731234567", "0911234567", "0921234567", "0931234567", "0941234567", "0951234567", "0961234567", "0971234567", "0981234567", "0991234567",
            "0800123456", "0900123456", "0891234567", // toll-free, premium, other special
            "+48600000000", "+79161234567", "+442071234567", "+375291234567", // foreign
        )) assertFalse(raw, NumberNormalizer.isUkrainianLandline(key(raw)))
    }

    @Test
    fun oddShapesAreNotLandlines() {
        assertFalse(NumberNormalizer.isUkrainianLandline(null))
        assertFalse(NumberNormalizer.isUkrainianLandline(""))
        assertFalse(NumberNormalizer.isUkrainianLandline("38044123456")) // too short
        assertFalse(NumberNormalizer.isUkrainianLandline("3804412345678")) // too long
        assertTrue(NumberNormalizer.isUkrainianLandline(key("818380441234567"))) // extra-line prefix is stripped first
    }

    private fun withPhoneBook(permission: Boolean = true) {
        Robolectric.buildContentProvider(FakeContactsProvider::class.java).create(ContactsContract.AUTHORITY)
        if (permission) shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
    }

    private fun verdict(raw: String?, now: Long = System.currentTimeMillis()) = CallPolicy.verdict(app, raw, now)

    private val prefs get() = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)

    // ---- the old switch becomes codes ---------------------------------------------------------------------

    @Test
    fun theCityCodesAreExactlyWhatTheOldSwitchBlocked() {
        for (area in 10..99) {
            val key = "380${area}1234567"
            assertEquals(key, NumberNormalizer.isUkrainianLandline(key), "$area" in AppPrefs.UKRAINIAN_CITY_CODES)
        }
    }

    @Test
    fun aPhoneWithTheOldSwitchOnGetsTheCityCodesOnceAndKeepsItsChoice() {
        withPhoneBook()
        AppPrefs.addBlockedPrefix(app, "+7")
        prefs.edit().putBoolean("block_ua_landlines", true).putString("action_REGIONAL", RuleAction.SILENCE.name).commit()
        AppPrefs.migrateLandlineRule(app)
        val codes = AppPrefs.blockedPrefixes(app)
        assertTrue(codes.containsAll(AppPrefs.UKRAINIAN_CITY_CODES.map { "380$it" } + "7"))
        assertEquals(AppPrefs.UKRAINIAN_CITY_CODES.size + 1, codes.size)
        assertEquals(CallPolicy.Verdict.PREFIX, verdict("+380441234567")) // still blocked, now as a code
        assertEquals(CallPolicy.Verdict.PREFIX, verdict("0322345678"))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("0671234567")) // mobile numbers still pass
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("0800123456"))
        assertEquals(RuleAction.REJECT, AppPrefs.ruleAction(app, CallPolicy.Verdict.PREFIX)) // the list already had a code
        assertFalse(prefs.contains("block_ua_landlines"))
        AppPrefs.migrateLandlineRule(app) // a second start changes nothing
        assertEquals(codes, AppPrefs.blockedPrefixes(app))
    }

    @Test
    fun withAnEmptyListTheOldSilenceChoiceCarriesOver() {
        prefs.edit().putBoolean("block_ua_landlines", true).putString("action_REGIONAL", RuleAction.SILENCE.name).commit()
        AppPrefs.migrateLandlineRule(app)
        assertEquals(RuleAction.SILENCE, AppPrefs.ruleAction(app, CallPolicy.Verdict.PREFIX))
    }

    @Test
    fun aPhoneWithTheOldSwitchOffKeepsItsListAsItWas() {
        AppPrefs.addBlockedPrefix(app, "044")
        prefs.edit().putBoolean("block_ua_landlines", false).commit()
        AppPrefs.migrateLandlineRule(app)
        assertEquals(listOf("38044"), AppPrefs.blockedPrefixes(app))
        assertFalse(prefs.contains("block_ua_landlines"))
    }

    @Test
    fun anOlderBackupWithTheSwitchOnBringsTheCityCodes() {
        val old = """{"app":"ua.antispam.whocalls","format":1,"settings":{"block_ua_landlines":true,"blocked_prefixes":["375"],"rule_actions":{"landlines":"SILENCE"}}}"""
        assertTrue(SettingsBackup.import(app, old) is SettingsBackup.Result.Imported)
        val codes = AppPrefs.blockedPrefixes(app)
        assertTrue(codes.contains("375") && codes.contains("38044") && codes.contains("38032"))
        assertFalse(codes.contains("38067"))
        assertEquals(RuleAction.REJECT, AppPrefs.ruleAction(app, CallPolicy.Verdict.PREFIX)) // "375" was already listed
        assertFalse(SettingsBackup.export(app, "0.12.1").contains("block_ua_landlines")) // no longer written
    }

    // ---- a regional code typed by hand ---------------------------------------------------------------------------

    @Test
    fun aNationalCodeBlocksOneRegionOnly() {
        withPhoneBook()
        assertTrue(AppPrefs.addBlockedPrefix(app, "044"))
        assertEquals(listOf("38044"), AppPrefs.blockedPrefixes(app))
        assertEquals(CallPolicy.Verdict.PREFIX, verdict("+380441234567"))
        assertEquals(CallPolicy.Verdict.PREFIX, verdict("0442223344"))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("0322345678")) // Lviv is not Kyiv
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("0671234567"))
    }

    // ---- settings screen, notification, diagnostics, backup ----------------------------------------------------------

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun texts(root: View) = views(root).filterIsInstance<TextView>().map { it.text.toString() }

    private fun screen(): MainActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.BLOCKING)).setup().get()
    }

    @Test
    fun theSeparateSwitchIsGone() {
        val activity = screen()
        assertFalse(views(activity.window.decorView).filterIsInstance<Switch>().any { it.contentDescription == "Block Ukrainian city numbers" })
    }

    @Test
    fun aRegionCodeCanBeTypedAs044AndIsListedAsTyped() {
        val activity = screen()
        val field = views(activity.window.decorView).filterIsInstance<EditText>().first { it.hint.toString() == "Code or pattern: +7, 044, 044*123" }
        field.setText("044")
        val add = AppConfig.wrap(app).getString(R.string.ignore_add)
        var row: View = field
        while (views(row).none { it is TextView && it.text.toString() == add }) row = row.parent as View
        views(row).first { it is TextView && it.text.toString() == add }.performClick()
        assertEquals(listOf("38044"), AppPrefs.blockedPrefixes(app))
        assertTrue(texts(activity.window.decorView).contains("044…"))
    }

    /** Older records still name the reason they were blocked for. */
    @Test
    fun theNotificationAndTheDiagnosticsSayItWasACityNumber() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val c = MissedCallNotifier.blockedContent(AppConfig.wrap(app), HistoryEntry.autoBlocked(1, "380441234567"), null, CallPolicy.Verdict.REGIONAL)
        assertEquals("Ukrainian city number — rejected automatically", c.text)
        assertEquals(listOf(CallActionReceiver.ACTION_ALLOW), MissedCallNotifier.actionsFor(HistoryEntry.autoBlocked(1, "380441234567"), missed = false, CallPolicy.Verdict.REGIONAL).map { it.action })
        assertEquals(Diagnostics.Kind.BLOCKED_REGIONAL, Diagnostics.kindFor(CallPolicy.Verdict.REGIONAL))

        val manager = app.getSystemService(NotificationManager::class.java)
        MissedCallNotifier.postBlocked(app, HistoryEntry.autoBlocked(2, "380441234567"), CallPolicy.Verdict.REGIONAL)
        val posted = shadowOf(manager).allNotifications.single()
        assertEquals("Blocked: +380 44 123 45 67", posted.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString().startsWith("Ukrainian city number"))
    }

}
