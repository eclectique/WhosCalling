package ua.antispam.whocalls

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.graphics.Insets
import android.provider.CallLog
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runner.notification.RunNotifier
import org.junit.runners.model.FrameworkMethod
import org.junit.runners.model.InitializationError
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

/**
 * Runs the app on an emulated Android 10 (API 29, the minSdk; e.g. a Galaxy S9). Robolectric has to download
 * the Android 10 framework for this, so the whole class runs only with WHOCALLS_ANDROID10=1.
 */
class Android10Runner(testClass: Class<*>) : RobolectricTestRunner(testClass) {
    override fun runChild(method: FrameworkMethod, notifier: RunNotifier) {
        if (System.getenv("WHOCALLS_ANDROID10") == "1") super.runChild(method, notifier) else notifier.fireTestIgnored(describeChild(method))
    }
}

@RunWith(Android10Runner::class)
@Config(sdk = [29])
class Android10Test {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun allViews(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) allViews(root.getChildAt(i), into)
        return into
    }

    private fun texts(activity: Activity) =
        allViews(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }

    @Test
    fun android10GivesNoSignerForAnArchiveReadWithTheNewFlagAlone() {
        // The bug from the Galaxy S9, on the real Android 10 framework code: GET_SIGNING_CERTIFICATES alone leaves
        // signingInfo empty for an archive, which made every update WRONG_SIGNER. (UpdateInstaller.archiveFlags adds
        // GET_SIGNATURES there; the certificate check it then runs needs JDK internals Robolectric cannot reach.)
        val apk = java.io.File(System.getProperty("user.dir")).resolve("../dist")
            .listFiles { f -> f.name.startsWith("AntiSpam-Android-v") && f.name.endsWith(".apk") }?.maxByOrNull { it.lastModified() }
        org.junit.Assume.assumeTrue("no release APK in dist", apk != null)
        val pm = RuntimeEnvironment.getApplication().packageManager
        val info = pm.getPackageArchiveInfo(apk!!.path, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        assertEquals("ua.antispam.whocalls", info?.packageName)
        assertEquals(null, info?.signingInfo)
    }

    @Test
    fun theEmulatedPhoneReallyRunsAndroid10() {
        assertEquals(29, android.os.Build.VERSION.SDK_INT)
    }

    @Test
    fun mainScreenOpensAndShowsTheSetupChecklist() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val texts = texts(activity)
        assertTrue(texts.any { it == app.getString(R.string.app_name) })
        assertTrue(texts.any { it == app.getString(R.string.setup_overlay_title) })
        assertTrue(texts.any { it == app.getString(R.string.scan_title) })
    }

    @Test
    fun theOtherScreensOpen() {
        listOf(HistoryActivity::class.java, DemoActivity::class.java, ScanActivity::class.java).forEach {
            val activity = Robolectric.buildActivity(it).setup().get()
            assertTrue("${it.simpleName} shows its title", texts(activity).isNotEmpty())
        }
        MainActivity.Page.entries.forEach { page ->
            val activity = Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, page)).setup().get()
            assertTrue("$page shows its title", texts(activity).contains(app.getString(page.title)))
        }
    }

    @Test
    fun darkThemeAndEnglishWorkOnAndroid10() {
        AppPrefs.setThemeMode(app, AppPrefs.THEME_DARK)
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(texts(activity).contains("Who's Calling"))
        assertEquals(0xFF070C16.toInt(), activity.getColor(R.color.bg))
    }

    @Test
    fun statusBarHeightComesFromTheOlderInsetsApi() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val screen = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        val insets = WindowInsets.Builder().setSystemWindowInsets(Insets.of(0, 80, 0, 60)).build()
        screen.dispatchApplyWindowInsets(insets)
        assertEquals(80, screen.getChildAt(0).layoutParams.height) // the fixed status-bar strip
    }

    @Test
    fun theCallCardShowsOnTopOfTheCallScreenAndGoesAway() {
        ShadowSettings.setCanDrawOverlays(true)
        val overlay = CallOverlay(app, onClose = {}, onRetry = {}, onOpenSite = {})
        assertTrue(overlay.show(CardState.Loading("+380 91 000 00 00")))
        assertTrue(overlay.isShown)
        overlay.render(CardState.Hidden)
        overlay.setOpacity(60)
        overlay.applyPosition()
        overlay.dismiss()
        assertTrue(!overlay.isShown)
    }

    @Test
    fun theCardIsRefusedWithoutTheOverlayPermission() {
        ShadowSettings.setCanDrawOverlays(false)
        assertTrue(!CallOverlay(app, {}, {}, {}).show(CardState.Hidden))
    }

    @Test
    fun theMissedCallNotificationIsPosted() {
        val manager = app.getSystemService(NotificationManager::class.java)
        val entry = HistoryEntry.create(
            time = 1_000, number = "380670001122",
            outcome = LookupOutcome.NotFound("https://example.invalid"), answered = false,
        )
        MissedCallNotifier.post(app, entry)
        val posted = shadowOf(manager).allNotifications.single()
        assertNotNull(posted.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun theCallLogCanBeReadWithTheBundleQuery() {
        Robolectric.buildContentProvider(FakeCallLogProvider::class.java).create(CallLog.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALL_LOG)
        val calls = CallLogReader.read(app, sinceMillis = 1_000)
        assertEquals(4, calls.size)
        assertEquals(3, CallLogScan.group(calls).size)
    }

    @Test
    fun theHistoryIsWrittenAndRead() {
        val entry = HistoryEntry.create(2_000, "380670001122", LookupOutcome.NotFound("u"), answered = true)
        HistoryStore.add(app, entry)
        assertEquals(listOf(entry), HistoryStore.list(app))
    }

    @Test
    fun theCallScreeningRoleExistsOnAndroid10() {
        val roles = app.getSystemService(android.app.role.RoleManager::class.java)
        assertNotNull(roles)
    }
}
