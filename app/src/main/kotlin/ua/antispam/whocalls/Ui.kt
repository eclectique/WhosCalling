package ua.antispam.whocalls

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
internal fun Context.percentText(value: Int): String =
    java.text.NumberFormat.getPercentInstance(resources.configuration.locales[0]).format(value / 100.0)

internal fun Context.dpF(value: Float): Float = value * resources.displayMetrics.density

internal fun Context.color(res: Int): Int = getColor(res)

internal fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

internal fun roundedRect(color: Int, radiusPx: Float, strokeColor: Int? = null, strokePx: Int = 0) =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(color)
        if (strokeColor != null) setStroke(strokePx, strokeColor)
    }

/** Adds a soft touch ripple on top of [content] (a plain rounded shape when nothing is pressed). */
internal fun pressable(content: Drawable): Drawable = RippleDrawable(ColorStateList.valueOf(0x33808090), content, null)

private val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

// ---- shared building blocks for the app's own screens (programmatic views, no layout XML) ----

/** A card: surface colour, generous corners, a hairline border instead of a shadow. */
internal fun Context.section() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = roundedRect(color(R.color.surface), dpF(20f), color(R.color.stroke), dp(1))
    setPadding(dp(16), dp(14), dp(16), dp(16))
}

internal fun Context.label(text: String, sizeSp: Float, colorRes: Int, bold: Boolean = false) = TextView(this).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    setTextColor(color(colorRes))
    if (bold) typeface = MEDIUM.let { Typeface.create(it, Typeface.BOLD) }
    setLineSpacing(0f, 1.08f)
}

/** Rounded square holding a tinted icon, e.g. in front of a section title or a setup row. */
internal fun Context.iconChip(iconRes: Int, tint: Int, background: Int, sizeDp: Int = 40, radiusDp: Float = 14f) =
    ImageView(this).apply {
        setImageResource(iconRes)
        setColorFilter(tint)
        this.background = roundedRect(background, dpF(radiusDp))
        val pad = dp(sizeDp * 9 / 40 + 2)
        setPadding(pad, pad, pad, pad)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

/** Small caps label with an icon chip: the heading of a group of cards. */
internal fun Context.sectionTitle(iconRes: Int, textRes: Int) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    addView(iconChip(iconRes, color(R.color.primary), color(R.color.primary_soft), sizeDp = 28, radiusDp = 9f))
    addView(
        TextView(this@sectionTitle).apply {
            text = getString(textRes)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_secondary))
            typeface = Typeface.create(MEDIUM, Typeface.BOLD)
            isAllCaps = true
            letterSpacing = 0.1f
        },
        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10) },
    )
}

internal fun Context.editText(hintText: String) = EditText(this).apply {
    hint = hintText
    inputType = InputType.TYPE_CLASS_PHONE
    setSingleLine()
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
    setTextColor(color(R.color.text_primary))
    setHintTextColor(color(R.color.text_secondary))
    background = roundedRect(color(R.color.surface2), dpF(16f))
    setPadding(dp(16), dp(13), dp(16), dp(13))
}

/** Pill button: solid primary colour, or a quiet tinted one when [filled] is false. */
internal fun Context.button(text: String, filled: Boolean, onClick: () -> Unit) = TextView(this).apply {
    this.text = text
    gravity = Gravity.CENTER
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    typeface = Typeface.create(MEDIUM, Typeface.BOLD)
    setPadding(dp(18), dp(12), dp(18), dp(12))
    styleButton(this, filled)
    setOnClickListener { onClick() }
}

/** Solid (selected / primary) or tinted look for a [button]. */
internal fun Context.styleButton(view: TextView, filled: Boolean) {
    if (filled) {
        view.setTextColor(color(R.color.on_primary))
        view.background = pressable(roundedRect(color(R.color.primary), dpF(24f)))
    } else {
        view.setTextColor(color(R.color.primary))
        view.background = pressable(roundedRect(color(R.color.primary_soft), dpF(24f)))
    }
}

/** Bold heading centred above a [segmentedRow]. */
internal fun Context.centeredTitle(text: String) = label(text, 14.5f, R.color.text_primary, bold = true).apply {
    gravity = Gravity.CENTER_HORIZONTAL
}

/**
 * Compact pill of mutually exclusive options, centred in its row; picking one moves the highlight and calls [onSelect]
 * with its code. Labels stay on one line (keep them short), so every segment is the same height.
 */
internal fun Context.segmentedRow(options: List<Pair<String, String>>, current: String, onSelect: (String) -> Unit): LinearLayout {
    val pill = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = roundedRect(color(R.color.surface2), dpF(22f), color(R.color.stroke), dp(1))
        setPadding(dp(3), dp(3), dp(3), dp(3))
    }
    val segments = ArrayList<Pair<String, TextView>>()
    fun style(view: TextView, selected: Boolean) {
        view.setTextColor(color(if (selected) R.color.on_primary else R.color.text_secondary))
        view.background = if (selected) roundedRect(color(R.color.primary), dpF(19f)) else null
    }
    options.forEach { (code, name) ->
        val view = TextView(this).apply {
            text = name
            gravity = Gravity.CENTER
            setSingleLine()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(MEDIUM, Typeface.BOLD)
            minWidth = dp(76)
            setPadding(dp(16), dp(9), dp(16), dp(9))
            style(this, code == current)
            setOnClickListener {
                segments.forEach { (c, v) -> style(v, c == code) }
                onSelect(code)
            }
        }
        segments += code to view
        pill.addView(view, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }
    return LinearLayout(this).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        addView(pill, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }
}

/**
 * Compact pill button with a small icon in front of the label: solid when [filled], an outline when [outlined],
 * otherwise the quiet tinted look. Sized to its content, so place it in a centred row.
 */
internal fun Context.iconButton(iconRes: Int, text: String, filled: Boolean, outlined: Boolean = false, onClick: () -> Unit) =
    button(text, filled, onClick).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setPadding(dp(20), dp(10), dp(22), dp(10))
        val tint = color(if (filled) R.color.on_primary else R.color.primary)
        if (outlined) background = pressable(roundedRect(Color.TRANSPARENT, dpF(24f), color(R.color.primary), dp(1) + dp(1) / 2))
        getDrawable(iconRes)?.mutate()?.let { icon ->
            icon.setBounds(0, 0, dp(18), dp(18))
            icon.setTint(tint)
            setCompoundDrawablesRelative(icon, null, null, null)
            compoundDrawablePadding = dp(8)
        }
    }

/** Switch tinted with the theme (white thumb, teal track when on). */
internal fun Context.styledSwitch(checked: Boolean, description: String, onChange: (Boolean) -> Unit) = Switch(this).apply {
    isChecked = checked
    contentDescription = description
    val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
    thumbTintList = ColorStateList(states, intArrayOf(Color.WHITE, Color.WHITE))
    trackTintList = ColorStateList(states, intArrayOf(color(R.color.primary), withAlpha(color(R.color.text_secondary), 0x70)))
    setOnCheckedChangeListener { _, value -> onChange(value) }
}

/** Title and description (left out when blank) on the left, a switch on the right. */
internal fun Context.switchRowText(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val texts = LinearLayout(this@switchRowText).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(title, 15.5f, R.color.text_primary, bold = true))
        if (description.isNotBlank()) texts.addView(label(description, 12.5f, R.color.text_secondary), lp(top = 2))
        addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(14) })
        addView(styledSwitch(checked, title, onChange))
    }

/** Thin line between rows inside a card. */
internal fun Context.divider(topMarginDp: Int = 0, startMarginDp: Int = 0) = View(this).apply {
    setBackgroundColor(color(R.color.stroke))
    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply {
        topMargin = dp(topMarginDp)
        marginStart = dp(startMarginDp)
    }
}

/** How many numbers a list in the settings shows at once. */
internal const val LIST_PAGE_SIZE = 10

/** Pages needed for [count] items (at least one, so an empty list still has a page 0). */
internal fun pageCount(count: Int, pageSize: Int = LIST_PAGE_SIZE): Int = maxOf(1, (count + pageSize - 1) / pageSize)

/** The items of page [page] (0-based). */
internal fun <T> pageItems(items: List<T>, page: Int, pageSize: Int = LIST_PAGE_SIZE): List<T> =
    items.drop(page.coerceAtLeast(0) * pageSize).take(pageSize)

/**
 * "‹  Page 2 of 5  ›": step buttons around the page number. At either end the button for the missing page is dimmed
 * and does nothing. [page] is 0-based; [onPage] gets the page to show.
 */
internal fun Context.pagerBar(page: Int, pages: Int, onPage: (Int) -> Unit) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
    fun step(iconRes: Int, descriptionRes: Int, target: Int) = iconChip(iconRes, color(R.color.text_primary), color(R.color.surface2), sizeDp = 40, radiusDp = 20f).apply {
        contentDescription = getString(descriptionRes)
        if (target in 0 until pages) {
            setOnClickListener { onPage(target) }
        } else {
            alpha = 0.35f
            isEnabled = false
        }
    }
    addView(step(R.drawable.ic_chevron_left, R.string.pager_prev, page - 1))
    addView(
        label(getString(R.string.pager_page, page + 1, pages), 14f, R.color.text_secondary).apply { gravity = Gravity.CENTER },
        LinearLayout.LayoutParams(dp(140), WRAP_CONTENT),
    )
    addView(step(R.drawable.ic_chevron_right, R.string.pager_next, page + 1))
}

internal fun Context.lp(top: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }

/**
 * Puts [text] on the clipboard. Android 13 and newer confirm a copy themselves; older versions get a short toast.
 * Returns true, so it can end a long-click listener directly.
 */
internal fun Context.copyToClipboard(label: String, text: String): Boolean {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, getString(R.string.copied), Toast.LENGTH_SHORT).show()
    return true
}

internal fun Context.toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

/**
 * Opens a screen of another app or of the system. Some phones lack one of them (or keep it to themselves): then [fallback]
 * is tried, and if that is missing too the app says so instead of crashing.
 */
internal fun android.app.Activity.openOrSay(vararg candidates: android.content.Intent) {
    for (intent in candidates) {
        try {
            startActivity(intent)
            return
        } catch (_: android.content.ActivityNotFoundException) {
            // not on this phone: the next one
        } catch (_: SecurityException) {
            // present, but not open to apps: the next one
        }
    }
    toast(R.string.toast_role_unavailable)
}

internal fun Context.toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

internal fun Activity.hideKeyboard(view: View) {
    getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
}

/** Round back button, big title and an optional trailing view: the top bar of the secondary screens. */
internal fun Activity.topBar(titleRes: Int, trailing: View? = null) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    addView(
        FrameLayout(this@topBar).apply {
            background = pressable(roundedRect(color(R.color.surface), dpF(22f), color(R.color.stroke), dp(1)))
            contentDescription = getString(R.string.back)
            setOnClickListener { finish() }
            addView(
                ImageView(this@topBar).apply {
                    setImageResource(R.drawable.ic_arrow_back)
                    setColorFilter(color(R.color.text_primary))
                },
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER),
            )
        },
        LinearLayout.LayoutParams(dp(44), dp(44)),
    )
    addView(
        label(getString(titleRes), 24f, R.color.text_primary, bold = true),
        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(14) },
    )
    if (trailing != null) addView(trailing)
}

private class BarInsets(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * Sizes of the status bar, navigation bar and display cutout. Android 11+ has the typed API; Android 10
 * (the oldest supported version) only has the older accessors, which also include the cutout.
 */
@Suppress("DEPRECATION")
private fun systemBarInsets(insets: WindowInsets): BarInsets =
    if (Build.VERSION.SDK_INT >= 30) {
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        BarInsets(bars.left, bars.top, bars.right, bars.bottom)
    } else {
        BarInsets(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
    }

@Suppress("DEPRECATION")
private fun consumeInsets(insets: WindowInsets): WindowInsets =
    if (Build.VERSION.SDK_INT >= 30) WindowInsets.CONSUMED else insets.consumeSystemWindowInsets()

/**
 * Edge-to-edge scrolling screen: a fixed strip the height of the status bar (so scrolled content never
 * runs under the clock and icons) above a ScrollView that holds [root], padded by the system bars.
 */
internal fun Activity.scrollScreen(root: LinearLayout): View {
    val statusBarSpace = View(this)
    val scroll = ScrollView(this).apply {
        addView(root, MATCH_PARENT, WRAP_CONTENT)
        isVerticalScrollBarEnabled = false
    }
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(color(R.color.bg))
        addView(statusBarSpace, MATCH_PARENT, 0)
        addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setOnApplyWindowInsetsListener { _, insets ->
            val bars = systemBarInsets(insets)
            statusBarSpace.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, bars.top)
            root.setPadding(bars.left + dp(16), dp(12), bars.right + dp(16), bars.bottom + dp(28))
            consumeInsets(insets)
        }
    }
}

/**
 * ScrollView that never grows taller than [maxHeightPx]. It also scrolls when it sits inside another scrolling screen
 * (the manual check on the home screen): a drag that starts on it is its own while it can still move, and what is
 * left over once it reaches an end goes on to the page (nested scrolling). A faded edge shows there is more.
 */
internal class MaxHeightScrollView(context: Context, var maxHeightPx: Int) : ScrollView(context) {
    init {
        isNestedScrollingEnabled = true
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(context.dp(24))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST))
    }

    /** True when the content is taller than the view, i.e. there is something to scroll. */
    internal val canScroll: Boolean get() = canScrollVertically(1) || canScrollVertically(-1)

    // A ViewGroup sees every touch here first, whether it lands on a comment or between them.
    override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN && canScroll) parent?.requestDisallowInterceptTouchEvent(true)
        return super.onInterceptTouchEvent(ev)
    }
}

/** Thin horizontal bar filled to [percent] (0..100) on a translucent track. */
internal class PercentBar(context: Context) : View(context) {
    var percent: Int = 0
        set(value) {
            field = value.coerceIn(0, 100)
            invalidate()
        }

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x4DFFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(rect, r, r, track)
        if (percent > 0) {
            rect.set(0f, 0f, maxOf(width * percent / 100f, height.toFloat()), height.toFloat())
            canvas.drawRoundRect(rect, r, r, fill)
        }
    }
}
