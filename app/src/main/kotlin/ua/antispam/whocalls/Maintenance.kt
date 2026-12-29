package ua.antispam.whocalls

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper

/** Small notifications that are not about a call (a new version, the weekly summary). Tapping one opens [target]. */
internal object AppNotifications {
    const val CHANNEL_UPDATES = "updates"
    const val CHANNEL_SUMMARY = "summary"
    const val ID_UPDATE = 9_001
    const val ID_SUMMARY = 9_002

    /** Silently does nothing while notifications are switched off. [channelName] is already in the app's language. */
    fun post(context: Context, channelId: String, channelName: String, id: Int, title: String, text: String, target: Class<*>): Boolean {
        val app = context.applicationContext
        val manager = app.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return false
        if (manager.getNotificationChannel(channelId)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        manager.createNotificationChannel(NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            app, id, Intent(app, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            id,
            Notification.Builder(app, channelId)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
        return true
    }
}

/**
 * The daily background work, done without opening the app: look for a newer release (and say so once per version) and,
 * if the user asked for it, post the weekly summary of what the rules did. A background check that fails (offline, rate
 * limit) says nothing - it would only be noise.
 */
internal object MaintenanceWork {
    class Result(val notifiedVersion: String?, val summaryPosted: Boolean)

    private const val WEEK_MS = 7 * 86_400_000L

    fun currentVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    } catch (_: Exception) {
        ""
    }

    private fun summaryDue(app: Context, now: Long) = AppPrefs.weeklySummary(app) && now - AppPrefs.lastSummaryAt(app) >= WEEK_MS

    fun run(context: Context, now: Long = System.currentTimeMillis(), check: (String) -> UpdateOutcome = { UpdateChecker.check(it) }): Result =
        prepare(context, now, check).invoke()

    /** Read the network and statistics on the worker. The service applies the result only while this job is current. */
    fun prepare(context: Context, now: Long = System.currentTimeMillis(), check: (String) -> UpdateOutcome = { UpdateChecker.check(it) }): () -> Result {
        val app = context.applicationContext
        val outcome = if (AppPrefs.autoUpdateCheck(app)) check(currentVersion(app)) else null
        val summary = if (!Thread.currentThread().isInterrupted && summaryDue(app, now)) {
            StatsStore.summarize(StatsStore.list(app), now - WEEK_MS)
        } else null
        return { publish(app, now, outcome, summary) }
    }

    private fun publish(app: Context, now: Long, outcome: UpdateOutcome?, summary: StatsStore.Summary?): Result {
        val localized = AppConfig.wrap(app)
        var notified: String? = null
        if (AppPrefs.autoUpdateCheck(app)) {
            when (outcome) {
                is UpdateOutcome.Available -> {
                    AppPrefs.recordUpdateOutcome(app, outcome, now)
                    val version = outcome.release.version
                    if (AppPrefs.updateNotifiedVersion(app) != version) {
                        val firstNote = outcome.release.notes.lineSequence().firstOrNull { it.isNotBlank() }?.removePrefix("- ")
                        val posted = AppNotifications.post(
                            app, AppNotifications.CHANNEL_UPDATES, localized.getString(R.string.notif_updates_channel), AppNotifications.ID_UPDATE,
                            localized.getString(R.string.update_banner_title, version), firstNote ?: localized.getString(R.string.update_notif_text), MainActivity::class.java,
                        )
                        if (posted) {
                            AppPrefs.setUpdateNotifiedVersion(app, version)
                            notified = version
                        }
                    }
                }
                is UpdateOutcome.UpToDate -> AppPrefs.recordUpdateOutcome(app, outcome, now)
                is UpdateOutcome.Failure, null -> Unit
            }
        }
        var posted = false
        if (summary != null && summaryDue(app, now)) {
            if (summary.total > 0) {
                val top = summary.top.firstOrNull()?.let { " · ${NumberNormalizer.pretty(it.first)} ×${it.second}" }.orEmpty()
                posted = AppNotifications.post(
                    app, AppNotifications.CHANNEL_SUMMARY, localized.getString(R.string.notif_summary_channel), AppNotifications.ID_SUMMARY,
                    localized.getString(R.string.summary_title), localized.getString(R.string.summary_text, summary.rejected, summary.silenced) + top, StatsActivity::class.java,
                )
            }
            if (summary.total == 0 || posted) AppPrefs.setLastSummaryAt(app, now)
        }
        return Result(notified, posted)
    }
}

/** Runs [MaintenanceWork] once a day through the system's job scheduler (no extra library, survives a reboot). */
class MaintenanceJobService : JobService() {
    private val main = Handler(Looper.getMainLooper())
    private var worker: Thread? = null // Accessed only on the main thread.

    override fun onStartJob(params: JobParameters): Boolean {
        worker?.interrupt()
        val next = Thread {
            val mine = Thread.currentThread()
            val publish = try { MaintenanceWork.prepare(applicationContext) } catch (_: Exception) { null }
            main.post {
                if (worker !== mine) return@post
                worker = null
                try {
                    publish?.invoke()
                } catch (_: Exception) {
                    // Best effort: a failed day is simply tried again tomorrow.
                } finally {
                    jobFinished(params, false)
                }
            }
        }.apply { isDaemon = true }
        worker = next
        next.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopWorker()
        return false
    }

    override fun onDestroy() {
        stopWorker()
        super.onDestroy()
    }

    private fun stopWorker() {
        worker?.interrupt()
        worker = null
    }
}

internal object MaintenanceScheduler {
    const val JOB_ID = 4_711
    private const val DAY_MS = 24 * 60 * 60_000L

    /** True when something needs the daily job: the update notice or the weekly summary. */
    fun wanted(context: Context): Boolean = AppPrefs.autoUpdateCheck(context) || AppPrefs.weeklySummary(context)

    /** Schedules the daily job if it is wanted and not yet scheduled, cancels it if it is no longer wanted. */
    fun sync(context: Context) {
        val app = context.applicationContext
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        if (!wanted(app)) {
            scheduler.cancel(JOB_ID)
            return
        }
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(app, MaintenanceJobService::class.java))
            .setPeriodic(DAY_MS, 4 * 60 * 60_000L)
            .setPersisted(true)
            .build()
        try {
            scheduler.schedule(job)
        } catch (_: Exception) {
            // the system refused (for example too many jobs): the app tries again the next time it is opened
        }
    }
}
