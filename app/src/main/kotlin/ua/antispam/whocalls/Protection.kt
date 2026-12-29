package ua.antispam.whocalls

import android.app.Activity
import android.app.AlarmManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews
import android.widget.Toast
import java.util.Calendar
import java.util.Locale

/** The quick pause of the automatic rules, shared by the app, the quick-settings tile, the home-screen widget and the launcher shortcut. */
internal object Protection {
    /** Pauses the automatic rules for an hour, or resumes them if they are paused. Returns true if they are paused now. */
    fun toggle(context: Context): Boolean {
        setPaused(context, !AppPrefs.isPaused(context))
        return AppPrefs.isPaused(context)
    }

    /**
     * For a control that shows a state: it asks for the opposite of what the user *sees*. A pause ends by itself, so a plain
     * [toggle] behind a "Resume" that is still on screen would start another hour without protection.
     */
    fun setPaused(context: Context, paused: Boolean) {
        if (paused) AppPrefs.pauseFor(context) else AppPrefs.resume(context)
        redrawWhenPauseEnds(context)
        changed(context)
    }

    /** The widget has no clock of its own: without this it says "Paused until 21:30" long after 21:30. */
    private fun redrawWhenPauseEnds(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val redraw = PendingIntent.getBroadcast(
            context, 1, Intent(context, ProtectionWidget::class.java).setAction(ProtectionWidget.ACTION_PAUSE_ENDED),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (AppPrefs.isPaused(context)) {
            alarms.setWindow(AlarmManager.RTC, AppPrefs.pausedUntil(context), REDRAW_WINDOW_MS, redraw) // no need to wake the phone
        } else {
            alarms.cancel(redraw)
        }
    }

    private const val REDRAW_WINDOW_MS = 600_000L

    /** Redraws the tile and the widget after their status or language changes. */
    fun changed(context: Context) {
        ProtectionTileService.refresh(context)
        ProtectionWidget.refresh(context)
    }

    /** "Active" or "Paused until 21:30", in the language of [localized]. */
    fun statusText(localized: Context, context: Context = localized): String {
        if (!AppPrefs.isPaused(context)) return localized.getString(R.string.tile_active)
        val t = Calendar.getInstance().apply { timeInMillis = AppPrefs.pausedUntil(context) }
        return localized.getString(R.string.tile_paused_until, String.format(Locale.ROOT, "%02d:%02d", t.get(Calendar.HOUR_OF_DAY), t.get(Calendar.MINUTE)))
    }
}

/** A small home-screen widget: shows whether the automatic blocking is active and pauses / resumes it with a tap. */
class ProtectionWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_LOCALE_CHANGED, ACTION_PAUSE_ENDED -> Protection.changed(context)
            else -> super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { manager.updateAppWidget(it, build(context)) }
    }

    companion object {
        const val ACTION_PAUSE_ENDED = "ua.antispam.whocalls.PAUSE_ENDED"

        internal fun build(context: Context): RemoteViews {
            val localized = AppConfig.wrap(context)
            val paused = AppPrefs.isPaused(context)
            val views = RemoteViews(context.packageName, R.layout.widget_protection)
            views.setTextViewText(R.id.widget_title, localized.getString(R.string.tile_label))
            views.setTextViewText(R.id.widget_status, Protection.statusText(localized, context))
            views.setInt(R.id.widget_root, "setBackgroundResource", if (paused) R.drawable.widget_bg_paused else R.drawable.widget_bg_active)
            views.setInt(R.id.widget_icon, "setColorFilter", localized.getColor(if (paused) R.color.warn else R.color.ok))
            val toggle = PendingIntent.getBroadcast(
                context, 0, Intent(context, ProtectionToggleReceiver::class.java).putExtra(ProtectionToggleReceiver.EXTRA_SHOWN_PAUSED, paused),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.widget_root, toggle)
            return views
        }

        /** Redraws every placed widget (nothing happens if there is none). */
        fun refresh(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                manager.getAppWidgetIds(ComponentName(context, ProtectionWidget::class.java)).forEach { manager.updateAppWidget(it, build(context)) }
            } catch (_: Exception) {
                // no launcher / the system is not ready: the widget redraws itself on its next update
            }
        }
    }
}

/** The tap on the widget: the opposite of the state the widget shows. Not exported, so no other app can pause the protection. */
class ProtectionToggleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Protection.setPaused(context, !intent.getBooleanExtra(EXTRA_SHOWN_PAUSED, AppPrefs.isPaused(context)))
    }

    companion object {
        const val EXTRA_SHOWN_PAUSED = "shown_paused"
    }
}

/** Target of the "Pause 1 h" launcher shortcut: toggles the pause, says so and closes at once (it has no screen). */
class QuickActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val paused = Protection.toggle(this)
        val localized = AppConfig.wrap(this)
        Toast.makeText(localized, localized.getString(if (paused) R.string.toast_paused else R.string.toast_resumed), Toast.LENGTH_SHORT).show()
        finish()
    }
}
