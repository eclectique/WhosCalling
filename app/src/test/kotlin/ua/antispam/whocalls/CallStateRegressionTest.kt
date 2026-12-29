package ua.antispam.whocalls

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.app.role.RoleManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.CallLog
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSettings

/** A call log the test fills in while a call is going on. */
class LiveCallLogProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
        MatrixCursor(arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE)).apply {
            rows.forEach { addRow(arrayOf<Any?>(it.first, it.second, it.third)) }
        }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        /** number, date, type */
        @Volatile var rows: List<Triple<String, Long, Int>> = emptyList()
    }
}

/** Found by reading the code for v0.12.8: each of these failed on v0.12.7. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35])
@LooperMode(LooperMode.Mode.PAUSED)
class CallStateRegressionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val main get() = shadowOf(Looper.getMainLooper())
    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java))
    private val first = "+380679991001"
    private val second = "+380679991002"
    private val day = 86_400_000L

    @Before
    fun quietPhone() {
        CallMonitor.onIdle()
        main.idle()
        val rejected = CallMonitor::class.java.getDeclaredField("rejected").apply { isAccessible = true }.get(CallMonitor) as MutableMap<*, *>
        synchronized(rejected) { rejected.clear() }
        LiveCallLogProvider.rows = emptyList()
        Robolectric.buildContentProvider(LiveCallLogProvider::class.java).create(CallLog.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALL_LOG)
        ShadowSettings.setCanDrawOverlays(true)
        notifications.setNotificationsEnabled(true)
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        for (raw in listOf(first, second)) LookupClient.lookup(raw) { LookupOutcome.NotFound("https://example.invalid") }
    }

    @After
    fun endCall() {
        CallMonitor.onIdle()
        main.idle()
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 3_000_000_000L
        do {
            main.idle()
            if (condition()) return
            Thread.sleep(15)
        } while (System.nanoTime() < deadline)
        assertTrue("Background work did not finish", condition())
    }

    private fun overlayShown(): Boolean {
        val field = CallMonitor::class.java.getDeclaredField("overlay").apply { isAccessible = true }
        return (field.get(CallMonitor) as? CallOverlay)?.isShown == true
    }

    private fun ring(raw: String) {
        var completed = false
        CallMonitor.onRinging(app, raw) { completed = true }
        waitFor { completed }
    }

    private fun entryOf(raw: String) = HistoryStore.list(app).singleOrNull { it.number == NumberNormalizer.key(raw) }

    private fun views(root: View): List<View> = listOf(root) +
        if (root is ViewGroup) (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()

    private fun textView(root: View, text: String) = views(root).filterIsInstance<TextView>().first { it.text.toString() == text }

    // ---- a second call during a conversation ---------------------------------------------------------------

    /** The first call is being talked on; the second one rings and the phone goes back to "off hook". */
    private fun secondCallDuringAConversation() {
        ring(first)
        CallMonitor.onOffHook(app)
        waitFor { entryOf(first)?.answered == true }
        ring(second)
        waitFor { entryOf(second) != null }
        assertTrue(overlayShown())
    }

    @Test
    fun aWaitingCallNobodyAnsweredIsReportedAsMissed() {
        secondCallDuringAConversation()
        LiveCallLogProvider.rows = listOf(Triple(second, System.currentTimeMillis(), CallLog.Calls.MISSED_TYPE))
        CallMonitor.onOffHook(app) // the second call stopped ringing, the first conversation goes on
        main.idle()
        assertFalse(overlayShown())
        main.idleFor(Duration.ofSeconds(5))
        waitFor { notifications.allNotifications.size == 1 }
        assertFalse(entryOf(second)!!.answered)
        assertTrue(entryOf(first)!!.answered)
        CallMonitor.onIdle()
        main.idleFor(Duration.ofSeconds(5))
        assertEquals(1, notifications.allNotifications.size)
    }

    @Test
    fun aWaitingCallThatWasAnsweredIsNotReportedAsMissed() {
        secondCallDuringAConversation()
        CallMonitor.onOffHook(app) // picked up: the call log has no row for it until it ends
        main.idleFor(Duration.ofSeconds(5))
        waitFor { entryOf(second)!!.answered }
        CallMonitor.onIdle()
        main.idleFor(Duration.ofSeconds(5))
        assertTrue(notifications.allNotifications.isEmpty())
    }

    @Test
    fun aWaitingCallThatEndsBeforeTheCallLogIsReadIsStillSettledFromTheLog() {
        secondCallDuringAConversation()
        CallMonitor.onOffHook(app)
        CallMonitor.onIdle() // answered and hung up within a moment
        main.idle()
        LiveCallLogProvider.rows = listOf(Triple(second, System.currentTimeMillis(), CallLog.Calls.INCOMING_TYPE))
        main.idleFor(Duration.ofSeconds(5))
        waitFor { entryOf(second)!!.answered }
        assertTrue(notifications.allNotifications.isEmpty())
    }

    // ---- the blocklist without the caller-ID role ----------------------------------------------------------

    @Test
    fun aBlockedNumberThatStillRingsBecauseTheRoleIsMissingGetsItsCard() {
        AppPrefs.addBlockedNumber(app, first)
        assertFalse(CallPolicy.isScreening(app))
        ring(first)
        assertTrue(overlayShown())
        waitFor { entryOf(first) != null }
    }

    @Test
    fun aBlockedNumberGetsNoCardWhileTheAppScreensCalls() {
        shadowOf(app.getSystemService(RoleManager::class.java)).apply {
            addAvailableRole(RoleManager.ROLE_CALL_SCREENING)
            addHeldRole(RoleManager.ROLE_CALL_SCREENING)
        }
        AppPrefs.addBlockedNumber(app, first)
        ring(first)
        assertFalse(overlayShown())
        assertNull(entryOf(first))
    }

    // ---- the card ------------------------------------------------------------------------------------------

    @Test
    fun theCardRemembersThatTheCallerWasBlockedWhenItIsFolded() {
        var blocked = 0
        val card = ResultCardView(AppConfig.wrap(app), 500, onClose = null, onRetry = {}, onOpenSite = {}, onBlock = { blocked++ })
        card.render(CardState.Done("+380 91 000 00 00", LookupOutcome.Found(DemoData.sampleInfo(app))))
        textView(card, AppConfig.wrap(app).getString(R.string.notif_action_block)).performClick()
        card.setExpanded(false)
        card.setExpanded(true)
        assertFalse(textView(card, AppConfig.wrap(app).getString(R.string.card_blocked)).isEnabled)
        assertEquals(1, blocked)
    }

    // ---- the pause -----------------------------------------------------------------------------------------

    private fun widget(): View = ProtectionWidget.build(app).apply(app, FrameLayout(app)).findViewById(R.id.widget_root)

    @Test
    fun aTapOnAWidgetThatStillSaysPausedNeverStartsAnotherPause() {
        AppPrefs.pauseFor(app)
        val stale = widget()
        AppPrefs.pauseFor(app, durationMs = -1) // the hour is over, the launcher still shows "Paused until ..."
        stale.performClick()
        main.idle()
        assertFalse(AppPrefs.isPaused(app))
    }

    @Test
    fun aTapOnAnActiveWidgetPausesAndASecondOneResumes() {
        widget().performClick()
        main.idle()
        assertTrue(AppPrefs.isPaused(app))
        widget().performClick()
        main.idle()
        assertFalse(AppPrefs.isPaused(app))
    }

    @Test
    fun theWidgetIsRedrawnWhenThePauseRunsOut() {
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        Protection.toggle(app)
        assertNotNull(alarms.peekNextScheduledAlarm())
        assertEquals(AppPrefs.pausedUntil(app), alarms.peekNextScheduledAlarm()!!.triggerAtMs)
        Protection.toggle(app)
        assertNull(alarms.peekNextScheduledAlarm())
    }

    @Test
    fun theResumeButtonOfAPauseThatIsAlreadyOverDoesNotPauseAgain() {
        AppPrefs.pauseFor(app)
        val activity = Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.BLOCKING)).setup().get()
        val resume = textView(activity.window.decorView, activity.getString(R.string.auto_pause_resume))
        AppPrefs.pauseFor(app, durationMs = -1)
        resume.performClick()
        assertFalse(AppPrefs.isPaused(app))
    }

    // ---- numbers and files ---------------------------------------------------------------------------------

    @Test
    fun aNumberASpreadsheetTurnedIntoScientificNotationIsNotImported() {
        val parsed = BlocklistCsv.parse("number\r\n3.80956E+11\r\n+380670001122\r\n")
        assertEquals(listOf("380670001122"), parsed.numbers)
        assertEquals(1, parsed.skipped)
    }

    @Test
    fun theHostOfAnInternetCallIsNotPartOfTheNumber() {
        assertEquals("380441234567", NumberNormalizer.key("380441234567@sip2.example365.com"))
        assertEquals("380441234567", NumberNormalizer.key("+380441234567@10.0.0.1"))
        assertNull(NumberNormalizer.key("operator@10.20.30.40"))
    }

    @Test
    fun anImportedBackupSchedulesTheWeeklySummaryItSwitchesOn() {
        AppPrefs.setAutoUpdateCheck(app, false)
        AppPrefs.setWeeklySummary(app, true)
        val file = SettingsBackup.export(app, "0.12.8")
        AppPrefs.setWeeklySummary(app, false)
        val jobs = app.getSystemService(JobScheduler::class.java)
        MaintenanceScheduler.sync(app)
        assertNull(jobs.getPendingJob(MaintenanceScheduler.JOB_ID))

        val before = System.currentTimeMillis()
        SettingsBackup.import(app, file)
        assertNotNull(jobs.getPendingJob(MaintenanceScheduler.JOB_ID))
        assertTrue(AppPrefs.lastSummaryAt(app) >= before) // like the switch: the first summary comes a week from now
    }

    // ---- the saved scan ------------------------------------------------------------------------------------

    private val rating = LookupOutcome.Found(NumberInfo("https://example.invalid/nomer/0679991001", 92, Level.DANGEROUS, 14, null, null, emptyList()))

    private fun restoredScan(savedAt: Long, callAt: Long): ScanActivity {
        val target = CallLogScan.group(listOf(LoggedCall(first, NumberNormalizer.key(first), callAt, false))).single()
        ScanStore.save(app, ScanStore.Saved(savedAt, listOf(target), listOf(rating), skipped = 0))
        return Robolectric.buildActivity(ScanActivity::class.java).setup().get()
    }

    @Test
    fun aRatingAddedToTheHistoryKeepsTheTimeItWasCheckedNotTheTimeOfTheCall() {
        val now = System.currentTimeMillis()
        val activity = restoredScan(savedAt = now - 2 * day, callAt = now - 60 * day)
        textView(activity.window.decorView, activity.getString(R.string.scan_import)).performClick()
        waitFor { HistoryStore.list(app).isNotEmpty() }
        val entry = HistoryStore.list(app).single()
        assertEquals(now - 60 * day, entry.time)
        assertEquals(now - 2 * day, entry.ratedAt)
        assertNotNull(CallPolicy.knownDanger(app, entry.number, now))
    }

    @Test
    fun savingARestoredScanAgainDoesNotMakeItLookNew() {
        val savedAt = System.currentTimeMillis() - 20 * day
        val activity = restoredScan(savedAt, callAt = savedAt - day)
        ScanActivity::class.java.getDeclaredMethod("persist").apply { isAccessible = true }.invoke(activity)
        val io = ScanStore::class.java.getDeclaredField("io").apply { isAccessible = true }.get(ScanStore) as java.util.concurrent.ExecutorService
        io.submit {}.get()
        assertEquals(savedAt, ScanStore.load(app)!!.savedAt)
    }

    // ---- phones without a settings screen ------------------------------------------------------------------

    @Test
    fun aMissingSystemSettingsScreenDoesNotCrashTheApp() {
        shadowOf(app).checkActivities(true)
        val activity = Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.ACCESS)).setup().get()
        textView(activity.window.decorView, activity.getString(R.string.action_configure)).performClick()
        assertFalse(activity.isFinishing)
    }
}
