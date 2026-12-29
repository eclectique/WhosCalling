package ua.antispam.whocalls

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon

/**
 * Notifications in the shade about calls nobody picked up: "Missed: +380 … — Dangerous · 92% · Ratings: 14" for a call
 * that went unanswered, and "Blocked: +380 …" for one the own blocklist turned away. Either way the call can be
 * identified without opening anything. Tapping a notification opens the call history.
 */
internal object MissedCallNotifier {
    private const val CHANNEL_MISSED = "missed_calls"
    private const val CHANNEL_BLOCKED = "blocked_calls"
    private val GRAY = 0xFF6B7280.toInt()

    class Content(val title: String, val text: String, val color: Int)

    /** What the notification says. [context] carries the language (wrap it with [AppConfig]). Also used by the demo preview. */
    fun content(context: Context, entry: HistoryEntry, calls: Int = 1): Content {
        val title = if (entry.kind == HistoryEntry.Kind.HIDDEN) {
            context.getString(R.string.notif_missed_title_hidden)
        } else {
            context.getString(R.string.notif_missed_title, NumberNormalizer.pretty(entry.number))
        }
        val level = entry.level
        val rated = entry.kind == HistoryEntry.Kind.FOUND && entry.ratings > 0 && level != null
        val parts = mutableListOf<String>()
        when {
            rated -> {
                parts += context.getString(level.labelRes)
                parts += context.percentText(entry.percent)
                parts += context.getString(R.string.card_stats, entry.ratings)
            }
            entry.kind == HistoryEntry.Kind.FOUND -> parts += context.getString(R.string.level_none)
            entry.kind == HistoryEntry.Kind.NOT_FOUND -> parts += context.getString(R.string.card_not_found_title)
            entry.kind == HistoryEntry.Kind.FAILED -> parts += context.getString(R.string.history_not_checked)
            else -> parts += context.getString(R.string.history_unanswered)
        }
        entry.owner?.let { parts += it }
        NumberKind.describe(context, entry.number)?.let { parts += it } // what kind of number it is, from its code
        if (calls > 1) parts += context.getString(R.string.suggest_calls, calls) // it has called before
        return Content(title, parts.joinToString(" · "), if (rated) level.color else GRAY)
    }

    /**
     * What the "blocked" notification says. A blocked number is never looked up, so [known] - an earlier history entry
     * of the same number that did get a verdict, if there is one - supplies the danger level.
     */
    fun blockedContent(
        context: Context,
        entry: HistoryEntry,
        known: HistoryEntry?,
        reason: CallPolicy.Verdict = CallPolicy.Verdict.BLOCKLISTED,
    ): Content {
        val title = if (entry.kind == HistoryEntry.Kind.HIDDEN) {
            context.getString(R.string.notif_blocked_title_hidden)
        } else {
            context.getString(R.string.notif_blocked_title, NumberNormalizer.pretty(entry.number))
        }
        val why = when (reason) {
            CallPolicy.Verdict.BLOCKLISTED, CallPolicy.Verdict.ALLOW -> R.string.notif_blocked_text
            CallPolicy.Verdict.NOT_IN_CONTACTS, CallPolicy.Verdict.HIDDEN_NUMBER -> R.string.notif_blocked_text_unknown
            CallPolicy.Verdict.PREFIX -> R.string.notif_blocked_text_prefix
            CallPolicy.Verdict.REGIONAL -> R.string.notif_blocked_text_regional
            CallPolicy.Verdict.DANGEROUS_RATING -> R.string.notif_blocked_text_rating
        }
        val parts = mutableListOf(context.getString(why))
        val level = known?.level
        val rated = known != null && known.kind == HistoryEntry.Kind.FOUND && known.ratings > 0 && level != null
        if (rated) {
            parts += context.getString(level.labelRes)
            parts += context.percentText(known.percent)
        }
        known?.owner?.let { parts += it }
        return Content(title, parts.joinToString(" · "), if (rated) level.color else GRAY)
    }

    fun areEnabled(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    /** Posts the notification for [entry]; silently does nothing while notifications are switched off. */
    fun post(context: Context, entry: HistoryEntry, calls: Int = 1) {
        send(context, entry, CHANNEL_MISSED, R.string.notif_channel_name, R.string.notif_channel_desc, actionsFor(entry, missed = true)) { content(it, entry, calls) }
    }

    /** Posts "this number was blocked" for a call the blocklist rejected; same rules as [post]. */
    fun postBlocked(context: Context, entry: HistoryEntry, reason: CallPolicy.Verdict = CallPolicy.Verdict.BLOCKLISTED) {
        val known = if (entry.number.isEmpty()) null else HistoryStore.list(context.applicationContext).firstOrNull {
            it.number == entry.number && it.kind == HistoryEntry.Kind.FOUND
        }
        send(context, entry, CHANNEL_BLOCKED, R.string.notif_blocked_channel_name, R.string.notif_blocked_channel_desc, actionsFor(entry, missed = false, reason)) {
            blockedContent(it, entry, known, reason)
        }
    }

    /** A button under a notification: its label and the [CallActionReceiver] action it triggers. */
    class Button(val label: Int, val action: String)

    /**
     * The buttons that make sense for a notification: a missed call can be blocked or let through; a blocked one
     * can be taken off the blocklist (own list) or let through (automatic rule). Hidden numbers have no buttons.
     */
    fun actionsFor(entry: HistoryEntry, missed: Boolean, reason: CallPolicy.Verdict = CallPolicy.Verdict.BLOCKLISTED): List<Button> = when {
        entry.number.isEmpty() || entry.kind == HistoryEntry.Kind.HIDDEN -> emptyList()
        missed -> listOf(Button(R.string.notif_action_block, CallActionReceiver.ACTION_BLOCK), Button(R.string.notif_action_allow, CallActionReceiver.ACTION_ALLOW))
        reason == CallPolicy.Verdict.BLOCKLISTED -> listOf(Button(R.string.notif_action_unblock, CallActionReceiver.ACTION_UNBLOCK))
        else -> listOf(Button(R.string.notif_action_allow, CallActionReceiver.ACTION_ALLOW))
    }

    private fun send(
        context: Context,
        entry: HistoryEntry,
        channelId: String,
        channelName: Int,
        channelDesc: Int,
        buttons: List<Button>,
        content: (Context) -> Content,
    ) {
        val app = context.applicationContext
        val manager = app.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        val localized = AppConfig.wrap(app)
        manager.createNotificationChannel(
            NotificationChannel(channelId, localized.getString(channelName), NotificationManager.IMPORTANCE_LOW).apply {
                description = localized.getString(channelDesc)
            },
        )
        val shown = content(localized)
        val id = (entry.id and 0x7FFFFFFF).toInt()
        val openHistory = PendingIntent.getActivity(
            app,
            0,
            Intent(app, HistoryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(app, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(shown.title)
            .setContentText(shown.text)
            .setStyle(Notification.BigTextStyle().bigText(shown.text))
            .setColor(shown.color)
            .setWhen(entry.time)
            .setShowWhen(true)
            .setGroup(channelId)
            .setContentIntent(openHistory)
            .setAutoCancel(true)
        for (button in buttons) {
            val intent = Intent(app, CallActionReceiver::class.java)
                .setAction(button.action)
                .putExtra(CallActionReceiver.EXTRA_NUMBER, entry.number)
                .putExtra(CallActionReceiver.EXTRA_NOTIFICATION_ID, id)
            val pending = PendingIntent.getBroadcast(app, id xor button.action.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            builder.addAction(Notification.Action.Builder(Icon.createWithResource(app, R.drawable.ic_notification), localized.getString(button.label), pending).build())
        }
        manager.notify(id, builder.build())
    }
}
