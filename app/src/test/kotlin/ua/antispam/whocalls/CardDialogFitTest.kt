package ua.antispam.whocalls

import android.app.AlertDialog
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The card dialog must show the card, every action button and "Close" on the screen at once, however many comments
 * there are: the comment list takes only the height that is left. (Real text metrics, so native graphics.)
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class CardDialogFitTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val dm get() = app.resources.displayMetrics
    private fun dp(v: Int) = (v * dm.density).toInt()

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun info(comments: Int, words: Int) = NumberInfo(
        "https://example.invalid/nomer/0910000000", 92, Level.DANGEROUS, comments, "14.10.2026", null,
        List(comments) { PageComment(Level.DANGEROUS, Level.DANGEROUS.siteLabel, "Коментар №$it " + "дуже довгий текст ".repeat(words), "14.10.2026") },
    )

    private class Shown(val column: LinearLayout, val list: MaxHeightScrollView) {
        val listContent: View get() = list.getChildAt(0)
    }

    private fun open(comments: Int, words: Int = 30, actions: Int = 3): Shown {
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val acts = List(actions) { DialogAction(R.string.history_add_exception) {} }
        val dialog = activity.showCardDialog(CardState.Done("+380 91 000 00 00", LookupOutcome.Found(info(comments, words))), acts)
        val decor = dialog.dialog.window!!.decorView
        val closeText = AppConfig.wrap(app).getString(R.string.card_close)
        val close = views(decor).first { it is TextView && it.text.toString() == closeText }
        val column = close.parent as LinearLayout
        // As the dialog lays it out: the width of a dialog, the height unbounded (the column sits in a ScrollView).
        column.measure(MeasureSpec.makeMeasureSpec((dm.widthPixels * 0.85f).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        return Shown(column, views(decor).filterIsInstance<MaxHeightScrollView>().single())
    }

    @Test
    fun manyCommentsStillLeaveRoomForEveryButton() {
        val shown = open(comments = 25)
        val budget = (dm.heightPixels * 0.86f).toInt()
        assertTrue("column ${shown.column.measuredHeight} within $budget", shown.column.measuredHeight <= budget)
        assertTrue(shown.list.measuredHeight >= dp(120))
        assertTrue("the list scrolls", shown.listContent.measuredHeight > 0 && shown.list.measuredHeight < shown.listContent.measuredHeight)
    }

    @Test
    fun aShortListIsNotStretchedOrCut() {
        val shown = open(comments = 2, words = 2)
        val budget = (dm.heightPixels * 0.86f).toInt()
        assertTrue(shown.column.measuredHeight <= budget)
        assertEquals(shown.listContent.measuredHeight, shown.list.measuredHeight) // everything visible, nothing to scroll
    }

    @Test
    @Config(qualifiers = "w360dp-h480dp-xxhdpi")
    fun onAVeryShortScreenTheListKeepsItsMinimumAndTheDialogScrolls() {
        val shown = open(comments = 25)
        assertEquals(dp(120), shown.list.measuredHeight)
        assertTrue(shown.column.measuredHeight > (dm.heightPixels * 0.86f).toInt()) // the outer scroll takes over here
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xxhdpi")
    fun historyBlockExceptionDeleteAndCloseFitOnASmallPortraitScreen() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val activity = Robolectric.buildActivity(HistoryActivity::class.java).setup().get()
        val dialog = activity.showCardDialog(
            CardState.Done("+380 91 000 00 00", LookupOutcome.Found(info(25, 30))),
            listOf(DialogAction(R.string.history_add_exception) {}, DialogAction(R.string.history_delete_entry) {}),
            blockNumber = "380910000000",
        )
        val decor = dialog.dialog.window!!.decorView
        val close = views(decor).filterIsInstance<TextView>().first { it.text.toString() == "Close" }
        val column = close.parent as LinearLayout
        column.measure(MeasureSpec.makeMeasureSpec((dm.widthPixels * 0.85f).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        column.layout(0, 0, column.measuredWidth, column.measuredHeight)
        assertTrue("all actions fit: ${column.measuredHeight}", column.measuredHeight <= (dm.heightPixels * 0.86f).toInt())
        val block = views(decor).filterIsInstance<TextView>().single { it.text.toString() == "Block this number" }
        assertEquals(View.VISIBLE, block.visibility)
        assertTrue(block.height >= dp(40))
        assertTrue(close.bottom <= column.measuredHeight)
    }
}
