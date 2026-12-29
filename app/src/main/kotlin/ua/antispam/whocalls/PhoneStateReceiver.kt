package ua.antispam.whocalls

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager

/** Reports ringing / answered / ended to [CallMonitor]. The number needs READ_CALL_LOG (Android 9+). */
class PhoneStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                // Android sends a second, redacted PHONE_STATE broadcast without this extra, in any order.
                // Missing extra != hidden caller. A genuinely hidden number has the extra with an empty value.
                @Suppress("DEPRECATION")
                if (!intent.hasExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)) return
                @Suppress("DEPRECATION")
                val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
                val pending = goAsync()
                CallMonitor.onRinging(context, number) { pending.finish() }
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> CallMonitor.onOffHook(context)
            TelephonyManager.EXTRA_STATE_IDLE -> CallMonitor.onIdle()
        }
    }
}
