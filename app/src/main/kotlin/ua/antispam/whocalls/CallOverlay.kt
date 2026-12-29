package ua.antispam.whocalls

import android.app.KeyguardManager
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Draws a [ResultCardView] in a system overlay window on top of the incoming-call screen.
 * The window is not focusable and does not dim or block anything outside the card, so the
 * answer / decline controls stay usable. The card can be dragged by its header (a plain tap folds
 * or unfolds it); its vertical position is stored as a percentage of the screen height and can also
 * be set in the settings.
 */
internal class CallOverlay(
    private val app: Context,
    private val onClose: () -> Unit,
    private val onRetry: () -> Unit,
    private val onOpenSite: (String) -> Unit,
    private val onBlock: (() -> Unit)? = null,
) {
    private val wm = app.getSystemService(WindowManager::class.java)
    private var card: ResultCardView? = null
    private var params: WindowManager.LayoutParams? = null
    private var screenHeight = 0

    val isShown: Boolean get() = card != null

    /**
     * Background opacity of the card (30..100 %). Only the card's own backgrounds are made see-through,
     * not the window, so text stays sharp and Android's untrusted-touch limits on translucent windows do not apply.
     */
    fun setOpacity(percent: Int) {
        card?.setBackgroundOpacity(percent)
    }

    /** Moves the card to the position from the settings. */
    fun applyPosition() {
        val view = card ?: return
        val p = params ?: return
        p.y = yFor(AppPrefs.positionPercent(app), view.height)
        try {
            wm.updateViewLayout(view, p)
        } catch (_: RuntimeException) {
            // Window went away.
        }
    }

    /**
     * Shows or updates the card. [expandedOverride] forces the folded / unfolded look of a *new* card;
     * by default it is folded while the phone is unlocked and in use (if the user wants that).
     * Returns false when the "display over other apps" permission is missing.
     */
    fun show(state: CardState, expandedOverride: Boolean? = null): Boolean {
        card?.let {
            it.render(state)
            return true
        }
        if (!Settings.canDrawOverlays(app)) return false

        val bounds = screenBounds()
        screenHeight = bounds.height()
        val margin = app.dp(12)
        val view = ResultCardView(
            context = AppConfig.wrap(app),
            maxCommentsHeightPx = (bounds.height() * 0.28f).toInt(),
            onClose = onClose,
            onRetry = onRetry,
            onOpenSite = onOpenSite,
            style = CardStyle.fromPrefs(app),
            onBlock = onBlock,
        )
        view.setBackgroundOpacity(AppPrefs.opacityPercent(app))
        view.setExpanded(expandedOverride ?: !(AppPrefs.compactWhileInUse(app) && deviceInUse()))
        view.render(state)

        @Suppress("DEPRECATION")
        val layout = WindowManager.LayoutParams(
            bounds.width() - 2 * margin,
            WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = margin
            y = yFor(AppPrefs.positionPercent(app), app.dp(160))
        }
        view.dragHandle.setOnTouchListener(DragListener(view, layout))

        return try {
            wm.addView(view, layout)
            card = view
            params = layout
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    fun render(state: CardState) {
        card?.render(state)
    }

    /** Full screen size in pixels. Android 11+ asks the window manager; Android 10 reads the display directly. */
    @Suppress("DEPRECATION")
    private fun screenBounds(): Rect =
        if (Build.VERSION.SDK_INT >= 30) {
            wm.currentWindowMetrics.bounds
        } else {
            val metrics = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(metrics)
            Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }

    /** Screen on and keyguard gone: the user is actively using the phone. */
    private fun deviceInUse(): Boolean {
        val power = app.getSystemService(PowerManager::class.java)
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        return power.isInteractive && !keyguard.isKeyguardLocked
    }

    fun dismiss() {
        card?.let {
            try {
                wm.removeViewImmediate(it)
            } catch (_: RuntimeException) {
                // Already detached.
            }
        }
        card = null
        params = null
    }

    /** Pixel offset from the top for a position in percent, kept far enough from the bottom edge. */
    private fun yFor(percent: Int, cardHeight: Int): Int {
        val max = (screenHeight - cardHeight).coerceAtLeast(0)
        return (screenHeight * percent / 100f).roundToInt().coerceIn(0, max)
    }

    private inner class DragListener(
        private val view: View,
        private val params: WindowManager.LayoutParams,
    ) : View.OnTouchListener {
        private val touchSlop = ViewConfiguration.get(app).scaledTouchSlop
        private var startTouchY = 0f
        private var startY = 0
        private var dragged = false

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startTouchY = event.rawY
                    startY = params.y
                    dragged = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - startTouchY
                    if (abs(dy) > touchSlop) dragged = true
                    if (dragged) {
                        val maxY = (screenHeight - view.height).coerceAtLeast(0)
                        params.y = (startY + dy.toInt()).coerceIn(0, maxY)
                        try {
                            wm.updateViewLayout(view, params)
                        } catch (_: RuntimeException) {
                            // Window went away mid-drag.
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    // A drag moves the card and remembers where; a plain tap folds / unfolds it.
                    if (dragged && screenHeight > 0) {
                        AppPrefs.setPositionPercent(app, (params.y * 100f / screenHeight).roundToInt())
                    } else {
                        v.performClick()
                    }
                }
                else -> return false
            }
            return true
        }
    }
}
