package ua.antispam.whocalls

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.util.concurrent.Executors

/**
 * Process-wide coordinator for one incoming call at a time. Two independent sources report
 * the same call (the call-screening service and the PHONE_STATE broadcast); duplicates are
 * folded here. All state is touched on the main thread only; history writes go through one
 * single-thread executor so they stay in order.
 */
object CallMonitor {
    private const val TEST_KEY = "test"
    private const val HIDDEN_KEY = "hidden"

    private const val HIDDEN_NUMBER_WAIT_MS = 1_500L
    private const val REJECTED_MEMORY_MS = 20_000L

    // Safety net for when no "ringing stopped" event can arrive (e.g. only the caller-ID role is granted,
    // which reports the call but not its end): a phone does not ring this long.
    private const val MAX_RING_MS = 60_000L
    private const val KEEP_DEMO_MS = 60_000L
    private const val BROADCAST_BUDGET_MS = 8_000L

    // How long the phone may take to write a missed call into its log, and how far that row may be dated before the first report.
    private const val CALL_LOG_DELAY_MS = 3_000L
    private const val CALL_LOG_LEAD_MS = 5_000L

    private class Once(private val block: () -> Unit) {
        private var called = false
        operator fun invoke() {
            if (!called) {
                called = true
                block()
            }
        }
    }

    /** One incoming call from first ring to hang-up. */
    private class Call(val key: String, val raw: String?, val startedAt: Long, val isTest: Boolean = false, val waiting: Boolean = false) {
        var screenedAt: Long? = null
        var ringingExpired = false
        var answered = false
        var ended = false

        /** A [waiting] call that has stopped ringing: the call log decides whether it was answered (see [settleWaiting]). */
        var settling = false
        var entry: HistoryEntry? = null
        var notified = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2)
    private val historyIo = Executors.newSingleThreadExecutor()

    // CallOverlay only holds the application context, so keeping it in a static is not a leak.
    @SuppressLint("StaticFieldLeak")
    private var overlay: CallOverlay? = null
    private var appContext: Context? = null
    private var call: Call? = null

    /** A conversation is going on, so a call that rings now is a second, waiting one. */
    private var offHook = false
    private var hiddenTimer: Runnable? = null
    private var expiryTimer: Runnable? = null

    /**
     * A call is ringing. [raw] is null/blank when the number is hidden. [done] is invoked once the
     * work for this event is finished (or abandoned) - used to release a pending broadcast.
     */
    fun onRinging(context: Context, raw: String?, source: String = Diagnostics.SOURCE_PHONE, screenedAt: Long? = null, done: () -> Unit = {}) {
        val finish = Once(done)
        main.postDelayed({ finish() }, BROADCAST_BUDGET_MS)
        main.post {
            val app = context.applicationContext
            appContext = app
            val key = NumberNormalizer.key(raw)
            val previous = call
            // Telecom identifies each call by its creation time, even when no phone-state permission supplies IDLE.
            val newCall = if (screenedAt != null && previous?.screenedAt != null) {
                previous.screenedAt != screenedAt
            } else {
                previous?.ringingExpired == true || previous?.settling == true
            }
            if (previous?.isTest == true || newCall) {
                cancelHiddenTimer()
                call = null
                dismissNow()
            }
            if (screenedAt != null) call?.screenedAt = screenedAt
            when {
                // Blocked numbers are turned away by the screening service; no card, no lookup, even if the
                // phone-state broadcast still reports the call. Without the caller-ID role the call really rings.
                key != null && (wasRejected(key) || (AppPrefs.isBlocked(app, raw) && CallPolicy.isScreening(app))) -> finish()
                key == null && raw.isNullOrBlank() -> scheduleHiddenNumber(app, finish, screenedAt)
                key == null -> finish() // short service code: nothing to look up
                key == call?.key -> finish() // same call reported by the second source
                else -> startCall(app, key, raw!!, finish, source, screenedAt)
            }
        }
    }

    /**
     * The screening service turned a call away: a history entry is kept, and - unless switched off in the settings -
     * a notification says which number was blocked and why. [outcome] is the site's answer when the rating rule had to
     * look the number up (the entry then carries its level); otherwise nothing is looked up.
     */
    internal fun onBlocked(
        context: Context,
        raw: String?,
        reason: CallPolicy.Verdict = CallPolicy.Verdict.BLOCKLISTED,
        outcome: LookupOutcome? = null,
        lookupMs: Long = 0,
        known: HistoryEntry? = null,
    ) {
        val key = NumberNormalizer.key(raw)
        if (key == null && reason != CallPolicy.Verdict.HIDDEN_NUMBER) return
        val app = context.applicationContext
        markRejected(key ?: HIDDEN_KEY)
        StatsStore.record(app, reason, false, key.orEmpty())
        Diagnostics.record(app, Diagnostics.kindFor(reason), Diagnostics.SOURCE_SERVICE, key.orEmpty(), when {
            outcome is LookupOutcome.Found -> "${outcome.info.percent}% · ${outcome.info.ratingCount}"
            known != null -> "${known.percent}% · ${known.ratings} (from history)"
            else -> ""
        }, lookupMs)
        historyIo.execute {
            val now = System.currentTimeMillis()
            val entry = when {
                key == null -> HistoryEntry.hiddenBlocked(now)
                outcome != null -> HistoryEntry.create(now, key, outcome, answered = false).copy(blocked = true)
                known != null -> known.copy(id = HistoryStore.nextId(), time = now, answered = false, blocked = true) // what the history already knew
                else -> HistoryEntry.autoBlocked(now, key)
            }
            HistoryStore.add(app, entry)
            if (AppPrefs.blockedNotifications(app)) MissedCallNotifier.postBlocked(app, entry, reason)
        }
    }

    /**
     * The screening service silenced a call (the user chose "silence" for the rule that caught it): the phone does not ring,
     * but the call is handled like any other - card, lookup, history and a missed-call notification - and the rule that
     * caught it is noted in the statistics and the diagnostics.
     */
    internal fun onSilenced(
        context: Context,
        raw: String?,
        reason: CallPolicy.Verdict,
        outcome: LookupOutcome? = null,
        lookupMs: Long = 0,
        screenedAt: Long? = null,
    ) {
        val app = context.applicationContext
        val key = NumberNormalizer.key(raw)
        StatsStore.record(app, reason, true, key.orEmpty())
        Diagnostics.record(app, Diagnostics.kindFor(reason), Diagnostics.SOURCE_SERVICE, key.orEmpty(), "silenced", lookupMs)
        outcome?.let {
            val (kind, detail) = Diagnostics.lookupEvent(it)
            Diagnostics.record(app, kind, Diagnostics.SOURCE_SERVICE, key.orEmpty(), detail, lookupMs)
        }
        onRinging(app, raw, source = Diagnostics.SOURCE_SERVICE, screenedAt = screenedAt)
    }

    // Numbers the screening service has just turned away: the phone-state broadcast may still report them ringing.
    private val rejected = HashMap<String, Long>()

    private fun markRejected(key: String) {
        synchronized(rejected) {
            val now = System.currentTimeMillis()
            rejected.entries.removeAll { now - it.value > REJECTED_MEMORY_MS }
            rejected[key] = now
        }
    }

    private fun wasRejected(key: String): Boolean = synchronized(rejected) {
        rejected[key]?.let { System.currentTimeMillis() - it <= REJECTED_MEMORY_MS } ?: false
    }

    /** Call was picked up: it has stopped ringing, so the card goes away at once. */
    fun onOffHook(context: Context) {
        main.post {
            val app = context.applicationContext
            appContext = app
            offHook = true
            cancelHiddenTimer() // a numberless ring may still be waiting to become a hidden-number card
            val c = call ?: return@post
            if (c.isTest) return@post
            dismissNow()
            if (c.waiting) settleWaiting(app, c) else markAnswered(app, c)
        }
    }

    private fun markAnswered(app: Context, c: Call) {
        c.answered = true
        c.entry?.let { e -> historyIo.execute { HistoryStore.markAnswered(app, e.id) } }
    }

    /**
     * A second call during a conversation has stopped ringing. The phone reports "off hook" either way - picked up, declined or
     * given up - so its log is asked: it has a missed or declined row for a call nobody took, and nothing yet for one that was
     * just picked up. Without access to the log the call counts as answered.
     */
    private fun settleWaiting(app: Context, c: Call) {
        if (c.settling) return // the broadcast can arrive twice
        c.settling = true
        main.postDelayed({
            pool.execute {
                val unanswered = CallLogReader.read(app, c.startedAt - CALL_LOG_LEAD_MS).any { !it.answered && (it.key ?: HIDDEN_KEY) == c.key }
                main.post {
                    if (unanswered) {
                        c.ended = true
                        maybeNotify(c)
                    } else {
                        markAnswered(app, c)
                    }
                }
            }
        }, CALL_LOG_DELAY_MS)
    }

    /**
     * Call ended (hung up, declined or missed): the card goes away at once. A call nobody answered
     * leaves a notification and a history entry that say who it was.
     */
    fun onIdle() {
        main.post {
            offHook = false
            val c = call
            if (c?.isTest == true) return@post // a real call ending must not remove a demo card
            cancelHiddenTimer()
            cancel(expiryTimer)
            expiryTimer = null
            call = null
            dismissNow()
            if (c != null && !c.settling) {
                c.ended = true
                maybeNotify(c)
            }
        }
    }

    /**
     * Shows [state] as the on-call card for a minute without any real call (the demo screen).
     * [expanded] forces the unfolded / folded look. Returns false if the overlay permission is missing.
     */
    fun showDemo(context: Context, state: CardState, expanded: Boolean?): Boolean {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return false
        main.post {
            appContext = app
            cancelHiddenTimer()
            dismissNow() // a fresh card, so the folded / unfolded choice applies
            beginCall(Call(TEST_KEY, null, System.currentTimeMillis(), isTest = true), KEEP_DEMO_MS)
            showCard(app, state, expanded)
        }
        return true
    }

    /** Applies opacity and position changes from the settings to a card that is already on screen. */
    fun refreshAppearance(context: Context) {
        val app = context.applicationContext
        main.post {
            overlay?.setOpacity(AppPrefs.opacityPercent(app))
            overlay?.applyPosition()
        }
    }

    private fun scheduleHiddenNumber(app: Context, finish: Once, screenedAt: Long?) {
        if (call != null) {
            finish()
            return
        }
        val c = Call(HIDDEN_KEY, null, System.currentTimeMillis(), waiting = offHook).apply { this.screenedAt = screenedAt }
        beginCall(c)
        val timer = Runnable {
            // The screening service has just turned this hidden call away: no card.
            hiddenTimer = null
            val turnedAway = wasRejected(HIDDEN_KEY)
            if (call === c && turnedAway) call = null
            if (call === c) {
                val entry = HistoryEntry.hidden(c.startedAt)
                c.entry = entry
                historyIo.execute { HistoryStore.add(app, entry) }
                showCard(app, CardState.Hidden)
            }
            finish()
        }
        hiddenTimer = timer
        main.postDelayed(timer, HIDDEN_NUMBER_WAIT_MS)
    }

    private fun startCall(app: Context, key: String, raw: String, finish: Once, source: String, screenedAt: Long?) {
        cancelHiddenTimer()
        // Replace a provisional hidden-number card (or a previous call's card) before checking contacts.
        // Otherwise the early "ignore" return leaves that old popup visible for the saved contact.
        val previous = call
        if (previous?.key == HIDDEN_KEY) {
            previous.entry?.let { entry -> historyIo.execute { HistoryStore.remove(app, entry.id) } }
        }
        dismissNow()
        val c = Call(key, raw, System.currentTimeMillis(), waiting = offHook).apply { this.screenedAt = screenedAt }
        beginCall(c)
        val pretty = NumberNormalizer.pretty(raw)
        pool.execute {
            // A call an automatic rule rejects never reaches the phone: no card, no lookup (only if this app really screens).
            if (CallPolicy.isScreening(app) && CallPolicy.shouldReject(app, raw)) {
                main.post {
                    if (call === c) {
                        call = null
                        dismissNow()
                    }
                    finish()
                }
                return@execute
            }
            Diagnostics.record(app, Diagnostics.Kind.RINGING, source, key)
            // Phone-book contacts and numbers on the ignore list are never sent to the website, logged or notified.
            if (AppPrefs.shouldIgnore(app, raw)) {
                Diagnostics.record(app, Diagnostics.Kind.IGNORED, source, key)
                main.post { finish() }
                return@execute
            }
            main.post { if (stillRinging(c)) showCard(app, CardState.Loading(pretty)) }
            // The lookup runs even if the card cannot be shown: the result still lands in the history.
            val cached = LookupClient.isCached(raw)
            val started = System.nanoTime()
            val outcome = LookupClient.lookup(raw)
            if (!cached) {
                val (kind, detail) = Diagnostics.lookupEvent(outcome)
                Diagnostics.record(app, kind, source, key, detail, (System.nanoTime() - started) / 1_000_000)
            }
            main.post {
                val entry = HistoryEntry.create(c.startedAt, key, outcome, answered = c.answered)
                c.entry = entry
                historyIo.execute { HistoryStore.add(app, entry) }
                if (stillRinging(c)) overlay?.render(CardState.Done(pretty, outcome))
                maybeNotify(c) // the call may already be over: the result arrived late
                finish()
            }
        }
    }

    /** Posts the missed-call notification once both facts are known: the call went unanswered and we know who it was. */
    private fun maybeNotify(c: Call) {
        val app = appContext ?: return
        val entry = c.entry ?: return
        if (c.isTest || !c.ended || c.answered || c.notified) return
        if (!AppPrefs.missedNotifications(app)) return
        c.notified = true
        // How many times this number has called (the entry itself may not be written yet, so it is counted separately).
        val calls = HistoryStore.list(app).count { it.number == entry.number && it.id != entry.id } + 1
        MissedCallNotifier.post(app, entry, calls)
    }

    private fun retry() {
        val c = call ?: return
        val raw = c.raw ?: return
        overlay?.render(CardState.Loading(NumberNormalizer.pretty(raw)))
        val pretty = NumberNormalizer.pretty(raw)
        pool.execute {
            val outcome = LookupClient.lookup(raw)
            main.post {
                if (stillRinging(c)) overlay?.render(CardState.Done(pretty, outcome))
                val app = appContext
                val entry = c.entry
                if (app != null && entry != null) {
                    c.entry = entry.withOutcome(outcome)
                    historyIo.execute { HistoryStore.updateOutcome(app, entry.id, outcome) }
                }
            }
        }
    }

    private fun stillRinging(c: Call) = call === c && !c.answered && !c.settling && !c.ringingExpired

    private fun beginCall(c: Call, lifetimeMs: Long = MAX_RING_MS) {
        cancel(expiryTimer)
        call = c
        val timer = Runnable {
            expiryTimer = null
            if (call === c) {
                // Keep the call for a late IDLE/OFFHOOK or another Telecom report with the same ID.
                c.ringingExpired = true
                if (c.isTest) call = null
                dismissNow()
            }
        }
        expiryTimer = timer
        main.postDelayed(timer, lifetimeMs)
    }

    private fun showCard(app: Context, state: CardState, expanded: Boolean? = null): Boolean {
        overlay?.let { return it.show(state, expanded) }
        val created = CallOverlay(
            app = app,
            onClose = { dismissNow() },
            onRetry = { retry() },
            onOpenSite = { url -> openUrl(app, url) },
            // A real call only: the demo card has nobody to block.
            onBlock = if (call?.isTest == true) null else ({ blockCurrentNumber(app) }),
        )
        if (!created.show(state, expanded)) return false
        overlay = created
        return true
    }

    /** The "Block" button of the on-call card: the caller goes on the blocklist (the next call is rejected). */
    private fun blockCurrentNumber(app: Context) {
        val c = call ?: return
        if (c.isTest || c.key == HIDDEN_KEY) return
        AppPrefs.addBlockedNumber(app, c.key)
        val localized = AppConfig.wrap(app)
        val message = if (CallPolicy.isScreening(app)) R.string.toast_blocked else R.string.toast_blocked_need_role
        android.widget.Toast.makeText(localized, localized.getString(message), android.widget.Toast.LENGTH_LONG).show()
    }

    private fun dismissNow() {
        overlay?.dismiss()
        overlay = null
    }

    private fun cancel(r: Runnable?) {
        if (r != null) main.removeCallbacks(r)
    }

    private fun cancelHiddenTimer() {
        cancel(hiddenTimer)
        hiddenTimer = null
    }

    internal fun openUrl(app: Context, url: String) {
        try {
            app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            // No browser installed.
        }
    }
}
