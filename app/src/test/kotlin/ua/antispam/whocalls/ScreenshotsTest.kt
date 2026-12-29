package ua.antispam.whocalls

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.PowerManager
import android.os.Looper
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSettings
import java.io.File
import java.io.FileOutputStream

/**
 * Renders the real activity and result card to PNG on the JVM (no device needed), using made-up
 * sample data. Enabled only when WHOCALLS_SCREENSHOTS points at an output folder.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotsTest {
    private val outputPath = System.getenv("WHOCALLS_SCREENSHOTS")
    private val outDir: File? = outputPath?.let(::File)

    @Before
    fun prepare() {
        assumeTrue("WHOCALLS_SCREENSHOTS not set", outDir != null)
        assertTrue("WHOCALLS_SCREENSHOTS must name a non-blank output directory", !outputPath.isNullOrBlank())
        assertTrue("Cannot create screenshot output directory: $outDir", outDir!!.isDirectory || outDir.mkdirs())
        // Robolectric's system locale is English; pin Ukrainian unless a test asks for English.
        AppPrefs.setLanguage(RuntimeEnvironment.getApplication(), AppPrefs.LANG_UK)
    }

    // ---- app screens -----------------------------------------------------------------------

    @Test
    fun settingsNeedSetup() = save("1_settings_needs_setup", appScreen(launch()))

    @Test
    fun settingsReady() {
        grantEverything()
        save("2_settings_ready", appScreen(launch()))
    }

    @Test
    @Config(qualifiers = "+night")
    fun settingsDark() = save("3_settings_dark", appScreen(launch()))

    @Test
    fun manualCheckResult() {
        grantEverything()
        val activity = launch()
        activity.showManualResult("+380 91 000 00 00", CardState.Done("+380 91 000 00 00", LookupOutcome.Found(dangerous())))
        save("4_manual_check_result", appScreen(activity))
    }

    @Test
    fun settingsEnglish() {
        grantEverything()
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        save("12_settings_en", appScreen(launch()))
    }

    @Test
    fun appearanceUkrainian() {
        AppPrefs.setOpacityPercent(app(), 60)
        save("13_appearance_uk", appScreen(launch(MainActivity.Page.CARD)))
    }

    @Test
    fun exceptionsUkrainian() {
        sampleIgnoredNumbers()
        save("14_exceptions_uk", appScreen(launch(MainActivity.Page.BLOCKING), anchor = R.string.ignore_title))
    }

    @Test
    fun appearanceEnglish() {
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        AppPrefs.setOpacityPercent(app(), 60)
        save("15_appearance_en", appScreen(launch(MainActivity.Page.CARD)))
    }

    @Test
    fun exceptionsEnglish() {
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        sampleIgnoredNumbers()
        save("16_exceptions_en", appScreen(launch(MainActivity.Page.BLOCKING), anchor = R.string.ignore_title))
    }

    // ---- on-call overlay -------------------------------------------------------------------

    @Test
    fun overlayDangerousEnglish() {
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        save("17_call_dangerous_en", callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(dangerous()))))
    }

    @Test
    fun overlayTranslucent() {
        AppPrefs.setOpacityPercent(app(), 55)
        save("18_call_translucent", callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(dangerous()))))
    }

    @Test
    fun overlayFullyOpaqueVsTranslucent() {
        val opaque = callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(dangerous())))
        AppPrefs.setOpacityPercent(app(), 50)
        val half = callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(dangerous())))
        save("19_call_opacity_100_vs_50", contactSheet(listOf("100 %" to opaque, "50 %" to half)))
    }

    // ---- compact card ----------------------------------------------------------------------

    @Test
    fun overlayCompact() =
        save("20_call_compact", callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(dangerous())), expanded = false))

    @Test
    fun overlayCompactEnglish() {
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        save("21_call_compact_en", callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(dangerous())), expanded = false))
    }

    @Test
    fun overlayCompactVsFull() {
        val state = CardState.Done(PRETTY, LookupOutcome.Found(dangerous()))
        save(
            "22_call_compact_vs_full",
            contactSheet(listOf("Телефон у користуванні" to callScreen(PRETTY, state, expanded = false), "Заблокований екран" to callScreen(PRETTY, state))),
        )
    }

    // ---- fine-tuning, demo, notification ---------------------------------------------------

    @Test
    fun foldedStyles() {
        val state = CardState.Done(PRETTY, LookupOutcome.Found(dangerous()))
        val oneLine = callScreen(PRETTY, state, expanded = false)
        AppPrefs.setCompactStyle(app(), AppPrefs.COMPACT_STRIP)
        val strip = callScreen(PRETTY, state, expanded = false)
        AppPrefs.setCompactStyle(app(), AppPrefs.COMPACT_LINE)
        AppPrefs.setTextScalePercent(app(), 130)
        val large = callScreen(PRETTY, state, expanded = false)
        save("27_folded_styles", contactSheet(listOf("Один рядок" to oneLine, "Смуга" to strip, "Один рядок, текст 130 %" to large)))
    }

    @Test
    fun fullCardWithLargeTextAndFewComments() {
        AppPrefs.setTextScalePercent(app(), 125)
        AppPrefs.setCommentsLimit(app(), 2)
        AppPrefs.setPositionPercent(app(), 30)
        save("28_full_large_text", callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(dangerous()))))
    }

    @Test
    fun settingsFineTuningUkrainian() {
        AppPrefs.setOpacityPercent(app(), 70)
        AppPrefs.setTextScalePercent(app(), 110)
        save("29_fine_tuning_uk", appScreen(launch(MainActivity.Page.CARD)))
    }

    @Test
    fun notificationsSectionUkrainian() {
        save("30_notifications_uk", appScreen(launch(MainActivity.Page.NOTIFICATIONS)))
    }

    private fun launchDemo(): DemoActivity = Robolectric.buildActivity(DemoActivity::class.java).setup().get()

    // In the app the demo's data comes from a real request; the screenshots feed in made-up data instead.
    private fun demoWith(outcome: LookupOutcome): DemoActivity =
        launchDemo().also { it.showResult(PRETTY, outcome) }

    @Test
    fun demoEmptyUkrainian() = save("34_demo_empty_uk", appScreen(launchDemo()))

    @Test
    fun demoTopUkrainian() = save("31_demo_top_uk", appScreen(demoWith(LookupOutcome.Found(dangerous()))))

    @Test
    fun demoScenariosUkrainian() =
        save("32_demo_scenarios_uk", appScreen(demoWith(LookupOutcome.Found(dangerous())), anchor = R.string.demo_simulated_title))

    @Test
    fun demoMissedCallEnglish() {
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        val activity = demoWith(LookupOutcome.Found(dangerous()))
        val section = requireNotNull(findText(activity.window.decorView, activity.getString(R.string.demo_sc_missed_title))).parent as View
        val sender = activity.getString(R.string.demo_notif_app, activity.getString(R.string.app_name))
        assertTrue("The preview must include the notification itself", findText(section, sender)?.visibility == View.VISIBLE)
        save("33_demo_missed_en", appScreen(activity, anchor = R.string.demo_sc_missed_title, requireFullSection = true))
    }

    @Test
    fun demoNumberWithoutRatingsUkrainian() =
        save("35_demo_no_ratings_uk", appScreen(demoWith(LookupOutcome.NotFound("https://example.invalid"))))

    // ---- call-log scan ---------------------------------------------------------------------

    private fun scanTargets(): List<CallLogScan.Target> {
        val now = System.currentTimeMillis()
        val hour = 3_600_000L
        fun target(raw: String, vararg calls: Pair<Long, Boolean>) = CallLogScan.group(
            calls.map { (ago, answered) -> LoggedCall(raw, NumberNormalizer.key(raw), now - ago, answered) },
        ).single()
        return listOf(
            target("+380910000000", 2 * hour to false, 30 * hour to false, 50 * hour to true),
            target("+380500003344", 5 * hour to false, 80 * hour to true),
            target("+380670001122", 26 * hour to true),
            target("+48600000000", 49 * hour to false),
            target("+380930002211", 100 * hour to false),
            target("+380960004455", 120 * hour to true),
            target("+380440005566", 140 * hour to false),
            target("+380680006677", 160 * hour to false),
        )
    }

    private fun launchScan(): ScanActivity = Robolectric.buildActivity(ScanActivity::class.java).setup().get()

    private fun scanFinished(first: NumberInfo = dangerous()): ScanActivity = launchScan().also {
        it.showFinished(
            scanTargets(),
            listOf(
                LookupOutcome.Found(first),
                LookupOutcome.Found(annoying()),
                LookupOutcome.Found(safe()),
                LookupOutcome.NotFound("https://example.invalid"),
                LookupOutcome.NotFound("https://example.invalid"),
            ),
            skipped = 7,
        )
    }

    @Test
    fun scanIdleLight() = save("50_scan_idle_light", appScreen(launchScan()))

    @Test
    fun scanFinishedLight() = save("51_scan_results_light", appScreen(scanFinished(), fromBottom = true))

    @Test
    fun scanFinishedDark() {
        darkTheme()
        save("52_scan_results_dark", appScreen(scanFinished(), fromBottom = true))
    }

    @Test
    fun scanEnglishWithBothFiltersOff() {
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        AppPrefs.setScanSkipContacts(app(), false)
        AppPrefs.setScanSkipFilter(app(), false)
        save("53_scan_all_en", appScreen(launchScan()))
    }

    @Test
    fun mainScreenWithScanEntryDark() {
        darkTheme()
        save("54_main_scan_entry_dark", appScreen(launch()))
    }

    @Test
    fun blocklistSectionDark() {
        darkTheme()
        AppPrefs.addBlockedNumber(app(), "+380 91 000 00 00")
        AppPrefs.addBlockedNumber(app(), "0500003344")
        save("55_blocklist_dark", appScreen(launch(MainActivity.Page.BLOCKING), anchor = R.string.block_title))
    }

    @Test
    fun blocklistSectionLightEmpty() = save("56_blocklist_light", appScreen(launch(MainActivity.Page.BLOCKING), anchor = R.string.block_title))

    /** The card dialog that opens when a number in the scan results is tapped. */
    @Test
    fun scanCardDialog() = cardDialogShot(scanFinished(), "57_scan_card_dialog")

    /** A number with many, partly long comments: the list inside the card scrolls and nothing is cut. */
    @Test
    fun scanCardDialogWithManyComments() {
        val info = manyComments()
        cardDialogShot(scanFinished(info), "58_scan_card_many_comments", scrollToComment = info.comments.last().text)
    }

    @Test
    fun scanCardDialogWithManyCommentsEnglishDark() {
        darkTheme()
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        cardDialogShot(scanFinished(manyComments()), "59_scan_card_many_comments_en_dark")
    }

    @Test
    fun historyBlockUkrainianLight() = historyDialogShot("72_history_block_uk_light")

    @Test
    @Config(qualifiers = "w360dp-h740dp-night-xxhdpi")
    fun historyBlockEnglishDarkSmallScreen() {
        darkTheme()
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        historyDialogShot("73_history_block_en_dark_small")
    }

    @Test
    fun historyUnblockEnglishDark() {
        darkTheme()
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        AppPrefs.addBlockedNumber(app(), "380910000000")
        historyDialogShot("74_history_unblock_en_dark")
    }

    @Test
    fun blocklistPagedDark() {
        darkTheme()
        for (i in 0 until 23) AppPrefs.addBlockedNumber(app(), "+38050000${1000 + i}")
        save("60_blocklist_paged_dark", appScreen(launch(MainActivity.Page.BLOCKING), anchor = R.string.block_title))
    }

    /** Reopening the scan screen: the last results are still there, until the next scan. */
    @Test
    fun scanSavedResultsDark() {
        darkTheme()
        ScanStore.save(
            app(),
            ScanStore.Saved(
                System.currentTimeMillis() - 3_600_000, scanTargets(),
                listOf(
                    LookupOutcome.Found(dangerous()), LookupOutcome.Found(annoying()), LookupOutcome.Found(safe()),
                    LookupOutcome.NotFound("https://example.invalid"), LookupOutcome.NotFound("https://example.invalid"),
                ),
                skipped = 7,
            ),
        )
        save("63_scan_saved_dark", appScreen(launchScan(), fromBottom = true))
    }

    /** The "only contacts and exceptions may call" switches, on, with the Contacts permission still missing. */
    @Test
    fun blockUnknownSwitchesEnglish() {
        darkTheme()
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        AppPrefs.setBlockUnknown(app(), true)
        AppPrefs.addBlockedNumber(app(), "+380 91 000 00 00")
        save("65_block_unknown_en_dark", appScreen(launch(MainActivity.Page.BLOCKING), anchor = R.string.block_unknown_title))
    }

    /** The "Automatic blocking" section with a few rules on (sample settings). */
    @Test
    fun autoBlockSectionDark() {
        darkTheme()
        AppPrefs.setBlockUnknown(app(), true)
        AppPrefs.setBlockUnknownScheduled(app(), true)
        AppPrefs.setAutoBlockDangerous(app(), true)
        AppPrefs.addBlockedPrefix(app(), "+7")
        AppPrefs.addBlockedPrefix(app(), "+375")
        AppPrefs.addBlockedPrefix(app(), "067?????99") // a pattern
        AppPrefs.setRuleAction(app(), CallPolicy.Verdict.PREFIX, RuleAction.SILENCE) // silence instead of reject
        save("66_auto_block_dark", appScreen(launch(MainActivity.Page.BLOCKING), anchor = R.string.auto_title))
    }

    /** The statistics screen with made-up events (sample data). */
    @Test
    fun statisticsScreenDark() {
        darkTheme()
        val t = System.currentTimeMillis()
        val hour = 3_600_000L
        val sample = listOf(
            Triple(CallPolicy.Verdict.PREFIX, false, "79161234567"), Triple(CallPolicy.Verdict.PREFIX, false, "79161234567"),
            Triple(CallPolicy.Verdict.PREFIX, false, "79161234567"), Triple(CallPolicy.Verdict.PREFIX, false, "375291112233"),
            Triple(CallPolicy.Verdict.REGIONAL, true, "380441234567"), Triple(CallPolicy.Verdict.REGIONAL, true, "380441234567"),
            Triple(CallPolicy.Verdict.REGIONAL, true, "380322345678"), Triple(CallPolicy.Verdict.DANGEROUS_RATING, false, "380910000000"),
            Triple(CallPolicy.Verdict.DANGEROUS_RATING, false, "380910000000"), Triple(CallPolicy.Verdict.NOT_IN_CONTACTS, false, "380670001122"),
            Triple(CallPolicy.Verdict.HIDDEN_NUMBER, false, ""),
        )
        sample.forEachIndexed { i, (reason, silenced, number) -> StatsStore.record(app(), reason, silenced, number, t - (i + 1) * 5 * hour) }
        val deadline = System.currentTimeMillis() + 3_000
        while (StatsStore.list(app()).size < sample.size && System.currentTimeMillis() < deadline) Thread.sleep(25)
        save("69_statistics_dark", appScreen(Robolectric.buildActivity(StatsActivity::class.java).setup().get()))
    }

    @Test
    fun autoBlockPausedEnglish() {
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        AppPrefs.pauseFor(app())
        save("67_auto_block_paused_en", appScreen(launch(MainActivity.Page.BLOCKING), anchor = R.string.auto_title))
    }

    /** The diagnostics screen filled with made-up events (sample data). */
    @Test
    fun diagnosticsScreenDark() {
        darkTheme()
        val t = System.currentTimeMillis()
        val e = Diagnostics
        e.record(app(), Diagnostics.Kind.BLOCKED_RATING, Diagnostics.SOURCE_SERVICE, "380910000000", "92% · 14", 640, now = t - 4 * 60_000)
        e.record(app(), Diagnostics.Kind.LOOKUP_OK, Diagnostics.SOURCE_SERVICE, "380910000000", "92% · 14", 640, now = t - 4 * 60_000 - 5)
        e.record(app(), Diagnostics.Kind.BLOCKED_PREFIX, Diagnostics.SOURCE_SERVICE, "79161234567", "", 0, now = t - 35 * 60_000)
        e.record(app(), Diagnostics.Kind.RINGING, Diagnostics.SOURCE_PHONE, "380500003344", "", 0, now = t - 3 * 3_600_000)
        e.record(app(), Diagnostics.Kind.LOOKUP_OK, Diagnostics.SOURCE_PHONE, "380500003344", "72% · 6", 880, now = t - 3 * 3_600_000 + 20)
        e.record(app(), Diagnostics.Kind.BLOCKED_CONTACTS, Diagnostics.SOURCE_SERVICE, "380670001122", "", 0, now = t - 5 * 3_600_000)
        e.record(app(), Diagnostics.Kind.LOOKUP_NOT_FOUND, Diagnostics.SOURCE_PHONE, "48600000000", "", 410, now = t - 26 * 3_600_000)
        val deadline = System.currentTimeMillis() + 3_000
        while (Diagnostics.list(app()).size < 7 && System.currentTimeMillis() < deadline) Thread.sleep(25)
        save("68_diagnostics_dark", appScreen(Robolectric.buildActivity(DiagnosticsActivity::class.java).setup().get()))
    }

    @Test
    fun languageAndThemeEnglishDark() {
        darkTheme()
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        save("64_language_theme_en_dark", appScreen(launch(MainActivity.Page.APP), anchor = R.string.settings_app_title))
    }

    @Test
    fun backupSectionDark() {
        darkTheme()
        save("61_backup_dark", appScreen(launch(MainActivity.Page.APP), anchor = R.string.backup_title))
    }

    @Test
    fun notificationsSectionLightEnglish() {
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        save("62_notifications_en", appScreen(launch(MainActivity.Page.NOTIFICATIONS)))
    }

    private fun manyComments() = dangerous().let { base ->
        val extra = (1..10).map {
            PageComment(
                Level.ANNOYING, "Надокучливий",
                "Дзвінок №$it: телефонують щодня, представляються різними компаніями й пропонують «вигідні умови». " +
                    "Просили не передзвонювати, але дзвінки тривають. Додав номер у чорний список.",
                "%02d.10.2026".format(it),
            )
        }
        base.copy(comments = base.comments + extra)
    }

    private fun cardDialogShot(activity: ScanActivity, name: String, scrollToComment: String? = null) {
        var row: View = findText(activity.window.decorView, "+380 91 000 00 00")!!
        while (!row.hasOnClickListeners()) row = row.parent as View
        row.performClick()
        val decor = ShadowDialog.getLatestDialog().window!!.decorView
        dialogShot(activity, decor, name, scrollToComment)
    }

    private fun historyDialogShot(name: String) {
        val number = "380910000000"
        val result = LookupOutcome.Found(manyComments())
        LookupClient.lookup(number) { result }
        HistoryStore.add(app(), HistoryEntry.create(System.currentTimeMillis(), number, result, answered = false))
        val activity = launchHistory()
        var row: View = findText(activity.window.decorView, PRETTY)!!
        while (!row.hasOnClickListeners()) row = row.parent as View
        row.performClick()
        val decor = ShadowDialog.getLatestDialog().window!!.decorView
        val deadline = System.nanoTime() + 3_000_000_000L
        val title = activity.getString(R.string.card_danger_level, result.info.percent)
        while (findText(decor, title) == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("History lookup must complete before the screenshot", findText(decor, title) != null)
        dialogShot(activity, decor, name)
    }

    private fun dialogShot(activity: Activity, decor: View, name: String, scrollToComment: String? = null) {
        val dm = activity.resources.displayMetrics
        decor.measure(View.MeasureSpec.makeMeasureSpec((dm.widthPixels * 0.92f).toInt(), View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST))
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        if (scrollToComment != null) {
            val comment = requireNotNull(findText(decor, scrollToComment))
            val list = generateSequence(comment.parent as? View) { it.parent as? View }
                .filterIsInstance<MaxHeightScrollView>().first()
            val commentTop = topWithin(list, comment)
            assertTrue("The last comment starts below the initial viewport", commentTop >= list.scrollY + list.height)
            list.scrollTo(0, commentTop)
            assertTrue("The whole last comment must be visible in the captured viewport", list.scrollY > 0 &&
                comment.height > 0 && commentTop >= list.scrollY && commentTop + comment.height <= list.scrollY + list.height)
        }
        val shot = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(shot)
        canvas.drawColor(0xFF050810.toInt())
        canvas.save()
        canvas.translate((dm.widthPixels - decor.measuredWidth) / 2f, ((dm.heightPixels - decor.measuredHeight) / 2f).coerceAtLeast(0f))
        decor.draw(canvas)
        canvas.restore()
        save(name, shot)
    }

    // ---- redesign: both themes -------------------------------------------------------------

    private fun darkTheme() = AppPrefs.setThemeMode(app(), AppPrefs.THEME_DARK)

    @Test
    fun uiMainLight() {
        grantEverything()
        save("40_main_light", appScreen(launch()))
    }

    @Test
    fun uiMainDark() {
        darkTheme()
        grantEverything()
        save("41_main_dark", appScreen(launch()))
    }

    @Test
    fun uiMainNeedsSetupDark() {
        darkTheme()
        save("42_main_needs_setup_dark", appScreen(launch()))
    }

    @Test
    fun uiAppearanceDark() {
        darkTheme()
        save("43_appearance_dark", appScreen(launch(MainActivity.Page.CARD)))
    }

    @Test
    fun uiLanguageThemeLight() = save("44_language_theme_light", appScreen(launch(MainActivity.Page.APP), anchor = R.string.settings_app_title))

    @Test
    fun uiLanguageThemeDark() {
        darkTheme()
        save("45_language_theme_dark", appScreen(launch(MainActivity.Page.APP), anchor = R.string.settings_app_title))
    }

    @Test
    fun proxyCardLight() = save("70_proxy_light", appScreen(launch(MainActivity.Page.APP), anchor = R.string.proxy_title))

    @Test
    fun proxyCardDark() {
        darkTheme()
        save("71_proxy_dark", appScreen(launch(MainActivity.Page.APP), anchor = R.string.proxy_title))
    }

    @Test
    fun uiHistoryDark() {
        darkTheme()
        sampleHistory()
        save("46_history_dark", appScreen(launchHistory()))
    }

    @Test
    fun uiDemoDark() {
        darkTheme()
        save("47_demo_dark", appScreen(demoWith(LookupOutcome.Found(dangerous()))))
    }

    @Test
    fun uiHistoryEmptyDark() {
        darkTheme()
        save("48_history_empty_dark", appScreen(launchHistory()))
    }

    // ---- call history ----------------------------------------------------------------------

    private fun sampleHistory() {
        val now = System.currentTimeMillis()
        val min = 60_000L
        val hour = 60 * min
        fun add(ago: Long, number: String, outcome: LookupOutcome, answered: Boolean) =
            HistoryStore.add(app(), HistoryEntry.create(now - ago, number, outcome, answered))
        add(12 * min, "380910000000", LookupOutcome.Found(dangerous()), answered = false)
        add(5 * hour, "380910000000", LookupOutcome.Found(dangerous()), answered = false) // a repeat caller: the history offers to block it
        add(30 * hour, "380910000000", LookupOutcome.Found(dangerous()), answered = false)
        add(3 * hour, "380500003344", LookupOutcome.Found(annoying()), answered = false)
        add(26 * hour, "380670001122", LookupOutcome.Found(safe()), answered = true)
        add(50 * hour, "48600000000", LookupOutcome.NotFound("https://example.invalid"), answered = false)
        HistoryStore.add(app(), HistoryEntry.hidden(now - 74 * hour))
        add(100 * hour, "380930002211", LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, null), answered = false)
    }

    private fun launchHistory(): HistoryActivity =
        Robolectric.buildActivity(HistoryActivity::class.java).setup().get()

    @Test
    fun historyUkrainian() {
        sampleHistory()
        save("23_history_uk", appScreen(launchHistory()))
    }

    @Test
    fun historyEnglish() {
        AppPrefs.setLanguage(app(), AppPrefs.LANG_EN)
        sampleHistory()
        save("24_history_en", appScreen(launchHistory()))
    }

    @Test
    fun historyEmpty() = save("25_history_empty", appScreen(launchHistory()))

    @Test
    fun mainScreenWithHistoryCount() {
        sampleHistory()
        grantEverything()
        save("26_main_with_history", appScreen(launch()))
    }

    @Test
    fun overlayDangerous() = save("5_call_dangerous", callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(dangerous()))))

    @Test
    fun overlayAnnoyingWithOwner() = save("6_call_annoying", callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(annoying()))))

    @Test
    fun overlaySafe() = save("7_call_safe", callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(safe()))))

    @Test
    fun overlayLoading() = save("8_call_loading", callScreen(PRETTY, CardState.Loading(PRETTY)))

    @Test
    fun overlayNotFound() =
        save("9_call_not_found", callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.NotFound("https://example.invalid"))))

    @Test
    fun overlayFailure() =
        save("10_call_error", callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, "https://example.invalid"))))

    @Test
    fun overlayHiddenNumber() = save("11_call_hidden", callScreen("Приховано", CardState.Hidden))

    @Test
    fun overview() {
        val shots = listOf(
            "Перевіряю…" to callScreen(PRETTY, CardState.Loading(PRETTY)),
            "Небезпечний" to callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(dangerous()))),
            "Надокучливий" to callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(annoying()))),
            "Корисний" to callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.Found(safe()))),
            "Немає в базі" to callScreen(PRETTY, CardState.Done(PRETTY, LookupOutcome.NotFound("https://example.invalid"))),
        )
        save("0_call_overview", contactSheet(shots))
    }

    // ---- sample data (invented) ------------------------------------------------------------

    private fun dangerous() = NumberInfo(
        url = "https://example.invalid/nomer/0910000000", percent = 92, level = Level.DANGEROUS, ratingCount = 14,
        lastRatingDate = "14.10.2026", owner = null,
        comments = listOf(
            PageComment(Level.DANGEROUS, "Небезпечний", "Телефонують нібито зі служби безпеки банку й просять назвати код із SMS. Це шахраї, не розмовляйте.", "14.10.2026"),
            PageComment(Level.DANGEROUS, "Небезпечний", "Лякали «блокуванням картки», просили встановити програму для «захисту». Поклав слухавку.", "13.10.2026"),
            PageComment(Level.ANNOYING, "Надокучливий", "Дзвонять по кілька разів на день і мовчать у слухавку.", "11.10.2026"),
            PageComment(Level.NEUTRAL, "Нейтральний", "Передзвонив — автовідповідач.", "09.10.2026"),
        ),
    )

    private fun annoying() = NumberInfo(
        url = "https://example.invalid/nomer/0910000000", percent = 72, level = Level.ANNOYING, ratingCount = 6,
        lastRatingDate = "02.10.2026", owner = "ТОВ «Приклад-Сервіс»",
        comments = listOf(
            PageComment(Level.ANNOYING, "Надокучливий", "Пропонують кредит, хоча я відмовлявся двічі.", "02.10.2026"),
            PageComment(Level.NEUTRAL, "Нейтральний", "Колл-центр, нічого страшного.", "28.09.2026"),
        ),
    )

    private fun safe() = NumberInfo(
        url = "https://example.invalid/nomer/0910000000", percent = 8, level = Level.USEFUL, ratingCount = 5,
        lastRatingDate = "30.09.2026", owner = "КП «Приклад-Лікарня»",
        comments = listOf(
            PageComment(Level.USEFUL, "Корисний", "Реєстратура, телефонують щодо запису на прийом.", "30.09.2026"),
            PageComment(Level.SAFE, "Безпечний", "Все добре, нагадали про візит.", "21.09.2026"),
        ),
    )

    // ---- rendering helpers -----------------------------------------------------------------

    private fun launch(page: MainActivity.Page = MainActivity.Page.HOME): MainActivity =
        Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(RuntimeEnvironment.getApplication(), page)).setup().get()

    private fun app() = RuntimeEnvironment.getApplication()

    private fun sampleIgnoredNumbers() {
        AppPrefs.addIgnoredNumber(app(), "+380 67 000 11 22")
        AppPrefs.addIgnoredNumber(app(), "0500003344")
    }

    private fun grantEverything() {
        val app = RuntimeEnvironment.getApplication()
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
        )
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_CALL_SCREENING)
        roles.addHeldRole(RoleManager.ROLE_CALL_SCREENING)
        shadowOf(app.getSystemService(PowerManager::class.java)).setIgnoringBatteryOptimizations(app.packageName, true)
    }

    private fun MainActivity.showManualResult(typed: String, state: CardState) {
        val input = MainActivity::class.java.getDeclaredField("input").apply { isAccessible = true }
        (input.get(this) as EditText).setText(typed)
        MainActivity::class.java.getDeclaredMethod("showCard", CardState::class.java)
            .apply { isAccessible = true }
            .invoke(this, state)
    }

    /** The whole scrolled content of the activity, laid out at the screen width. */
    private fun renderContent(activity: Activity): Bitmap {
        val dm = activity.resources.displayMetrics
        val screen = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        val insets = WindowInsets.Builder()
            .setInsets(WindowInsets.Type.systemBars(), Insets.of(0, statusBarHeight(dm), 0, (24 * dm.density).toInt()))
            .build()
        screen.dispatchApplyWindowInsets(insets)
        val content = (screen.getChildAt(1) as ViewGroup).getChildAt(0)
        content.measure(MeasureSpec.makeMeasureSpec(dm.widthPixels, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        content.layout(0, 0, dm.widthPixels, content.measuredHeight)
        val bmp = Bitmap.createBitmap(dm.widthPixels, content.measuredHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(activity.getColor(R.color.bg))
        content.draw(canvas)
        return bmp
    }

    private fun findText(view: View, text: String): TextView? {
        if (view is TextView && view.text.toString() == text) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findText(view.getChildAt(i), text)?.let { return it }
        return null
    }

    /** Distance from the top of [root] to [view], adding up the offsets of every parent in between. */
    private fun topWithin(root: View, view: View): Int {
        var y = 0
        var v: View = view
        while (v !== root) {
            y += v.top
            v = v.parent as View
        }
        return y
    }

    /** [anchor]: string resource of a section heading to scroll to; [fromBottom]: scroll to the end. */
    private fun appScreen(activity: Activity, fromBottom: Boolean = false, anchor: Int? = null, requireFullSection: Boolean = false): Bitmap {
        val dm = activity.resources.displayMetrics
        val full = renderContent(activity)
        val top = statusBarHeight(dm)
        val maxScroll = (full.height - (dm.heightPixels - top)).coerceAtLeast(0)
        val content = ((activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup).getChildAt(1) as ViewGroup).getChildAt(0)
        val heading = anchor?.let { requireNotNull(findText(content, activity.getString(it))) }
        val focus = if (requireFullSection) requireNotNull(heading).parent as View else heading
        val y0 = when {
            focus != null -> (topWithin(content, focus) - (12 * dm.density).toInt()).coerceIn(0, maxScroll)
            fromBottom -> maxScroll
            else -> 0
        }
        if (requireFullSection) {
            val section = requireNotNull(heading).parent as View
            val firstPixel = top + topWithin(content, section) - y0
            val navHeight = (24 * dm.density).toInt()
            assertTrue("The entire preview section must be between the rendered system bars",
                section.height > 0 && firstPixel >= top && firstPixel + section.height <= dm.heightPixels - navHeight)
        }
        val shot = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(shot)
        canvas.drawColor(activity.getColor(R.color.bg))
        canvas.save()
        canvas.clipRect(0, top, dm.widthPixels, dm.heightPixels) // scrolled content stops below the status bar
        canvas.drawBitmap(full, 0f, (top - y0).toFloat(), null)
        canvas.restore()
        val dark = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        drawSystemBars(canvas, dm, if (dark) Color.WHITE else Color.BLACK)
        return shot
    }

    private fun callScreen(callerLabel: String, state: CardState, expanded: Boolean = true, positionPercent: Int? = null): Bitmap {
        val activity = launch()
        val dm = activity.resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val d = dm.density
        val frame = FrameLayout(activity).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF2B3A55.toInt(), 0xFF0B111C.toInt()))
        }

        fun text(value: String, sp: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        // Stand-in for the system incoming-call screen (not part of the app).
        val english = AppPrefs.language(app()) == AppPrefs.LANG_EN
        frame.addView(text(if (english) "Incoming call" else "Вхідний дзвінок", 15f, 0xB3FFFFFF.toInt()), FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (62 * d).toInt() })
        frame.addView(text(callerLabel, 30f, Color.WHITE), FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (86 * d).toInt() })
        frame.addView(View(activity).apply { background = oval(0x33FFFFFF) }, FrameLayout.LayoutParams((120 * d).toInt(), (120 * d).toInt()).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = (h * 0.50f).toInt()
        })
        for ((label, color, gravity) in listOf(
            Triple(if (english) "Decline" else "Відхилити", 0xFFE5484D.toInt(), Gravity.START),
            Triple(if (english) "Accept" else "Прийняти", 0xFF30A46C.toInt(), Gravity.END),
        )) {
            frame.addView(View(activity).apply { background = oval(color) }, FrameLayout.LayoutParams((72 * d).toInt(), (72 * d).toInt()).apply {
                this.gravity = Gravity.BOTTOM or gravity
                leftMargin = (56 * d).toInt()
                rightMargin = (56 * d).toInt()
                bottomMargin = (96 * d).toInt()
            })
            frame.addView(text(label, 13f, 0xCCFFFFFF.toInt()), FrameLayout.LayoutParams((100 * d).toInt(), WRAP_CONTENT).apply {
                this.gravity = Gravity.BOTTOM or gravity
                leftMargin = (42 * d).toInt()
                rightMargin = (42 * d).toInt()
                bottomMargin = (66 * d).toInt()
            })
        }

        // Exactly what CallOverlay creates: full width minus 12dp margins, 17% from the top.
        val margin = (12 * d).toInt()
        val card = ResultCardView(
            AppConfig.wrap(activity), (h * 0.28f).toInt(), onClose = {}, onRetry = {}, onOpenSite = {},
            style = CardStyle.fromPrefs(app()),
        )
        card.render(state)
        card.setBackgroundOpacity(AppPrefs.opacityPercent(app()))
        card.setExpanded(expanded)
        frame.addView(card, FrameLayout.LayoutParams(w - 2 * margin, WRAP_CONTENT).apply {
            leftMargin = margin
            topMargin = (h * (positionPercent ?: AppPrefs.positionPercent(app())) / 100f).toInt()
        })

        frame.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        frame.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        frame.draw(canvas)
        drawSystemBars(canvas, dm, Color.WHITE)
        return bmp
    }

    private fun statusBarHeight(dm: DisplayMetrics) = (34 * dm.density).toInt()

    private fun oval(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun drawSystemBars(canvas: Canvas, dm: DisplayMetrics, ink: Int) {
        val d = dm.density
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            textSize = 14f * d
            typeface = Typeface.DEFAULT_BOLD
        }
        canvas.drawText("14:32", 24 * d, 24 * d, paint)
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText("5G  87%", dm.widthPixels - 24 * d, 24 * d, paint)
        paint.alpha = 140
        val pillW = 110 * d
        canvas.drawRoundRect(
            RectF((dm.widthPixels - pillW) / 2, dm.heightPixels - 12 * d, (dm.widthPixels + pillW) / 2, dm.heightPixels - 8 * d),
            2 * d, 2 * d, paint,
        )
    }

    private fun contactSheet(shots: List<Pair<String, Bitmap>>): Bitmap {
        val scale = 0.5f
        val gap = 24
        val caption = 56
        val cellW = (shots[0].second.width * scale).toInt()
        val cellH = (shots[0].second.height * scale).toInt()
        val sheet = Bitmap.createBitmap(shots.size * cellW + (shots.size + 1) * gap, cellH + caption + 2 * gap, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(0xFF10141A.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 28f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        shots.forEachIndexed { i, (label, bmp) ->
            val left = gap + i * (cellW + gap)
            canvas.drawText(label, left + cellW / 2f, gap + 34f, paint)
            canvas.drawBitmap(bmp, null, Rect(left, gap + caption, left + cellW, gap + caption + cellH), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return sheet
    }

    private fun save(name: String, bitmap: Bitmap) {
        val file = File(outDir!!, "$name.png")
        FileOutputStream(file).use {
            assertTrue("PNG encoding failed: $file", bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        assertTrue("Screenshot output is empty: $file", file.length() > 0)
    }

    private companion object {
        const val PRETTY = "+380 91 000 00 00"
    }
}
