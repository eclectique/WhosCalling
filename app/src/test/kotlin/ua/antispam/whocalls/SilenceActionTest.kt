package ua.antispam.whocalls

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** "Silence" instead of "Reject" for the automatic rules. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SilenceActionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val automatic = listOf(
        CallPolicy.Verdict.NOT_IN_CONTACTS, CallPolicy.Verdict.HIDDEN_NUMBER, CallPolicy.Verdict.PREFIX,
        CallPolicy.Verdict.DANGEROUS_RATING,
    )

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        assertTrue("timed out", condition())
    }

    // ---- the setting ---------------------------------------------------------------------------

    @Test
    fun everyAutomaticRuleRejectsByDefault() {
        for (v in automatic) assertEquals(RuleAction.REJECT, AppPrefs.ruleAction(app, v))
    }

    @Test
    fun eachRuleHasItsOwnAction() {
        AppPrefs.setRuleAction(app, CallPolicy.Verdict.PREFIX, RuleAction.SILENCE)
        assertEquals(RuleAction.SILENCE, AppPrefs.ruleAction(app, CallPolicy.Verdict.PREFIX))
        for (v in automatic - CallPolicy.Verdict.PREFIX) assertEquals(RuleAction.REJECT, AppPrefs.ruleAction(app, v))
        AppPrefs.setRuleAction(app, CallPolicy.Verdict.PREFIX, RuleAction.REJECT)
        assertEquals(RuleAction.REJECT, AppPrefs.ruleAction(app, CallPolicy.Verdict.PREFIX))
    }

    @Test
    fun theOwnBlocklistAlwaysRejects() {
        AppPrefs.setRuleAction(app, CallPolicy.Verdict.BLOCKLISTED, RuleAction.SILENCE) // refused
        assertEquals(RuleAction.REJECT, AppPrefs.ruleAction(app, CallPolicy.Verdict.BLOCKLISTED))
        assertEquals(CallPolicy.Disposition.REJECT, CallPolicy.disposition(app, CallPolicy.Verdict.BLOCKLISTED))
    }

    // ---- what the service does -------------------------------------------------------------------------

    @Test
    fun dispositionFollowsTheRulesAction() {
        assertEquals(CallPolicy.Disposition.ALLOW, CallPolicy.disposition(app, CallPolicy.Verdict.ALLOW))
        for (v in automatic) assertEquals(CallPolicy.Disposition.REJECT, CallPolicy.disposition(app, v))
        AppPrefs.setRuleAction(app, CallPolicy.Verdict.DANGEROUS_RATING, RuleAction.SILENCE)
        assertEquals(CallPolicy.Disposition.SILENCE, CallPolicy.disposition(app, CallPolicy.Verdict.DANGEROUS_RATING))
        assertEquals(CallPolicy.Disposition.REJECT, CallPolicy.disposition(app, CallPolicy.Verdict.PREFIX))
    }

    @Test
    fun theSilenceResponseOnlySilencesTheRinger() {
        val r = CallPolicy.silenceResponse()
        assertTrue(r.silenceCall)
        assertFalse(r.disallowCall)
        assertFalse(r.rejectCall)
        val reject = CallPolicy.rejectResponse()
        assertTrue(reject.disallowCall && reject.rejectCall)
    }

    @Test
    fun aSilencedCallIsNotSuppressedLikeARejectedOne() {
        AppPrefs.addBlockedPrefix(app, "044")
        Robolectric.buildContentProvider(FakeContactsProvider::class.java).create(android.provider.ContactsContract.AUTHORITY)
        shadowOf(app).grantPermissions(android.Manifest.permission.READ_CONTACTS)
        assertTrue(CallPolicy.shouldReject(app, "+380441234567")) // rejected: no card
        AppPrefs.setRuleAction(app, CallPolicy.Verdict.PREFIX, RuleAction.SILENCE)
        assertFalse(CallPolicy.shouldReject(app, "+380441234567")) // silenced: the call is still shown, so it keeps its card
    }

    @Test
    fun aSilencedCallIsCountedLoggedAndHandledLikeAnyOtherCall() {
        CallMonitor.onSilenced(app, "+380441234567", CallPolicy.Verdict.REGIONAL)
        waitFor { StatsStore.list(app).isNotEmpty() && Diagnostics.list(app).any { it.kind == Diagnostics.Kind.RINGING } }
        val stat = StatsStore.list(app).single()
        assertTrue(stat.silenced)
        assertEquals(CallPolicy.Verdict.REGIONAL, stat.reason)
        assertEquals("380441234567", stat.number)
        val logged = Diagnostics.list(app).first { it.kind == Diagnostics.Kind.BLOCKED_REGIONAL }
        assertEquals("silenced", logged.detail)
        // the normal call path ran: a lookup was attempted (blocked in unit tests) and the call reached the history
        waitFor { HistoryStore.list(app).any { it.number == "380441234567" } }
        assertFalse(HistoryStore.list(app).first { it.number == "380441234567" }.blocked)
    }

    @Test
    fun aRejectedCallIsCountedAsRejected() {
        CallMonitor.onBlocked(app, "+380441234567", CallPolicy.Verdict.REGIONAL)
        waitFor { StatsStore.list(app).isNotEmpty() }
        assertFalse(StatsStore.list(app).single().silenced)
    }

    // ---- the settings screen ----------------------------------------------------------------------------------

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    @Test
    fun theChoiceAppearsUnderARuleThatIsOnAndIsStored() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        AppPrefs.setAutoBlockDangerous(app, true)
        val activity = Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.BLOCKING)).setup().get()
        val silence = views(activity.window.decorView).filterIsInstance<TextView>().filter { it.isShown && it.text.toString() == "Silence" }
        // visible under the rating rule (on) and under the code list (always shown); not under the rules that are off
        assertEquals(2, silence.size)
        silence.first().performClick()
        assertEquals(RuleAction.SILENCE, AppPrefs.ruleAction(app, CallPolicy.Verdict.DANGEROUS_RATING))
        assertEquals(RuleAction.REJECT, AppPrefs.ruleAction(app, CallPolicy.Verdict.PREFIX))
    }

    @Test
    fun switchingARuleOnRevealsItsChoice() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val activity = Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.BLOCKING)).setup().get()
        fun visibleSilence() = views(activity.window.decorView).filterIsInstance<TextView>().count { it.isShown && it.text.toString() == "Silence" }
        val before = visibleSilence()
        views(activity.window.decorView).filterIsInstance<android.widget.Switch>()
            .first { it.contentDescription == "Block numbers rated dangerous" }.performClick()
        assertEquals(before + 1, visibleSilence())
    }

    // ---- the settings backup --------------------------------------------------------------------------------------

    @Test
    fun theSettingsBackupCarriesTheChoices() {
        AppPrefs.setRuleAction(app, CallPolicy.Verdict.PREFIX, RuleAction.SILENCE)
        AppPrefs.setRuleAction(app, CallPolicy.Verdict.HIDDEN_NUMBER, RuleAction.SILENCE)
        val file = SettingsBackup.export(app, "0.10.0")

        AppPrefs.setRuleAction(app, CallPolicy.Verdict.PREFIX, RuleAction.REJECT)
        AppPrefs.setRuleAction(app, CallPolicy.Verdict.HIDDEN_NUMBER, RuleAction.REJECT)
        assertTrue(SettingsBackup.import(app, file) is SettingsBackup.Result.Imported)
        assertEquals(RuleAction.SILENCE, AppPrefs.ruleAction(app, CallPolicy.Verdict.PREFIX))
        assertEquals(RuleAction.SILENCE, AppPrefs.ruleAction(app, CallPolicy.Verdict.HIDDEN_NUMBER))
        assertEquals(RuleAction.REJECT, AppPrefs.ruleAction(app, CallPolicy.Verdict.REGIONAL))
    }

    @Test
    fun anUnknownRuleOrActionInTheFileIsSkippedAndTheRestApplies() {
        val file = org.json.JSONObject(SettingsBackup.export(app, "0.10.0"))
        file.getJSONObject("settings").put(
            "rule_actions",
            org.json.JSONObject().put("prefix", "SILENCE").put("blocklist", "SILENCE").put("landlines", "EXPLODE"),
        )
        val result = SettingsBackup.import(app, file.toString()) as SettingsBackup.Result.Imported
        assertEquals(2, result.skipped)
        assertEquals(RuleAction.SILENCE, AppPrefs.ruleAction(app, CallPolicy.Verdict.PREFIX))
        assertEquals(RuleAction.REJECT, AppPrefs.ruleAction(app, CallPolicy.Verdict.REGIONAL))
    }

    @Test
    fun theWeeklySummaryAndUpdateCheckSwitchesTravelWithTheBackup() {
        AppPrefs.setWeeklySummary(app, true)
        AppPrefs.setAutoUpdateCheck(app, false)
        val file = SettingsBackup.export(app, "0.10.0")
        AppPrefs.setWeeklySummary(app, false)
        AppPrefs.setAutoUpdateCheck(app, true)
        SettingsBackup.import(app, file)
        assertTrue(AppPrefs.weeklySummary(app))
        assertFalse(AppPrefs.autoUpdateCheck(app))
    }

    @Test
    fun patternsSurviveTheBackup() {
        assertTrue(AppPrefs.addBlockedPrefix(app, "044*123"))
        assertTrue(AppPrefs.addBlockedPrefix(app, "+38067?????99"))
        val file = SettingsBackup.export(app, "0.10.0")
        AppPrefs.setBlockedPrefixes(app, emptyList())
        val result = SettingsBackup.import(app, file) as SettingsBackup.Result.Imported
        assertEquals(0, result.skipped)
        assertEquals(listOf("38044*123", "38067?????99"), AppPrefs.blockedPrefixes(app))
    }
}
