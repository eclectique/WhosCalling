package ua.antispam.whocalls

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Private routing settings, a card on the App settings page. Edits stay in the fields (and survive recreation through
 * [saveState]) until Save; only Save changes the active configuration. The host calls [destroy] from onDestroy.
 */
internal class ProxySection(private val activity: Activity, state: Bundle?) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val stopped = AtomicBoolean(false)
    private var busy = false
    private lateinit var enabled: Switch
    private lateinit var rotate: Switch
    private lateinit var automatic: Switch
    private lateinit var manual: EditText
    private lateinit var source: EditText
    private lateinit var status: TextView
    private lateinit var update: TextView

    val view: LinearLayout = build(state)

    private fun build(state: Bundle?): LinearLayout = with(activity) {
        val c = LookupProxy.config(this)
        val box = section()

        val enabledRow = switchRowText(getString(R.string.proxy_enable), getString(R.string.proxy_help), state?.getBoolean(KEY_ENABLED) ?: c.enabled) {}
        enabled = enabledRow.switch()
        box.addView(enabledRow)

        box.addView(divider(topMarginDp = 16))
        box.addView(label(getString(R.string.proxy_manual), 15.5f, R.color.text_primary, bold = true), lp(top = 16))
        manual = field(getString(R.string.proxy_manual_hint)).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(false)
            gravity = Gravity.TOP or Gravity.START
            minLines = 3
            maxLines = 7
            filters = arrayOf(InputFilter.LengthFilter(12_000))
            setText(state?.getString(KEY_MANUAL) ?: c.manual.joinToString("\n"))
            contentDescription = getString(R.string.proxy_manual)
        }
        box.addView(manual, lp(top = 10))
        val rotateRow = switchRowText(getString(R.string.proxy_rotate), "", state?.getBoolean(KEY_ROTATE) ?: c.rotate) {}
        rotate = rotateRow.switch()
        box.addView(rotateRow, lp(top = 14))

        box.addView(divider(topMarginDp = 16))
        val autoRow = switchRowText(getString(R.string.proxy_auto), getString(R.string.proxy_source_help), state?.getBoolean(KEY_AUTO) ?: c.autoRefresh) {}
        automatic = autoRow.switch()
        box.addView(autoRow, lp(top = 16))
        box.addView(label(getString(R.string.proxy_source), 14.5f, R.color.text_primary, bold = true), lp(top = 14))
        source = field("https://raw.githubusercontent.com/owner/repo/main/proxies.txt").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            filters = arrayOf(InputFilter.LengthFilter(2_000))
            setText(state?.getString(KEY_SOURCE) ?: c.source)
            contentDescription = getString(R.string.proxy_source)
        }
        box.addView(source, lp(top = 8))

        box.addView(divider(topMarginDp = 16))
        status = label("", 13f, R.color.text_secondary)
        box.addView(status, lp(top = 14))
        // The same pair as the update card: the quiet action first, the main one (Save) last.
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        update = button(getString(R.string.proxy_update), filled = false) { updateNow() }
        buttons.addView(update, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) })
        buttons.addView(
            button(getString(R.string.proxy_save), filled = true) {
                hideKeyboard(box)
                if (save()) { toast(R.string.proxy_saved); refreshStatus() }
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) },
        )
        box.addView(buttons, lp(top = 14))
        refreshStatus()
        box
    }

    /** The app's input field, with slightly smaller type for addresses and links than for phone numbers. */
    private fun field(hint: String) = activity.editText(hint).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f) }

    private fun LinearLayout.switch(): Switch = getChildAt(childCount - 1) as Switch

    private fun save(): Boolean {
        val entries = LookupProxy.parseList(manual.text.toString())
        if (entries == null) { manual.error = activity.getString(R.string.proxy_bad_list); return false }
        val typed = source.text.toString().trim()
        val url = if (typed.isEmpty()) "" else ProxyFeed.sourceUrl(typed)
        if (url == null || (automatic.isChecked && url.isEmpty())) {
            source.error = activity.getString(R.string.proxy_bad_source); return false
        }
        val keptRemote = if (url == LookupProxy.config(activity).source) LookupProxy.remote(activity) else emptyList()
        if (enabled.isChecked && entries.isEmpty() && keptRemote.isEmpty() && url.isEmpty()) {
            manual.error = activity.getString(R.string.proxy_need_address); return false
        }
        LookupProxy.save(activity, ProxyConfig(enabled.isChecked, entries, rotate.isChecked, automatic.isChecked, url))
        manual.error = null
        source.error = null
        return true
    }

    private fun updateNow() {
        if (busy || !save()) return
        if (!enabled.isChecked || source.text.isBlank()) { activity.toast(R.string.proxy_need_source); return }
        busy = true
        update.isEnabled = false
        update.alpha = 0.5f
        status.text = activity.getString(R.string.proxy_updating)
        val app = activity.applicationContext
        io.execute {
            val result = ProxyFeed.refresh(app, force = true, cancelled = { stopped.get() })
            main.post {
                if (stopped.get()) return@post
                busy = false
                update.isEnabled = true
                update.alpha = 1f
                refreshStatus()
                activity.toast(if (result in listOf(ProxyFeed.Result.UPDATED, ProxyFeed.Result.UNCHANGED)) R.string.proxy_updated else R.string.proxy_update_failed)
            }
        }
    }

    private fun refreshStatus() {
        val c = LookupProxy.config(activity)
        val at = LookupProxy.lastSuccess(activity)
        val stamp = if (at == 0L) activity.getString(R.string.proxy_never) else {
            val locale = activity.resources.configuration.locales[0]
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(at))
        }
        val count = LookupProxy.endpoints(activity).size
        val lines = buildList {
            add(activity.getString(R.string.proxy_status, count, stamp))
            if (LookupProxy.lastError(activity).isNotEmpty()) add(activity.getString(R.string.proxy_update_failed))
            if (c.enabled && count == 0) add(activity.getString(R.string.proxy_no_route))
        }
        status.text = lines.joinToString("\n")
        status.setTextColor(activity.color(if (lines.size == 1) R.color.text_secondary else R.color.warn))
    }

    fun saveState(out: Bundle) {
        out.putBoolean(KEY_ENABLED, enabled.isChecked)
        out.putBoolean(KEY_ROTATE, rotate.isChecked)
        out.putBoolean(KEY_AUTO, automatic.isChecked)
        out.putString(KEY_MANUAL, manual.text.toString())
        out.putString(KEY_SOURCE, source.text.toString())
    }

    fun destroy() {
        stopped.set(true)
        io.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }

    private companion object {
        const val KEY_ENABLED = "proxy_enabled"
        const val KEY_ROTATE = "proxy_rotate"
        const val KEY_AUTO = "proxy_auto"
        const val KEY_MANUAL = "proxy_manual"
        const val KEY_SOURCE = "proxy_source"
    }
}
