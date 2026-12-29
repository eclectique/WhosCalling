package ua.antispam.whocalls

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import java.util.TimeZone

private val NEUTRAL_GRAY = Color.parseColor("#6B7280")

internal fun HistoryEntry.hasRatings(): Boolean = kind == HistoryEntry.Kind.FOUND && ratings > 0 && level != null

/** Level colour of a rated number; grey when nothing is known, amber when the lookup failed. */
internal fun Context.accentColor(entry: HistoryEntry): Int = when {
    entry.hasRatings() -> entry.level!!.color
    entry.kind == HistoryEntry.Kind.FAILED -> color(R.color.warn)
    else -> NEUTRAL_GRAY
}

/**
 * One call as a card row, shared by the history and the call-log scan: a level-coloured phone chip, the number,
 * owner, level word, "when · answered or not" and (for rated numbers) the danger percentage on the right.
 * [extraLine] adds one more small line (the scan uses it for "calls: 3 · missed: 2").
 */
internal fun Context.callRow(entry: HistoryEntry, now: Long, extraLine: String? = null, onClick: (() -> Unit)? = null): View {
    val accent = accentColor(entry)
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = pressable(roundedRect(color(R.color.surface), dpF(20f), color(R.color.stroke), dp(1)))
        setPadding(dp(14), dp(14), dp(16), dp(14))
        if (onClick != null) setOnClickListener { onClick() }
        // A long press copies the number (a hidden number has nothing to copy).
        if (entry.kind != HistoryEntry.Kind.HIDDEN) setOnLongClickListener { copyToClipboard("number", NumberNormalizer.pretty(entry.number)) }
    }
    row.addView(
        iconChip(R.drawable.ic_phone, accent, withAlpha(accent, 0x26), sizeDp = 46, radiusDp = 16f),
        LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(14) },
    )

    val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val number = if (entry.kind == HistoryEntry.Kind.HIDDEN) getString(R.string.card_hidden_title) else NumberNormalizer.pretty(entry.number)
    texts.addView(label(number, 16f, R.color.text_primary, bold = true))
    if (entry.kind != HistoryEntry.Kind.HIDDEN) {
        NumberKind.describe(this, entry.number)?.let { texts.addView(label(it, 12f, R.color.text_secondary), lp(top = 1)) }
    }
    entry.owner?.let { texts.addView(label(it, 13f, R.color.text_secondary), lp(top = 1)) }
    summaryText(entry, accent)?.let { texts.addView(it, lp(top = 3)) }
    texts.addView(whenAndStatus(entry, now), lp(top = 3))
    extraLine?.let { texts.addView(label(it, 12.5f, R.color.text_secondary), lp(top = 3)) }
    row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

    if (entry.hasRatings()) {
        row.addView(TextView(this).apply {
            text = context.percentText(entry.percent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextColor(accent)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(10), 0, 0, 0)
        })
    }
    return row
}

/** The level word, e.g. "Dangerous", or what happened instead of a lookup. */
private fun Context.summaryText(entry: HistoryEntry, accent: Int): TextView? {
    val text = when {
        entry.hasRatings() -> getString(entry.level!!.labelRes)
        entry.kind == HistoryEntry.Kind.FOUND -> getString(R.string.level_none)
        entry.kind == HistoryEntry.Kind.NOT_FOUND -> getString(R.string.card_not_found_title)
        entry.kind == HistoryEntry.Kind.FAILED -> getString(R.string.history_not_checked)
        else -> return null
    }
    return TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(if (entry.hasRatings()) accent else color(R.color.text_secondary))
        if (entry.hasRatings()) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
}

/** "Today, 14:32 · No answer" with the status picked out, so missed calls stand out. */
private fun Context.whenAndStatus(entry: HistoryEntry, now: Long): TextView {
    val whenText = HistoryFormat.whenText(
        now, entry.time, TimeZone.getDefault(), getString(R.string.history_today), getString(R.string.history_yesterday),
    )
    val status = getString(
        when {
            entry.blocked -> R.string.history_blocked
            entry.answered -> R.string.history_answered
            else -> R.string.history_unanswered
        },
    )
    val text = SpannableStringBuilder("$whenText · ")
    val start = text.length
    text.append(status)
    text.setSpan(StyleSpan(Typeface.BOLD), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    if (!entry.answered && !entry.blocked) text.setSpan(ForegroundColorSpan(color(R.color.warn)), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    return TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(color(R.color.text_secondary))
    }
}
