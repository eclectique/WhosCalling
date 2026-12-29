package ua.antispam.whocalls

import android.Manifest
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.junit.After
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
import org.robolectric.shadows.ShadowSettings

/** The home screen keeps the everyday things; the settings sit behind five category rows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeScreenTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun english() = AppPrefs.setLanguage(app, AppPrefs.LANG_EN)

    @After
    fun overlayOff() = ShadowSettings.setCanDrawOverlays(false)

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun shown(activity: MainActivity) =
        views(activity.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    private fun home() = Robolectric.buildActivity(MainActivity::class.java).setup().get()

    private fun ready() {
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG)
    }

    @Test
    fun theHomeScreenHasTheSearchTheEntriesAndTheCategories() {
        ready()
        val texts = shown(home())
        assertTrue(views(home().window.decorView).any { it is EditText && it.hint == "Number to check" })
        for (entry in listOf("Call history", "Statistics", "Call log scan", "Diagnostics", "Demo")) {
            assertTrue("entry $entry", texts.contains(app.getString(titleOf(entry))))
        }
        assertTrue(texts.contains("Settings"))
        for (category in listOf("Blocking", "Call card", "Notifications", "Access & permissions", "App")) {
            assertTrue("category $category", texts.any { it.equals(category, ignoreCase = true) })
        }
        // The settings themselves are no longer on this screen.
        assertFalse(texts.contains(app.getString(R.string.block_title)))
        assertFalse(texts.contains(app.getString(R.string.backup_title)))
    }

    private fun titleOf(entry: String) = when (entry) {
        "Call history" -> R.string.history_title
        "Statistics" -> R.string.stats_title
        "Call log scan" -> R.string.scan_title
        "Diagnostics" -> R.string.diag_title
        else -> R.string.demo_title
    }

    @Test
    fun theCategoryRowsSummariseWhatIsSet() {
        ready()
        AppPrefs.addBlockedNumber(app, "+380501112233")
        AppPrefs.addBlockedPrefix(app, "+7")
        AppPrefs.setAutoBlockDangerous(app, true)
        val texts = shown(home())
        assertTrue(texts.contains("List: 1 · Codes: 1 · Rules on: 1"))
        assertTrue(texts.contains("Language, theme, updates, proxy, backup"))
        assertTrue(texts.any { it.startsWith("Missing: ") }) // contacts, notifications, the role, battery
    }

    @Test
    fun aCategoryRowOpensItsPage() {
        ready()
        val activity = home()
        views(activity.window.decorView).first { it is TextView && it.text.toString() == "Blocking" }.let { (it.parent.parent as View).performClick() }
        val next = shadowOf(activity).nextStartedActivity
        assertEquals(MainActivity.Page.BLOCKING.name, next.getStringExtra(MainActivity.EXTRA_PAGE))
        val page = Robolectric.buildActivity(MainActivity::class.java, next).setup().get()
        val texts = shown(page)
        assertTrue(texts.contains(app.getString(R.string.block_title)))
        assertTrue(texts.contains(app.getString(R.string.auto_title)))
        assertTrue(texts.contains(app.getString(R.string.ignore_title)))
        assertFalse(texts.contains("Settings")) // no home-screen parts on a category page
    }

    @Test
    fun returningHomeAppliesLanguageAndThemeChosenOnTheSettingsPage() {
        AppPrefs.setThemeMode(app, AppPrefs.THEME_LIGHT)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertTrue(shown(controller.get()).contains("Settings"))
        controller.pause().stop()
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        AppPrefs.setThemeMode(app, AppPrefs.THEME_DARK)
        controller.restart().start().resume()
        shadowOf(Looper.getMainLooper()).idle()
        val expected = AppConfig.wrap(app)
        val current = controller.get()
        assertTrue(shown(current).contains(expected.getString(R.string.settings_title)))
        assertEquals(expected.getColor(R.color.bg), current.getColor(R.color.bg))
        controller.pause().stop().destroy()
    }

    @Test
    fun theSearchButtonIsASmallRoundIconAndTheCardSitsFlatUnderTheRow() {
        ready()
        val activity = home()
        val button = views(activity.window.decorView).first { it.contentDescription == app.getString(R.string.manual_check) }
        assertEquals((42 * app.resources.displayMetrics.density).toInt(), button.layoutParams.height)
        val showCard = MainActivity::class.java.getDeclaredMethod("showCard", CardState::class.java).apply { isAccessible = true }
        showCard.invoke(activity, CardState.Loading("+380 50 000 78 06"))
        val card = views(activity.window.decorView).filterIsInstance<ResultCardView>().single()
        assertEquals(0f, card.elevation)
        assertFalse("not inside the search frame", generateSequence(card.parent as View?) { it.parent as? View }.any { it === button.parent })
    }

    /** Records whether a child asked it not to take the touch stream (what a scrolling page does on a drag). */
    private class RecordingPage(context: android.content.Context) : android.widget.FrameLayout(context) {
        var disallowed = false
        override fun requestDisallowInterceptTouchEvent(disallow: Boolean) {
            disallowed = disallowed || disallow
            super.requestDisallowInterceptTouchEvent(disallow)
        }
    }

    @Test
    fun aLongCommentListKeepsTheDragForItselfInsideTheScrollingScreen() {
        val page = RecordingPage(app)
        val list = MaxHeightScrollView(app, maxHeightPx = 200)
        list.addView(View(app).apply { minimumHeight = 1_000 }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        page.addView(list)
        page.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2_000, View.MeasureSpec.AT_MOST))
        page.layout(0, 0, 400, page.measuredHeight)
        assertEquals(200, list.height)
        assertTrue(list.canScroll)
        assertTrue(list.isNestedScrollingEnabled) // what is left at either end goes on to the page
        list.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 100f, 100f, 0))
        assertTrue(page.disallowed)

        val shortPage = RecordingPage(app)
        val shortList = MaxHeightScrollView(app, maxHeightPx = 200)
        shortList.addView(View(app).apply { minimumHeight = 50 }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        shortPage.addView(shortList)
        shortPage.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2_000, View.MeasureSpec.AT_MOST))
        shortPage.layout(0, 0, 400, shortPage.measuredHeight)
        shortList.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0))
        assertFalse("nothing to scroll: the page keeps the drag", shortPage.disallowed)
    }

    @Test
    fun theChecklistStaysOnTheHomeScreenOnlyWhileSomethingEssentialIsMissing() {
        val notReady = shown(home())
        assertTrue(notReady.contains(app.getString(R.string.setup_overlay_title)))
        ready()
        val readyTexts = shown(home())
        assertFalse(readyTexts.contains(app.getString(R.string.setup_overlay_title)))
        val access = shown(Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.ACCESS)).setup().get())
        assertTrue(access.contains(app.getString(R.string.setup_overlay_title))) // still reachable under its category
    }
}
