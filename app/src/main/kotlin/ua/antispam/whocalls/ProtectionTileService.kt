package ua.antispam.whocalls

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.util.Calendar
import java.util.Locale

/**
 * The "Shield" tile of the quick settings: lit while the automatic blocking rules are active, dim while they are
 * paused. One tap pauses them for an hour (waiting for a courier), another resumes at once. The own blocklist is
 * not affected. The user adds the tile from the quick-settings edit panel.
 */
class ProtectionTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        update()
    }

    override fun onClick() {
        super.onClick()
        Protection.toggle(this)
        update()
    }

    private fun update() {
        val tile = qsTile ?: return
        val app = AppConfig.wrap(this)
        val paused = AppPrefs.isPaused(this)
        tile.state = if (paused) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        tile.label = app.getString(R.string.tile_label)
        tile.subtitle = if (paused) app.getString(R.string.tile_paused_until, time(AppPrefs.pausedUntil(this))) else app.getString(R.string.tile_active)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_shield)
        tile.updateTile()
    }

    private fun time(millis: Long): String =
        Calendar.getInstance().apply { timeInMillis = millis }.let { String.format(Locale.ROOT, "%02d:%02d", it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) }

    companion object {
        /** Redraws the tile after the pause was changed from inside the app. */
        fun refresh(context: Context) {
            try {
                requestListeningState(context, ComponentName(context, ProtectionTileService::class.java))
            } catch (_: Exception) {
                // no tile added, or the system is not ready: the tile redraws itself when it is next shown
            }
        }
    }
}
