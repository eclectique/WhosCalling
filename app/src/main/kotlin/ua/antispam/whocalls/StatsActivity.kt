package ua.antispam.whocalls

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView

/**
 * What the blocklist and the automatic rules did lately: calls rejected and silenced, which rules caught them and the
 * numbers that keep calling (each with a one-tap "Block"). The weekly summary notification is switched on here.
 */
class StatsActivity : Activity() {
    private lateinit var content: LinearLayout
    private var days = 7

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppConfig.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(scrollScreen(content))
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun reasonLabel(reason: CallPolicy.Verdict): Int = when (reason) {
        CallPolicy.Verdict.BLOCKLISTED -> R.string.diag_kind_blocked_list
        CallPolicy.Verdict.NOT_IN_CONTACTS -> R.string.diag_kind_blocked_contacts
        CallPolicy.Verdict.HIDDEN_NUMBER -> R.string.diag_kind_blocked_hidden
        CallPolicy.Verdict.PREFIX -> R.string.diag_kind_blocked_prefix
        CallPolicy.Verdict.REGIONAL -> R.string.diag_kind_blocked_regional
        CallPolicy.Verdict.DANGEROUS_RATING -> R.string.diag_kind_blocked_rating
        CallPolicy.Verdict.ALLOW -> R.string.diag_kind_allowed
    }

    private fun render() {
        content.removeAllViews()
        val now = System.currentTimeMillis()
        val summary = StatsStore.summarize(StatsStore.list(this), now - days * 86_400_000L)

        content.addView(topBar(R.string.stats_title), MATCH_PARENT, WRAP_CONTENT)
        content.addView(
            segmentedRow(listOf("7" to getString(R.string.scan_days, 7), "30" to getString(R.string.scan_days, 30)), days.toString()) {
                days = it.toInt()
                render()
            },
            lp(top = 18),
        )

        val totals = section()
        val numbers = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun column(value: Int, caption: Int) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(label(value.toString(), 28f, R.color.text_primary, bold = true).apply { gravity = Gravity.CENTER_HORIZONTAL })
            addView(label(getString(caption), 12.5f, R.color.text_secondary).apply { gravity = Gravity.CENTER_HORIZONTAL })
        }
        numbers.addView(column(summary.rejected, R.string.stats_rejected), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        numbers.addView(column(summary.silenced, R.string.stats_silenced), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        numbers.addView(column(summary.total, R.string.stats_total), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        totals.addView(numbers)
        content.addView(totals, lp(top = 14))

        if (summary.total == 0) {
            content.addView(label(getString(R.string.stats_empty), 13.5f, R.color.text_secondary).apply { gravity = Gravity.CENTER_HORIZONTAL }, lp(top = 18))
        } else {
            content.addView(sectionTitle(R.drawable.ic_shield, R.string.stats_by_rule), lp(top = 24))
            val rules = section()
            summary.byReason.entries.sortedByDescending { it.value }.forEachIndexed { i, (reason, count) ->
                if (i > 0) rules.addView(divider(topMarginDp = 10))
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(label(getString(reasonLabel(reason)), 14f, R.color.text_primary), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                row.addView(label(count.toString(), 14f, R.color.text_primary, bold = true))
                rules.addView(row, lp(top = if (i > 0) 10 else 0))
            }
            content.addView(rules, lp(top = 10))

            if (summary.top.isNotEmpty()) {
                content.addView(sectionTitle(R.drawable.ic_phone, R.string.stats_top), lp(top = 24))
                val top = section()
                summary.top.forEachIndexed { i, (number, count) ->
                    if (i > 0) top.addView(divider(topMarginDp = 10))
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    texts.addView(label(NumberNormalizer.pretty(number), 15f, R.color.text_primary, bold = true))
                    val kind = NumberKind.describe(this, number)
                    texts.addView(label("×$count" + (kind?.let { " · $it" } ?: ""), 12.5f, R.color.text_secondary), lp(top = 1))
                    row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    numberBlockButton(number, compact = true, onChanged = { render() })?.let { row.addView(it) }
                    top.addView(row, lp(top = if (i > 0) 10 else 0))
                }
                content.addView(top, lp(top = 10))
            }
        }

        val weekly = section()
        weekly.addView(
            switchRowText(getString(R.string.stats_weekly_title), getString(R.string.stats_weekly_desc), AppPrefs.weeklySummary(this)) { on ->
                AppPrefs.setWeeklySummary(this, on)
                if (on) AppPrefs.setLastSummaryAt(this, System.currentTimeMillis()) // the first summary comes a week from now
                MaintenanceScheduler.sync(this)
            },
        )
        content.addView(weekly, lp(top = 24))

        val clear: TextView = button(getString(R.string.stats_clear), filled = false) {
            StatsStore.clear(this)
            render()
        }
        content.addView(clear, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            topMargin = dp(18)
            gravity = Gravity.CENTER_HORIZONTAL
        })
        content.addView(label(getString(R.string.stats_note, StatsStore.RETENTION_DAYS), 12f, R.color.text_secondary).apply { gravity = Gravity.CENTER_HORIZONTAL }, lp(top = 14))
    }
}
