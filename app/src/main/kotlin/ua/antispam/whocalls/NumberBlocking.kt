package ua.antispam.whocalls

import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.widget.TextView

private const val BLOCK_ROLE_REQUEST = 203

/** One shared action for real numbers, independent of the website's response or availability. */
internal fun Activity.numberBlockButton(
    raw: String?,
    compact: Boolean = false,
    onChanged: () -> Unit = {},
): TextView? {
    val key = NumberNormalizer.key(raw) ?: return null // no action for hidden callers or service codes
    fun label(): String = getString(when {
        AppPrefs.isBlocked(this, key) -> if (compact) R.string.notif_action_unblock else R.string.action_unblock
        else -> if (compact) R.string.notif_action_block else R.string.action_block
    })
    lateinit var action: TextView
    action = button(label(), filled = false) {
        // Read the current setting, not a snapshot from when the dialog was opened.
        val blocking = !AppPrefs.isBlocked(this, key)
        if (blocking) AppPrefs.addBlockedNumber(this, key) else AppPrefs.removeBlockedNumber(this, key)
        action.text = label()
        onChanged()
        if (blocking) {
            val active = CallPolicy.isScreening(this)
            toast(if (active) R.string.toast_blocked else R.string.toast_blocked_need_role)
            if (!active) offerCallScreeningRole()
        } else {
            toast(R.string.toast_unblocked)
        }
    }
    if (compact) action.setPadding(dp(14), dp(8), dp(14), dp(8))
    return action
}

/** Saving the number still succeeds if the role is unavailable or the user declines the system prompt. */
private fun Activity.offerCallScreeningRole() {
    val roles = getSystemService(RoleManager::class.java) ?: return
    if (!roles.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) return
    try {
        @Suppress("DEPRECATION")
        startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING), BLOCK_ROLE_REQUEST)
    } catch (_: ActivityNotFoundException) {
        // The toast explains the missing role; the number remains saved in the blocklist.
    }
}
