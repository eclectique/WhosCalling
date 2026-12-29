package ua.antispam.whocalls

import android.Manifest
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSettings

/** A saved number can exist even when DISPLAY_NAME is null. Only its full number matches here. */
class ContactIgnoreProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        beforeQuery?.invoke()
        val columns = projection ?: arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME)
        return MatrixCursor(columns).apply {
            if (uri.lastPathSegment == NUMBER) {
                addRow(columns.map { if (it == ContactsContract.PhoneLookup.DISPLAY_NAME) displayName else 42L }.toTypedArray<Any?>())
            }
        }
    }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        const val NUMBER = "+380501112233"
        var displayName: String? = "Мама"
        @Volatile var beforeQuery: (() -> Unit)? = null
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35])
@LooperMode(LooperMode.Mode.PAUSED)
class ContactIgnoreTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val main get() = shadowOf(Looper.getMainLooper())

    @Before
    fun phoneBook() {
        CallMonitor.onIdle()
        main.idle()
        // Robolectric reuses the process singleton across classes; another test's blocked call is not this call.
        val rejected = CallMonitor::class.java.getDeclaredField("rejected").apply { isAccessible = true }.get(CallMonitor) as MutableMap<*, *>
        synchronized(rejected) { rejected.clear() }
        app.getSystemService(NotificationManager::class.java).cancelAll()
        ContactIgnoreProvider.displayName = "Мама"
        Robolectric.buildContentProvider(ContactIgnoreProvider::class.java).create(ContactsContract.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        ShadowSettings.setCanDrawOverlays(true)
    }

    @After
    fun endCall() {
        CallMonitor.onIdle()
        main.idle()
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 3_000_000_000L
        do {
            main.idle()
            if (condition()) return
            Thread.sleep(15)
        } while (System.nanoTime() < deadline)
        assertTrue("Background work did not finish", condition())
    }

    private fun overlayShown(): Boolean {
        val field = CallMonitor::class.java.getDeclaredField("overlay").apply { isAccessible = true }
        return (field.get(CallMonitor) as? CallOverlay)?.isShown == true
    }

    @Test
    fun savedNumbersAreIgnoredInNationalInternationalAndExtraLineForms() {
        for (raw in listOf(ContactIgnoreProvider.NUMBER, "0501112233", "00380501112233", "818380501112233")) {
            assertTrue(raw, AppPrefs.shouldIgnore(app, raw))
        }
        assertFalse(AppPrefs.shouldIgnore(app, "+380679990001"))
        AppPrefs.setIgnoreContacts(app, false)
        assertFalse(AppPrefs.shouldIgnore(app, ContactIgnoreProvider.NUMBER))
    }

    @Test
    fun aSavedNumberWithoutADisplayNameIsStillIgnoredAndTrusted() {
        ContactIgnoreProvider.displayName = null
        assertTrue(AppPrefs.shouldIgnore(app, ContactIgnoreProvider.NUMBER))
        AppPrefs.setBlockUnknown(app, true)
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.verdict(app, ContactIgnoreProvider.NUMBER))
    }

    @Test
    fun aContactReportedByBothSourcesNeverShowsACardOrCreatesHistory() {
        var completed = 0
        CallMonitor.onRinging(app, "0501112233") { completed++ }
        CallMonitor.onRinging(app, ContactIgnoreProvider.NUMBER, Diagnostics.SOURCE_SERVICE) { completed++ }
        waitFor { completed == 2 }
        assertFalse(overlayShown())
        assertTrue(HistoryStore.list(app).isEmpty())
        assertTrue(Diagnostics.list(app).any { it.kind == Diagnostics.Kind.IGNORED })
        assertTrue(Diagnostics.list(app).none { it.kind in setOf(
            Diagnostics.Kind.LOOKUP_OK, Diagnostics.Kind.LOOKUP_NOT_FOUND, Diagnostics.Kind.LOOKUP_FAILED,
        ) })
        assertFalse(LookupClient.isCached(ContactIgnoreProvider.NUMBER))
    }

    @Test
    fun aLateContactNumberRemovesTheProvisionalHiddenCardAndHistory() {
        var completed = false
        CallMonitor.onRinging(app, null)
        main.idle()
        main.idleFor(Duration.ofMillis(1_500))
        assertTrue(overlayShown())
        waitFor { HistoryStore.list(app).isNotEmpty() }
        CallMonitor.onRinging(app, ContactIgnoreProvider.NUMBER, Diagnostics.SOURCE_SERVICE) { completed = true }
        waitFor { completed }
        assertFalse("An ignored contact must not leave the hidden-number popup on screen", overlayShown())
        waitFor { HistoryStore.list(app).isEmpty() }
        CallMonitor.onIdle()
        main.idle()
        assertTrue(shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.isEmpty())
    }

    @Test
    fun aTrulyHiddenCallStillShowsTheHiddenCard() {
        CallMonitor.onRinging(app, null)
        main.idle()
        main.idleFor(Duration.ofMillis(1_500))
        assertTrue(overlayShown())
        waitFor { HistoryStore.list(app).singleOrNull()?.kind == HistoryEntry.Kind.HIDDEN }
    }

    @Test
    fun aRedactedPhoneStateBroadcastIsNotAHiddenCaller() {
        app.sendBroadcast(Intent(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
            .setClass(app, PhoneStateReceiver::class.java)
            .putExtra(TelephonyManager.EXTRA_STATE, TelephonyManager.EXTRA_STATE_RINGING))
        main.idle()
        main.idleFor(Duration.ofMillis(1_500))
        assertFalse("A broadcast without the number extra says nothing about contact membership", overlayShown())
        assertTrue(HistoryStore.list(app).isEmpty())
    }

    @Test
    @Suppress("DEPRECATION")
    fun anExplicitlyHiddenPhoneStateBroadcastStillShowsACard() {
        app.sendBroadcast(Intent(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
            .setClass(app, PhoneStateReceiver::class.java)
            .putExtra(TelephonyManager.EXTRA_STATE, TelephonyManager.EXTRA_STATE_RINGING)
            .putExtra(TelephonyManager.EXTRA_INCOMING_NUMBER, ""))
        main.idle()
        main.idleFor(Duration.ofMillis(1_500))
        assertTrue(overlayShown())
    }

    @Test
    @Suppress("DEPRECATION")
    fun duplicatePhoneStateBroadcastsInEitherOrderDoNotShowACardForAContact() {
        fun ring(withNumber: Boolean) = Intent(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
            .setClass(app, PhoneStateReceiver::class.java)
            .putExtra(TelephonyManager.EXTRA_STATE, TelephonyManager.EXTRA_STATE_RINGING)
            .apply { if (withNumber) putExtra(TelephonyManager.EXTRA_INCOMING_NUMBER, ContactIgnoreProvider.NUMBER) }
        for (numberFirst in listOf(false, true)) {
            app.sendBroadcast(ring(numberFirst))
            main.idle()
            main.idleFor(Duration.ofMillis(2_000)) // the second broadcast may arrive after the old hidden-card timeout
            app.sendBroadcast(ring(!numberFirst))
            waitFor { Diagnostics.list(app).any { it.kind == Diagnostics.Kind.IGNORED } }
            main.idleFor(Duration.ofMillis(2_000))
            assertFalse(overlayShown())
            assertTrue(HistoryStore.list(app).isEmpty())
            CallMonitor.onIdle()
            main.idle()
            Diagnostics.clear(app)
        }
    }

    @Test
    fun answeringBeforeTheHiddenTimerFiresDoesNotShowAPopupAfterwards() {
        CallMonitor.onRinging(app, null)
        CallMonitor.onOffHook(app)
        main.idle()
        main.idleFor(Duration.ofMillis(1_500))
        assertFalse(overlayShown())
    }

    @Test
    fun anUnknownNumberStillGetsACardAndHistory() {
        val raw = "+380679990001"
        LookupClient.lookup(raw) { LookupOutcome.NotFound("https://example.invalid") }
        var completed = false
        CallMonitor.onRinging(app, raw) { completed = true }
        waitFor { completed }
        assertTrue(overlayShown())
        waitFor { HistoryStore.list(app).any { it.number == "380679990001" } }
    }

    @Test
    fun repeatedScreenedCallsFromTheSameNumberAreDistinctEvenWithoutAnIdleBroadcast() {
        val raw = "+380679990002"
        LookupClient.lookup(raw) { LookupOutcome.NotFound("https://example.invalid") }
        var completed = 0
        fun ring(screenedAt: Long) {
            CallMonitor.onRinging(app, raw, Diagnostics.SOURCE_SERVICE, screenedAt) { completed++ }
        }
        CallMonitor.onRinging(app, raw) { completed++ } // broadcast first, then the same call from Telecom
        ring(100)
        waitFor { completed == 2 && HistoryStore.list(app).size == 1 }
        ring(200)
        waitFor { completed == 3 && HistoryStore.list(app).size == 2 }
        ring(200)
        waitFor { completed == 4 }
        assertEquals(2, HistoryStore.list(app).size)
        main.idleFor(Duration.ofSeconds(61))
        ring(200)
        waitFor { completed == 5 }
        assertFalse(overlayShown())
        assertEquals(2, HistoryStore.list(app).size)
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        notifications.setNotificationsEnabled(true)
        AppPrefs.setMissedNotifications(app, true)
        CallMonitor.onIdle()
        main.idle()
        assertEquals(1, notifications.allNotifications.size)
    }

    @Test
    fun slowContactLookupAfterTheCardTimeoutStillRecordsALateAnswerWithoutShowingTheCard() {
        val raw = "+380679990003"
        LookupClient.lookup(raw) { LookupOutcome.NotFound("https://example.invalid") }
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        ContactIgnoreProvider.beforeQuery = {
            started.countDown()
            proceed.await(10, TimeUnit.SECONDS)
            Unit
        }
        try {
            CallMonitor.onRinging(app, raw)
            main.idle()
            assertTrue(started.await(3, TimeUnit.SECONDS))
            main.idleFor(Duration.ofSeconds(61))
        } finally {
            ContactIgnoreProvider.beforeQuery = null
            proceed.countDown()
        }
        waitFor { HistoryStore.list(app).size == 1 }
        assertFalse(overlayShown())
        CallMonitor.onOffHook(app)
        CallMonitor.onIdle()
        waitFor { HistoryStore.list(app).single().answered }
        assertTrue(shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.isEmpty())
    }

    @Test
    fun anotherHiddenCallCanShowAfterThePreviousCardTimesOutWithoutAnIdleBroadcast() {
        CallMonitor.onRinging(app, null)
        main.idleFor(Duration.ofSeconds(2))
        waitFor { HistoryStore.list(app).size == 1 }
        main.idleFor(Duration.ofSeconds(61))
        assertFalse(overlayShown())
        CallMonitor.onRinging(app, null)
        main.idleFor(Duration.ofSeconds(2))
        waitFor { HistoryStore.list(app).size == 2 }
        assertTrue(overlayShown())
    }

    private fun views(root: View): List<View> = listOf(root) +
        if (root is ViewGroup) (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()

    private fun screen(): MainActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.BLOCKING)).setup().get()
    }

    private fun ignoreSwitch(activity: MainActivity) = views(activity.window.decorView).filterIsInstance<Switch>()
        .first { it.contentDescription == "Ignore phone book" }

    @Test
    fun enablingIgnorePhoneBookRequestsMissingContactsPermission() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        AppPrefs.setIgnoreContacts(app, false)
        val activity = screen()
        ignoreSwitch(activity).performClick()
        assertTrue(AppPrefs.ignoreContacts(app))
        assertNotNull("The switch must request Contacts access", shadowOf(activity).lastRequestedPermission)
        assertTrue(shadowOf(activity).lastRequestedPermission.requestedPermissions.contains(Manifest.permission.READ_CONTACTS))
    }

    @Test
    fun anEnabledSwitchWarnsWhenContactsPermissionIsMissing() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        val activity = screen()
        val warning = views(activity.window.decorView).filterIsInstance<TextView>().firstOrNull {
            it.text.toString().startsWith("Phone-book ignoring is not active")
        }
        assertNotNull("An enabled switch alone does not mean Contacts access was granted", warning)
        assertEquals(View.VISIBLE, warning!!.visibility)
    }

    @Test
    fun withContactsPermissionEnablingTheSwitchDoesNotAskAgain() {
        AppPrefs.setIgnoreContacts(app, false)
        val activity = screen()
        ignoreSwitch(activity).performClick()
        assertTrue(AppPrefs.ignoreContacts(app))
        assertNull(shadowOf(activity).lastRequestedPermission)
    }

    @Test
    fun grantingContactsPermissionHidesTheWarningOnReturnFromSettings() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val controller = Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.BLOCKING)).setup()
        val warning = views(controller.get().window.decorView).filterIsInstance<TextView>().first {
            it.text.toString().startsWith("Phone-book ignoring is not active")
        }.parent as View
        assertEquals(View.VISIBLE, warning.visibility)
        controller.pause()
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        controller.resume()
        assertEquals(View.GONE, warning.visibility)
    }

    @Test
    fun anAlreadyEnabledSwitchOffersAPermissionButtonWithoutTogglingOff() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        val activity = screen()
        val note = views(activity.window.decorView).filterIsInstance<TextView>().first {
            it.text.toString().startsWith("Phone-book ignoring is not active")
        }.parent as View
        views(note).filterIsInstance<TextView>().first { it.text.toString() == "Allow" }.performClick()
        assertTrue(AppPrefs.ignoreContacts(app))
        assertTrue(shadowOf(activity).lastRequestedPermission.requestedPermissions.contains(Manifest.permission.READ_CONTACTS))
    }
}
