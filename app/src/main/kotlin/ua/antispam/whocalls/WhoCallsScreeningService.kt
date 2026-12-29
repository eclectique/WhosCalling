package ua.antispam.whocalls

import android.telecom.Call
import android.telecom.CallScreeningService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Active once the user makes this app the "caller ID & spam app". Every call is allowed straight away and its
 * number is passed on for the lookup - except calls the user asked to block (their own blocklist, or an automatic
 * rule: contacts-only mode, a blocked prefix, or a dangerous rating), which are rejected before they ring and
 * noted in the history. The decision runs on a worker thread because the rating rule may have to ask the site; it
 * is bounded (see [CallPolicy.SCREEN_BUDGET_MS], with a watchdog at [CallPolicy.ANSWER_DEADLINE_MS]) and always ends in
 * exactly one answer to the system, by default "allow".
 */
class WhoCallsScreeningService : CallScreeningService() {
    override fun onScreenCall(callDetails: Call.Details) {
        val incoming = callDetails.callDirection == Call.Details.DIRECTION_INCOMING
        if (!incoming) {
            respondToCall(callDetails, CallPolicy.allowResponse())
            return
        }
        val number = callDetails.handle?.schemeSpecificPart
        val app = applicationContext
        // Exactly one answer per call, and always before the system's five seconds run out: if the decision is still
        // being made (a slow phone book or call log), the watchdog lets the call ring and the late decision is dropped.
        val answered = AtomicBoolean(false)
        fun answer(response: CallScreeningService.CallResponse): Boolean =
            answered.compareAndSet(false, true).also { if (it) respondToCall(callDetails, response) }
        val watchdog = timer.schedule(Runnable {
            if (answer(CallPolicy.allowResponse())) {
                Diagnostics.record(app, Diagnostics.Kind.ALLOWED, Diagnostics.SOURCE_SERVICE, NumberNormalizer.key(number).orEmpty(), "deadline", CallPolicy.ANSWER_DEADLINE_MS)
                CallMonitor.onRinging(app, number, source = Diagnostics.SOURCE_SERVICE, screenedAt = callDetails.creationTimeMillis)
            }
        }, CallPolicy.ANSWER_DEADLINE_MS, TimeUnit.MILLISECONDS)
        workers.execute {
            val decision = try {
                CallPolicy.screen(app, number)
            } catch (_: Exception) {
                CallPolicy.Decision(CallPolicy.Verdict.ALLOW) // never leave a call hanging on our own trouble
            }
            watchdog.cancel(false)
            when (CallPolicy.disposition(app, decision.verdict)) {
                CallPolicy.Disposition.REJECT -> {
                    if (answer(CallPolicy.rejectResponse())) {
                        CallMonitor.onBlocked(app, number, decision.verdict, decision.outcome, decision.lookupMs, decision.known)
                    }
                }
                CallPolicy.Disposition.SILENCE -> {
                    // The phone stays quiet, but the call is still shown, looked up and listed as missed if nobody answers.
                    if (answer(CallPolicy.silenceResponse())) {
                        CallMonitor.onSilenced(app, number, decision.verdict, decision.outcome, decision.lookupMs, callDetails.creationTimeMillis)
                    }
                }
                CallPolicy.Disposition.ALLOW -> {
                    if (answer(CallPolicy.allowResponse())) {
                        decision.outcome?.let { outcome ->
                            // The rating rule already asked the site: keep that in the log too.
                            val (kind, detail) = Diagnostics.lookupEvent(outcome)
                            Diagnostics.record(app, kind, Diagnostics.SOURCE_SERVICE, NumberNormalizer.key(number).orEmpty(), detail, decision.lookupMs)
                        }
                        CallMonitor.onRinging(app, number, source = Diagnostics.SOURCE_SERVICE, screenedAt = callDetails.creationTimeMillis)
                    }
                }
            }
        }
    }

    private companion object {
        val workers = Executors.newCachedThreadPool { r -> Thread(r, "screening").apply { isDaemon = true } }
        val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "screening-deadline").apply { isDaemon = true } }
    }
}
