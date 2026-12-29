package ua.antispam.whocalls

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.Switch
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The "Automatic blocking" section, the buttons under notifications, the card's Block button and the tile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoBlockUiTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val en get() = AppConfig.wrap(app)

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun texts(root: View) = views(root).filterIsInstance<TextView>().map { it.text.toString() }

    private fun screen(): MainActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.BLOCKING)).setup().get()
    }

    private fun switchOf(activity: MainActivity, title: String) =
        views(activity.window.decorView).filterIsInstance<Switch>().first { it.contentDescription == title }

    private fun tap(activity: MainActivity, text: String) =
        views(activity.window.decorView).first { it is TextView && it.text.toString() == text }.performClick()

    // ---- settings -------------------------------------------------------------------------------

    @Test
    fun theSectionShowsAllTheRulesOffAndNotPaused() {
        val activity = screen()
        val shown = texts(activity.window.decorView)
        assertTrue(shown.contains("Automatic blocking is active"))
        assertTrue(shown.contains("Pause for 1 hour"))
        assertFalse(switchOf(activity, "Block calls not from contacts or exceptions").isChecked)
        assertFalse(switchOf(activity, "Block numbers rated dangerous").isChecked)
        assertFalse(switchOf(activity, "Only on a schedule").isChecked)
        assertTrue(switchOf(activity, "Let through numbers I called").isChecked) // on by default
        assertTrue(shown.contains("Danger threshold: 80%"))
    }

    @Test
    fun thePauseButtonPausesAndResumes() {
        val activity = screen()
        tap(activity, "Pause for 1 hour")
        assertTrue(AppPrefs.isPaused(app))
        val shown = texts(activity.window.decorView)
        assertTrue(shown.any { it.startsWith("Paused until ") })
        assertTrue(shown.contains("Resume"))
        tap(activity, "Resume")
        assertFalse(AppPrefs.isPaused(app))
        assertTrue(texts(activity.window.decorView).contains("Automatic blocking is active"))
    }

    @Test
    fun theRatingSwitchIsStoredAndAsksForContacts() {
        val activity = screen()
        switchOf(activity, "Block numbers rated dangerous").performClick()
        assertTrue(AppPrefs.autoBlockDangerous(app))
        assertTrue(shadowOf(activity).lastRequestedPermission.requestedPermissions.contains(Manifest.permission.READ_CONTACTS))
    }

    @Test
    fun theScheduleSwitchRevealsTheTimes() {
        val activity = screen()
        val from = views(activity.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == "From 22:00" }
        assertEquals(View.GONE, from.parent.let { (it as View).visibility })
        switchOf(activity, "Only on a schedule").performClick()
        assertTrue(AppPrefs.blockUnknownScheduled(app))
        assertEquals(View.VISIBLE, (from.parent as View).visibility)
        assertTrue(texts(activity.window.decorView).contains("Until 08:00"))
    }

    private fun prefixField(activity: MainActivity) =
        views(activity.window.decorView).filterIsInstance<EditText>().first { it.hint.toString() == en.getString(R.string.prefix_hint) }

    private fun addPrefix(activity: MainActivity, text: String) {
        val field = prefixField(activity)
        field.setText(text)
        val add = en.getString(R.string.ignore_add)
        var row: View = field
        while (views(row).none { it is TextView && it.text.toString() == add }) row = row.parent as View
        views(row).first { it is TextView && it.text.toString() == add }.performClick()
    }

    @Test
    fun aCountryCodeCanBeAddedAndRemoved() {
        val activity = screen()
        addPrefix(activity, "+7")
        assertEquals(listOf("7"), AppPrefs.blockedPrefixes(app))
        assertTrue(texts(activity.window.decorView).contains("+7…"))
        views(activity.window.decorView).filterIsInstance<ImageView>()
            .first { it.contentDescription == en.getString(R.string.ignore_remove) }.performClick()
        assertTrue(AppPrefs.blockedPrefixes(app).isEmpty())
    }

    @Test
    fun aCodeThatWouldHitTheOwnCountryIsRefused() {
        val activity = screen()
        addPrefix(activity, "+380")
        addPrefix(activity, "7")
        assertTrue(AppPrefs.blockedPrefixes(app).isEmpty())
    }

    @Test
    fun theWarningAppearsForAnyAutomaticRuleWithoutTheContactsPermission() {
        AppPrefs.addBlockedPrefix(app, "+7")
        val activity = screen()
        val warning = views(activity.window.decorView).filterIsInstance<TextView>().first { it.text.toString().startsWith("Without the Contacts permission") }
        assertEquals(View.VISIBLE, warning.visibility)
    }

    @Test
    fun theDiagnosticsTileIsOnTheMainScreen() {
        val home = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(texts(home.window.decorView).contains("Diagnostics"))
    }

    // ---- buttons under notifications --------------------------------------------------------------

    private val rated = HistoryEntry.create(
        1_000, "380679990000",
        LookupOutcome.Found(NumberInfo("u", 92, Level.DANGEROUS, 14, "01.10.2026", null, emptyList())), answered = false,
    )

    @Test
    fun theButtonsThatMakeSenseForEachNotification() {
        val labels = { l: List<MissedCallNotifier.Button> -> l.map { it.action } }
        assertEquals(
            listOf(CallActionReceiver.ACTION_BLOCK, CallActionReceiver.ACTION_ALLOW),
            labels(MissedCallNotifier.actionsFor(rated, missed = true)),
        )
        assertEquals(
            listOf(CallActionReceiver.ACTION_UNBLOCK),
            labels(MissedCallNotifier.actionsFor(HistoryEntry.autoBlocked(1, "380679990000"), missed = false, CallPolicy.Verdict.BLOCKLISTED)),
        )
        for (reason in listOf(CallPolicy.Verdict.NOT_IN_CONTACTS, CallPolicy.Verdict.PREFIX, CallPolicy.Verdict.DANGEROUS_RATING)) {
            assertEquals(listOf(CallActionReceiver.ACTION_ALLOW), labels(MissedCallNotifier.actionsFor(HistoryEntry.autoBlocked(1, "380679990000"), missed = false, reason)))
        }
        assertTrue(MissedCallNotifier.actionsFor(HistoryEntry.hidden(1), missed = true).isEmpty())
        assertTrue(MissedCallNotifier.actionsFor(HistoryEntry.hiddenBlocked(1), missed = false, CallPolicy.Verdict.HIDDEN_NUMBER).isEmpty())
    }

    @Test
    fun aMissedCallNotificationCarriesBlockAndAllowButtons() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val manager = app.getSystemService(NotificationManager::class.java)
        MissedCallNotifier.post(app, rated)
        val posted = shadowOf(manager).allNotifications.single()
        assertEquals(listOf("Block", "Allow"), posted.actions.map { it.title.toString() })
    }

    @Test
    fun aBlockedNotificationNamesTheReasonAndOffersTheRightButton() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        HistoryStore.add(app, rated)
        val manager = app.getSystemService(NotificationManager::class.java)
        MissedCallNotifier.postBlocked(app, rated.copy(blocked = true), CallPolicy.Verdict.DANGEROUS_RATING)
        val posted = shadowOf(manager).allNotifications.single()
        assertEquals("Rated dangerous on the site — rejected automatically · Dangerous · 92%", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(listOf("Allow"), posted.actions.map { it.title.toString() })
    }

    @Test
    fun theTextForACountryCodeBlock() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val c = MissedCallNotifier.blockedContent(en, HistoryEntry.autoBlocked(1, "79161234567"), null, CallPolicy.Verdict.PREFIX)
        assertEquals("Blocked country code — rejected automatically", c.text)
    }

    private fun press(action: String, number: String, notificationId: Int = 77) {
        CallActionReceiver().onReceive(
            app,
            Intent(action).putExtra(CallActionReceiver.EXTRA_NUMBER, number).putExtra(CallActionReceiver.EXTRA_NOTIFICATION_ID, notificationId),
        )
    }

    @Test
    fun blockPutsTheNumberOnTheBlocklistAndClearsTheNotification() {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.notify(77, Notification.Builder(app, "x").setSmallIcon(R.drawable.ic_notification).build())
        assertEquals(1, shadowOf(manager).allNotifications.size)
        press(CallActionReceiver.ACTION_BLOCK, "380679990000")
        assertTrue(AppPrefs.isBlocked(app, "0679990000"))
        assertEquals(0, shadowOf(manager).allNotifications.size)
    }

    @Test
    fun allowAndUnblockDoWhatTheySay() {
        AppPrefs.addBlockedNumber(app, "0679990000")
        press(CallActionReceiver.ACTION_UNBLOCK, "380679990000")
        assertFalse(AppPrefs.isBlocked(app, "0679990000"))
        press(CallActionReceiver.ACTION_ALLOW, "380679990000")
        assertEquals(listOf("380679990000"), AppPrefs.ignoredNumbers(app))
    }

    @Test
    fun anUnknownActionOrAnInvalidNumberChangesNothing() {
        press("something.else", "380679990000")
        press(CallActionReceiver.ACTION_BLOCK, "112")
        press(CallActionReceiver.ACTION_BLOCK, "")
        assertTrue(AppPrefs.blockedNumbers(app).isEmpty())
        assertTrue(AppPrefs.ignoredNumbers(app).isEmpty())
    }

    // ---- the Block button on the card ---------------------------------------------------------------

    private fun card(onBlock: (() -> Unit)?) = ResultCardView(app, 400, onClose = null, onRetry = {}, onOpenSite = {}, onBlock = onBlock)

    private val info = NumberInfo("u", 92, Level.DANGEROUS, 14, "01.10.2026", null, emptyList())

    private fun block(card: ResultCardView) = views(card).filterIsInstance<TextView>().firstOrNull { it.text.toString() == "Block" || it.text.toString() == "Заблокувати" }

    @Test
    fun theCardOffersBlockOnlyWhenAskedAndOnlyWithAResult() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val none = card(null).apply { render(CardState.Done("+380 67 999 00 00", LookupOutcome.Found(info))) }
        assertTrue(block(none) == null || block(none)!!.visibility != View.VISIBLE)

        val c = card {}
        c.render(CardState.Loading("+380 67 999 00 00"))
        assertTrue(block(c)!!.visibility != View.VISIBLE)
        c.render(CardState.Done("+380 67 999 00 00", LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, null)))
        assertTrue(block(c)!!.visibility != View.VISIBLE)
        c.render(CardState.Done("+380 67 999 00 00", LookupOutcome.Found(info)))
        assertEquals(View.VISIBLE, block(c)!!.visibility)
        c.render(CardState.Done("+380 67 999 00 00", LookupOutcome.NotFound("u")))
        assertEquals(View.VISIBLE, block(c)!!.visibility)
    }

    @Test
    fun tappingBlockCallsBackOnceAndShowsItIsDone() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        var count = 0
        val c = card { count++ }
        c.render(CardState.Done("+380 67 999 00 00", LookupOutcome.Found(info)))
        val button = block(c)!!
        button.performClick()
        assertEquals(1, count)
        assertEquals("Blocked", button.text.toString())
        assertFalse(button.isEnabled)
        c.render(CardState.Done("+380 67 999 00 00", LookupOutcome.Found(info))) // a re-render starts fresh
        assertEquals("Block", block(c)!!.text.toString())
        assertTrue(block(c)!!.isEnabled)
    }

    // ---- the tile ---------------------------------------------------------------------------------------

    @Test
    fun tappingTheTilePausesAndTappingAgainResumes() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val service = Robolectric.setupService(ProtectionTileService::class.java)
        assertFalse(AppPrefs.isPaused(app))
        service.onStartListening()
        assertEquals(android.service.quicksettings.Tile.STATE_ACTIVE, service.qsTile.state)
        assertEquals("Shield", service.qsTile.label.toString())

        service.onClick()
        assertTrue(AppPrefs.isPaused(app))
        assertEquals(android.service.quicksettings.Tile.STATE_INACTIVE, service.qsTile.state)
        assertTrue(service.qsTile.subtitle.toString().startsWith("Paused until "))

        service.onClick()
        assertFalse(AppPrefs.isPaused(app))
        assertEquals(android.service.quicksettings.Tile.STATE_ACTIVE, service.qsTile.state)
        assertEquals("Active", service.qsTile.subtitle.toString())
    }
}
