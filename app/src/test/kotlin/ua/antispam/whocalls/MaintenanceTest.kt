package ua.antispam.whocalls

import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.DialogInterface
import android.os.Looper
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.util.ReflectionHelpers

/** The daily background work (update notice, weekly summary), its schedule, and the "what's new" dialog. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MaintenanceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val now = System.currentTimeMillis()
    private val day = 86_400_000L

    private fun release(version: String, notes: String = "- Silence mode for the rules\n- Statistics") = ReleaseInfo(
        version, "AntiSpam-Android-v$version.apk", "https://github.com/eclectique/whoscalling-releases/releases/download/v$version/AntiSpam-Android-v$version.apk",
        1_000_000, "a".repeat(64), notes, "2026-10-17T10:00:00Z",
    )

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(25)
        assertTrue("timed out", condition())
    }

    private fun titles() = shadowOf(manager).allNotifications.map { it.extras.getString(Notification.EXTRA_TITLE) }

    // ---- the update notice ---------------------------------------------------------------------------------

    @Test
    fun aNewVersionIsAnnouncedOncePerVersion() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        var asked: String? = null
        val check = { current: String ->
            asked = current
            UpdateOutcome.Available(release("9.9.9"))
        }
        val first = MaintenanceWork.run(app, now, check)
        assertEquals("9.9.9", first.notifiedVersion)
        assertEquals(MaintenanceWork.currentVersion(app), asked)
        assertTrue(MaintenanceWork.currentVersion(app).matches(Regex("""\d+\.\d+\.\d+""")))
        val posted = shadowOf(manager).allNotifications.single()
        assertEquals("New version 9.9.9 is available", posted.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Silence mode for the rules", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(shadowOf(manager).notificationChannels.any { it.id == AppNotifications.CHANNEL_UPDATES })

        manager.cancelAll()
        assertNull(MaintenanceWork.run(app, now + day, check).notifiedVersion) // same version: silent
        assertTrue(shadowOf(manager).allNotifications.isEmpty())

        assertEquals("9.9.10", MaintenanceWork.run(app, now + 2 * day) { UpdateOutcome.Available(release("9.9.10")) }.notifiedVersion)
        assertEquals(1, shadowOf(manager).allNotifications.size)
    }

    @Test
    fun theFoundReleaseIsRememberedForTheScreen() {
        MaintenanceWork.run(app, now) { UpdateOutcome.Available(release("9.9.9")) }
        assertEquals("9.9.9", AppPrefs.updateRelease(app)!!.version)
        assertEquals(now, AppPrefs.updateLastCheck(app))
    }

    @Test
    fun withTheCheckSwitchedOffTheSiteIsNotAsked() {
        AppPrefs.setAutoUpdateCheck(app, false)
        var asked = false
        val result = MaintenanceWork.run(app, now) { asked = true; UpdateOutcome.Available(release("9.9.9")) }
        assertFalse(asked)
        assertNull(result.notifiedVersion)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun upToDateIsRecordedAndSaysNothing() {
        MaintenanceWork.run(app, now) { UpdateOutcome.UpToDate("0.0.1") }
        assertEquals(now, AppPrefs.updateLastCheck(app))
        assertNull(AppPrefs.updateRelease(app))
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun aFailedBackgroundCheckIsSilentAndChangesNothing() {
        MaintenanceWork.run(app, now) { UpdateOutcome.Failure(UpdateOutcome.Failure.Reason.NO_CONNECTION) }
        assertEquals(0L, AppPrefs.updateLastCheck(app))
        assertEquals("", AppPrefs.updateLastError(app))
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun anUpdateCanStillBeAnnouncedAfterNotificationsAreEnabled() {
        val check = { _: String -> UpdateOutcome.Available(release("9.9.9")) }
        shadowOf(manager).setNotificationsEnabled(false)
        assertNull(MaintenanceWork.run(app, now, check).notifiedVersion)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        shadowOf(manager).setNotificationsEnabled(true)
        assertEquals("9.9.9", MaintenanceWork.run(app, now + day, check).notifiedVersion)
        assertEquals(1, shadowOf(manager).allNotifications.size)
    }

    @Test
    fun theNoteFallsBackToAShortSentenceWhenTheReleaseHasNone() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        MaintenanceWork.run(app, now) { UpdateOutcome.Available(release("9.9.9", notes = "")) }
        assertEquals("Open the app to update.", shadowOf(manager).allNotifications.single().extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    // ---- the weekly summary --------------------------------------------------------------------------------

    private fun stat(reason: CallPolicy.Verdict, ago: Long, silenced: Boolean = false, number: String = "380679990000") =
        StatsStore.record(app, reason, silenced, number, now - ago)

    private fun statsReady(count: Int) = waitFor { StatsStore.list(app).size == count }

    private val noUpdate = { _: String -> UpdateOutcome.UpToDate(null) }

    @Test
    fun disablingTheUpdateCheckDuringTheRequestStillAllowsTheWeeklySummary() {
        AppPrefs.setWeeklySummary(app, true)
        stat(CallPolicy.Verdict.PREFIX, 1_000)
        statsReady(1)
        val result = MaintenanceWork.run(app, now) {
            AppPrefs.setAutoUpdateCheck(app, false)
            UpdateOutcome.Available(release("9.9.9"))
        }
        assertNull(result.notifiedVersion)
        assertNull(AppPrefs.updateRelease(app))
        assertEquals(0L, AppPrefs.updateLastCheck(app))
        assertTrue(result.summaryPosted)
        assertEquals(AppNotifications.CHANNEL_SUMMARY, shadowOf(manager).allNotifications.single().channelId)
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun stoppingTheJobDiscardsAResultAlreadyWaitingForTheMainThread() {
        AppPrefs.setAutoUpdateCheck(app, false)
        AppPrefs.setWeeklySummary(app, true)
        stat(CallPolicy.Verdict.PREFIX, 1_000)
        statsReady(1)
        val controller = Robolectric.buildService(MaintenanceJobService::class.java).create()
        val service = controller.get()
        val params = ReflectionHelpers.newInstance(JobParameters::class.java)
        assertTrue(service.onStartJob(params))
        val worker: Thread = ReflectionHelpers.getField(service, "worker")
        worker.join(3_000)
        assertFalse("Result ready for publication", worker.isAlive)
        service.onStopJob(params)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(service).isJobFinished)
        assertEquals(0L, AppPrefs.lastSummaryAt(app))
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        controller.destroy()
    }

    @Test
    fun aDisabledSummaryChannelDoesNotConsumeTheWeeklySummary() {
        AppPrefs.setWeeklySummary(app, true)
        stat(CallPolicy.Verdict.PREFIX, 1_000)
        statsReady(1)
        manager.createNotificationChannel(android.app.NotificationChannel(
            AppNotifications.CHANNEL_SUMMARY, "Weekly summary", NotificationManager.IMPORTANCE_NONE,
        ))
        val previous = AppPrefs.lastSummaryAt(app)
        assertFalse(MaintenanceWork.run(app, now, noUpdate).summaryPosted)
        assertEquals(previous, AppPrefs.lastSummaryAt(app))
    }

    @Test
    fun theSummaryIsOffByDefault() {
        stat(CallPolicy.Verdict.PREFIX, 1_000)
        statsReady(1)
        assertFalse(MaintenanceWork.run(app, now + 8 * day, noUpdate).summaryPosted)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun aWeekWithBlockedCallsGetsOneSummaryThenWaitsAWeek() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        AppPrefs.setWeeklySummary(app, true)
        stat(CallPolicy.Verdict.PREFIX, 1 * day)
        stat(CallPolicy.Verdict.PREFIX, 2 * day)
        stat(CallPolicy.Verdict.REGIONAL, 3 * day, silenced = true, number = "380441234567")
        stat(CallPolicy.Verdict.BLOCKLISTED, 20 * day) // too old for the week
        statsReady(4)

        assertTrue(MaintenanceWork.run(app, now, noUpdate).summaryPosted)
        val posted = shadowOf(manager).allNotifications.single()
        assertEquals("Summary of the week", posted.extras.getString(Notification.EXTRA_TITLE))
        val text = posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text, text.startsWith("Rejected: 2 · silenced: 1"))
        assertTrue(text, text.contains("+380 67 999 00 00 ×2"))
        assertEquals(now, AppPrefs.lastSummaryAt(app))
        assertTrue(shadowOf(manager).notificationChannels.any { it.id == AppNotifications.CHANNEL_SUMMARY })

        manager.cancelAll()
        assertFalse(MaintenanceWork.run(app, now + 6 * day, noUpdate).summaryPosted) // not yet a week
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun aQuietWeekPostsNothingButStartsTheNextWeek() {
        AppPrefs.setWeeklySummary(app, true)
        assertFalse(MaintenanceWork.run(app, now, noUpdate).summaryPosted)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        assertEquals(now, AppPrefs.lastSummaryAt(app))
    }

    @Test
    fun theSummaryAndTheUpdateNoticeAreIndependent() {
        AppPrefs.setWeeklySummary(app, true)
        stat(CallPolicy.Verdict.PREFIX, 1_000)
        statsReady(1)
        val result = MaintenanceWork.run(app, now) { UpdateOutcome.Available(release("9.9.9")) }
        assertEquals("9.9.9", result.notifiedVersion)
        assertTrue(result.summaryPosted)
        assertEquals(2, titles().size)
    }

    // ---- the schedule --------------------------------------------------------------------------------------

    private val scheduler get() = app.getSystemService(JobScheduler::class.java)

    @Test
    fun theDailyJobIsScheduledOncePersistedAndDaily() {
        assertTrue(MaintenanceScheduler.wanted(app)) // the update check is on by default
        MaintenanceScheduler.sync(app)
        MaintenanceScheduler.sync(app)
        val job = scheduler.getPendingJob(MaintenanceScheduler.JOB_ID)!!
        assertEquals(1, scheduler.allPendingJobs.count { it.id == MaintenanceScheduler.JOB_ID })
        assertTrue(job.isPeriodic)
        assertTrue(job.isPersisted)
        assertEquals(24 * 60 * 60_000L, job.intervalMillis)
        assertEquals(MaintenanceJobService::class.java.name, job.service.className)
    }

    @Test
    fun theJobIsCancelledWhenNothingNeedsIt() {
        MaintenanceScheduler.sync(app)
        assertNotNull(scheduler.getPendingJob(MaintenanceScheduler.JOB_ID))
        AppPrefs.setAutoUpdateCheck(app, false)
        MaintenanceScheduler.sync(app)
        assertNull(scheduler.getPendingJob(MaintenanceScheduler.JOB_ID))
        AppPrefs.setWeeklySummary(app, true)
        assertTrue(MaintenanceScheduler.wanted(app))
        MaintenanceScheduler.sync(app)
        assertNotNull(scheduler.getPendingJob(MaintenanceScheduler.JOB_ID))
    }

    @Test
    fun openingTheAppSchedulesTheJob() {
        Robolectric.buildActivity(MainActivity::class.java).setup()
        assertNotNull(scheduler.getPendingJob(MaintenanceScheduler.JOB_ID))
    }

    @Test
    fun theJobServiceIsDeclaredAndProtectedBySystemPermission() {
        val info = app.packageManager.getServiceInfo(android.content.ComponentName(app, MaintenanceJobService::class.java), 0)
        assertEquals("android.permission.BIND_JOB_SERVICE", info.permission)
    }

    // ---- "what's new" after an update ----------------------------------------------------------------------

    private fun open(): MainActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(MainActivity::class.java).setup().get()
    }

    @Test
    fun theNotesOfTheInstalledVersionAreShownOnceAfterTheUpdate() {
        val version = MaintenanceWork.currentVersion(app)
        AppPrefs.setPendingNotes(app, version, "- Silence mode\n- Statistics")
        open()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(dialog.isShowing)
        assertEquals("What's new in version $version", shadowOf(dialog).title.toString())
        assertEquals("- Silence mode\n- Statistics", shadowOf(dialog).message.toString())
        assertEquals("Got it", dialog.getButton(DialogInterface.BUTTON_POSITIVE).text.toString())
        assertNull(AppPrefs.pendingNotes(app)) // gone: it is shown only once

        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle() // the dismissal is posted
        assertFalse(dialog.isShowing)
        Robolectric.buildActivity(MainActivity::class.java).setup() // opened again: nothing to say
        assertFalse(ShadowAlertDialog.getLatestAlertDialog()?.isShowing ?: false)
    }

    @Test
    fun notesOfAVersionThatIsNotInstalledYetAreKept() {
        AppPrefs.setPendingNotes(app, "99.0.0", "- Later")
        open()
        assertFalse(ShadowAlertDialog.getLatestAlertDialog()?.isShowing ?: false)
        assertEquals("99.0.0", AppPrefs.pendingNotes(app)!!.first)
    }

    @Test
    fun notesOfAnOlderVersionAreDroppedSilently() {
        AppPrefs.setPendingNotes(app, "0.0.1", "- Ancient")
        open()
        assertFalse(ShadowAlertDialog.getLatestAlertDialog()?.isShowing ?: false)
        assertNull(AppPrefs.pendingNotes(app))
    }

    @Test
    fun emptyNotesShowNothing() {
        AppPrefs.setPendingNotes(app, MaintenanceWork.currentVersion(app), "  ")
        open()
        assertFalse(ShadowAlertDialog.getLatestAlertDialog()?.isShowing ?: false)
        assertNull(AppPrefs.pendingNotes(app))
    }

    @Test
    fun longNotesAreCutForTheDialog() {
        AppPrefs.setPendingNotes(app, MaintenanceWork.currentVersion(app), "x".repeat(5_000))
        open()
        assertEquals(1_500, shadowOf(ShadowAlertDialog.getLatestAlertDialog()).message.length)
    }
}
