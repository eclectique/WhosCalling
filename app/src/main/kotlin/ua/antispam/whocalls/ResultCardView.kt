package ua.antispam.whocalls

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Look of the card that the user can tune in the settings. */
internal data class CardStyle(
    /** 0.8 .. 1.4: scales every text on the card. */
    val textScale: Float = 1f,
    /** Folded card as a single line (true) or as a strip with the danger bar (false). */
    val oneLine: Boolean = true,
    /** Comments listed before "…and N more". */
    val maxComments: Int = AppPrefs.DEFAULT_COMMENTS,
    /** Show every comment in full (no 400-character cut, no line limit): for the cards opened inside the app. */
    val fullComments: Boolean = false,
) {
    companion object {
        /** Cards opened in the app (details, manual check): all the comments, whole, in a scrolling list. */
        val EVERYTHING = CardStyle(maxComments = Int.MAX_VALUE, fullComments = true)

        fun fromPrefs(context: Context) = CardStyle(
            textScale = AppPrefs.textScalePercent(context) / 100f,
            oneLine = AppPrefs.compactStyle(context) == AppPrefs.COMPACT_LINE,
            maxComments = AppPrefs.commentsLimit(context),
        )
    }
}

/** Human-readable reason for a failed lookup, in the language of [this] context. */
internal fun Context.failureText(failure: LookupOutcome.Failure): String = when (failure.reason) {
    LookupOutcome.Failure.Reason.BAD_NUMBER -> getString(R.string.failure_bad_number)
    LookupOutcome.Failure.Reason.NO_CONNECTION -> getString(R.string.failure_no_connection)
    LookupOutcome.Failure.Reason.PARSE_ERROR -> getString(R.string.failure_parse)
    LookupOutcome.Failure.Reason.RATE_LIMITED -> getString(R.string.failure_rate_limited)
    LookupOutcome.Failure.Reason.HTTP_ERROR -> getString(R.string.failure_http, failure.httpCode)
    LookupOutcome.Failure.Reason.BANNED -> getString(R.string.failure_banned)
}

/**
 * The "who is calling" card: danger level on a coloured header, then the number, owner,
 * rating statistics and the latest comments. Used both as the on-call overlay and inside the app.
 * Always dark so it stays readable over any call screen. [context] decides the language
 * (pass a context wrapped with [AppConfig]).
 */
internal class ResultCardView(
    context: Context,
    maxCommentsHeightPx: Int,
    private val onClose: (() -> Unit)?,
    private val onRetry: () -> Unit,
    private val onOpenSite: (String) -> Unit,
    private val style: CardStyle = CardStyle(),
    /** When set, a "Block" button is offered under the result (the on-call card); it adds the caller to the blocklist. */
    private val onBlock: (() -> Unit)? = null,
) : LinearLayout(context) {

    private val header = LinearLayout(context).apply { orientation = VERTICAL }
    private val levelText = text(LEVEL_SP, Color.WHITE, bold = true)
    private val subText = text(14f, 0xE6FFFFFF.toInt())

    // A drawn icon, not a "✕" glyph: the dismiss control must not depend on font coverage.
    private val closeButton = ImageView(context).apply {
        setImageResource(R.drawable.ic_close)
        contentDescription = str(R.string.card_close)
        setPadding(context.dp(12), context.dp(10), context.dp(10), context.dp(10))
        setOnClickListener { onClose?.invoke() }
    }
    private val bar = PercentBar(context)

    // Shown only when the card can be folded to its header.
    private val chevron = ImageView(context).apply {
        visibility = GONE
        setPadding(context.dp(8), context.dp(10), context.dp(4), context.dp(10))
    }
    private val body = LinearLayout(context)

    private var expanded = true
    private var foldable = false
    private var lastState: CardState = CardState.Hidden

    /** "Block" was tapped for the result on screen: the button stays "Blocked" when the card is folded and unfolded. */
    private var blocked = false

    /** Whether the card is currently unfolded (the user can toggle it by tapping the header). */
    val isExpanded: Boolean get() = expanded

    private val numberText = text(20f, TEXT, bold = true)
    private val kindText = text(12.5f, TEXT_SECONDARY)
    private val ownerText = text(14f, TEXT_SECONDARY)
    private val statsText = text(13f, TEXT_SECONDARY)
    private val commentsTitle = text(13f, TEXT_SECONDARY, bold = true).apply {
        text = str(R.string.card_comments_title).uppercase()
    }
    private val commentsBox = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = MaxHeightScrollView(context, maxCommentsHeightPx).apply {
        overScrollMode = OVER_SCROLL_NEVER
        addView(commentsBox, MATCH_PARENT, WRAP_CONTENT)
    }
    private val openButton = textButton(str(R.string.card_open_site))

    // Only on the cards inside the app: the on-call card already offers "Block" here and has no room for a third action.
    private val copyLinkButton = textButton(str(R.string.card_copy_link)).apply { visibility = GONE }
    private val retryButton = textButton(str(R.string.card_retry)).apply { setOnClickListener { onRetry() } }
    private val blockButton = textButton(str(R.string.notif_action_block)).apply {
        visibility = GONE
        setOnClickListener {
            onBlock?.invoke()
            blocked = true
            text = str(R.string.card_blocked)
            isEnabled = false
        }
    }
    private val actions = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.END
        addView(blockButton)
        addView(retryButton)
        addView(copyLinkButton)
        addView(openButton)
    }

    /**
     * For a container that fits the card to the screen: the most height the comment list may take. Takes effect on the
     * next measure, so it asks for no layout itself (the caller is in the middle of one).
     */
    fun setCommentsMaxHeight(px: Int) {
        scroll.maxHeightPx = px
    }

    /** Height the comment list got in the last measure; 0 while it is not shown. */
    val commentsHeight: Int get() = if (scroll.visibility == VISIBLE) scroll.measuredHeight else 0

    /** The overlay lets the user drag the card by this part. */
    val dragHandle: View get() = header

    /**
     * Folds the card to its header (level, percent, number) or unfolds it. Only applies to a
     * number that has ratings; tapping the header toggles it.
     */
    fun setExpanded(value: Boolean) {
        expanded = value
        redraw()
    }

    private var loadingMore = false
    private var loadingFooter: View? = null

    /**
     * Adds comments (for example from further pages of the site) to the end of the list, keeping the scroll position.
     * While the card is folded they are only remembered and appear the next time it is unfolded.
     */
    fun appendComments(extra: List<PageComment>) {
        val state = lastState as? CardState.Done ?: return
        val found = state.outcome as? LookupOutcome.Found ?: return
        val before = found.info.comments
        lastState = CardState.Done(state.number, LookupOutcome.Found(found.info.copy(comments = before + extra)))
        if (extra.isEmpty() || !expanded || !foldable) return
        if (before.isEmpty()) {
            redraw() // the "no text comments" note was showing; redraw the list
            return
        }
        dropFooter()
        extra.forEach { commentsBox.addView(commentView(it)) }
        if (loadingMore) addFooter()
        applyBackgroundOpacity()
    }

    /** Shows or hides a small "Loading more comments…" line at the end of the list. */
    fun setLoadingMore(on: Boolean) {
        loadingMore = on
        if (on) {
            if (listVisible() && loadingFooter == null) addFooter()
        } else {
            dropFooter()
        }
    }

    private fun listVisible() = foldable && expanded && scroll.visibility == VISIBLE

    private fun addFooter() {
        val footer = text(12.5f, TEXT_SECONDARY).apply {
            text = str(R.string.card_loading_more)
            setPadding(context.dp(4), context.dp(4), context.dp(4), context.dp(8))
        }
        commentsBox.addView(footer)
        loadingFooter = footer
    }

    private fun dropFooter() {
        loadingFooter?.let { commentsBox.removeView(it) }
        loadingFooter = null
    }

    private var backgroundOpacity = 1f

    /**
     * Makes the card's *backgrounds* (header, body, comment tiles) see-through so the call screen shows
     * beneath it; text, icons and level badges stay fully opaque and readable.
     */
    fun setBackgroundOpacity(percent: Int) {
        backgroundOpacity = percent.coerceIn(0, 100) / 100f
        applyBackgroundOpacity()
    }

    private fun applyBackgroundOpacity() {
        val alpha = (backgroundOpacity * 255).toInt()
        background?.alpha = alpha
        header.background?.alpha = alpha
        for (i in 0 until commentsBox.childCount) commentsBox.getChildAt(i).background?.alpha = alpha
    }

    init {
        orientation = VERTICAL
        background = roundedRect(BODY_BG, context.dpF(20f))
        outlineProvider = ViewOutlineProvider.BACKGROUND
        elevation = context.dpF(12f)

        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(levelText, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(chevron, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            if (onClose != null) addView(closeButton, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        header.setOnClickListener {
            if (foldable) {
                expanded = !expanded
                redraw()
            }
        }
        header.addView(titleRow, MATCH_PARENT, WRAP_CONTENT)
        header.addView(subText, MATCH_PARENT, WRAP_CONTENT)
        header.addView(bar, LayoutParams(MATCH_PARENT, context.dp(8)).apply {
            topMargin = context.dp(10)
            rightMargin = context.dp(8)
        })
        addView(header, MATCH_PARENT, WRAP_CONTENT)

        body.apply {
            orientation = VERTICAL
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(8))
            addView(numberText, MATCH_PARENT, WRAP_CONTENT)
            addView(kindText, MATCH_PARENT, WRAP_CONTENT)
            addView(ownerText, MATCH_PARENT, WRAP_CONTENT)
            addView(statsText, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(2) })
            addView(commentsTitle, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = context.dp(12)
                bottomMargin = context.dp(6)
            })
            addView(scroll, MATCH_PARENT, WRAP_CONTENT)
            addView(actions, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(4) })
        }
        addView(body, MATCH_PARENT, WRAP_CONTENT)
        render(CardState.Hidden)
    }

    /** Shows a new state (or result); everything starts fresh. */
    fun render(state: CardState) {
        lastState = state
        blocked = false
        redraw()
    }

    /** Draws [lastState] again, for example folded instead of unfolded. */
    private fun redraw() {
        val state = lastState
        foldable = false
        body.visibility = VISIBLE
        chevron.visibility = GONE
        header.isClickable = false
        // Back to the normal header look; the folded one-line look is applied by renderFound.
        header.setPadding(context.dp(16), context.dp(12), context.dp(8), context.dp(14))
        levelText.typeface = Typeface.DEFAULT_BOLD
        levelText.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)
        levelText.maxLines = Int.MAX_VALUE
        levelText.ellipsize = null
        levelText.setTextSize(TypedValue.COMPLEX_UNIT_SP, LEVEL_SP * style.textScale)
        subText.visibility = VISIBLE
        commentsBox.removeAllViews()
        loadingFooter = null
        for (v in listOf(kindText, ownerText, statsText, commentsTitle, scroll, bar, openButton, copyLinkButton, retryButton, blockButton)) {
            v.visibility = GONE
        }
        blockButton.text = str(if (blocked) R.string.card_blocked else R.string.notif_action_block)
        blockButton.isEnabled = !blocked
        when (state) {
            is CardState.Loading -> {
                paint(NEUTRAL_GRAY, str(R.string.card_loading_title), str(R.string.card_loading_sub))
                showNumber(state.number)
            }
            CardState.Hidden -> {
                paint(NEUTRAL_GRAY, str(R.string.card_hidden_title).uppercase(), str(R.string.card_hidden_sub))
                numberText.visibility = GONE
            }
            is CardState.Done -> renderOutcome(state.number, state.outcome)
        }
        if (loadingMore && listVisible()) addFooter()
        applyBackgroundOpacity()
    }

    private fun renderOutcome(number: String, outcome: LookupOutcome) {
        showNumber(number)
        if (onBlock != null && outcome !is LookupOutcome.Failure) blockButton.visibility = VISIBLE
        when (outcome) {
            is LookupOutcome.Found -> renderFound(outcome.info)
            is LookupOutcome.NotFound -> {
                paint(NEUTRAL_GRAY, str(R.string.card_not_found_title).uppercase(), str(R.string.card_not_found_sub))
                note(str(R.string.card_not_found_note))
                offerSite(outcome.url)
            }
            is LookupOutcome.Failure -> {
                paint(FAILURE, str(R.string.card_failure_title).uppercase(), failureMessage(outcome))
                retryButton.visibility = VISIBLE
                outcome.url?.let(::offerSite)
            }
        }
    }

    private fun failureMessage(failure: LookupOutcome.Failure): String = context.failureText(failure)

    private fun renderFound(info: NumberInfo) {
        info.owner?.let {
            ownerText.text = str(R.string.card_owner, it)
            ownerText.visibility = VISIBLE
        }
        offerSite(info.url)
        if (info.ratingCount == 0) {
            paint(Level.NONE.color, str(Level.NONE.labelRes).uppercase(), str(R.string.card_no_ratings_sub))
            return
        }
        val levelWord = str(info.level.labelRes).uppercase()
        paint(info.level.color, levelWord, str(R.string.card_danger_level, info.percent))
        bar.percent = info.percent
        bar.visibility = VISIBLE

        foldable = true
        header.isClickable = true
        chevron.setImageResource(if (expanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more)
        chevron.contentDescription = str(if (expanded) R.string.card_collapse else R.string.card_expand)
        chevron.visibility = VISIBLE
        if (!expanded) {
            foldHeader(info, levelWord)
            return
        }

        statsText.text = info.lastRatingDate
            ?.let { str(R.string.card_stats_with_last, info.ratingCount, it) }
            ?: str(R.string.card_stats, info.ratingCount)
        statsText.visibility = VISIBLE

        commentsTitle.visibility = VISIBLE
        scroll.visibility = VISIBLE
        if (info.comments.isEmpty()) {
            note(str(R.string.card_no_text_comments))
            return
        }
        info.comments.take(style.maxComments).forEach { commentsBox.addView(commentView(it)) }
        val more = info.comments.size - style.maxComments
        if (more > 0) note(str(R.string.card_more_comments, more))
    }

    /** Header only: either one line ("DANGEROUS  92 % · +380 …") or the header with its danger bar. */
    private fun foldHeader(info: NumberInfo, levelWord: String) {
        val summary = str(R.string.card_compact_sub, info.percent, numberText.text)
        body.visibility = GONE
        if (style.oneLine) {
            val line = SpannableStringBuilder(levelWord).append("  ").append(summary)
            line.setSpan(StyleSpan(Typeface.BOLD), 0, levelWord.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            levelText.typeface = Typeface.DEFAULT
            // Always a single line: the text shrinks (down to 10 sp) instead of wrapping when the width is tight.
            levelText.maxLines = 1
            levelText.ellipsize = TextUtils.TruncateAt.END
            levelText.setAutoSizeTextTypeUniformWithConfiguration(
                ONE_LINE_MIN_SP, (ONE_LINE_SP * style.textScale).toInt(), 1, TypedValue.COMPLEX_UNIT_SP,
            )
            levelText.text = line
            subText.visibility = GONE
            bar.visibility = GONE
            header.setPadding(context.dp(14), context.dp(5), context.dp(4), context.dp(5))
        } else {
            subText.text = summary
        }
        // With the body gone the header is the whole card, so round its bottom corners as well.
        header.background = GradientDrawable().apply {
            setColor(info.level.color)
            cornerRadius = context.dpF(20f)
        }
    }

    private fun paint(color: Int, title: String, subtitle: String) {
        // Rounded top corners only, matching the card's own corner radius.
        val r = context.dpF(20f)
        header.background = GradientDrawable().apply {
            setColor(color)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        levelText.text = title
        subText.text = subtitle
    }

    private fun showNumber(number: String) {
        numberText.text = number
        numberText.setOnLongClickListener { context.copyToClipboard("number", number) }
        numberText.visibility = VISIBLE
        // "Mobile · Kyivstar", "City · Kyiv": what the number is, from its code alone.
        val kind = NumberKind.describe(context, NumberNormalizer.key(number))
        kindText.text = kind.orEmpty()
        kindText.visibility = if (kind != null) VISIBLE else GONE
    }

    private fun note(message: String) {
        scroll.visibility = VISIBLE
        commentsBox.addView(text(13f, TEXT_SECONDARY).apply { text = message })
    }

    private fun offerSite(url: String) {
        openButton.setOnClickListener { onOpenSite(url) }
        openButton.visibility = VISIBLE
        if (onBlock == null) {
            copyLinkButton.setOnClickListener { context.copyToClipboard("link", url) }
            copyLinkButton.visibility = VISIBLE
        }
    }

    private fun commentView(comment: PageComment): View {
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            background = roundedRect(COMMENT_BG, context.dpF(10f))
            setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
        }
        val meta = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // Known levels are shown in the user's language; anything else keeps the site's wording.
        val rank = comment.level?.let { str(it.labelRes) } ?: comment.rankText
        if (rank.isNotEmpty()) {
            meta.addView(text(11f, Color.WHITE, bold = true).apply {
                text = rank
                background = roundedRect(comment.level?.color ?: NEUTRAL_GRAY, context.dpF(8f))
                setPadding(context.dp(8), context.dp(2), context.dp(8), context.dp(2))
            })
        }
        if (comment.date.isNotEmpty()) {
            meta.addView(text(12f, TEXT_SECONDARY).apply {
                text = comment.date
                setPadding(context.dp(8), 0, 0, 0)
            })
        }
        box.addView(meta, MATCH_PARENT, WRAP_CONTENT)
        if (comment.text.isNotEmpty()) {
            box.addView(text(14f, TEXT).apply {
                if (style.fullComments) {
                    text = comment.text
                } else {
                    text = compactComment(comment.text)
                    maxLines = 8
                    ellipsize = TextUtils.TruncateAt.END
                }
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(4) })
        }
        // A long press copies the whole comment (also when the card shows it shortened).
        if (comment.text.isNotEmpty()) box.setOnLongClickListener { context.copyToClipboard("comment", comment.text) }
        return box.also {
            it.layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = context.dp(6) }
        }
    }

    private fun str(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun compactComment(value: String): String {
        if (value.length <= MAX_COMMENT_CHARS) return value
        val graphemes = android.icu.text.BreakIterator.getCharacterInstance(context.resources.configuration.locales[0])
        graphemes.setText(value)
        val end = if (graphemes.isBoundary(MAX_COMMENT_CHARS)) MAX_COMMENT_CHARS else graphemes.preceding(MAX_COMMENT_CHARS)
        return value.substring(0, end) + "…"
    }

    private fun text(sizeSp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp * style.textScale)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        setLineSpacing(0f, 1.1f)
    }

    private fun textButton(label: String) = TextView(context).apply {
        text = label
        maxLines = 1 // two actions side by side, each on one line
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * style.textScale)
        setTextColor(ACTION)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
    }

    private companion object {
        const val LEVEL_SP = 22f
        const val ONE_LINE_SP = 15f
        const val ONE_LINE_MIN_SP = 10
        const val MAX_COMMENT_CHARS = 400
        val BODY_BG = 0xFF0F1727.toInt()
        val COMMENT_BG = 0xFF172238.toInt()
        val TEXT = 0xFFEAF0FA.toInt()
        val TEXT_SECONDARY = 0xFF93A5C2.toInt()
        val ACTION = 0xFF2DD9CC.toInt()
        val NEUTRAL_GRAY = 0xFF4A5A75.toInt()
        val FAILURE = 0xFF9A5B14.toInt()
    }
}
