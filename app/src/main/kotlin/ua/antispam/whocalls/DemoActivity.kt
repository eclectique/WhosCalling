package ua.antispam.whocalls

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Type a number (say, an annoying one): the app asks the site for it - a real request, once per press -
 * and shows the real answer on the card in different situations: phone in use (folded), lock screen (full)
 * and the missed-call notification. Situations that are not data (still loading, not in the database,
 * no connection, hidden number) are re-enacted with the same number and labelled as simulations. Each card
 * can also be shown on top of the real screen, as during a call. No made-up data is ever shown here.
 */
class DemoActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newSingleThreadExecutor()
    private var token = 0

    private lateinit var input: EditText
    private lateinit var sourceNote: TextView
    private lateinit var scenarios: LinearLayout

    private class Scenario(val title: Int, val description: Int, val state: CardState, val expanded: Boolean)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppConfig.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(topBar(R.string.demo_title), MATCH_PARENT, WRAP_CONTENT)
        root.addView(label(getString(R.string.demo_intro), 13.5f, R.color.text_secondary), lp(top = 14))

        val form = section()
        input = editText(getString(R.string.demo_hint))
        input.setText(AppPrefs.demoNumber(this))
        form.addView(input, MATCH_PARENT, WRAP_CONTENT)
        form.addView(button(getString(R.string.demo_show), filled = true) { run() }, lp(top = 12))
        sourceNote = label(getString(R.string.demo_prompt), 12.5f, R.color.text_secondary)
        form.addView(sourceNote, lp(top = 12))
        root.addView(form, lp(top = 16))

        scenarios = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(scenarios, lp(top = 6))
        setContentView(scrollScreen(root))
    }

    /** Asks the site about the entered number (a real, user-initiated request) and shows the answer. */
    private fun run() {
        val raw = input.text.toString().trim()
        if (NumberNormalizer.candidates(raw).isEmpty()) {
            toast(R.string.toast_enter_number)
            return
        }
        hideKeyboard(input)
        AppPrefs.setDemoNumber(this, raw)
        val mine = ++token
        scenarios.removeAllViews()
        sourceNote.text = getString(R.string.demo_loading)
        val pretty = NumberNormalizer.pretty(raw)
        pool.execute {
            val outcome = LookupClient.lookup(raw)
            main.post { if (mine == token && !isFinishing && !isDestroyed) showResult(pretty, outcome) }
        }
    }

    override fun onDestroy() {
        pool.shutdown()
        super.onDestroy()
    }

    /**
     * Builds the screen from what the site really answered. A number with ratings gets the data scenarios;
     * anything else shows the real (unrated / unknown / failed) card, because there is nothing to demonstrate.
     */
    internal fun showResult(number: String, outcome: LookupOutcome) {
        scenarios.removeAllViews()
        val info = (outcome as? LookupOutcome.Found)?.info?.takeIf { it.ratingCount > 0 }
        sourceNote.text = when {
            info != null -> getString(R.string.demo_source_site)
            outcome is LookupOutcome.Found -> getString(R.string.demo_result_no_ratings)
            outcome is LookupOutcome.NotFound -> getString(R.string.demo_result_not_found)
            outcome is LookupOutcome.Failure -> failureText(outcome)
            else -> ""
        }

        if (info != null) {
            val found = CardState.Done(number, outcome)
            scenarios.addView(scenarioBlock(Scenario(R.string.demo_sc_inuse_title, R.string.demo_sc_inuse_desc, found, expanded = false)), lp(top = 14))
            scenarios.addView(scenarioBlock(Scenario(R.string.demo_sc_full_title, R.string.demo_sc_full_desc, found, expanded = true)), lp(top = 14))
            val entry = HistoryEntry.create(
                time = System.currentTimeMillis(),
                number = NumberNormalizer.key(number) ?: "",
                outcome = outcome,
                answered = false,
            )
            scenarios.addView(notificationBlock(entry), lp(top = 14))
        } else {
            scenarios.addView(
                scenarioBlock(Scenario(R.string.demo_real_title, R.string.demo_real_desc, CardState.Done(number, outcome), expanded = true)),
                lp(top = 14),
            )
        }

        scenarios.addView(sectionTitle(R.drawable.ic_play, R.string.demo_simulated_title), lp(top = 28))
        scenarios.addView(label(getString(R.string.demo_simulated_desc), 12.5f, R.color.text_secondary), lp(top = 8))
        val url = NumberNormalizer.candidates(number).firstOrNull()?.let(LookupClient::urlFor)
        val simulated = listOf(
            Scenario(R.string.demo_sc_loading_title, R.string.demo_sc_loading_desc, CardState.Loading(number), expanded = true),
            Scenario(
                R.string.demo_sc_notfound_title, R.string.demo_sc_notfound_desc,
                CardState.Done(number, LookupOutcome.NotFound(url ?: "")), expanded = true,
            ),
            Scenario(
                R.string.demo_sc_error_title, R.string.demo_sc_error_desc,
                CardState.Done(number, LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, url)), expanded = true,
            ),
            Scenario(R.string.demo_sc_hidden_title, R.string.demo_sc_hidden_desc, CardState.Hidden, expanded = true),
        )
        simulated.forEach { scenarios.addView(scenarioBlock(it), lp(top = 12)) }
    }

    private fun scenarioBlock(s: Scenario): View {
        val box = section()
        box.addView(label(getString(s.title), 15.5f, R.color.text_primary, bold = true))
        box.addView(label(getString(s.description), 12.5f, R.color.text_secondary), lp(top = 2))

        val backdrop = callScreenBackdrop(120)
        val card = ResultCardView(
            this, dp(150), onClose = null,
            onRetry = { run() },
            onOpenSite = { url -> CallMonitor.openUrl(applicationContext, url) },
            style = CardStyle.fromPrefs(this),
        ).apply {
            setBackgroundOpacity(AppPrefs.opacityPercent(this@DemoActivity))
            setExpanded(s.expanded)
            render(s.state)
        }
        backdrop.addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        box.addView(backdrop, lp(top = 12))

        box.addView(
            button(getString(R.string.demo_on_screen), filled = false) {
                toast(if (CallMonitor.showDemo(this, s.state, s.expanded)) R.string.toast_demo_shown else R.string.toast_need_overlay)
            },
            lp(top = 12),
        )
        return box
    }

    /** A mock of the shade entry for a missed call, plus a button that posts the real thing. */
    private fun notificationBlock(entry: HistoryEntry): View {
        val box = section()
        box.addView(label(getString(R.string.demo_sc_missed_title), 15.5f, R.color.text_primary, bold = true))
        box.addView(label(getString(R.string.demo_sc_missed_desc), 12.5f, R.color.text_secondary), lp(top = 2))

        val content = MissedCallNotifier.content(this, entry)
        val mock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedRect(color(R.color.surface2), dpF(20f))
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        mock.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_notification)
                setColorFilter(Color.WHITE)
                background = roundedRect(content.color, dpF(12f))
                setPadding(dp(5), dp(5), dp(5), dp(5))
            },
            LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(12) },
        )
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(getString(R.string.demo_notif_app, getString(R.string.app_name)), 12f, R.color.text_secondary))
        texts.addView(label(content.title, 15f, R.color.text_primary, bold = true), lp(top = 2))
        texts.addView(label(content.text, 14f, R.color.text_primary).apply { typeface = Typeface.DEFAULT }, lp(top = 1))
        mock.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        box.addView(mock, lp(top = 12))

        box.addView(
            button(getString(R.string.demo_send_notification), filled = false) {
                if (!MissedCallNotifier.areEnabled(this)) {
                    toast(R.string.toast_notifications_off)
                } else {
                    MissedCallNotifier.post(this, entry.copy(id = HistoryStore.nextId(), time = System.currentTimeMillis()))
                    toast(R.string.toast_notification_sent)
                }
            },
            lp(top = 12),
        )
        return box
    }
}
