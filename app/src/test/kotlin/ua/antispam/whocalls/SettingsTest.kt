package ua.antispam.whocalls

import org.junit.Assert.assertEquals
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    // ---- ignore list -----------------------------------------------------------------------

    @Test
    fun ignoreListStartsEmpty() {
        assertEquals(emptyList<String>(), AppPrefs.ignoredNumbers(app))
    }

    @Test
    fun addedNumberIsStoredInCanonicalForm() {
        assertTrue(AppPrefs.addIgnoredNumber(app, "+38 (067) 000-11-22"))
        assertEquals(listOf("380670001122"), AppPrefs.ignoredNumbers(app))
    }

    @Test
    fun sameNumberInAnotherSpellingIsADuplicate() {
        assertTrue(AppPrefs.addIgnoredNumber(app, "0670001122"))
        assertFalse(AppPrefs.addIgnoredNumber(app, "+380670001122"))
        assertFalse(AppPrefs.addIgnoredNumber(app, "00380670001122"))
        assertEquals(1, AppPrefs.ignoredNumbers(app).size)
    }

    @Test
    fun invalidNumbersAreRejected() {
        assertFalse(AppPrefs.addIgnoredNumber(app, ""))
        assertFalse(AppPrefs.addIgnoredNumber(app, "abc"))
        assertFalse(AppPrefs.addIgnoredNumber(app, "112"))
        assertEquals(emptyList<String>(), AppPrefs.ignoredNumbers(app))
    }

    @Test
    fun numberCanBeRemoved() {
        AppPrefs.addIgnoredNumber(app, "0670001122")
        AppPrefs.addIgnoredNumber(app, "+48 600 000 000")
        AppPrefs.removeIgnoredNumber(app, "380670001122")
        assertEquals(listOf("48600000000"), AppPrefs.ignoredNumbers(app))
    }

    @Test
    fun ignoredNumberIsSkippedInAnySpelling() {
        AppPrefs.addIgnoredNumber(app, "0670001122")
        assertTrue(AppPrefs.shouldIgnore(app, "+380670001122"))
        assertTrue(AppPrefs.shouldIgnore(app, "0670001122"))
        assertFalse(AppPrefs.shouldIgnore(app, "+380670001123"))
    }

    @Test
    fun unknownNumberIsNotIgnoredEvenWithPhoneBookIgnoringOn() {
        // Contacts permission is not granted here, so the phone book cannot match anything.
        assertTrue(AppPrefs.ignoreContacts(app))
        assertFalse(AppPrefs.shouldIgnore(app, "+380670001122"))
    }

    @Test
    fun ignoringPhoneBookIsOnByDefaultAndCanBeSwitchedOff() {
        assertTrue(AppPrefs.ignoreContacts(app))
        AppPrefs.setIgnoreContacts(app, false)
        assertFalse(AppPrefs.ignoreContacts(app))
    }

    @Test
    fun compactCardWhileInUseIsOnByDefaultAndCanBeSwitchedOff() {
        assertTrue(AppPrefs.compactWhileInUse(app))
        AppPrefs.setCompactWhileInUse(app, false)
        assertFalse(AppPrefs.compactWhileInUse(app))
    }

    // ---- fine-tuning of the card -----------------------------------------------------------

    @Test
    fun cardStyleDefaultsAreOneLineNormalTextSixComments() {
        val style = CardStyle.fromPrefs(app)
        assertEquals(1f, style.textScale, 0.0001f)
        assertTrue(style.oneLine)
        assertEquals(6, style.maxComments)
    }

    @Test
    fun cardStyleFollowsTheSettings() {
        AppPrefs.setTextScalePercent(app, 130)
        AppPrefs.setCompactStyle(app, AppPrefs.COMPACT_STRIP)
        AppPrefs.setCommentsLimit(app, 3)
        val style = CardStyle.fromPrefs(app)
        assertEquals(1.3f, style.textScale, 0.0001f)
        assertFalse(style.oneLine)
        assertEquals(3, style.maxComments)
    }

    @Test
    fun textSizePositionAndCommentCountAreClamped() {
        AppPrefs.setTextScalePercent(app, 10)
        assertEquals(AppPrefs.MIN_TEXT_SCALE, AppPrefs.textScalePercent(app))
        AppPrefs.setTextScalePercent(app, 999)
        assertEquals(AppPrefs.MAX_TEXT_SCALE, AppPrefs.textScalePercent(app))

        assertEquals(AppPrefs.DEFAULT_POSITION, AppPrefs.positionPercent(app))
        AppPrefs.setPositionPercent(app, -5)
        assertEquals(AppPrefs.MIN_POSITION, AppPrefs.positionPercent(app))
        AppPrefs.setPositionPercent(app, 95)
        assertEquals(AppPrefs.MAX_POSITION, AppPrefs.positionPercent(app))

        AppPrefs.setCommentsLimit(app, 0)
        assertEquals(AppPrefs.MIN_COMMENTS, AppPrefs.commentsLimit(app))
        AppPrefs.setCommentsLimit(app, 50)
        assertEquals(AppPrefs.MAX_COMMENTS, AppPrefs.commentsLimit(app))
    }

    @Test
    fun foldedStyleFallsBackToOneLineOnGarbage() {
        assertEquals(AppPrefs.COMPACT_LINE, AppPrefs.compactStyle(app))
        AppPrefs.setCompactStyle(app, "weird")
        assertEquals(AppPrefs.COMPACT_LINE, AppPrefs.compactStyle(app))
    }

    @Test
    fun missedCallNotificationsAreOnByDefault() {
        assertTrue(AppPrefs.missedNotifications(app))
        AppPrefs.setMissedNotifications(app, false)
        assertFalse(AppPrefs.missedNotifications(app))
    }

    @Test
    fun blockedCallNotificationsAreOnByDefaultAndIndependentOfMissedOnes() {
        assertTrue(AppPrefs.blockedNotifications(app))
        AppPrefs.setBlockedNotifications(app, false)
        assertFalse(AppPrefs.blockedNotifications(app))
        assertTrue(AppPrefs.missedNotifications(app))
        AppPrefs.setMissedNotifications(app, false)
        AppPrefs.setBlockedNotifications(app, true)
        assertTrue(AppPrefs.blockedNotifications(app))
    }

    @Test
    fun demoNumberIsRemembered() {
        assertEquals("", AppPrefs.demoNumber(app))
        AppPrefs.setDemoNumber(app, "+380 91 000 00 00")
        assertEquals("+380 91 000 00 00", AppPrefs.demoNumber(app))
    }

    // ---- theme -----------------------------------------------------------------------------

    @Test
    fun themeDefaultsToSystemAndIgnoresGarbage() {
        assertEquals(AppPrefs.THEME_SYSTEM, AppPrefs.themeMode(app))
        AppPrefs.setThemeMode(app, "purple")
        assertEquals(AppPrefs.THEME_SYSTEM, AppPrefs.themeMode(app))
    }

    @Test
    fun systemLanguageAndThemeLeaveTheContextAlone() {
        assertSame(app, AppConfig.wrap(app))
    }

    @Test
    fun chosenThemeOverridesTheNightMode() {
        fun night(context: android.content.Context) =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

        AppPrefs.setThemeMode(app, AppPrefs.THEME_DARK)
        assertEquals(Configuration.UI_MODE_NIGHT_YES, night(AppConfig.wrap(app)))
        AppPrefs.setThemeMode(app, AppPrefs.THEME_LIGHT)
        assertEquals(Configuration.UI_MODE_NIGHT_NO, night(AppConfig.wrap(app)))
    }

    @Test
    fun chosenThemePicksTheMatchingPalette() {
        AppPrefs.setThemeMode(app, AppPrefs.THEME_DARK)
        assertEquals(0xFF070C16.toInt(), AppConfig.wrap(app).getColor(R.color.bg))
        assertEquals(0xFF2DD9CC.toInt(), AppConfig.wrap(app).getColor(R.color.primary))
        AppPrefs.setThemeMode(app, AppPrefs.THEME_LIGHT)
        assertEquals(0xFFEDF2F8.toInt(), AppConfig.wrap(app).getColor(R.color.bg))
        assertEquals(0xFF0B8A82.toInt(), AppConfig.wrap(app).getColor(R.color.primary))
    }

    @Test
    fun themeAndLanguageCombine() {
        AppPrefs.setThemeMode(app, AppPrefs.THEME_DARK)
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val context = AppConfig.wrap(app)
        assertEquals("Dangerous", context.getString(R.string.level_dangerous))
        assertEquals(0xFF070C16.toInt(), context.getColor(R.color.bg))
    }

    // ---- opacity ---------------------------------------------------------------------------

    @Test
    fun opacityDefaultsToFullyOpaque() {
        assertEquals(100, AppPrefs.opacityPercent(app))
    }

    @Test
    fun opacityIsClampedToTheAllowedRange() {
        AppPrefs.setOpacityPercent(app, 5)
        assertEquals(AppPrefs.MIN_OPACITY, AppPrefs.opacityPercent(app))
        AppPrefs.setOpacityPercent(app, 250)
        assertEquals(AppPrefs.MAX_OPACITY, AppPrefs.opacityPercent(app))
        AppPrefs.setOpacityPercent(app, 64)
        assertEquals(64, AppPrefs.opacityPercent(app))
    }

    // ---- language --------------------------------------------------------------------------

    @Test
    fun languageDefaultsToSystemAndIgnoresGarbage() {
        assertEquals(AppPrefs.LANG_SYSTEM, AppPrefs.language(app))
        AppPrefs.setLanguage(app, "xx")
        assertEquals(AppPrefs.LANG_SYSTEM, AppPrefs.language(app))
    }

    @Test
    fun androidLanguagePickerAndInAppChoiceStayInSyncIncludingTheBackup() {
        val manager = app.getSystemService(LocaleManager::class.java)
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        assertEquals("uk", manager.applicationLocales.toLanguageTags())
        manager.applicationLocales = LocaleList.forLanguageTags("en-GB")
        assertEquals("en", AppPrefs.language(app))
        val localized = AppConfig.wrap(app)
        assertEquals("en-GB", localized.resources.configuration.locales[0].toLanguageTag())
        assertEquals("Dangerous", localized.getString(R.string.level_dangerous))
        val backup = JSONObject(SettingsBackup.export(app, "test")).getJSONObject("settings")
        assertEquals("en", backup.getString("language"))
        AppPrefs.setLanguage(app, AppPrefs.LANG_SYSTEM)
        assertTrue(manager.applicationLocales.isEmpty)
    }

    @Test
    fun upgradingMigratesOnlyAnUnclaimedLanguageAndSystemResetStaysReset() {
        val storage = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val manager = app.getSystemService(LocaleManager::class.java)
        storage.edit().putString("language", "uk").apply()
        AppPrefs.migrateLanguage(app)
        assertEquals("uk", manager.applicationLocales.toLanguageTags())
        manager.applicationLocales = LocaleList.getEmptyLocaleList()
        AppPrefs.migrateLanguage(app)
        assertEquals(AppPrefs.LANG_SYSTEM, AppPrefs.language(app))

        storage.edit().putString("language", "uk").apply()
        manager.applicationLocales = LocaleList.forLanguageTags("en")
        AppPrefs.migrateLanguage(app)
        assertEquals("en", AppPrefs.language(app))
        assertFalse(storage.contains("language"))
    }

    @Test
    @Config(sdk = [29])
    fun olderAndroidKeepsItsPrivateLanguageSelection() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        AppPrefs.migrateLanguage(app)
        assertEquals("uk", app.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("language", null))
        assertEquals("Небезпечний", AppConfig.wrap(app).getString(R.string.level_dangerous))
    }

    @Test
    fun chosenLanguageDecidesWhichStringsAreUsed() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        assertEquals("Небезпечний", AppConfig.wrap(app).getString(R.string.level_dangerous))
        assertEquals("Хто дзвонить", AppConfig.wrap(app).getString(R.string.app_name))

        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        assertEquals("Dangerous", AppConfig.wrap(app).getString(R.string.level_dangerous))
        assertEquals("Who's Calling", AppConfig.wrap(app).getString(R.string.app_name))
    }

    @Test
    fun formattedStringsKeepTheirPlaceholdersInBothLanguages() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        assertEquals("Ступінь небезпеки: 92 %", AppConfig.wrap(app).getString(R.string.card_danger_level, 92))
        assertEquals("Оцінок: 14 · остання: 14.10.2026", AppConfig.wrap(app).getString(R.string.card_stats_with_last, 14, "14.10.2026"))

        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        assertEquals("Danger level: 92%", AppConfig.wrap(app).getString(R.string.card_danger_level, 92))
        assertEquals("Ratings: 14 · last: 14.10.2026", AppConfig.wrap(app).getString(R.string.card_stats_with_last, 14, "14.10.2026"))
        assertEquals("Popup opacity: 60%", AppConfig.wrap(app).getString(R.string.opacity_label, 60))
    }
}
