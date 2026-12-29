package ua.antispam.whocalls

import android.app.LocaleManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/** What to do with a call that an automatic rule caught. */
internal enum class RuleAction { REJECT, SILENCE }

/** The verdicts that come from automatic rules (the own blocklist is not one of them). */
private val AUTOMATIC_RULES = setOf(
    CallPolicy.Verdict.NOT_IN_CONTACTS, CallPolicy.Verdict.HIDDEN_NUMBER, CallPolicy.Verdict.PREFIX,
    CallPolicy.Verdict.DANGEROUS_RATING,
)

/** User settings, kept in a small private SharedPreferences file. */
object AppPrefs {
    const val LANG_SYSTEM = "system"
    const val LANG_UK = "uk"
    const val LANG_EN = "en"

    const val THEME_SYSTEM = "system"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"

    const val MIN_OPACITY = 30
    const val MAX_OPACITY = 100

    const val MIN_TEXT_SCALE = 80
    const val MAX_TEXT_SCALE = 140

    /** Vertical position of the card: percent of the screen height, measured from the top. */
    const val MIN_POSITION = 0
    const val MAX_POSITION = 80
    const val DEFAULT_POSITION = 17

    const val MIN_COMMENTS = 1
    const val MAX_COMMENTS = 10
    const val DEFAULT_COMMENTS = 6

    /** Automatic blocking: how long the quick "pause" lasts, and how far back "numbers I called" reaches. */
    const val PAUSE_MS = 60 * 60_000L
    const val RECENT_OUTGOING_DAYS = 14

    /** Rating auto-block: threshold range, and the fewest ratings a number needs before its percentage counts. */
    const val MIN_AUTO_BLOCK_THRESHOLD = 50
    const val MAX_AUTO_BLOCK_THRESHOLD = 100
    const val DEFAULT_AUTO_BLOCK_THRESHOLD = 80
    const val AUTO_BLOCK_MIN_RATINGS = 3
    private const val MAX_PREFIX_DIGITS = 9
    private const val MAX_PATTERN_CHARS = 20
    private const val MIN_PATTERN_DIGITS = 5

    /** Folded card: a single line, or a taller strip that also keeps the danger bar. */
    const val COMPACT_LINE = "line"
    const val COMPACT_STRIP = "strip"

    private const val FILE = "settings"
    private const val KEY_OPACITY = "opacity"
    private const val KEY_TEXT_SCALE = "text_scale"
    private const val KEY_POSITION = "position"
    private const val KEY_COMMENTS = "comments_limit"
    private const val KEY_COMPACT_STYLE = "compact_style"
    private const val KEY_LANGUAGE = "language"
    private const val KEY_THEME = "theme"
    private const val KEY_COMPACT = "compact_in_use"
    private const val KEY_MISSED_NOTIFICATIONS = "missed_notifications"
    private const val KEY_BLOCKED_NOTIFICATIONS = "blocked_notifications"
    private const val KEY_BLOCK_UNKNOWN = "block_unknown"
    private const val KEY_BLOCK_HIDDEN = "block_hidden"
    private const val KEY_PAUSED_UNTIL = "paused_until"
    private const val KEY_SCHEDULED = "block_unknown_scheduled"
    private const val KEY_SCHEDULE_START = "schedule_start"
    private const val KEY_SCHEDULE_END = "schedule_end"
    private const val KEY_RECENT_OUTGOING = "allow_recent_outgoing"
    private const val KEY_AUTO_BLOCK = "auto_block_dangerous"
    private const val KEY_AUTO_BLOCK_THRESHOLD = "auto_block_threshold"
    private const val KEY_BLOCKED_PREFIXES = "blocked_prefixes"
    private const val KEY_BLOCK_LANDLINES = "block_ua_landlines" // legacy: see migrateLandlineRule
    private const val KEY_LANDLINE_ACTION = "action_REGIONAL" // legacy: the old rule's Reject / Silence choice
    private const val KEY_AUTO_UPDATE = "auto_update_check"
    private const val KEY_UPDATE_LAST_CHECK = "update_last_check"
    private const val KEY_UPDATE_RELEASE = "update_release"
    private const val KEY_UPDATE_ERROR = "update_error"
    private const val KEY_WEEKLY_SUMMARY = "weekly_summary"
    private const val KEY_LAST_SUMMARY = "last_summary"
    private const val KEY_UPDATE_NOTIFIED = "update_notified"
    private const val KEY_PENDING_VERSION = "pending_notes_version"
    private const val KEY_PENDING_NOTES = "pending_notes"
    private const val KEY_IGNORE_CONTACTS = "ignore_contacts"
    private const val KEY_IGNORED_NUMBERS = "ignored_numbers"
    private const val KEY_BLOCKED_NUMBERS = "blocked_numbers"
    private const val KEY_DEMO_NUMBER = "demo_number"
    private const val KEY_SCAN_DAYS = "scan_days"
    private const val KEY_SCAN_SKIP_CONTACTS = "scan_skip_contacts"
    private const val KEY_SCAN_SKIP_FILTER = "scan_skip_filter"
    private const val KEY_SCAN_PAUSE = "scan_pause"
    private const val KEY_SCAN_BLOCKED_UNTIL = "scan_blocked_until"

    /** Shortest pause between scanned numbers, in seconds (the pause is random up to twice that). */
    val SCAN_PAUSE_OPTIONS = listOf(5, 10, 20, 30)

    /** How long the scan stays off after the site banned the address, or only limited the requests. */
    const val SCAN_OFF_AFTER_BAN_MS = 24 * 60 * 60_000L
    const val SCAN_OFF_AFTER_LIMIT_MS = 60 * 60_000L

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Opacity of the on-call card, in percent. */
    fun opacityPercent(context: Context): Int =
        prefs(context).getInt(KEY_OPACITY, MAX_OPACITY).coerceIn(MIN_OPACITY, MAX_OPACITY)

    fun setOpacityPercent(context: Context, percent: Int) {
        prefs(context).edit().putInt(KEY_OPACITY, percent.coerceIn(MIN_OPACITY, MAX_OPACITY)).apply()
    }

    /** Size of the text on the on-call card, in percent of normal. */
    fun textScalePercent(context: Context): Int =
        prefs(context).getInt(KEY_TEXT_SCALE, 100).coerceIn(MIN_TEXT_SCALE, MAX_TEXT_SCALE)

    fun setTextScalePercent(context: Context, percent: Int) {
        prefs(context).edit().putInt(KEY_TEXT_SCALE, percent.coerceIn(MIN_TEXT_SCALE, MAX_TEXT_SCALE)).apply()
    }

    fun positionPercent(context: Context): Int =
        prefs(context).getInt(KEY_POSITION, DEFAULT_POSITION).coerceIn(MIN_POSITION, MAX_POSITION)

    fun setPositionPercent(context: Context, percent: Int) {
        prefs(context).edit().putInt(KEY_POSITION, percent.coerceIn(MIN_POSITION, MAX_POSITION)).apply()
    }

    /** How many comments the card lists before "…and N more on the site". */
    fun commentsLimit(context: Context): Int =
        prefs(context).getInt(KEY_COMMENTS, DEFAULT_COMMENTS).coerceIn(MIN_COMMENTS, MAX_COMMENTS)

    fun setCommentsLimit(context: Context, count: Int) {
        prefs(context).edit().putInt(KEY_COMMENTS, count.coerceIn(MIN_COMMENTS, MAX_COMMENTS)).apply()
    }

    /** One of [COMPACT_LINE], [COMPACT_STRIP]. */
    fun compactStyle(context: Context): String =
        prefs(context).getString(KEY_COMPACT_STYLE, COMPACT_LINE).takeIf { it == COMPACT_STRIP } ?: COMPACT_LINE

    fun setCompactStyle(context: Context, style: String) {
        prefs(context).edit().putString(KEY_COMPACT_STYLE, style).apply()
    }

    /** While the phone is unlocked and in use, the on-call card starts folded. */
    fun compactWhileInUse(context: Context): Boolean = prefs(context).getBoolean(KEY_COMPACT, true)

    fun setCompactWhileInUse(context: Context, compact: Boolean) {
        prefs(context).edit().putBoolean(KEY_COMPACT, compact).apply()
    }

    /** Post a notification (number + danger level) after a call nobody answered. */
    fun missedNotifications(context: Context): Boolean = prefs(context).getBoolean(KEY_MISSED_NOTIFICATIONS, true)

    fun setMissedNotifications(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MISSED_NOTIFICATIONS, enabled).apply()
    }

    /** Post a notification (number, and the danger level if it is known) when the own blocklist rejects a call. */
    fun blockedNotifications(context: Context): Boolean = prefs(context).getBoolean(KEY_BLOCKED_NOTIFICATIONS, true)

    fun setBlockedNotifications(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BLOCKED_NOTIFICATIONS, enabled).apply()
    }

    /**
     * Allow-list mode: reject every call from a number that is neither in the phone book nor on the exceptions list.
     * Off by default. Needs the Contacts permission to tell who is a contact (without it nothing is blocked this way).
     */
    fun blockUnknown(context: Context): Boolean = prefs(context).getBoolean(KEY_BLOCK_UNKNOWN, false)

    fun setBlockUnknown(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BLOCK_UNKNOWN, enabled).apply()
    }

    /** With [blockUnknown] on: also reject calls that come without a number. Off by default. */
    fun blockHidden(context: Context): Boolean = prefs(context).getBoolean(KEY_BLOCK_HIDDEN, false)

    fun setBlockHidden(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BLOCK_HIDDEN, enabled).apply()
    }

    // ---- automatic blocking: pause, schedule, recent calls, prefixes, rating -----------------------

    /** Time (epoch millis) until which all *automatic* blocking is suspended; 0 when it is not. The own blocklist is not paused. */
    fun pausedUntil(context: Context): Long = prefs(context).getLong(KEY_PAUSED_UNTIL, 0L)

    fun isPaused(context: Context, now: Long = System.currentTimeMillis()): Boolean = pausedUntil(context) > now

    fun pauseFor(context: Context, durationMs: Long = PAUSE_MS, now: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_PAUSED_UNTIL, now + durationMs).apply()
    }

    fun resume(context: Context) {
        prefs(context).edit().remove(KEY_PAUSED_UNTIL).apply()
    }

    /** Allow-list mode applies only between [scheduleStart] and [scheduleEnd] (minutes after midnight; may wrap past midnight). */
    fun blockUnknownScheduled(context: Context): Boolean = prefs(context).getBoolean(KEY_SCHEDULED, false)

    fun scheduleStart(context: Context): Int = prefs(context).getInt(KEY_SCHEDULE_START, 22 * 60).coerceIn(0, 24 * 60 - 1)

    fun scheduleEnd(context: Context): Int = prefs(context).getInt(KEY_SCHEDULE_END, 8 * 60).coerceIn(0, 24 * 60 - 1)

    fun setBlockUnknownScheduled(context: Context, scheduled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SCHEDULED, scheduled).apply()
    }

    fun setSchedule(context: Context, startMinute: Int, endMinute: Int) {
        prefs(context).edit()
            .putInt(KEY_SCHEDULE_START, startMinute.coerceIn(0, 24 * 60 - 1))
            .putInt(KEY_SCHEDULE_END, endMinute.coerceIn(0, 24 * 60 - 1))
            .apply()
    }

    /** In allow-list mode, numbers the user called in the last [RECENT_OUTGOING_DAYS] days still get through (callbacks). */
    fun allowRecentOutgoing(context: Context): Boolean = prefs(context).getBoolean(KEY_RECENT_OUTGOING, true)

    fun setAllowRecentOutgoing(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_RECENT_OUTGOING, enabled).apply()
    }

    /** Reject numbers the site rates as dangerous (needs a lookup before the call rings). Off by default. */
    fun autoBlockDangerous(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_BLOCK, false)

    fun setAutoBlockDangerous(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_BLOCK, enabled).apply()
    }

    /** Danger percentage from which [autoBlockDangerous] rejects a number. */
    fun autoBlockThreshold(context: Context): Int =
        prefs(context).getInt(KEY_AUTO_BLOCK_THRESHOLD, DEFAULT_AUTO_BLOCK_THRESHOLD).coerceIn(MIN_AUTO_BLOCK_THRESHOLD, MAX_AUTO_BLOCK_THRESHOLD)

    fun setAutoBlockThreshold(context: Context, percent: Int) {
        prefs(context).edit().putInt(KEY_AUTO_BLOCK_THRESHOLD, percent.coerceIn(MIN_AUTO_BLOCK_THRESHOLD, MAX_AUTO_BLOCK_THRESHOLD)).apply()
    }

    /**
     * Area codes (the two digits after 380) of every Ukrainian city number - what the old "block Ukrainian city numbers"
     * switch rejected: the first digit 3 to 6, without the mobile operator codes in that range.
     */
    internal val UKRAINIAN_CITY_CODES: List<String> =
        ('3'..'6').flatMap { a -> ('0'..'9').map { b -> "$a$b" } }.filter { it !in NumberNormalizer.MOBILE_CODES_3_TO_6 }

    /**
     * The separate "block Ukrainian city numbers" switch is gone: a code such as 044 in the code list does the same, one
     * region at a time. A phone (or a backup) that still has the old switch on keeps the same effect: every city area code
     * is added to the code list once, the rule's Reject / Silence choice carries over when the list had no codes yet, and
     * the old switch is cleared. Nothing happens when it was off.
     */
    fun migrateLandlineRule(context: Context) {
        val p = prefs(context)
        if (!p.getBoolean(KEY_BLOCK_LANDLINES, false)) {
            p.edit().remove(KEY_BLOCK_LANDLINES).remove(KEY_LANDLINE_ACTION).apply()
            return
        }
        val current = blockedPrefixes(context)
        if (current.isEmpty() && p.getString(KEY_LANDLINE_ACTION, null) == RuleAction.SILENCE.name) {
            setRuleAction(context, CallPolicy.Verdict.PREFIX, RuleAction.SILENCE)
        }
        setBlockedPrefixes(context, current + UKRAINIAN_CITY_CODES.map { "380$it" })
        p.edit().remove(KEY_BLOCK_LANDLINES).remove(KEY_LANDLINE_ACTION).apply()
    }

    /** Only for an older backup file: puts the old switch and its action back so [migrateLandlineRule] can convert them. */
    internal fun restoreLegacyLandlineRule(context: Context, on: Boolean?, action: RuleAction?) {
        prefs(context).edit().apply {
            if (on != null) putBoolean(KEY_BLOCK_LANDLINES, on)
            if (action != null) putString(KEY_LANDLINE_ACTION, action.name)
        }.apply()
    }

    /**
     * What happens to a call an automatic rule catches: it is turned away ([RuleAction.REJECT], the default) or only
     * silenced ([RuleAction.SILENCE]: the phone does not ring, but the call still shows on screen and in the missed calls).
     * The user's own blocklist always rejects.
     */
    internal fun ruleAction(context: Context, reason: CallPolicy.Verdict): RuleAction {
        if (reason !in AUTOMATIC_RULES) return RuleAction.REJECT
        return if (prefs(context).getString("action_${reason.name}", RuleAction.REJECT.name) == RuleAction.SILENCE.name) RuleAction.SILENCE else RuleAction.REJECT
    }

    internal fun setRuleAction(context: Context, reason: CallPolicy.Verdict, action: RuleAction) {
        if (reason !in AUTOMATIC_RULES) return
        prefs(context).edit().putString("action_${reason.name}", action.name).apply()
    }

    /**
     * Digits of a number prefix in international form ("+7" -> "7", "00375" -> "375"), or null when it is not
     * usable. Too short prefixes that would cut off the user's own country (Ukraine, "3", "38", "380") are refused.
     */
    fun normalizePrefix(raw: String): String? {
        if ('*' in raw || '?' in raw) return normalizePattern(raw)
        val trimmed = raw.trim()
        var digits = trimmed.filter { it.isDigit() }
        if (!trimmed.startsWith("+")) {
            digits = when {
                digits.startsWith("00") -> digits.removePrefix("00")
                // A Ukrainian national code like "044" (Kyiv) or "0412": at least three digits, so it names a region
                // or an operator and not a whole group of them; it means +380 44 / +380 412.
                digits.startsWith("0") && digits.length >= 3 -> "380" + digits.drop(1)
                else -> return null
            }
        }
        if (digits.isEmpty() || digits.length > MAX_PREFIX_DIGITS || digits[0] == '0') return null
        if ("380".startsWith(digits)) return null
        return digits
    }

    /**
     * A number pattern: digits with "*" (any digits) and "?" (exactly one digit), e.g. `044*123` or `+38067?????99`, in
     * international form after the same rules as a prefix (a leading 0 means Ukraine). It needs at least
     * [MIN_PATTERN_DIGITS] real digits, so no pattern can swallow a whole country or region by accident.
     */
    private fun normalizePattern(raw: String): String? {
        val trimmed = raw.trim()
        // "**" means the same as "*": collapsed, so a pattern never holds runs of stars.
        val body = trimmed.filter { it.isDigit() || it == '*' || it == '?' }.replace(Regex("\\*+"), "*")
        if (body.isEmpty()) return null
        val pattern = when {
            trimmed.startsWith("+") -> body
            body.startsWith("00") -> body.removePrefix("00")
            body.startsWith("0") -> "380" + body.drop(1) // Ukrainian national form: 044*123 -> 38044*123
            else -> body
        }
        if (pattern.isEmpty() || pattern.length > MAX_PATTERN_CHARS || pattern[0] == '0') return null
        if (pattern.count { it.isDigit() } < MIN_PATTERN_DIGITS) return null
        return pattern
    }

    /**
     * Does the blocked [entry] (a prefix or a pattern) match the canonical number [key]? Runs on every incoming call
     * before the screening service answers, so it is a plain wildcard walk (at most entry x key steps) and never a regex:
     * an imported entry like `1***************9999` would make a backtracking regex take seconds.
     */
    internal fun entryMatches(entry: String, key: String): Boolean {
        if ('*' !in entry && '?' !in entry) return key.startsWith(entry)
        if (!key.all { it.isDigit() }) return false // wildcards stand for digits only
        var p = 0
        var k = 0
        var star = -1 // position of the last '*' seen in entry
        var resume = 0 // where in key that '*' would take over next
        while (k < key.length) {
            when {
                p < entry.length && (entry[p] == key[k] || entry[p] == '?') -> { p++; k++ }
                p < entry.length && entry[p] == '*' -> { star = p++; resume = k }
                star >= 0 -> { p = star + 1; k = ++resume } // let the last '*' take one more digit
                else -> return false
            }
        }
        while (p < entry.length && entry[p] == '*') p++
        return p == entry.length
    }

    /** How an entry of the blocked-codes list is shown: Ukrainian codes as typed (044...), others with a plus. */
    internal fun describeEntry(entry: String): String {
        val pattern = '*' in entry || '?' in entry
        val tail = if (pattern) "" else "…"
        return if (entry.startsWith("380") && entry.length > 3) "0${entry.drop(3)}$tail" else "+$entry$tail"
    }

    /** Country codes / number prefixes (digits, international form) and patterns whose calls are rejected unless trusted. */
    fun blockedPrefixes(context: Context): List<String> =
        prefs(context).getStringSet(KEY_BLOCKED_PREFIXES, emptySet()).orEmpty().sorted()

    /** Returns false if [raw] is not a usable prefix or is already on the list. */
    fun addBlockedPrefix(context: Context, raw: String): Boolean {
        val prefix = normalizePrefix(raw) ?: return false
        val current = blockedPrefixes(context).toMutableSet()
        if (!current.add(prefix)) return false
        prefs(context).edit().putStringSet(KEY_BLOCKED_PREFIXES, current).apply()
        return true
    }

    fun removeBlockedPrefix(context: Context, prefix: String) {
        val current = blockedPrefixes(context).toMutableSet()
        if (current.remove(prefix)) prefs(context).edit().putStringSet(KEY_BLOCKED_PREFIXES, current).apply()
    }

    fun setBlockedPrefixes(context: Context, prefixes: Collection<String>) {
        prefs(context).edit().putStringSet(KEY_BLOCKED_PREFIXES, prefixes.toSet()).apply()
    }

    // ---- app updates ------------------------------------------------------------------------------------

    /** When the app is opened and a day has passed, ask GitHub whether a newer release is published. On by default. */
    internal fun autoUpdateCheck(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_UPDATE, true)

    internal fun setAutoUpdateCheck(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_UPDATE, enabled).apply()
    }

    internal fun updateLastCheck(context: Context): Long = prefs(context).getLong(KEY_UPDATE_LAST_CHECK, 0L)

    /** The newest published release found by the last successful check (it may already be installed: compare versions). */
    internal fun updateRelease(context: Context): ReleaseInfo? =
        prefs(context).getString(KEY_UPDATE_RELEASE, "")?.takeIf { it.isNotEmpty() }?.let(ReleaseInfo::fromJson)

    /** Name of the [UpdateOutcome.Failure.Reason] of the last check, or "" if it worked. */
    internal fun updateLastError(context: Context): String = prefs(context).getString(KEY_UPDATE_ERROR, "").orEmpty()

    /** Remembers what a check found, so the screen can show it without asking again. */
    internal fun recordUpdateOutcome(context: Context, outcome: UpdateOutcome, now: Long = System.currentTimeMillis()) {
        val edit = prefs(context).edit().putLong(KEY_UPDATE_LAST_CHECK, now)
        when (outcome) {
            is UpdateOutcome.Available -> edit.putString(KEY_UPDATE_RELEASE, outcome.release.toJson()).putString(KEY_UPDATE_ERROR, "")
            is UpdateOutcome.UpToDate -> edit.remove(KEY_UPDATE_RELEASE).putString(KEY_UPDATE_ERROR, "")
            is UpdateOutcome.Failure -> edit.putString(KEY_UPDATE_ERROR, outcome.reason.name) // keep what was known before
        }
        edit.apply()
    }

    // ---- maintenance: background update notice, weekly summary, "what's new" --------------------------

    /** A short summary notification once a week (blocked / silenced calls). Off by default. */
    internal fun weeklySummary(context: Context): Boolean = prefs(context).getBoolean(KEY_WEEKLY_SUMMARY, false)

    internal fun setWeeklySummary(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WEEKLY_SUMMARY, enabled).apply()
    }

    internal fun lastSummaryAt(context: Context): Long = prefs(context).getLong(KEY_LAST_SUMMARY, 0L)

    internal fun setLastSummaryAt(context: Context, time: Long) {
        prefs(context).edit().putLong(KEY_LAST_SUMMARY, time).apply()
    }

    /** The newest version the user was already notified about, so one release produces one notification. */
    internal fun updateNotifiedVersion(context: Context): String = prefs(context).getString(KEY_UPDATE_NOTIFIED, "").orEmpty()

    internal fun setUpdateNotifiedVersion(context: Context, version: String) {
        prefs(context).edit().putString(KEY_UPDATE_NOTIFIED, version).apply()
    }

    /** The release notes of an update that is being installed: shown once, after the app has restarted on that version. */
    internal fun pendingNotes(context: Context): Pair<String, String>? {
        val version = prefs(context).getString(KEY_PENDING_VERSION, "").orEmpty()
        if (version.isEmpty()) return null
        return version to prefs(context).getString(KEY_PENDING_NOTES, "").orEmpty()
    }

    internal fun setPendingNotes(context: Context, version: String, notes: String) {
        prefs(context).edit().putString(KEY_PENDING_VERSION, version).putString(KEY_PENDING_NOTES, notes).apply()
    }

    internal fun clearPendingNotes(context: Context) {
        prefs(context).edit().remove(KEY_PENDING_VERSION).remove(KEY_PENDING_NOTES).apply()
    }

    /** One of [LANG_SYSTEM], [LANG_UK], [LANG_EN]. */
    fun language(context: Context): String = appLocale(context)?.language ?: LANG_SYSTEM

    internal fun appLocale(context: Context): Locale? {
        if (Build.VERSION.SDK_INT >= 33) {
            val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
            return locales[0]?.takeIf { it.language == LANG_EN || it.language == LANG_UK }
        }
        val selected = supportedLanguage(prefs(context).getString(KEY_LANGUAGE, LANG_SYSTEM))
        return if (selected == LANG_SYSTEM) null else Locale.forLanguageTag(selected)
    }

    private fun supportedLanguage(language: String?): String =
        language.takeIf { it == LANG_UK || it == LANG_EN } ?: LANG_SYSTEM

    fun setLanguage(context: Context, language: String) {
        val selected = supportedLanguage(language)
        if (Build.VERSION.SDK_INT >= 33) {
            val manager = context.getSystemService(LocaleManager::class.java)
            val locales = if (selected == LANG_SYSTEM) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(selected)
            if (manager.applicationLocales != locales) manager.applicationLocales = locales
        } else {
            prefs(context).edit().putString(KEY_LANGUAGE, selected).apply()
            Protection.changed(context)
        }
    }

    /** Move the old in-app choice once; an existing Android app-language selection takes precedence. */
    internal fun migrateLanguage(context: Context) {
        if (Build.VERSION.SDK_INT < 33) return
        val settings = prefs(context)
        val old = settings.getString(KEY_LANGUAGE, null) ?: return
        if (context.getSystemService(LocaleManager::class.java).applicationLocales.isEmpty) {
            setLanguage(context, old)
        }
        settings.edit().remove(KEY_LANGUAGE).apply()
    }

    /** One of [THEME_SYSTEM], [THEME_LIGHT], [THEME_DARK]. */
    fun themeMode(context: Context): String =
        prefs(context).getString(KEY_THEME, THEME_SYSTEM).takeIf { it == THEME_LIGHT || it == THEME_DARK } ?: THEME_SYSTEM

    fun setThemeMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_THEME, mode).apply()
    }

    /** Call-log scan: how many days back to look (7, 30 or 90). */
    fun scanDays(context: Context): Int =
        prefs(context).getInt(KEY_SCAN_DAYS, 30).takeIf { it == 7 || it == 90 } ?: 30

    fun setScanDays(context: Context, days: Int) {
        prefs(context).edit().putInt(KEY_SCAN_DAYS, days).apply()
    }

    /** Call-log scan: leave out numbers saved in the phone book. */
    fun scanSkipContacts(context: Context): Boolean = prefs(context).getBoolean(KEY_SCAN_SKIP_CONTACTS, true)

    fun setScanSkipContacts(context: Context, skip: Boolean) {
        prefs(context).edit().putBoolean(KEY_SCAN_SKIP_CONTACTS, skip).apply()
    }

    /**
     * Call-log scan: the shortest pause before each next number, in seconds; the real pause is a random time between
     * this and twice this. Only these choices exist, so it can never be shorter than five seconds. Calls that ring now
     * are never delayed by it.
     */
    fun scanPauseSec(context: Context): Int =
        prefs(context).getInt(KEY_SCAN_PAUSE, SCAN_PAUSE_OPTIONS.first()).takeIf { it in SCAN_PAUSE_OPTIONS } ?: SCAN_PAUSE_OPTIONS.first()

    fun setScanPauseSec(context: Context, seconds: Int) {
        if (seconds in SCAN_PAUSE_OPTIONS) prefs(context).edit().putInt(KEY_SCAN_PAUSE, seconds).apply()
    }

    /** A random pause before the next scanned number: between [minSec] and twice that, in milliseconds. */
    internal fun nextScanPauseMs(minSec: Int, random: kotlin.random.Random = kotlin.random.Random): Long {
        val min = maxOf(minSec, SCAN_PAUSE_OPTIONS.first()) * 1_000L
        return random.nextLong(min, 2 * min + 1)
    }

    /** Until when the call-log scan stays off because the site banned or rate-limited the requests (0 = not). */
    fun scanBlockedUntil(context: Context): Long = prefs(context).getLong(KEY_SCAN_BLOCKED_UNTIL, 0L)

    fun setScanBlockedUntil(context: Context, until: Long) {
        prefs(context).edit().putLong(KEY_SCAN_BLOCKED_UNTIL, until).apply()
    }

    /** Call-log scan: leave out numbers on the user's exceptions list. */
    fun scanSkipFilter(context: Context): Boolean = prefs(context).getBoolean(KEY_SCAN_SKIP_FILTER, true)

    fun setScanSkipFilter(context: Context, skip: Boolean) {
        prefs(context).edit().putBoolean(KEY_SCAN_SKIP_FILTER, skip).apply()
    }

    /** The number last typed into the demo screen. */
    fun demoNumber(context: Context): String = prefs(context).getString(KEY_DEMO_NUMBER, "").orEmpty()

    fun setDemoNumber(context: Context, number: String) {
        prefs(context).edit().putString(KEY_DEMO_NUMBER, number).apply()
    }

    /** Skip numbers saved in the phone book (needs the Contacts permission to take effect). */
    fun ignoreContacts(context: Context): Boolean = prefs(context).getBoolean(KEY_IGNORE_CONTACTS, true)

    fun setIgnoreContacts(context: Context, ignore: Boolean) {
        prefs(context).edit().putBoolean(KEY_IGNORE_CONTACTS, ignore).apply()
    }

    /** Numbers the user added to the ignore list, as canonical keys ([NumberNormalizer.key]), sorted. */
    fun ignoredNumbers(context: Context): List<String> =
        prefs(context).getStringSet(KEY_IGNORED_NUMBERS, emptySet()).orEmpty().sorted()

    /** Returns false if [raw] is not a valid number or is already on the list. */
    fun addIgnoredNumber(context: Context, raw: String): Boolean {
        val key = NumberNormalizer.key(raw) ?: return false
        val current = ignoredNumbers(context).toMutableSet()
        if (!current.add(key)) return false
        prefs(context).edit().putStringSet(KEY_IGNORED_NUMBERS, current).apply()
        return true
    }

    /** Replaces the whole ignore list ([keys] are canonical keys). Used when settings are imported. */
    fun setIgnoredNumbers(context: Context, keys: Collection<String>) {
        prefs(context).edit().putStringSet(KEY_IGNORED_NUMBERS, keys.toSet()).apply()
    }

    fun removeIgnoredNumber(context: Context, key: String) {
        val current = ignoredNumbers(context).toMutableSet()
        if (current.remove(key)) prefs(context).edit().putStringSet(KEY_IGNORED_NUMBERS, current).apply()
    }

    /**
     * The user's own blocklist, as canonical keys ([NumberNormalizer.key]), sorted. Calls from these numbers are
     * rejected by the call-screening service, which needs the "caller ID & spam app" role.
     */
    fun blockedNumbers(context: Context): List<String> =
        prefs(context).getStringSet(KEY_BLOCKED_NUMBERS, emptySet()).orEmpty().sorted()

    fun isBlocked(context: Context, raw: String?): Boolean {
        val key = NumberNormalizer.key(raw) ?: return false
        return key in prefs(context).getStringSet(KEY_BLOCKED_NUMBERS, emptySet()).orEmpty()
    }

    /** Returns false if [raw] is not a valid number or is already blocked. */
    fun addBlockedNumber(context: Context, raw: String): Boolean {
        val key = NumberNormalizer.key(raw) ?: return false
        return mergeBlockedNumbers(context, listOf(key)) == 1
    }

    /** Merges canonical keys in one preference edit, including when a CSV import overlaps a manual change. */
    @Synchronized
    internal fun mergeBlockedNumbers(context: Context, keys: Collection<String>): Int {
        val p = prefs(context)
        val stored = p.getStringSet(KEY_BLOCKED_NUMBERS, emptySet()).orEmpty()
        val merged = stored.toMutableSet()
        if (!merged.addAll(keys)) return 0
        p.edit().putStringSet(KEY_BLOCKED_NUMBERS, merged).apply()
        return merged.size - stored.size
    }

    /** Replaces the whole blocklist ([keys] are canonical keys). Used when settings are imported. */
    @Synchronized
    fun setBlockedNumbers(context: Context, keys: Collection<String>) {
        prefs(context).edit().putStringSet(KEY_BLOCKED_NUMBERS, keys.toSet()).apply()
    }

    @Synchronized
    fun removeBlockedNumber(context: Context, key: String) {
        val p = prefs(context)
        val current = p.getStringSet(KEY_BLOCKED_NUMBERS, emptySet()).orEmpty().toMutableSet()
        if (current.remove(key)) p.edit().putStringSet(KEY_BLOCKED_NUMBERS, current).apply()
    }

    /** True for numbers on the ignore list or (when enabled) saved in the phone book. Blocking; call off the main thread. */
    fun shouldIgnore(context: Context, raw: String): Boolean {
        val key = NumberNormalizer.key(raw) ?: return false
        if (key in ignoredNumbers(context)) return true
        if (!ignoreContacts(context)) return false
        // Keep the existing explicit permission warning; after access is granted, provider trouble must not leak contacts.
        if (!CallPolicy.hasContactsPermission(context)) return false
        return Contacts.membership(context, raw) != Contacts.Membership.NOT_SAVED
    }
}
