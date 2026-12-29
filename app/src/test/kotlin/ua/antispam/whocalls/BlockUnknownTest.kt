package ua.antispam.whocalls

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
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

/** A phone book with a few contacts; answers PhoneLookup like the real provider (any spelling of a saved number matches). */
class FakeContactsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val cursor = MatrixCursor(arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME))
        val asked = NumberNormalizer.key(uri.lastPathSegment)
        if (asked != null && asked in CONTACT_KEYS) cursor.addRow(arrayOf<Any?>("Мама"))
        return cursor
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        val CONTACT_KEYS = setOf("380501112233")
    }
}

/** "Block calls not from contacts or exceptions": who is let through, who is turned away, and what it never touches. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BlockUnknownTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun withPhoneBook(permission: Boolean = true) {
        Robolectric.buildContentProvider(FakeContactsProvider::class.java).create(ContactsContract.AUTHORITY)
        if (permission) shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
    }

    private fun verdict(raw: String?) = CallPolicy.verdict(app, raw)

    // ---- the verdict ---------------------------------------------------------------------------

    @Test
    fun theModeIsOffByDefaultAndEveryoneIsAllowed() {
        withPhoneBook()
        assertFalse(AppPrefs.blockUnknown(app))
        assertFalse(AppPrefs.blockHidden(app))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+380671234567"))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict(null))
    }

    @Test
    fun withTheModeOnOnlyContactsAndExceptionsGetThrough() {
        withPhoneBook()
        AppPrefs.setBlockUnknown(app, true)
        AppPrefs.addIgnoredNumber(app, "0991110000")

        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+380501112233")) // a contact, any spelling
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("0501112233"))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("818380501112233")) // extra-line prefix
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+380 99 111 00 00")) // on the exceptions list
        assertEquals(CallPolicy.Verdict.NOT_IN_CONTACTS, verdict("+380671234567"))
        assertEquals(CallPolicy.Verdict.NOT_IN_CONTACTS, verdict("+48600000000"))
        assertTrue(CallPolicy.isBlocked(app, "0671234567"))
        assertFalse(CallPolicy.isBlocked(app, "0501112233"))
    }

    @Test
    fun theOwnBlocklistStillWinsOverAContact() {
        withPhoneBook()
        AppPrefs.setBlockUnknown(app, true)
        AppPrefs.addBlockedNumber(app, "0501112233")
        assertEquals(CallPolicy.Verdict.BLOCKLISTED, verdict("+380501112233"))
    }

    @Test
    fun theBlocklistWorksWithTheModeOffToo() {
        withPhoneBook()
        AppPrefs.addBlockedNumber(app, "0671234567")
        assertEquals(CallPolicy.Verdict.BLOCKLISTED, verdict("0671234567"))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("0509999999"))
    }

    @Test
    fun withoutTheContactsPermissionNothingIsBlockedThisWay() {
        withPhoneBook(permission = false)
        AppPrefs.setBlockUnknown(app, true)
        // the app cannot tell who is a contact, so it must not turn away everybody
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+380501112233"))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("+380671234567"))
    }

    @Test
    fun serviceCodesAndEmergencyNumbersAreNeverBlocked() {
        withPhoneBook()
        AppPrefs.setBlockUnknown(app, true)
        AppPrefs.setBlockHidden(app, true)
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("112"))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("*100#"))
        assertEquals(CallPolicy.Verdict.ALLOW, verdict("102"))
    }

    @Test
    fun hiddenNumbersAreBlockedOnlyWhenAskedExplicitly() {
        withPhoneBook()
        AppPrefs.setBlockUnknown(app, true)
        assertEquals(CallPolicy.Verdict.ALLOW, verdict(null)) // not unless "hidden too" is on
        assertEquals(CallPolicy.Verdict.ALLOW, verdict(""))
        AppPrefs.setBlockHidden(app, true)
        assertEquals(CallPolicy.Verdict.HIDDEN_NUMBER, verdict(null))
        assertEquals(CallPolicy.Verdict.HIDDEN_NUMBER, verdict(" "))
        AppPrefs.setBlockUnknown(app, false) // "hidden too" does nothing on its own
        assertEquals(CallPolicy.Verdict.ALLOW, verdict(null))
    }

    // ---- what happens to a turned-away call ----------------------------------------------------

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(25)
        assertTrue("timed out", condition())
    }

    @Test
    fun aRejectedUnknownNumberIsLoggedAndNotified() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val manager = app.getSystemService(NotificationManager::class.java)
        CallMonitor.onBlocked(app, "+380 67 123 45 67", CallPolicy.Verdict.NOT_IN_CONTACTS)
        waitFor { shadowOf(manager).allNotifications.size == 1 }
        val posted = shadowOf(manager).allNotifications.single()
        assertEquals("Blocked: +380 67 123 45 67", posted.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Not in contacts or exceptions — rejected automatically", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        val entry = HistoryStore.list(app).single()
        assertTrue(entry.blocked)
        assertEquals("380671234567", entry.number)
    }

    @Test
    fun aRejectedHiddenCallIsLoggedAsHiddenAndBlocked() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val manager = app.getSystemService(NotificationManager::class.java)
        CallMonitor.onBlocked(app, null, CallPolicy.Verdict.HIDDEN_NUMBER)
        waitFor { shadowOf(manager).allNotifications.size == 1 }
        val posted = shadowOf(manager).allNotifications.single()
        assertEquals("Blocked: number hidden", posted.extras.getString(Notification.EXTRA_TITLE))
        val entry = HistoryStore.list(app).single()
        assertEquals(HistoryEntry.Kind.HIDDEN, entry.kind)
        assertTrue(entry.blocked)
        assertEquals("", entry.number)
    }

    @Test
    fun aBlocklistedCallWithoutANumberIsStillIgnored() {
        CallMonitor.onBlocked(app, null, CallPolicy.Verdict.BLOCKLISTED)
        Thread.sleep(300)
        assertTrue(HistoryStore.list(app).isEmpty())
    }

    @Test
    fun theNotificationTextSaysWhyInEitherLanguage() {
        val uk = { AppPrefs.setLanguage(app, AppPrefs.LANG_UK); AppConfig.wrap(app) }
        val hidden = HistoryEntry.hiddenBlocked(1_000)
        assertEquals("Заблоковано: номер приховано", MissedCallNotifier.blockedContent(uk(), hidden, null, CallPolicy.Verdict.HIDDEN_NUMBER).title)
        assertEquals(
            "Немає в контактах і винятках — відхилено автоматично",
            MissedCallNotifier.blockedContent(uk(), HistoryEntry.autoBlocked(1_000, "380671234567"), null, CallPolicy.Verdict.NOT_IN_CONTACTS).text,
        )
        assertEquals(
            "Дзвінок відхилено автоматично",
            MissedCallNotifier.blockedContent(uk(), HistoryEntry.autoBlocked(1_000, "380671234567"), null, CallPolicy.Verdict.BLOCKLISTED).text,
        )
    }

    // ---- settings ------------------------------------------------------------------------------

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun screen(): MainActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.BLOCKING)).setup().get()
    }

    private fun switchOf(activity: MainActivity, title: String) =
        views(activity.window.decorView).filterIsInstance<Switch>().first { it.contentDescription == title }

    @Test
    fun theSettingsScreenOffersBothSwitchesOff() {
        val activity = screen()
        assertFalse(switchOf(activity, "Block calls not from contacts or exceptions").isChecked)
        assertFalse(switchOf(activity, "Block hidden numbers too").isChecked)
    }

    @Test
    fun turningTheModeOnAsksForTheContactsPermissionAndWarnsUntilItIsGiven() {
        val activity = screen()
        switchOf(activity, "Block calls not from contacts or exceptions").performClick()
        assertTrue(AppPrefs.blockUnknown(app))
        val request = shadowOf(activity).lastRequestedPermission
        assertTrue(request.requestedPermissions.contains(Manifest.permission.READ_CONTACTS))
        val warning = views(activity.window.decorView).filterIsInstance<TextView>()
            .first { it.text.toString().startsWith("Without the Contacts permission") }
        assertEquals(View.VISIBLE, warning.visibility)
    }

    @Test
    fun withThePermissionAlreadyGivenThereIsNoRequestAndNoWarning() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        val activity = screen()
        switchOf(activity, "Block calls not from contacts or exceptions").performClick()
        assertEquals(null, shadowOf(activity).lastRequestedPermission)
        val warning = views(activity.window.decorView).filterIsInstance<TextView>()
            .first { it.text.toString().startsWith("Without the Contacts permission") }
        assertEquals(View.GONE, warning.visibility)
    }

    @Test
    fun theHiddenSwitchIsStored() {
        val activity = screen()
        switchOf(activity, "Block hidden numbers too").performClick()
        assertTrue(AppPrefs.blockHidden(app))
    }

    @Test
    fun bothSettingsTravelInABackupFile() {
        AppPrefs.setBlockUnknown(app, true)
        AppPrefs.setBlockHidden(app, true)
        val text = SettingsBackup.export(app, "0.7.2")
        app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        assertFalse(AppPrefs.blockUnknown(app))
        SettingsBackup.import(app, text)
        assertTrue(AppPrefs.blockUnknown(app))
        assertTrue(AppPrefs.blockHidden(app))
    }
}
