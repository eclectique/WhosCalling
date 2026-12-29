package ua.antispam.whocalls

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The settings as one small JSON file the user keeps, or moves to another phone: look and feel, notification switches,
 * language and theme, scan filters, the exceptions list and the blocklist. The call history and the demo number are
 * not part of it. Importing replaces what the file mentions and leaves everything else alone; every value is checked
 * and clamped on the way in, so a hand-edited or damaged file cannot put the app into an impossible state.
 */
internal object SettingsBackup {
    const val FORMAT = 1
    const val MIME = "application/json"

    /** Upper bound for reading a user-selected document. */
    const val MAX_BYTES = 512 * 1024
    class FileTooLarge : java.io.IOException()

    private const val APP = "ua.antispam.whocalls"
    private const val MAX_PREFIX_RULES = 2_000

    /** Names of the rules in the file, and the verdict each one stands for. */
    private val RULE_ACTION_KEYS = linkedMapOf(
        "not_in_contacts" to CallPolicy.Verdict.NOT_IN_CONTACTS,
        "hidden_number" to CallPolicy.Verdict.HIDDEN_NUMBER,
        "prefix" to CallPolicy.Verdict.PREFIX,
        "dangerous_rating" to CallPolicy.Verdict.DANGEROUS_RATING,
    )

    sealed class Result {
        /** [skipped]: values in the file that were of the wrong type or not allowed and were left as they were. */
        class Imported(val blocked: Int, val exceptions: Int, val skipped: Int) : Result()
        object NotABackup : Result()
        object TooNew : Result()
    }

    /** Reads at most [MAX_BYTES] of settings or CSV data. */
    fun readText(input: java.io.InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > MAX_BYTES) throw FileTooLarge()
            out.write(buffer, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    fun fileName(now: Long = System.currentTimeMillis()): String =
        "antispam-settings-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now)) + ".json"

    fun export(context: Context, appVersion: String, now: Long = System.currentTimeMillis()): String {
        val settings = JSONObject()
            .put("opacity", AppPrefs.opacityPercent(context))
            .put("text_scale", AppPrefs.textScalePercent(context))
            .put("position", AppPrefs.positionPercent(context))
            .put("comments_limit", AppPrefs.commentsLimit(context))
            .put("compact_style", AppPrefs.compactStyle(context))
            .put("compact_in_use", AppPrefs.compactWhileInUse(context))
            .put("missed_notifications", AppPrefs.missedNotifications(context))
            .put("blocked_notifications", AppPrefs.blockedNotifications(context))
            .put("block_unknown", AppPrefs.blockUnknown(context))
            .put("block_hidden", AppPrefs.blockHidden(context))
            .put("block_unknown_scheduled", AppPrefs.blockUnknownScheduled(context))
            .put("schedule_start", AppPrefs.scheduleStart(context))
            .put("schedule_end", AppPrefs.scheduleEnd(context))
            .put("allow_recent_outgoing", AppPrefs.allowRecentOutgoing(context))
            .put("auto_block_dangerous", AppPrefs.autoBlockDangerous(context))
            .put("auto_block_threshold", AppPrefs.autoBlockThreshold(context))
            .put("blocked_prefixes", JSONArray(AppPrefs.blockedPrefixes(context)))
            .put("rule_actions", JSONObject().also { o -> RULE_ACTION_KEYS.forEach { (key, verdict) -> o.put(key, AppPrefs.ruleAction(context, verdict).name) } })
            .put("weekly_summary", AppPrefs.weeklySummary(context))
            .put("auto_update_check", AppPrefs.autoUpdateCheck(context))
            .put("proxy", LookupProxy.config(context).toJson())
            .put("language", AppPrefs.language(context))
            .put("theme", AppPrefs.themeMode(context))
            .put("scan_days", AppPrefs.scanDays(context))
            .put("scan_skip_contacts", AppPrefs.scanSkipContacts(context))
            .put("scan_skip_filter", AppPrefs.scanSkipFilter(context))
            .put("scan_pause", AppPrefs.scanPauseSec(context))
            .put("ignore_contacts", AppPrefs.ignoreContacts(context))
            .put("ignored_numbers", JSONArray(AppPrefs.ignoredNumbers(context)))
            .put("blocked_numbers", JSONArray(AppPrefs.blockedNumbers(context)))
        val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val backup = JSONObject()
            .put("app", APP)
            .put("format", FORMAT)
            .put("appVersion", appVersion)
            .put("exportedAt", stamp.format(Date(now)))
            .put("settings", settings)
        val readable = backup.toString(2)
        if (readable.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) return readable
        val compact = backup.toString()
        if (compact.toByteArray(Charsets.UTF_8).size > MAX_BYTES) throw FileTooLarge()
        return compact
    }

    fun import(context: Context, text: String): Result {
        val root = BoundedJson.objectOrNull(text, MAX_BYTES) ?: return Result.NotABackup
        if (root.optString("app") != APP) return Result.NotABackup
        val format = root.optInt("format", 0)
        if (format < 1) return Result.NotABackup
        if (format > FORMAT) return Result.TooNew
        val settings = root.optJSONObject("settings") ?: return Result.NotABackup

        var skipped = 0
        val summaryWasOn = AppPrefs.weeklySummary(context)

        fun int(key: String, valid: (Int) -> Boolean = { true }, apply: (Int) -> Unit) {
            if (!settings.has(key)) return
            val v = settings.opt(key)
            if (v is Int && valid(v)) apply(v) else skipped++
        }

        fun bool(key: String, apply: (Boolean) -> Unit) {
            if (!settings.has(key)) return
            val v = settings.opt(key)
            if (v is Boolean) apply(v) else skipped++
        }

        fun choice(key: String, allowed: Set<String>, apply: (String) -> Unit) {
            if (!settings.has(key)) return
            val v = settings.opt(key)
            if (v is String && v in allowed) apply(v) else skipped++
        }

        fun numbers(key: String, limit: Int = Int.MAX_VALUE, normalize: (String) -> String? = NumberNormalizer::key, apply: (List<String>) -> Unit) {
            if (!settings.has(key)) return
            val array = settings.optJSONArray(key)
            if (array == null) {
                skipped++
                return
            }
            val keys = LinkedHashSet<String>()
            for (i in 0 until array.length()) {
                val k = (array.opt(i) as? String)?.let(normalize)
                when {
                    k == null -> skipped++
                    keys.size < limit -> keys += k
                    k !in keys -> skipped++
                }
            }
            if (keys.isNotEmpty() || array.length() == 0) apply(keys.toList())
        }

        int("opacity") { AppPrefs.setOpacityPercent(context, it) }
        int("text_scale") { AppPrefs.setTextScalePercent(context, it) }
        int("position") { AppPrefs.setPositionPercent(context, it) }
        int("comments_limit") { AppPrefs.setCommentsLimit(context, it) }
        choice("compact_style", setOf(AppPrefs.COMPACT_LINE, AppPrefs.COMPACT_STRIP)) { AppPrefs.setCompactStyle(context, it) }
        bool("compact_in_use") { AppPrefs.setCompactWhileInUse(context, it) }
        bool("missed_notifications") { AppPrefs.setMissedNotifications(context, it) }
        bool("blocked_notifications") { AppPrefs.setBlockedNotifications(context, it) }
        bool("block_unknown") { AppPrefs.setBlockUnknown(context, it) }
        bool("block_hidden") { AppPrefs.setBlockHidden(context, it) }
        // Older files: the removed city-number switch becomes city codes in the list (after the list itself is read).
        bool("block_ua_landlines") { AppPrefs.restoreLegacyLandlineRule(context, it, null) }
        bool("block_unknown_scheduled") { AppPrefs.setBlockUnknownScheduled(context, it) }
        bool("allow_recent_outgoing") { AppPrefs.setAllowRecentOutgoing(context, it) }
        bool("auto_block_dangerous") { AppPrefs.setAutoBlockDangerous(context, it) }
        int("auto_block_threshold") { AppPrefs.setAutoBlockThreshold(context, it) }
        // Both ends of the schedule are read together; a missing or invalid one keeps the current value.
        run {
            val start = (settings.opt("schedule_start") as? Int)?.takeIf { it in 0 until 24 * 60 }
            val end = (settings.opt("schedule_end") as? Int)?.takeIf { it in 0 until 24 * 60 }
            if (settings.has("schedule_start") && start == null) skipped++
            if (settings.has("schedule_end") && end == null) skipped++
            if (start != null || end != null) AppPrefs.setSchedule(context, start ?: AppPrefs.scheduleStart(context), end ?: AppPrefs.scheduleEnd(context))
        }
        // Prefixes are stored as digits ("7", "375"); they pass the same checks as a typed one.
        numbers("blocked_prefixes", MAX_PREFIX_RULES, normalize = { AppPrefs.normalizePrefix("+$it") }) { AppPrefs.setBlockedPrefixes(context, it) }
        // What each automatic rule does with a call it catches; an unknown rule or action is skipped, the rest still applies.
        if (settings.has("rule_actions")) {
            val actions = settings.optJSONObject("rule_actions")
            if (actions == null) skipped++ else actions.keys().forEach { name ->
                val verdict = RULE_ACTION_KEYS[name]
                val action = RuleAction.entries.firstOrNull { it.name == actions.opt(name) }
                when {
                    action != null && name == "landlines" -> AppPrefs.restoreLegacyLandlineRule(context, null, action)
                    verdict == null || action == null -> skipped++
                    else -> AppPrefs.setRuleAction(context, verdict, action)
                }
            }
        }
        bool("weekly_summary") { AppPrefs.setWeeklySummary(context, it) }
        bool("auto_update_check") { AppPrefs.setAutoUpdateCheck(context, it) }
        if (settings.has("proxy")) {
            val proxy = settings.optJSONObject("proxy")?.let(ProxyConfig::fromJson)
            if (proxy == null) skipped++ else LookupProxy.save(context, proxy)
        }
        choice("language", setOf(AppPrefs.LANG_SYSTEM, AppPrefs.LANG_UK, AppPrefs.LANG_EN)) { AppPrefs.setLanguage(context, it) }
        choice("theme", setOf(AppPrefs.THEME_SYSTEM, AppPrefs.THEME_LIGHT, AppPrefs.THEME_DARK)) { AppPrefs.setThemeMode(context, it) }
        int("scan_days", valid = { it == 7 || it == 30 || it == 90 }) { AppPrefs.setScanDays(context, it) }
        bool("scan_skip_contacts") { AppPrefs.setScanSkipContacts(context, it) }
        bool("scan_skip_filter") { AppPrefs.setScanSkipFilter(context, it) }
        int("scan_pause", valid = { it in AppPrefs.SCAN_PAUSE_OPTIONS }) { AppPrefs.setScanPauseSec(context, it) }
        bool("ignore_contacts") { AppPrefs.setIgnoreContacts(context, it) }
        numbers("ignored_numbers") { AppPrefs.setIgnoredNumbers(context, it) }
        numbers("blocked_numbers") { AppPrefs.setBlockedNumbers(context, it) }

        AppPrefs.migrateLandlineRule(context)
        // The same as moving the switches by hand: the first summary comes a week from now, and the daily job follows the settings.
        if (!summaryWasOn && AppPrefs.weeklySummary(context)) AppPrefs.setLastSummaryAt(context, System.currentTimeMillis())
        MaintenanceScheduler.sync(context)
        return Result.Imported(AppPrefs.blockedNumbers(context).size, AppPrefs.ignoredNumbers(context).size, skipped)
    }
}
