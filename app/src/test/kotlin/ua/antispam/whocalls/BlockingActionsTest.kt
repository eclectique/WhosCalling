package ua.antispam.whocalls

import android.app.Activity
import android.app.AlertDialog
import android.app.role.RoleManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

/** Real history/manual UI actions, including a failed lookup and an input edited after the card was opened. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35])
@LooperMode(LooperMode.Mode.PAUSED)
class BlockingActionsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val number = "380440005605"
    private val pretty = "+380 44 000 56 05"
    private val outcome = LookupOutcome.NotFound("https://example.invalid/nomer/0440005605")

    @Before
    fun english() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
    }

    private fun views(root: View): List<View> = listOf(root) +
        if (root is ViewGroup) (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()

    private fun button(root: View, text: String): TextView {
        val found = views(root).filterIsInstance<TextView>().firstOrNull { it.text.toString() == text && it.visibility == View.VISIBLE }
        assertNotNull("Missing action: $text", found)
        return found!!
    }

    private fun history(): Pair<HistoryActivity, AlertDialog> {
        LookupClient.lookup(number) { outcome }
        HistoryStore.add(app, HistoryEntry.create(System.currentTimeMillis(), number, outcome, answered = false))
        val activity = Robolectric.buildActivity(HistoryActivity::class.java).setup().get()
        var row: View = button(activity.window.decorView, pretty)
        while (!row.hasOnClickListeners()) row = row.parent as View
        row.performClick()
        return activity to (ShadowDialog.getLatestDialog() as AlertDialog)
    }

    private fun Activity.blockText() = getString(R.string.action_block)
    private fun Activity.unblockText() = getString(R.string.action_unblock)

    private fun manual(activity: MainActivity, state: CardState) {
        MainActivity::class.java.getDeclaredMethod("showCard", CardState::class.java).apply { isAccessible = true }.invoke(activity, state)
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 3_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(15)
        } while (System.nanoTime() < deadline)
        assertTrue("Background work did not finish", condition())
    }

    @Test
    fun openingHistoryDetailsOfflineKeepsTheSavedRating() {
        val info = NumberInfo("https://example.invalid", 92, Level.DANGEROUS, 9, null, null, emptyList())
        val entry = HistoryEntry.create(System.currentTimeMillis(), number, LookupOutcome.Found(info), answered = false)
        HistoryStore.add(app, entry)
        LookupClient.clearCache()
        LookupProxy.save(app, ProxyConfig(enabled = true)) // No route: the lookup fails without accessing the network.
        val controller = Robolectric.buildActivity(HistoryActivity::class.java).setup()
        val activity = controller.get()
        var row: View = button(activity.window.decorView, pretty)
        while (!row.hasOnClickListeners()) row = row.parent as View
        row.performClick()
        val dialog = ShadowDialog.getLatestDialog()
        waitFor { views(dialog.window!!.decorView).filterIsInstance<TextView>().any {
            it.text.toString() == activity.getString(R.string.failure_no_connection)
        } }
        assertEquals(entry, HistoryStore.list(app).single())
        dialog.dismiss()
        controller.pause().stop().destroy()
    }

    @Test
    fun historyDetailsCanBlockAndUndoWithoutClosingTheCard() {
        val (activity, dialog) = history()
        val action = button(dialog.window!!.decorView, activity.blockText())
        action.performClick()
        assertTrue(AppPrefs.isBlocked(app, "0440005605"))
        assertEquals(listOf(number), AppPrefs.blockedNumbers(app))
        assertTrue(dialog.isShowing)
        button(dialog.window!!.decorView, activity.unblockText()).performClick()
        assertFalse(AppPrefs.isBlocked(app, number))
        assertTrue(dialog.isShowing)
    }

    @Test
    fun manualLookupFailureStillLetsTheDisplayedNumberBeBlocked() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        manual(activity, CardState.Done(pretty, LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, null)))
        val input = MainActivity::class.java.getDeclaredField("input").apply { isAccessible = true }.get(activity) as EditText
        input.setText("+48600000000") // not checked yet: the action must still refer to the card's number
        button(activity.window.decorView, activity.blockText()).performClick()
        assertTrue(AppPrefs.isBlocked(app, number))
        assertFalse(AppPrefs.isBlocked(app, "+48600000000"))
        button(activity.window.decorView, activity.unblockText()).performClick()
        assertFalse(AppPrefs.isBlocked(app, number))
    }

    @Test
    fun anAlreadyBlockedHistoryNumberOffersRemovalNotAnotherBlock() {
        AppPrefs.addBlockedNumber(app, number)
        val (activity, dialog) = history()
        button(dialog.window!!.decorView, activity.unblockText()).performClick()
        assertFalse(AppPrefs.isBlocked(app, number))
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.verdict(app, number))
        button(dialog.window!!.decorView, activity.blockText()).performClick()
        assertEquals(CallPolicy.Verdict.BLOCKLISTED, CallPolicy.verdict(app, number))
        assertFalse(HistoryStore.list(app).single().blocked) // a past call is not rewritten as blocked
    }

    @Test
    fun aHiddenHistoryEntryNeverOffersToBlockAnInventedNumber() {
        HistoryStore.add(app, HistoryEntry.hidden(System.currentTimeMillis()))
        val activity = Robolectric.buildActivity(HistoryActivity::class.java).setup().get()
        var row: View = button(activity.window.decorView, activity.getString(R.string.card_hidden_title))
        while (!row.hasOnClickListeners()) row = row.parent as View
        row.performClick()
        val dialog = ShadowDialog.getLatestDialog()
        assertFalse(views(dialog.window!!.decorView).filterIsInstance<TextView>().any {
            it.text.toString() in listOf(activity.blockText(), activity.unblockText())
        })
        assertTrue(AppPrefs.blockedNumbers(app).isEmpty())
    }

    @Test
    fun aDialogCanBlockDuringLoadingAndUndoAfterAFailedLookup() {
        val activity = Robolectric.buildActivity(HistoryActivity::class.java).setup().get()
        val dialog = activity.showCardDialog(CardState.Loading(pretty), blockNumber = number)
        button(dialog.dialog.window!!.decorView, activity.blockText()).performClick()
        assertTrue(AppPrefs.isBlocked(app, number))
        dialog.render(CardState.Done(pretty, LookupOutcome.Failure(LookupOutcome.Failure.Reason.BANNED, null)))
        button(dialog.dialog.window!!.decorView, activity.unblockText()).performClick()
        assertFalse(AppPrefs.isBlocked(app, number))
        assertTrue(dialog.dialog.isShowing)
    }

    @Test
    fun foldingTheResultNeverHidesTheDialogBlockAction() {
        val activity = Robolectric.buildActivity(HistoryActivity::class.java).setup().get()
        val rated = LookupOutcome.Found(NumberInfo("https://example.invalid", 92, Level.DANGEROUS, 9, null, null, emptyList()))
        val dialog = activity.showCardDialog(CardState.Done(pretty, rated), blockNumber = number)
        val decor = dialog.dialog.window!!.decorView
        val card = views(decor).filterIsInstance<ResultCardView>().single()
        card.setExpanded(false)
        val action = button(decor, activity.blockText())
        var parent: View = action
        while (parent.parent is View) {
            assertEquals(View.VISIBLE, parent.visibility)
            parent = parent.parent as View
        }
        action.performClick()
        assertTrue(AppPrefs.isBlocked(app, number))
    }

    @Test
    fun aNewManualCheckBindsTheActionToTheNewNumberOnly() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        manual(activity, CardState.Done(pretty, outcome))
        button(activity.window.decorView, activity.blockText()).performClick()
        manual(activity, CardState.Loading("+48 600 000 000"))
        button(activity.window.decorView, activity.blockText()).performClick()
        assertEquals(listOf(number, "48600000000"), AppPrefs.blockedNumbers(app))
        button(activity.window.decorView, activity.unblockText()).performClick()
        assertTrue(AppPrefs.isBlocked(app, number))
        assertFalse(AppPrefs.isBlocked(app, "48600000000"))
    }

    @Test
    fun aRealManualCheckKeepsItsBlockStateWhenTheLookupCompletes() {
        LookupClient.lookup(number) { outcome }
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val input = MainActivity::class.java.getDeclaredField("input").apply { isAccessible = true }.get(activity) as EditText
        input.setText("0440005605")
        views(activity.window.decorView).single { it.contentDescription == activity.getString(R.string.manual_check) }.performClick()
        button(activity.window.decorView, activity.blockText()).performClick()
        waitFor { views(activity.window.decorView).filterIsInstance<TextView>().any {
            it.text.toString() == activity.getString(R.string.card_not_found_title).uppercase()
        } }
        assertTrue(AppPrefs.isBlocked(app, number))
        button(activity.window.decorView, activity.unblockText()).performClick()
        assertFalse(AppPrefs.isBlocked(app, number))
    }

    @Test
    fun manualButtonReflectsAChangeMadeElsewhereWhenTheScreenResumes() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        manual(controller.get(), CardState.Done(pretty, outcome))
        controller.pause()
        AppPrefs.addBlockedNumber(app, number)
        controller.resume()
        button(controller.get().window.decorView, controller.get().unblockText()).performClick()
        assertFalse(AppPrefs.isBlocked(app, number))
    }

    @Test
    fun aMissingAvailableCallerIdRoleIsOfferedAfterSavingTheNumber() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(app.getSystemService(RoleManager::class.java)).addAvailableRole(RoleManager.ROLE_CALL_SCREENING)
        manual(activity, CardState.Loading(pretty))
        button(activity.window.decorView, activity.blockText()).performClick()
        assertTrue(AppPrefs.isBlocked(app, number))
        assertEquals(activity.getString(R.string.toast_blocked_need_role), ShadowToast.getTextOfLatestToast())
        assertNotNull(shadowOf(activity).nextStartedActivityForResult)
        assertTrue(AppPrefs.isBlocked(app, number)) // declining the prompt does not discard the blocklist entry
    }

    @Test
    fun anAlreadyAssignedRoleNeedsNoPrompt() {
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_CALL_SCREENING)
        roles.addHeldRole(RoleManager.ROLE_CALL_SCREENING)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        manual(activity, CardState.Loading(pretty))
        button(activity.window.decorView, activity.blockText()).performClick()
        assertEquals(activity.getString(R.string.toast_blocked), ShadowToast.getTextOfLatestToast())
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test
    fun anUnavailableRoleStillSavesAndWarnsWithoutLaunchingAnActivity() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        manual(activity, CardState.Loading(pretty))
        button(activity.window.decorView, activity.blockText()).performClick()
        assertTrue(AppPrefs.isBlocked(app, number))
        assertEquals(activity.getString(R.string.toast_blocked_need_role), ShadowToast.getTextOfLatestToast())
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test
    fun savedScanResultsUseTheSameBlockAndUndoAction() {
        val target = CallLogScan.group(listOf(LoggedCall("0440005605", number, System.currentTimeMillis(), false))).single()
        ScanStore.save(app, ScanStore.Saved(System.currentTimeMillis(), listOf(target), listOf(outcome), 0))
        val activity = Robolectric.buildActivity(ScanActivity::class.java).setup().get()
        var row: View = button(activity.window.decorView, pretty)
        while (!row.hasOnClickListeners()) row = row.parent as View
        row.performClick()
        val dialog = ShadowDialog.getLatestDialog()
        button(dialog.window!!.decorView, activity.blockText()).performClick()
        assertTrue(AppPrefs.isBlocked(app, number))
        button(dialog.window!!.decorView, activity.unblockText()).performClick()
        assertFalse(AppPrefs.isBlocked(app, number))
        assertTrue(dialog.isShowing)
    }

    @Test
    fun statisticsOfferUnblockForAnAlreadyBlockedCaller() {
        StatsStore.record(app, CallPolicy.Verdict.BLOCKLISTED, false, number)
        waitFor { StatsStore.list(app).isNotEmpty() }
        AppPrefs.addBlockedNumber(app, number)
        val activity = Robolectric.buildActivity(StatsActivity::class.java).setup().get()
        button(activity.window.decorView, activity.getString(R.string.notif_action_unblock)).performClick()
        assertFalse(AppPrefs.isBlocked(app, number))
        button(activity.window.decorView, activity.getString(R.string.notif_action_block)).performClick()
        assertTrue(AppPrefs.isBlocked(app, number))
    }

    @Test
    fun hiddenAndServiceNumbersHaveNoBlockButton() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        for (raw in listOf(null, "", "112", "*100#")) assertNull(activity.numberBlockButton(raw))
    }

    @Test
    fun theActionNormalizesExtraLineNumbersAndKeepsExceptionsUnchanged() {
        AppPrefs.addIgnoredNumber(app, number)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val action = activity.numberBlockButton("818$number")!!
        action.performClick()
        assertEquals(listOf(number), AppPrefs.blockedNumbers(app))
        assertEquals(listOf(number), AppPrefs.ignoredNumbers(app))
        assertEquals(CallPolicy.Verdict.BLOCKLISTED, CallPolicy.verdict(app, "+$number"))
        action.performClick()
        assertTrue(AppPrefs.blockedNumbers(app).isEmpty())
        assertEquals(listOf(number), AppPrefs.ignoredNumbers(app))
    }
}
