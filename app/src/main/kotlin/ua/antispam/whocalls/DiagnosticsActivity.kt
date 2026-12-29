package ua.antispam.whocalls

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import java.util.TimeZone

/** One line of the status list: what is checked, whether it is fine and a few words on it. */
internal class StatusLine(val label: String, val ok: Boolean, val detail: String)

/**
 * "What is the app doing with my calls": the permissions and settings that decide whether blocking and the card work,
 * how the site has been answering lately, and the last calls with what was decided for each. A copyable report makes
 * it easy to show somebody else what happens on a real phone.
 */
class DiagnosticsActivity : Activity() {
    private lateinit var content: LinearLayout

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

    private fun render() {
        content.removeAllViews()
        val now = System.currentTimeMillis()
        val events = Diagnostics.list(this)
        val status = statusLines(this)
        val health = Diagnostics.health(events, now - DAY_MS)

        content.addView(topBar(R.string.diag_title), MATCH_PARENT, WRAP_CONTENT)

        content.addView(sectionTitle(R.drawable.ic_check_circle, R.string.diag_status_title), lp(top = 22))
        val statusBox = section()
        status.forEachIndexed { i, line ->
            if (i > 0) statusBox.addView(divider(topMarginDp = 10))
            statusBox.addView(statusRow(line), lp(top = 10))
        }
        content.addView(statusBox, lp(top = 10))

        content.addView(sectionTitle(R.drawable.ic_search, R.string.diag_site_title), lp(top = 24))
        val siteBox = section()
        siteBox.addView(label(siteVerdict(health), 14.5f, siteColor(health), bold = true))
        if (health.total > 0) {
            siteBox.addView(label(getString(R.string.diag_site_counts, health.answered, health.notFound, health.failed), 13f, R.color.text_secondary), lp(top = 6))
            if (health.averageMs > 0) siteBox.addView(label(getString(R.string.diag_site_speed, health.averageMs.toInt()), 13f, R.color.text_secondary), lp(top = 2))
        }
        content.addView(siteBox, lp(top = 10))

        content.addView(sectionTitle(R.drawable.ic_history, R.string.diag_events_title), lp(top = 24))
        val eventsBox = section()
        if (events.isEmpty()) {
            eventsBox.addView(label(getString(R.string.diag_events_empty), 13f, R.color.text_secondary))
        } else {
            events.take(SHOWN_EVENTS).forEachIndexed { i, e ->
                if (i > 0) eventsBox.addView(divider(topMarginDp = 10))
                eventsBox.addView(eventRow(e, now), lp(top = if (i > 0) 10 else 0))
            }
        }
        content.addView(eventsBox, lp(top = 10))

        val crashes = CrashLog.list(this)
        if (crashes.isNotEmpty()) {
            content.addView(sectionTitle(R.drawable.ic_alert_circle, R.string.diag_crashes_title), lp(top = 24))
            val crashBox = section()
            crashes.take(3).forEachIndexed { i, c ->
                if (i > 0) crashBox.addView(divider(topMarginDp = 10))
                crashBox.addView(label(c.type.substringAfterLast('.'), 14f, R.color.warn, bold = true), lp(top = if (i > 0) 10 else 0))
                val whenText = HistoryFormat.whenText(now, c.time, TimeZone.getDefault(), getString(R.string.history_today), getString(R.string.history_yesterday))
                crashBox.addView(label("$whenText · ${c.version} · ${c.thread}", 12.5f, R.color.text_secondary), lp(top = 1))
                if (c.message.isNotBlank()) crashBox.addView(label(c.message, 12.5f, R.color.text_primary), lp(top = 2))
                crashBox.addView(label(c.trace.lines().drop(1).take(5).joinToString("\n") { it.trim() }, 11f, R.color.text_secondary), lp(top = 4))
            }
            content.addView(crashBox, lp(top = 10))
        }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        buttons.addView(
            button(getString(R.string.diag_copy), filled = true) { copyReport(status, health, events, now) },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) },
        )
        buttons.addView(
            button(getString(R.string.diag_clear), filled = false) {
                Diagnostics.clear(this)
                CrashLog.clear(this)
                render()
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) },
        )
        content.addView(buttons, lp(top = 20))
        content.addView(label(getString(R.string.diag_note, Diagnostics.MAX), 12f, R.color.text_secondary).apply { gravity = Gravity.CENTER_HORIZONTAL }, lp(top = 14))
    }

    private fun statusRow(line: StatusLine) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            TextView(this@DiagnosticsActivity).apply {
                text = "●"
                setTextColor(color(if (line.ok) R.color.ok else R.color.warn))
                textSize = 14f
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(12) },
        )
        val texts = LinearLayout(this@DiagnosticsActivity).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(line.label, 14.5f, R.color.text_primary, bold = true))
        texts.addView(label(line.detail, 12.5f, if (line.ok) R.color.text_secondary else R.color.warn), lp(top = 1))
        addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    private fun eventRow(e: Diagnostics.Event, now: Long) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val number = if (e.number.isEmpty()) getString(R.string.diag_hidden) else NumberNormalizer.pretty(e.number)
        addView(label(kindText(e.kind), 14f, kindColor(e.kind), bold = true))
        addView(label(number, 14.5f, R.color.text_primary), lp(top = 1))
        addView(label(eventMeta(e, now), 12.5f, R.color.text_secondary), lp(top = 1))
    }

    private fun eventMeta(e: Diagnostics.Event, now: Long): String {
        val whenText = HistoryFormat.whenText(now, e.time, TimeZone.getDefault(), getString(R.string.history_today), getString(R.string.history_yesterday))
        val parts = mutableListOf(whenText, sourceText(e.source))
        if (e.detail.isNotEmpty()) parts += e.detail
        if (e.ms > 0) parts += "${e.ms} ${getString(R.string.diag_ms)}"
        return parts.joinToString(" · ")
    }

    private fun sourceText(source: String) =
        getString(if (source == Diagnostics.SOURCE_SERVICE) R.string.diag_source_service else R.string.diag_source_phone)

    private fun kindText(kind: Diagnostics.Kind) = getString(kindRes(kind))

    private fun kindColor(kind: Diagnostics.Kind): Int = when (kind) {
        Diagnostics.Kind.BLOCKED_LIST, Diagnostics.Kind.BLOCKED_CONTACTS, Diagnostics.Kind.BLOCKED_HIDDEN,
        Diagnostics.Kind.BLOCKED_PREFIX, Diagnostics.Kind.BLOCKED_REGIONAL, Diagnostics.Kind.BLOCKED_RATING -> R.color.warn
        Diagnostics.Kind.LOOKUP_FAILED -> R.color.warn
        else -> R.color.text_primary
    }

    private fun siteVerdict(h: Diagnostics.Health): String = when {
        h.total == 0 -> getString(R.string.diag_site_none)
        h.limited > 0 -> getString(R.string.diag_site_limited, h.limited)
        h.failed > 0 -> getString(R.string.diag_site_failed, h.failed)
        else -> getString(R.string.diag_site_ok)
    }

    private fun siteColor(h: Diagnostics.Health): Int = if (h.total > 0 && h.failed == 0) R.color.ok else if (h.total == 0) R.color.text_secondary else R.color.warn

    private fun copyReport(status: List<StatusLine>, health: Diagnostics.Health, events: List<Diagnostics.Event>, now: Long) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("report", report(this, status, health, events, now, CrashLog.list(this))))
        toast(R.string.diag_copied)
    }

    internal companion object {
        const val DAY_MS = 86_400_000L
        const val SHOWN_EVENTS = 40

        fun kindRes(kind: Diagnostics.Kind): Int = when (kind) {
            Diagnostics.Kind.RINGING -> R.string.diag_kind_ringing
            Diagnostics.Kind.ALLOWED -> R.string.diag_kind_allowed
            Diagnostics.Kind.BLOCKED_LIST -> R.string.diag_kind_blocked_list
            Diagnostics.Kind.BLOCKED_CONTACTS -> R.string.diag_kind_blocked_contacts
            Diagnostics.Kind.BLOCKED_HIDDEN -> R.string.diag_kind_blocked_hidden
            Diagnostics.Kind.BLOCKED_PREFIX -> R.string.diag_kind_blocked_prefix
            Diagnostics.Kind.BLOCKED_REGIONAL -> R.string.diag_kind_blocked_regional
            Diagnostics.Kind.BLOCKED_RATING -> R.string.diag_kind_blocked_rating
            Diagnostics.Kind.IGNORED -> R.string.diag_kind_ignored
            Diagnostics.Kind.LOOKUP_OK -> R.string.diag_kind_lookup_ok
            Diagnostics.Kind.LOOKUP_NOT_FOUND -> R.string.diag_kind_lookup_not_found
            Diagnostics.Kind.LOOKUP_FAILED -> R.string.diag_kind_lookup_failed
        }

        /** What must be in place for blocking and the card to work, and what the automatic rules are doing right now. */
        fun statusLines(context: Context): List<StatusLine> {
            fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
            fun line(labelRes: Int, ok: Boolean, okRes: Int = R.string.diag_ok, missingRes: Int = R.string.diag_missing) =
                StatusLine(context.getString(labelRes), ok, context.getString(if (ok) okRes else missingRes))
            val battery = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
            return listOf(
                line(R.string.diag_status_role, CallPolicy.isScreening(context), missingRes = R.string.diag_missing_role),
                line(R.string.diag_status_overlay, Settings.canDrawOverlays(context)),
                line(
                    R.string.diag_status_phone,
                    granted(Manifest.permission.READ_PHONE_STATE) && granted(Manifest.permission.READ_CALL_LOG),
                    missingRes = R.string.diag_missing_phone,
                ),
                line(R.string.diag_status_contacts, granted(Manifest.permission.READ_CONTACTS), missingRes = R.string.diag_missing_contacts),
                line(R.string.diag_status_notifications, MissedCallNotifier.areEnabled(context)),
                line(R.string.diag_status_battery, battery, missingRes = R.string.diag_missing_battery),
                autoLine(context),
            )
        }

        private fun autoLine(context: Context): StatusLine {
            val label = context.getString(R.string.diag_status_auto)
            val rules = mutableListOf<String>()
            if (AppPrefs.blockUnknown(context)) {
                rules += context.getString(if (AppPrefs.blockUnknownScheduled(context)) R.string.diag_rule_allowlist_night else R.string.diag_rule_allowlist)
            }
            if (AppPrefs.blockedPrefixes(context).isNotEmpty()) rules += context.getString(R.string.diag_rule_prefix, AppPrefs.blockedPrefixes(context).size)
            if (AppPrefs.autoBlockDangerous(context)) rules += context.getString(R.string.diag_rule_rating, AppPrefs.autoBlockThreshold(context))
            val now = System.currentTimeMillis()
            return when {
                AppPrefs.isPaused(context, now) -> {
                    val t = java.util.Calendar.getInstance().apply { timeInMillis = AppPrefs.pausedUntil(context) }
                    StatusLine(label, false, context.getString(R.string.diag_auto_paused, String.format(Locale.ROOT, "%02d:%02d", t.get(java.util.Calendar.HOUR_OF_DAY), t.get(java.util.Calendar.MINUTE))))
                }
                rules.isEmpty() -> StatusLine(label, true, context.getString(R.string.diag_auto_off))
                else -> StatusLine(label, true, rules.joinToString(", "))
            }
        }

        /** A plain-text report: app and phone, the status lines, the site's health and the events (raw, newest first). */
        fun report(
            context: Context,
            status: List<StatusLine>,
            health: Diagnostics.Health,
            events: List<Diagnostics.Event>,
            now: Long,
            crashes: List<CrashLog.Entry> = emptyList(),
        ): String = buildString {
            val version = try {
                context.packageManager.getPackageInfo(context.packageName, 0).let { "${it.versionName} (${it.longVersionCode})" }
            } catch (_: Exception) {
                "?"
            }
            appendLine("AntiSpam $version · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine()
            status.forEach { appendLine("${if (it.ok) "OK  " else "WARN"} ${it.label}: ${it.detail}") }
            appendLine()
            appendLine("Site (24 h): found ${health.answered}, not found ${health.notFound}, failed ${health.failed} (limited ${health.limited}), avg ${health.averageMs} ms")
            appendLine()
            events.take(SHOWN_EVENTS).forEach { e ->
                val age = (now - e.time) / 60_000
                appendLine("-${age}min ${e.kind.name} ${e.source} ${e.number.ifEmpty { "hidden" }} ${e.detail} ${if (e.ms > 0) "${e.ms}ms" else ""}".trimEnd())
            }
            if (crashes.isNotEmpty()) {
                appendLine()
                appendLine("Crashes (newest first):")
                crashes.forEach { c ->
                    appendLine("-${(now - c.time) / 60_000}min ${c.version} thread=${c.thread} ${c.type}: ${c.message}")
                    appendLine(c.trace.prependIndent("    "))
                }
            }
        }
    }
}
