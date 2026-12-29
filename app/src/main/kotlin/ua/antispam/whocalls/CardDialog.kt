package ua.antispam.whocalls

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A button under the card in [showCardDialog]; [dismiss] closes the dialog after [run]. */
internal class DialogAction(val label: Int, val dismiss: Boolean = false, val run: () -> Unit)

/** A card dialog that is open: draw a new state into it (more comments are fetched when the number has several pages). */
internal class CardDialog(val dialog: AlertDialog, private val card: ResultCardView, private val activity: Activity) {
    private val main = Handler(Looper.getMainLooper())
    private var token = 0

    fun render(state: CardState) {
        token++
        card.render(state)
        val info = ((state as? CardState.Done)?.outcome as? LookupOutcome.Found)?.info
        if (info != null) CommentPager.loadRest(card, info, isAlive(token))
    }

    private fun isAlive(mine: Int): () -> Boolean = { dialog.isShowing && mine == token }
}

/**
 * Fetches the further pages of comments of a number and appends them to a card, so every comment the site has can be
 * scrolled through. One request per page, about one a second, at most [MAX_EXTRA_PAGES] extra pages per number, and
 * only for a card the user opened on purpose (never for the popup shown during a call).
 */
internal object CommentPager {
    const val MAX_EXTRA_PAGES = 4
    private const val PAUSE_MS = 1_000L

    private val main = Handler(Looper.getMainLooper())

    fun loadRest(card: ResultCardView, info: NumberInfo, alive: () -> Boolean) {
        if (info.pages <= 1) {
            card.setLoadingMore(false)
            return
        }
        card.setLoadingMore(true)
        Thread {
            var page = 2
            val last = minOf(info.pages, 1 + MAX_EXTRA_PAGES)
            while (page <= last && alive()) {
                if (page > 2) {
                    try {
                        Thread.sleep(PAUSE_MS)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
                val comments = LookupClient.fetchCommentsPage(info, page) ?: break // on any trouble keep what we have
                main.post { if (alive()) card.appendComments(comments) }
                page++
            }
            // Only the pager that is still current clears the footer; a newer one (after a retry) owns it.
            main.post { if (alive()) card.setLoadingMore(false) }
        }.start()
    }
}

/**
 * The dialog's content. The card, the action buttons and "Close" must all be on screen at once, so the comment list is
 * given only the height that is left once everything else has its place (never less than [minCommentsPx]); the list
 * itself then scrolls. Measured twice: first with the list as tall as it wants, then, if the column is taller than
 * [budgetPx], again with the list shortened by exactly the excess.
 */
private class FitColumn(
    context: Context,
    private val card: ResultCardView,
    private val budgetPx: Int,
    private val minCommentsPx: Int,
    private val tallPx: Int,
) : LinearLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        card.setCommentsMaxHeight(tallPx)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val excess = measuredHeight - budgetPx
        val list = card.commentsHeight
        if (excess > 0 && list > 0) {
            card.setCommentsMaxHeight((list - excess).coerceAtLeast(minCommentsPx))
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
}

/**
 * Shows the same card as the on-call popup and the manual check - level, owner, statistics and every comment, whole,
 * in a list that scrolls - in a dialog, with a column of [actions] and a centred "Close" button beneath it.
 * A result that is already known needs no new request; further pages of comments are loaded as it opens.
 */
internal fun Activity.showCardDialog(
    state: CardState,
    actions: List<DialogAction> = emptyList(),
    onRetry: () -> Unit = {},
    blockNumber: String? = null,
    onBlockChanged: () -> Unit = {},
): CardDialog {
    val tall = dp(2000)
    val card = ResultCardView(
        context = this,
        maxCommentsHeightPx = tall,
        onClose = null,
        onRetry = onRetry,
        onOpenSite = { url -> CallMonitor.openUrl(applicationContext, url) },
        style = CardStyle.EVERYTHING,
    )

    val content = FitColumn(this, card, budgetPx = (resources.displayMetrics.heightPixels * 0.86f).toInt(), minCommentsPx = dp(120), tallPx = tall).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(6))
        addView(card, MATCH_PARENT, WRAP_CONTENT)
    }
    // The column is sized to fit the screen, so this outer scroll only ever engages on a very short screen (landscape).
    val dialog = AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(content, MATCH_PARENT, WRAP_CONTENT) }).create()
    // Outside the card's foldable body, so blocking remains reachable while loading, offline or folded.
    numberBlockButton(blockNumber, onChanged = onBlockChanged)?.let {
        content.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
    }
    for (action in actions) {
        content.addView(
            button(getString(action.label), filled = false) {
                action.run()
                if (action.dismiss) dialog.dismiss()
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) },
        )
    }
    // "Close" is its own centred, full-width pill with room above and below, not a corner button.
    content.addView(
        TextView(this).apply {
            text = getString(R.string.card_close)
            gravity = Gravity.CENTER
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(color(R.color.text_primary))
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            background = pressable(roundedRect(color(R.color.surface2), dpF(24f)))
            setPadding(dp(18), dp(14), dp(18), dp(14))
            setOnClickListener { dialog.dismiss() }
        },
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(22)
            bottomMargin = dp(10)
        },
    )
    dialog.show()
    val handle = CardDialog(dialog, card, this)
    handle.render(state)
    return handle
}
