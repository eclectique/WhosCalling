package ua.antispam.whocalls

import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The segmented controls and the backup buttons are compact, single-line and centred. (Real text metrics.) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xxhdpi")
class UiStyleTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val dm get() = app.resources.displayMetrics
    private fun dp(v: Int) = (v * dm.density).toInt()

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun main(language: String): MainActivity {
        AppPrefs.setLanguage(app, language)
        return Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.APP)).setup().get()
    }

    private fun measureAt(view: View, widthDp: Int) =
        view.measure(MeasureSpec.makeMeasureSpec(dp(widthDp), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))

    @Test
    fun everySegmentIsOneLineAndTheSameHeight() {
        for (lang in listOf(AppPrefs.LANG_UK, AppPrefs.LANG_EN)) {
            val activity = main(lang)
            val row = activity.segmentedRow(
                listOf(
                    AppPrefs.LANG_SYSTEM to activity.getString(R.string.lang_system),
                    AppPrefs.LANG_UK to "Українська",
                    AppPrefs.LANG_EN to "English",
                ),
                AppPrefs.LANG_SYSTEM,
            ) {}
            measureAt(row, 296) // a 360 dp phone: card inner width
            val segments = views(row).filterIsInstance<TextView>()
            assertEquals(3, segments.size)
            assertTrue(segments.all { it.maxLines == 1 })
            assertEquals("same height in $lang", 1, segments.map { it.measuredHeight }.toSet().size)
            assertTrue("fits a 360 dp phone in $lang", row.measuredWidth <= dp(296))
        }
    }

    @Test
    fun theSegmentedPillIsCentredAndSizedToItsContent() {
        val activity = main(AppPrefs.LANG_UK)
        val row = activity.segmentedRow(listOf("a" to "Світла", "b" to "Темна"), "a") {}
        assertEquals(Gravity.CENTER_HORIZONTAL, row.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
        val pill = row.getChildAt(0)
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, pill.layoutParams.width)
    }

    @Test
    fun theTitlesAboveSegmentedRowsAreCentredToo() {
        val activity = main(AppPrefs.LANG_EN)
        val titles = views(activity.window.decorView).filterIsInstance<TextView>()
            .filter { it.text.toString() in setOf("Language", "Theme") }
        assertEquals(2, titles.size)
        assertTrue(titles.all { (it.gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.CENTER_HORIZONTAL })
    }

    @Test
    fun exportAndImportAreCompactIconButtonsCentredAsAPair() {
        val activity = main(AppPrefs.LANG_EN)
        val export = views(activity.window.decorView).first { it is TextView && it.text.toString() == "Export" } as TextView
        val import = views(activity.window.decorView).first { it is TextView && it.text.toString() == "Import" } as TextView
        val pair = export.parent as LinearLayout
        assertTrue(pair === import.parent)
        assertEquals(Gravity.CENTER_HORIZONTAL, pair.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
        for (button in listOf(export, import)) {
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, button.layoutParams.width) // not stretched across the card
            assertNotNull("icon on ${button.text}", button.compoundDrawablesRelative[0])
        }
        measureAt(pair, 296)
        assertTrue("the pair is narrower than the card", pair.getChildAt(0).measuredWidth + pair.getChildAt(1).measuredWidth < dp(296))
    }

    @Test
    fun theSystemOptionIsShortEnoughForOneLine() {
        assertEquals("System", AppConfig.wrap(app).also { AppPrefs.setLanguage(app, AppPrefs.LANG_EN) }.let { AppConfig.wrap(app).getString(R.string.theme_system) })
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        assertEquals("Системна", AppConfig.wrap(app).getString(R.string.lang_system))
    }
}
