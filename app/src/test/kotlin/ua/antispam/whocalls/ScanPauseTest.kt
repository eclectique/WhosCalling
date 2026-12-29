package ua.antispam.whocalls

import android.Manifest
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import kotlin.random.Random

/** The call-log scan waits a random five seconds or more before each number, and stops when the site turns it away. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScanPauseTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun english() = AppPrefs.setLanguage(app, AppPrefs.LANG_EN)

    @Test
    fun thePauseIsRandomBetweenTheChoiceAndTwiceIt() {
        val random = Random(1)
        for (choice in AppPrefs.SCAN_PAUSE_OPTIONS) {
            val pauses = (1..500).map { AppPrefs.nextScanPauseMs(choice, random) }
            assertTrue(pauses.all { it in choice * 1_000L..choice * 2_000L })
            assertTrue("it varies", pauses.toSet().size > 100)
        }
    }

    @Test
    fun thePauseIsNeverShorterThanFiveSeconds() {
        assertEquals(5, AppPrefs.scanPauseSec(app)) // the default: 5 to 10 s
        AppPrefs.setScanPauseSec(app, 1)
        AppPrefs.setScanPauseSec(app, 3)
        assertEquals(5, AppPrefs.scanPauseSec(app)) // shorter choices do not exist
        assertTrue((1..200).all { AppPrefs.nextScanPauseMs(1) >= 5_000L })
        AppPrefs.setScanPauseSec(app, 20)
        assertEquals(20, AppPrefs.scanPauseSec(app))
    }

    @Test
    fun theSitesBanPageIsRecognised() {
        assertTrue(LookupClient.isBanPage("<h1>Your IP address is banned</h1><p>If you keep getting this error, contact us</p>"))
        assertFalse(LookupClient.isBanPage("<div class=\"comment-text\">banned from calling me</div>"))
        assertEquals(
            "The site has blocked your IP address. Lookups won't work until the site's owners lift the block.",
            app.failureText(LookupOutcome.Failure(LookupOutcome.Failure.Reason.BANNED, null)),
        )
    }

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    @Test
    fun whileTheSiteHasTurnedTheScanAwayItDoesNotStart() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS)
        AppPrefs.setScanBlockedUntil(app, System.currentTimeMillis() + AppPrefs.SCAN_OFF_AFTER_BAN_MS)
        val activity = Robolectric.buildActivity(ScanActivity::class.java).setup().get()
        views(activity.window.decorView).first { it is TextView && it.text.toString() == "Scan" }.performClick()
        assertTrue(ShadowToast.getTextOfLatestToast().startsWith("The site limited or blocked the requests, so the scan is off until "))
        assertTrue(views(activity.window.decorView).any { it is TextView && it.text.toString() == "Scan" }) // still idle
    }

    @Test
    fun theScanOffersThePauseChoices() {
        val activity = Robolectric.buildActivity(ScanActivity::class.java).setup().get()
        val texts = views(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(texts.contains("Pause between numbers"))
        assertTrue(texts.containsAll(listOf("5–10 s", "10–20 s", "20–40 s", "30–60 s")))
    }
}
