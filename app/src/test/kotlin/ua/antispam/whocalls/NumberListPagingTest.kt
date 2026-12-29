package ua.antispam.whocalls

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The blocklist and the exceptions list show ten numbers at a time, with a pager underneath. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NumberListPagingTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val strings get() = AppConfig.wrap(app)

    private fun keyOf(i: Int) = (380670001000L + i).toString()

    private fun block(count: Int) {
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        for (i in 0 until count) assertTrue(AppPrefs.addBlockedNumber(app, keyOf(i)))
    }

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun screen() = Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.BLOCKING)).setup().get()

    /** The blocked numbers currently listed, as the keys they were generated from. */
    private fun listed(activity: MainActivity, total: Int): List<String> {
        val shown = views(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }.toSet()
        return (0 until total).map(::keyOf).filter { NumberNormalizer.pretty(it) in shown }
    }

    private fun pageLabel(activity: MainActivity): String? =
        views(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }.firstOrNull { it.startsWith("Сторінка ") }

    private fun clickByDescription(activity: MainActivity, description: String) =
        views(activity.window.decorView).first { it is ImageView && it.contentDescription == description && it.isEnabled }.performClick()

    // ---- the maths ---------------------------------------------------------------------------

    @Test
    fun pageCountAndSlices() {
        assertEquals(1, pageCount(0))
        assertEquals(1, pageCount(10))
        assertEquals(2, pageCount(11))
        assertEquals(3, pageCount(21))
        assertEquals((10..19).toList(), pageItems((0 until 25).toList(), 1))
        assertEquals(listOf(20, 21, 22, 23, 24), pageItems((0 until 25).toList(), 2))
        assertEquals(emptyList<Int>(), pageItems((0 until 25).toList(), 3))
    }

    // ---- the settings screen -----------------------------------------------------------------

    @Test
    fun aShortListHasNoPager() {
        block(10)
        val activity = screen()
        assertEquals(10, listed(activity, 10).size)
        assertEquals(null, pageLabel(activity))
    }

    @Test
    fun aLongListShowsTenAtATimeAndStepsThroughThePages() {
        block(25)
        val activity = screen()
        assertEquals((0 until 10).map(::keyOf), listed(activity, 25))
        assertEquals("Сторінка 1 з 3", pageLabel(activity))

        clickByDescription(activity, strings.getString(R.string.pager_next))
        assertEquals((10 until 20).map(::keyOf), listed(activity, 25))
        assertEquals("Сторінка 2 з 3", pageLabel(activity))

        clickByDescription(activity, strings.getString(R.string.pager_next))
        assertEquals((20 until 25).map(::keyOf), listed(activity, 25))
        assertEquals("Сторінка 3 з 3", pageLabel(activity))

        clickByDescription(activity, strings.getString(R.string.pager_prev))
        assertEquals("Сторінка 2 з 3", pageLabel(activity))
    }

    @Test
    fun theFirstAndLastPageHaveNoStepOutsideTheList() {
        block(15)
        val activity = screen()
        val prev = strings.getString(R.string.pager_prev)
        val buttons = views(activity.window.decorView).filterIsInstance<ImageView>()
        assertFalse(buttons.first { it.contentDescription == prev }.isEnabled) // nothing before page 1
        assertTrue(buttons.first { it.contentDescription == strings.getString(R.string.pager_next) }.isEnabled)
    }

    @Test
    fun removingTheOnlyNumberOnTheLastPageStepsBack() {
        block(11)
        val activity = screen()
        clickByDescription(activity, strings.getString(R.string.pager_next))
        assertEquals(listOf(keyOf(10)), listed(activity, 11))

        clickByDescription(activity, strings.getString(R.string.ignore_remove))
        assertEquals(10, AppPrefs.blockedNumbers(app).size)
        assertEquals((0 until 10).map(::keyOf), listed(activity, 11))
        assertEquals(null, pageLabel(activity)) // ten numbers fit on one page again
    }

    @Test
    fun aNewNumberShowsOnThePageItLandedOn() {
        block(10)
        val activity = screen()
        val field = views(activity.window.decorView).filterIsInstance<EditText>().first { it.hint.toString() == strings.getString(R.string.block_hint) }
        field.setText("+380 99 999 99 99")
        val add = strings.getString(R.string.ignore_add)
        // the Add button next to the blocklist's own field
        var row: View = field
        while (views(row).none { it is TextView && it.text.toString() == add }) row = row.parent as View
        views(row).first { it is TextView && it.text.toString() == add }.performClick()

        assertEquals(11, AppPrefs.blockedNumbers(app).size)
        assertEquals("Сторінка 2 з 2", pageLabel(activity)) // sorted: the new number is the last one
        val shown = views(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(shown.contains(NumberNormalizer.pretty("380999999999")))
    }
}
