package ua.antispam.whocalls

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.util.TimeZone

/**
 * Reads the phone's call log (incoming, missed and declined calls) and looks up each distinct number on the
 * site, so calls that were never checked live get a danger level too. Hidden numbers are skipped; the user chooses
 * whether phone-book contacts and the personal exceptions list are left out (both off = every number).
 *
 * This is a batch of lookups, so it is kept gentle: only on the user's tap, at most [MAX_LOOKUPS] numbers per run,
 * a random pause of at least five seconds before each request (the user picks the range), and it stops at the first
 * sign of trouble; a ban or a rate limit from the site switches it off for a day or an hour. A scan can be stopped at
 * any time and continued; results can be added to the call history (numbers, times and levels only).
 */
class ScanActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var worker: Thread? = null
    @Volatile private var cancelled = false

    /**
     * Bumped whenever a worker's answers stop being wanted (the screen closes, a new run starts). A blocking request
     * does not end on an interrupt, so a worker checks this - and [cancelled] - before it touches the screen or saves.
     */
    @Volatile private var generation = 0

    /**
     * [checkedAt] is when the site answered. [complete] is false for a result restored from the saved scan: its summary is
     * known, its comments are not.
     */
    private class Result(
        val target: CallLogScan.Target,
        val outcome: LookupOutcome,
        val checkedAt: Long = System.currentTimeMillis(),
        val complete: Boolean = true,
    )

    // Screen state; touched on the main thread only.
    private val results = ArrayList<Result>()
    private var targets: List<CallLogScan.Target> = emptyList()
    private var nextIndex = 0
    private var skippedByFilter = 0
    private var running = false
    private var finishedOnce = false
    private var failureNote: String? = null

    /** When the saved scan on screen was made; 0 for a scan run in this session. */
    private var restoredAt = 0L
    private var detailToken = 0

    private lateinit var allHint: TextView
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var summaryText: TextView
    private lateinit var actions: LinearLayout
    private lateinit var resultsBox: LinearLayout

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppConfig.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(topBar(R.string.scan_title), MATCH_PARENT, WRAP_CONTENT)
        root.addView(label(getString(R.string.scan_intro, MAX_LOOKUPS), 13.5f, R.color.text_secondary), lp(top = 14))

        root.addView(buildOptions(), lp(top = 16))

        statusText = label("", 13.5f, R.color.text_primary, bold = true)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            progressTintList = ColorStateList.valueOf(color(R.color.primary))
            progressBackgroundTintList = ColorStateList.valueOf(withAlpha(color(R.color.text_secondary), 0x40))
            visibility = View.GONE
        }
        summaryText = label("", 13f, R.color.text_secondary)
        actions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        resultsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        root.addView(actions, lp(top = 14))
        root.addView(statusText, lp(top = 14))
        root.addView(progress, LinearLayout.LayoutParams(MATCH_PARENT, dp(8)).apply { topMargin = dp(8) })
        root.addView(summaryText, lp(top = 8))
        root.addView(resultsBox, lp(top = 8))
        root.addView(label(getString(R.string.scan_limit_note, MAX_LOOKUPS), 12f, R.color.text_secondary), lp(top = 20))

        setContentView(scrollScreen(root))
        restoreSaved()
        refreshUi()
    }

    // ---- the saved scan --------------------------------------------------------------------

    /** Shows the last scan again (until the next scan replaces it). A stored scan that was cut short offers to go on. */
    private fun restoreSaved() {
        val saved = ScanStore.load(this) ?: return
        targets = saved.targets
        results += saved.outcomes.mapIndexed { i, outcome ->
            val hasComments = outcome is LookupOutcome.Found && outcome.info.ratingCount > 0
            Result(saved.targets[i], outcome, saved.savedAt, complete = !hasComments) // comments are not stored: fetched when a card is opened
        }
        nextIndex = results.size
        skippedByFilter = saved.skipped
        restoredAt = saved.savedAt
        finishedOnce = true
        cancelled = results.size < targets.size // shown as "Stopped: checked N of M"
    }

    /**
     * Keeps what is on screen for next time. Written in the background; the last write wins. A restored scan keeps its date
     * when one of its numbers is refreshed or more are checked: most of its ratings are still that old.
     */
    private fun persist() {
        val savedAt = if (restoredAt > 0L) restoredAt else System.currentTimeMillis()
        ScanStore.saveAsync(this, ScanStore.Saved(savedAt, targets, results.map { it.outcome }, skippedByFilter))
    }

    private fun clearResults() {
        results.clear()
        targets = emptyList()
        nextIndex = 0
        skippedByFilter = 0
        finishedOnce = false
        failureNote = null
        restoredAt = 0L
        ScanStore.clearAsync(this)
        refreshUi()
    }

    override fun onDestroy() {
        cancelled = true
        generation++
        worker?.interrupt()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) startScan()
    }

    // ---- options ---------------------------------------------------------------------------

    private fun buildOptions(): LinearLayout {
        val box = section()
        box.addView(centeredTitle(getString(R.string.scan_period_title)))
        box.addView(
            segmentedRow(
                listOf(7, 30, 90).map { it.toString() to getString(R.string.scan_days, it) },
                AppPrefs.scanDays(this).toString(),
            ) { AppPrefs.setScanDays(this, it.toInt()) },
            lp(top = 10),
        )

        box.addView(divider(topMarginDp = 18))
        box.addView(label(getString(R.string.scan_filter_title), 14.5f, R.color.text_primary, bold = true), lp(top = 16))
        allHint = label(getString(R.string.scan_all_hint), 12.5f, R.color.primary)
        box.addView(
            switchRowText(
                getString(R.string.ignore_contacts_title), getString(R.string.scan_skip_contacts_desc),
                AppPrefs.scanSkipContacts(this),
            ) {
                AppPrefs.setScanSkipContacts(this, it)
                refreshAllHint()
            },
            lp(top = 12),
        )
        box.addView(
            switchRowText(
                getString(R.string.scan_skip_filter_title),
                getString(R.string.scan_skip_filter_desc, AppPrefs.ignoredNumbers(this).size),
                AppPrefs.scanSkipFilter(this),
            ) {
                AppPrefs.setScanSkipFilter(this, it)
                refreshAllHint()
            },
            lp(top = 14),
        )
        box.addView(allHint, lp(top = 12))
        refreshAllHint()

        box.addView(divider(topMarginDp = 18))
        box.addView(centeredTitle(getString(R.string.scan_pause_title)), lp(top = 16))
        box.addView(
            segmentedRow(
                AppPrefs.SCAN_PAUSE_OPTIONS.map { it.toString() to getString(R.string.scan_pause_option, it, it * 2) },
                AppPrefs.scanPauseSec(this).toString(),
            ) { AppPrefs.setScanPauseSec(this, it.toInt()) },
            lp(top = 10),
        )
        box.addView(label(getString(R.string.scan_pause_desc), 12.5f, R.color.text_secondary), lp(top = 10))
        return box
    }

    /** With both filters off the scan checks every number in the log - say so. */
    private fun refreshAllHint() {
        allHint.visibility = if (!AppPrefs.scanSkipContacts(this) && !AppPrefs.scanSkipFilter(this)) View.VISIBLE else View.GONE
    }

    // ---- scan ------------------------------------------------------------------------------

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** True (and says so) while the scan is off because the site banned or rate-limited the requests. */
    private fun refuseWhileTurnedAway(): Boolean {
        val until = AppPrefs.scanBlockedUntil(this)
        if (until <= System.currentTimeMillis()) return false
        val text = android.text.format.DateUtils.formatDateTime(
            this, until, android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME,
        )
        toast(getString(R.string.scan_turned_away, text))
        return true
    }

    private fun startScan() {
        if (running) return
        if (refuseWhileTurnedAway()) return
        if (!CallLogReader.hasPermission(this)) {
            toast(R.string.scan_need_log_permission)
            requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), REQ_PERMS)
            return
        }
        // Without the Contacts permission "ignore the phone book" cannot work, and contacts would be looked up.
        if (AppPrefs.scanSkipContacts(this) && !granted(Manifest.permission.READ_CONTACTS)) {
            toast(R.string.scan_need_contacts_permission)
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQ_PERMS)
            return
        }

        // A new scan replaces the saved one - the old results are only given up once this one starts.
        results.clear()
        targets = emptyList()
        nextIndex = 0
        skippedByFilter = 0
        finishedOnce = false
        failureNote = null
        restoredAt = 0L
        running = true
        cancelled = false
        persist()
        refreshUi()

        val app = applicationContext
        val days = AppPrefs.scanDays(app)
        val skipContacts = AppPrefs.scanSkipContacts(app)
        val skipFilter = AppPrefs.scanSkipFilter(app)
        val gen = ++generation
        worker = Thread {
            val calls = CallLogReader.read(app, System.currentTimeMillis() - days * DAY_MS)
            val grouped = CallLogScan.group(calls)
            val filtered = CallLogScan.filter(grouped, AppPrefs.ignoredNumbers(app).toSet(), skipFilter, skipContacts) { t ->
                Contacts.membership(app, t.raw) != Contacts.Membership.NOT_SAVED
            }
            main.post {
                if (gen != generation || isDestroyed) return@post
                targets = filtered
                skippedByFilter = grouped.size - filtered.size
                if (cancelled || filtered.isEmpty()) {
                    running = false
                    finishedOnce = true
                    refreshUi()
                } else if (!runBatch()) {
                    running = false // the site turned the app away (a live call) while the log was being read
                    finishedOnce = true
                    cancelled = true
                    refreshUi()
                }
            }
        }.also { it.start() }
    }

    /**
     * Checks the next [MAX_LOOKUPS] numbers with a random pause of [AppPrefs.scanPauseSec] to twice that before each real
     * request; stops early on any failure. A ban or a rate limit from the site also switches the scan off for a while.
     * Returns false when nothing was started for that reason.
     */
    private fun runBatch(): Boolean {
        if (refuseWhileTurnedAway()) return false
        val pauseSec = AppPrefs.scanPauseSec(this)
        val batch = targets.subList(nextIndex, minOf(nextIndex + MAX_LOOKUPS, targets.size)).toList()
        running = true
        cancelled = false
        refreshUi()
        val gen = ++generation
        worker = Thread {
            var trouble: LookupOutcome.Failure? = null
            try {
                for ((i, target) in batch.withIndex()) {
                    if (cancelled) break
                    if (i > 0 && !LookupClient.isCached(target.raw)) Thread.sleep(AppPrefs.nextScanPauseMs(pauseSec))
                    if (cancelled) break
                    val outcome = LookupClient.lookup(target.raw)
                    if (cancelled || gen != generation) break // stopped while waiting for the site: the answer is dropped
                    if (outcome is LookupOutcome.Failure) {
                        trouble = outcome
                        turnedAwayFor(outcome)?.let { AppPrefs.setScanBlockedUntil(applicationContext, System.currentTimeMillis() + it) }
                        break
                    }
                    main.post {
                        if (gen != generation || isDestroyed || cancelled) return@post
                        results += Result(target, outcome)
                        nextIndex++
                        persist()
                        refreshUi()
                    }
                }
            } catch (_: InterruptedException) {
                // Screen closed or stop pressed while waiting.
            }
            main.post {
                if (gen != generation || isDestroyed) return@post
                running = false
                finishedOnce = true
                failureNote = trouble?.let { failureText(it) }
                refreshUi()
            }
        }.also { it.start() }
        return true
    }

    /**
     * The card with the comments for a checked number, straight from the scan's own answer (no new request), and
     * what can be done with the number: find it in the call log, block it, or add it to the exceptions.
     */
    private fun showDetails(result: Result) {
        val key = result.target.key
        val pretty = NumberNormalizer.pretty(key)
        val actions = listOf(
            DialogAction(R.string.action_call_log) { openCallLog(key) },
            DialogAction(R.string.history_add_exception, dismiss = true) {
                toast(if (AppPrefs.addIgnoredNumber(this, key)) R.string.toast_exception_added else R.string.toast_ignore_duplicate)
            },
        )
        if (result.complete) {
            showCardDialog(CardState.Done(pretty, result.outcome), actions, blockNumber = key)
            return
        }

        // A result from the saved scan keeps no comments: fetch them now (one request, on the user's tap).
        var reload: () -> Unit = {}
        val dialog = showCardDialog(CardState.Loading(pretty), actions, onRetry = { reload() }, blockNumber = key)
        dialog.dialog.setOnDismissListener { detailToken++ }
        reload = {
            val token = ++detailToken
            dialog.render(CardState.Loading(pretty))
            Thread {
                val outcome = LookupClient.lookup(result.target.raw)
                main.post {
                    if (isDestroyed) return@post
                    if (outcome !is LookupOutcome.Failure) {
                        // The fresh answer replaces the stored summary (it may have new ratings) for this and later taps.
                        val i = results.indexOf(result)
                        if (i >= 0) {
                            results[i] = Result(result.target, outcome)
                            persist()
                            refreshUi()
                        }
                    }
                    if (token == detailToken) dialog.render(CardState.Done(pretty, outcome))
                }
            }.start()
        }
        reload()
    }

    /**
     * Android has no public way to open the call log focused on one number, so open the log and put the number on
     * the clipboard, ready to paste into the log's search box.
     */
    private fun openCallLog(key: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("number", "+$key"))
        toast(R.string.toast_call_log_copied)
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setType(CallLog.Calls.CONTENT_TYPE))
        } catch (_: ActivityNotFoundException) {
            openOrSay(Intent(Intent.ACTION_DIAL, Uri.parse("tel:+$key")))
        }
    }

    private fun stopScan() {
        cancelled = true
        worker?.interrupt()
    }

    /** Adds every logged call of the checked numbers to the history (calls already there are skipped). */
    private fun importToHistory() {
        val app = applicationContext
        val snapshot = results.toList()
        Thread {
            val entries = snapshot.flatMap { r ->
                r.target.calls.map { call -> HistoryEntry.create(call.time, r.target.key, r.outcome, call.answered, checkedAt = r.checkedAt) }
            }
            val added = HistoryStore.importNew(app, entries)
            main.post {
                val text = if (added > 0) getString(R.string.scan_imported, added) else getString(R.string.scan_import_none)
                Toast.makeText(this, text, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    /** Fills the screen with a finished scan without running one (used by the screenshot tests). */
    internal fun showFinished(all: List<CallLogScan.Target>, outcomes: List<LookupOutcome>, skipped: Int) {
        results.clear()
        targets = all
        results += outcomes.mapIndexed { i, outcome -> Result(all[i], outcome) }
        nextIndex = outcomes.size
        skippedByFilter = skipped
        restoredAt = 0L
        running = false
        finishedOnce = true
        refreshUi()
    }

    // ---- screen ----------------------------------------------------------------------------

    private fun refreshUi() {
        statusText.text = when {
            running && targets.isEmpty() -> getString(R.string.scan_reading)
            running -> getString(R.string.scan_progress, results.size, targets.size)
            finishedOnce && targets.isEmpty() -> getString(R.string.scan_nothing)
            finishedOnce && failureNote != null -> failureNote
            finishedOnce && cancelled -> getString(R.string.scan_stopped, results.size, targets.size)
            finishedOnce -> resources.getQuantityString(R.plurals.scan_done, results.size, results.size)
            else -> ""
        }
        statusText.visibility = if (statusText.text.isEmpty()) View.GONE else View.VISIBLE
        progress.visibility = if (running && targets.isNotEmpty()) View.VISIBLE else View.GONE
        progress.max = targets.size.coerceAtLeast(1)
        progress.progress = results.size

        summaryText.text = summaryLine()
        summaryText.visibility = if (summaryText.text.isEmpty()) View.GONE else View.VISIBLE

        resultsBox.removeAllViews()
        val now = System.currentTimeMillis()
        for (r in results) {
            val entry = HistoryEntry.create(r.target.last.time, r.target.key, r.outcome, r.target.last.answered, id = 0L, checkedAt = r.checkedAt)
            val extra = getString(R.string.scan_calls_line, r.target.calls.size, r.target.missedCount)
            resultsBox.addView(callRow(entry, now, extra) { showDetails(r) }, lp(top = 10))
        }

        actions.removeAllViews()
        if (running) {
            actions.addView(button(getString(R.string.scan_stop), filled = false) { stopScan() })
        } else {
            actions.addView(button(getString(R.string.scan_start), filled = true) { startScan() })
            val left = targets.size - nextIndex
            if (finishedOnce && left > 0) {
                actions.addView(
                    button(getString(R.string.scan_more, minOf(left, MAX_LOOKUPS)), filled = false) { runBatch() },
                    lp(top = 10),
                )
            }
            if (results.isNotEmpty()) {
                actions.addView(button(getString(R.string.scan_import), filled = false) { importToHistory() }, lp(top = 10))
                actions.addView(button(getString(R.string.scan_clear), filled = false) { clearResults() }, lp(top = 10))
            }
        }
    }

    private fun summaryLine(): String {
        if (results.isEmpty() && skippedByFilter == 0) return ""
        val rated = results.mapNotNull { (it.outcome as? LookupOutcome.Found)?.info?.takeIf { info -> info.ratingCount > 0 } }
        val dangerous = rated.count { it.level == Level.DANGEROUS }
        val annoying = rated.count { it.level == Level.ANNOYING }
        val rest = results.size - dangerous - annoying
        return buildString {
            if (restoredAt > 0L && results.isNotEmpty()) {
                val whenText = HistoryFormat.whenText(
                    System.currentTimeMillis(), restoredAt, TimeZone.getDefault(), getString(R.string.history_today), getString(R.string.history_yesterday),
                )
                append(getString(R.string.scan_saved_note, whenText)).append("\n")
            }
            if (results.isNotEmpty()) append(getString(R.string.scan_summary, dangerous, annoying, rest))
            if (skippedByFilter > 0) {
                if (isNotEmpty()) append("\n")
                append(getString(R.string.scan_skipped_note, skippedByFilter))
            }
            if (results.isNotEmpty()) {
                if (isNotEmpty()) append("\n")
                append(getString(R.string.scan_tap_hint))
            }
        }
    }

    /** How long the scan stays off after [failure], or null when the failure says nothing about the site's will. */
    private fun turnedAwayFor(failure: LookupOutcome.Failure): Long? = when (failure.reason) {
        LookupOutcome.Failure.Reason.BANNED -> AppPrefs.SCAN_OFF_AFTER_BAN_MS
        LookupOutcome.Failure.Reason.RATE_LIMITED -> AppPrefs.SCAN_OFF_AFTER_LIMIT_MS
        else -> null
    }

    private companion object {
        const val REQ_PERMS = 200
        const val MAX_LOOKUPS = 50
        const val DAY_MS = 86_400_000L
    }
}
