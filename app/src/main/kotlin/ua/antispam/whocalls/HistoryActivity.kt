package ua.antispam.whocalls

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/** Recent incoming calls with what the site said about them, so a missed call can be identified afterwards. */
class HistoryActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newSingleThreadExecutor()
    private var detailToken = 0

    private lateinit var clearButton: TextView
    private lateinit var list: LinearLayout
    private lateinit var suggestions: LinearLayout

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppConfig.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        clearButton = button(getString(R.string.history_clear), filled = false) { confirmClear() }
            .apply { setPadding(dp(16), dp(9), dp(16), dp(9)) }
        root.addView(topBar(R.string.history_title, clearButton), MATCH_PARENT, WRAP_CONTENT)
        root.addView(label(getString(R.string.history_note, HistoryStore.MAX_ENTRIES), 12.5f, R.color.text_secondary), lp(top = 14))

        suggestions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(suggestions, lp(top = 14))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list, lp(top = 14))
        setContentView(scrollScreen(root))
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        pool.shutdown()
        super.onDestroy()
    }

    private fun refresh() {
        val entries = HistoryStore.list(this)
        list.removeAllViews()
        clearButton.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
        refreshSuggestions(entries)
        if (entries.isEmpty()) {
            list.addView(emptyState(), lp(top = 40))
            return
        }
        val now = System.currentTimeMillis()
        entries.forEach { entry ->
            val calls = HistoryInsights.callCount(entries, entry.number)
            val extra = if (calls > 1) getString(R.string.history_calls_count, calls) else null
            list.addView(callRow(entry, now, extra) { showDetails(entry) }, lp(top = 10))
        }
    }

    /** Repeat callers with a high rating that are not blocked yet, each with a one-tap "Block". */
    private fun refreshSuggestions(entries: List<HistoryEntry>) {
        suggestions.removeAllViews()
        val found = HistoryInsights.suggestions(entries, AppPrefs.blockedNumbers(this).toSet(), AppPrefs.ignoredNumbers(this).toSet())
        if (found.isEmpty()) return
        val box = section()
        box.addView(label(getString(R.string.history_suggest_title), 15.5f, R.color.text_primary, bold = true))
        box.addView(label(getString(R.string.history_suggest_desc), 12.5f, R.color.text_secondary), lp(top = 2))
        for (s in found) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(label(NumberNormalizer.pretty(s.number), 15f, R.color.text_primary, bold = true))
            texts.addView(label("${percentText(s.percent)} · ${getString(R.string.suggest_calls, s.calls)}", 12.5f, R.color.text_secondary), lp(top = 1))
            row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            numberBlockButton(s.number, compact = true, onChanged = { refresh() })?.let { row.addView(it) }
            box.addView(row, lp(top = 12))
        }
        suggestions.addView(box)
    }

    private fun emptyState() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(iconChip(R.drawable.ic_history, color(R.color.primary), color(R.color.primary_soft), sizeDp = 64, radiusDp = 22f))
        addView(
            label(getString(R.string.history_empty), 14f, R.color.text_secondary).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(16)
                marginStart = dp(24)
                marginEnd = dp(24)
            },
        )
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle(R.string.history_clear_title)
            .setMessage(R.string.history_clear_message)
            .setPositiveButton(R.string.history_clear) { _, _ ->
                HistoryStore.clear(this)
                refresh()
            }
            .setNegativeButton(R.string.history_cancel, null)
            .show()
    }

    /** Opens the entry with a fresh lookup (comments are not stored); the stored summary is updated from it. */
    private fun showDetails(entry: HistoryEntry) {
        val pretty = NumberNormalizer.pretty(entry.number)
        var reload: () -> Unit = {}
        val actions = mutableListOf<DialogAction>()
        if (entry.number.isNotEmpty()) {
            actions += DialogAction(R.string.history_add_exception, dismiss = true) {
                toast(if (AppPrefs.addIgnoredNumber(this, entry.number)) R.string.toast_exception_added else R.string.toast_ignore_duplicate)
                refresh()
            }
        }
        actions += DialogAction(R.string.history_delete_entry, dismiss = true) {
            HistoryStore.remove(this, entry.id)
            refresh()
        }
        val hidden = entry.kind == HistoryEntry.Kind.HIDDEN
        val dialog = showCardDialog(
            if (hidden) CardState.Hidden else CardState.Loading(pretty), actions, onRetry = { reload() },
            blockNumber = entry.number.takeUnless { hidden }, onBlockChanged = { refresh() },
        )
        dialog.dialog.setOnDismissListener { detailToken++ }
        if (hidden) return
        reload = {
            val token = ++detailToken
            dialog.render(CardState.Loading(pretty))
            pool.execute {
                val outcome = LookupClient.lookup(entry.number)
                if (outcome !is LookupOutcome.Failure) HistoryStore.updateOutcome(applicationContext, entry.id, outcome)
                main.post {
                    if (token == detailToken && dialog.dialog.isShowing && !isFinishing && !isDestroyed) {
                        dialog.render(CardState.Done(pretty, outcome))
                        refresh()
                    }
                }
            }
        }
        reload()
    }
}
