package ua.antispam.whocalls

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * The buttons under the missed-call and blocked-call notifications: block the number, let it through
 * (exceptions list) or take it off the blocklist - without opening the app. The notification is dismissed afterwards.
 */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = NumberNormalizer.key(intent.getStringExtra(EXTRA_NUMBER)) ?: return
        val localized = AppConfig.wrap(context)
        val message = when (intent.action) {
            ACTION_BLOCK -> {
                AppPrefs.addBlockedNumber(context, key)
                if (CallPolicy.isScreening(context)) R.string.toast_blocked else R.string.toast_blocked_need_role
            }
            ACTION_ALLOW -> {
                AppPrefs.addIgnoredNumber(context, key)
                R.string.toast_exception_added
            }
            ACTION_UNBLOCK -> {
                AppPrefs.removeBlockedNumber(context, key)
                R.string.toast_unblocked
            }
            else -> return
        }
        val id = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        if (id >= 0) context.getSystemService(NotificationManager::class.java).cancel(id)
        Toast.makeText(localized, localized.getString(message), Toast.LENGTH_LONG).show()
    }

    companion object {
        const val ACTION_BLOCK = "ua.antispam.whocalls.action.BLOCK"
        const val ACTION_ALLOW = "ua.antispam.whocalls.action.ALLOW"
        const val ACTION_UNBLOCK = "ua.antispam.whocalls.action.UNBLOCK"
        const val EXTRA_NUMBER = "number"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
    }
}
