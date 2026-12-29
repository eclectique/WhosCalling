package ua.antispam.whocalls

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.CallScreeningService
import java.util.Calendar
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * What the call-screening service does with a call. A call is turned away only when the user asked for it:
 *  - its number is on their own blocklist (always, even when it is also a contact), or
 *  - an *automatic* rule says so and the number is not trusted: the "only contacts and exceptions" mode (optionally
 *    only at night), a blocked country code / prefix, or - after a quick lookup - a rating of the site at or above the
 *    user's danger threshold. Trusted = a saved contact, a number on the exceptions list, or (allow-list mode and
 *    prefixes) a number the user called in the last two weeks.
 * The automatic rules can be paused for an hour. Short service codes (emergency numbers included) are never blocked,
 * and every automatic rule fails open: without the Contacts permission the app cannot tell who is trusted, and with no
 * answer from the site in time it has no rating, so in both cases the call just rings.
 */
internal object CallPolicy {
    /** [REGIONAL] is no longer decided (the city-number switch became codes in the list); it stays for older records. */
    enum class Verdict { ALLOW, BLOCKLISTED, NOT_IN_CONTACTS, HIDDEN_NUMBER, PREFIX, REGIONAL, DANGEROUS_RATING }

    /** [outcome]/[lookupMs]: the lookup done for the rating rule, if any (reused for the history and diagnostics). */
    /** [known]: set when the verdict came from the history of this phone instead of a new lookup. */
    class Decision(val verdict: Verdict, val outcome: LookupOutcome? = null, val lookupMs: Long = 0, val known: HistoryEntry? = null)

    private val lookups = Executors.newCachedThreadPool { r -> Thread(r, "policy-lookup").apply { isDaemon = true } }

    /** True when [minuteOfDay] lies in the window that starts at [start] and ends at [end]; the window may wrap midnight. */
    fun inWindow(start: Int, end: Int, minuteOfDay: Int): Boolean = when {
        start == end -> true // a whole day
        start < end -> minuteOfDay in start until end
        else -> minuteOfDay >= start || minuteOfDay < end
    }

    private fun minuteOfDay(now: Long): Int =
        Calendar.getInstance().apply { timeInMillis = now }.let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }

    /** Allow-list mode is on and, if it has a schedule, we are inside it. */
    fun allowListActive(context: Context, now: Long = System.currentTimeMillis()): Boolean =
        AppPrefs.blockUnknown(context) &&
            (!AppPrefs.blockUnknownScheduled(context) || inWindow(AppPrefs.scheduleStart(context), AppPrefs.scheduleEnd(context), minuteOfDay(now)))

    fun hasContactsPermission(context: Context) =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /**
     * A number the automatic rules must leave alone: on the exceptions list, saved as a contact, or (if enabled)
     * called by the user lately. Blocking; it queries the phone book and the call log.
     */
    fun isTrusted(context: Context, raw: String?, key: String): Boolean {
        if (key in AppPrefs.ignoredNumbers(context)) return true
        if (Contacts.membership(context, raw ?: "+$key") != Contacts.Membership.NOT_SAVED) return true
        if (AppPrefs.allowRecentOutgoing(context)) {
            val since = System.currentTimeMillis() - AppPrefs.RECENT_OUTGOING_DAYS * 86_400_000L
            if (key in CallLogReader.outgoingKeys(context, since)) return true
        }
        return false
    }

    /** The decision that needs no network. Blocking (it may query the phone book); fine in the screening service. */
    fun verdict(context: Context, raw: String?, now: Long = System.currentTimeMillis()): Verdict =
        verdict(context, raw, now, Trust(context, raw))

    /**
     * [isTrusted] for one call, asked at most once: the phone book and the call log are slow providers, and the
     * screening service has only seconds for the whole decision.
     */
    private class Trust(private val context: Context, private val raw: String?) {
        private var known: Boolean? = null
        fun of(key: String): Boolean = known ?: isTrusted(context, raw, key).also { known = it }
    }

    private fun verdict(context: Context, raw: String?, now: Long, trust: Trust): Verdict {
        val key = NumberNormalizer.key(raw)
        val automatic = !AppPrefs.isPaused(context, now)
        if (key == null) {
            // No usable number: a call without any number, or a short service code (112, *100#, ...).
            val hidden = raw.isNullOrBlank()
            return if (hidden && automatic && allowListActive(context, now) && AppPrefs.blockHidden(context)) Verdict.HIDDEN_NUMBER else Verdict.ALLOW
        }
        if (AppPrefs.isBlocked(context, raw)) return Verdict.BLOCKLISTED // the user's own list wins over a contact
        if (!automatic) return Verdict.ALLOW
        val allowList = allowListActive(context, now)
        val byPrefix = AppPrefs.blockedPrefixes(context).any { AppPrefs.entryMatches(it, key) }
        if (!allowList && !byPrefix) return Verdict.ALLOW
        if (!hasContactsPermission(context)) return Verdict.ALLOW
        if (trust.of(key)) return Verdict.ALLOW
        return when {
            byPrefix -> Verdict.PREFIX
            else -> Verdict.NOT_IN_CONTACTS
        }
    }

    fun isBlocked(context: Context, raw: String?): Boolean = verdict(context, raw) != Verdict.ALLOW

    /** What the screening service does for a verdict: let the call ring, turn it away, or only silence it. */
    enum class Disposition { ALLOW, REJECT, SILENCE }

    fun disposition(context: Context, verdict: Verdict): Disposition = when {
        verdict == Verdict.ALLOW -> Disposition.ALLOW
        AppPrefs.ruleAction(context, verdict) == RuleAction.SILENCE -> Disposition.SILENCE
        else -> Disposition.REJECT
    }

    /** True when the call would be turned away (a silenced call still shows on screen, so it keeps its card). */
    fun shouldReject(context: Context, raw: String?): Boolean = disposition(context, verdict(context, raw)) == Disposition.REJECT

    /** The phone does not ring, but the call stays visible and ends up in the missed calls. */
    fun silenceResponse(): CallScreeningService.CallResponse =
        CallScreeningService.CallResponse.Builder().setSilenceCall(true).build()

    /**
     * The full decision for an incoming call: [verdict], then - only if that lets it through and the rating rule is
     * on - a lookup of the number, waited for at most [timeoutMs] and never past [budgetMs] counted from the start of
     * this call (a screening service must answer within five seconds, and the phone book may already have used some).
     * Blocking; call it off the main thread.
     */
    fun screen(
        context: Context,
        raw: String?,
        now: Long = System.currentTimeMillis(),
        timeoutMs: Long = LOOKUP_TIMEOUT_MS,
        lookup: (String) -> LookupOutcome = LookupClient::lookup,
        budgetMs: Long = SCREEN_BUDGET_MS,
    ): Decision {
        val begun = System.nanoTime()
        val trust = Trust(context, raw)
        val verdict = verdict(context, raw, now, trust)
        if (verdict != Verdict.ALLOW) return Decision(verdict)
        val key = NumberNormalizer.key(raw) ?: return Decision(Verdict.ALLOW)
        if (!AppPrefs.autoBlockDangerous(context) || AppPrefs.isPaused(context, now)) return Decision(Verdict.ALLOW)
        if (!hasContactsPermission(context) || trust.of(key)) return Decision(Verdict.ALLOW)
        // Seen on this phone before and rated dangerous: no need to ask the site (faster, works offline, one request less).
        knownDanger(context, key, now)?.let { return Decision(Verdict.DANGEROUS_RATING, null, 0, it) }

        val left = budgetMs - (System.nanoTime() - begun) / 1_000_000
        if (left < MIN_LOOKUP_WAIT_MS) return Decision(Verdict.ALLOW) // the local checks took the time: let it ring
        val started = System.nanoTime()
        val outcome = lookupWithin(raw.orEmpty(), minOf(timeoutMs, left), lookup) ?: return Decision(Verdict.ALLOW) // too slow: let it ring
        val ms = (System.nanoTime() - started) / 1_000_000
        val info = (outcome as? LookupOutcome.Found)?.info
        val dangerous = info != null && info.ratingCount >= AppPrefs.AUTO_BLOCK_MIN_RATINGS && info.percent >= AppPrefs.autoBlockThreshold(context)
        return Decision(if (dangerous) Verdict.DANGEROUS_RATING else Verdict.ALLOW, outcome, ms)
    }

    /**
     * The latest rated verdict this phone holds for [key] (the history), if it is recent and at or above the user's
     * threshold with enough ratings - the same bar the live rule applies.
     */
    fun knownDanger(context: Context, key: String, now: Long): HistoryEntry? {
        val latest = HistoryStore.list(context).asSequence()
            .filter { it.number == key && it.kind == HistoryEntry.Kind.FOUND && it.ratings > 0 && it.ratedAt in 1L..now }
            .maxByOrNull { it.ratedAt } ?: return null
        val fresh = latest.ratedAt >= now - HISTORY_VERDICT_MAX_AGE_DAYS * 86_400_000L
        return latest.takeIf { fresh && it.ratings >= AppPrefs.AUTO_BLOCK_MIN_RATINGS && it.percent >= AppPrefs.autoBlockThreshold(context) }
    }

    /**
     * The lookup keeps running after a timeout, so its answer still lands in the cache for the call card; the card's own
     * lookup joins this request instead of sending another one (see [LookupClient.lookup]).
     */
    private fun lookupWithin(raw: String, timeoutMs: Long, lookup: (String) -> LookupOutcome): LookupOutcome? {
        val future = lookups.submit<LookupOutcome> { lookup(raw) }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            null
        } catch (_: ExecutionException) {
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }
    }

    /** True while this app holds the "caller ID & spam app" role, i.e. its rejections really happen. */
    fun isScreening(context: Context): Boolean {
        val roles = context.getSystemService(RoleManager::class.java) ?: return false
        return roles.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && roles.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
    }

    /** Turn the call away before it rings, without a notification; it still appears in the system call log. */
    fun rejectResponse(): CallScreeningService.CallResponse =
        CallScreeningService.CallResponse.Builder()
            .setDisallowCall(true)
            .setRejectCall(true)
            .setSkipNotification(true)
            .build()

    fun allowResponse(): CallScreeningService.CallResponse = CallScreeningService.CallResponse.Builder().build()

    /** How long the screening service may wait for the site before letting the call through. */
    const val LOOKUP_TIMEOUT_MS = 3_000L

    /** The whole decision (phone book, call log, site) must fit in this; the system allows five seconds. */
    const val SCREEN_BUDGET_MS = 3_800L

    /** Waiting less than this for the site makes no sense: it is skipped and the call rings. */
    private const val MIN_LOOKUP_WAIT_MS = 300L

    /** The screening service answers "allow" by itself at this point if the decision is still not made. */
    const val ANSWER_DEADLINE_MS = 4_300L

    /** A rating remembered in the history is trusted for this long. */
    const val HISTORY_VERDICT_MAX_AGE_DAYS = 30
}
