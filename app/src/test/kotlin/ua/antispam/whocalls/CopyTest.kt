package ua.antispam.whocalls

import android.content.ClipboardManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A long press copies a number or a comment; the cards in the app also copy the number's link on the site. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CopyTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun english() = AppPrefs.setLanguage(app, AppPrefs.LANG_EN)

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun clipboard() = app.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()

    private val url = "https://www.telefonnyjdovidnyk.com.ua/nomer/0500007806"
    private val long = "Телефонують нібито зі служби безпеки банку. ".repeat(20).trim()

    private fun card(onBlock: (() -> Unit)? = null, style: CardStyle = CardStyle.EVERYTHING, comment: String = long): ResultCardView {
        val view = ResultCardView(AppConfig.wrap(app), 600, null, {}, {}, style, onBlock)
        val info = NumberInfo(url, 82, Level.DANGEROUS, 28, "14.10.2026", null, listOf(PageComment(Level.DANGEROUS, "Небезпечний", comment, "14.10.2026")))
        view.render(CardState.Done("+380 50 000 78 06", LookupOutcome.Found(info)))
        return view
    }

    private fun ResultCardView.text(value: String) = views(this).filterIsInstance<TextView>().first { it.text.toString() == value }

    @Test
    fun aLongPressOnTheNumberCopiesIt() {
        val view = card()
        assertTrue(view.text("+380 50 000 78 06").performLongClick())
        assertEquals("+380 50 000 78 06", clipboard())
    }

    @Test
    fun aLongPressOnACommentCopiesAllOfItEvenWhenTheCardShortensIt() {
        val view = card(style = CardStyle()) // the on-call look cuts comments at 400 characters
        val shown = views(view).filterIsInstance<TextView>().first { it.text.startsWith("Телефонують") }
        assertTrue(shown.text.length < long.length)
        assertTrue((shown.parent as View).performLongClick())
        assertEquals(long, clipboard())
    }

    @Test
    fun theCompactCommentKeepsWholeEmojiAndLettersWithCombiningAccents() {
        val prefix = "a".repeat(399)
        for (symbol in listOf("📞", "e\u0301", "👩‍💻")) {
            val original = prefix + symbol + "!"
            val view = card(style = CardStyle(), comment = original)
            val shown = view.text(prefix + "…")
            assertTrue((shown.parent as View).performLongClick())
            assertEquals(original, clipboard())
        }
    }

    @Test
    fun theCardsInTheAppCopyTheLinkToTheNumbersPage() {
        val view = card()
        val button = view.text("Copy link")
        assertTrue(button.isShown || button.visibility == View.VISIBLE)
        button.performClick()
        assertEquals(url, clipboard())
    }

    @Test
    fun theOnCallCardKeepsItsTwoActions() {
        val view = card(onBlock = {})
        assertEquals(View.GONE, view.text("Copy link").visibility)
    }

    @Test
    fun aLongPressOnAHistoryRowCopiesItsNumber() {
        val entry = HistoryEntry.create(System.currentTimeMillis(), "380500007806", LookupOutcome.NotFound(url), answered = false)
        val row = AppConfig.wrap(app).callRow(entry, System.currentTimeMillis())
        assertTrue(row.performLongClick())
        assertEquals("+380 50 000 78 06", clipboard())
        val hidden = AppConfig.wrap(app).callRow(HistoryEntry.hidden(System.currentTimeMillis()), System.currentTimeMillis())
        assertFalse(hidden.isLongClickable) // nothing to copy
    }
}
