package ua.antispam.whocalls

import android.app.AlertDialog
import android.content.ClipboardManager
import android.view.View
import android.view.ViewGroup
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
import org.robolectric.shadows.ShadowDialog

/** Tapping a number in the call-log scan opens the card with its comments, plus actions for that number. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScanDetailsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private val comments = listOf(
        PageComment(Level.DANGEROUS, Level.DANGEROUS.siteLabel, "Просять назвати код із SMS", "14.10.2026"),
        PageComment(Level.ANNOYING, Level.ANNOYING.siteLabel, "Дзвонять по кілька разів на день", "11.10.2026"),
    )

    private fun info() = NumberInfo("https://example.invalid/nomer/0910000000", 92, Level.DANGEROUS, 14, "14.10.2026", "ТОВ «Приклад»", comments)

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun texts(root: View) = views(root).filterIsInstance<TextView>().map { it.text.toString() }

    /** A number with [count] long comments, each several times the 400 characters the popup keeps. */
    private fun longInfo(count: Int) = NumberInfo(
        "https://example.invalid/nomer/0910000000", 92, Level.DANGEROUS, count, "14.10.2026", null,
        List(count) { PageComment(Level.DANGEROUS, Level.DANGEROUS.siteLabel, "Коментар №$it " + "дуже довгий текст ".repeat(40) + "КІНЕЦЬ$it", "14.10.2026") },
    )

    private fun scanScreen(shown: NumberInfo = info()): ScanActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        val activity = Robolectric.buildActivity(ScanActivity::class.java).setup().get()
        val now = System.currentTimeMillis()
        val target = CallLogScan.group(listOf(LoggedCall("+380910000000", "380910000000", now - 3_600_000, answered = false))).single()
        val other = CallLogScan.group(listOf(LoggedCall("+48600000000", "48600000000", now - 7_200_000, answered = true))).single()
        activity.showFinished(listOf(target, other), listOf(LookupOutcome.Found(shown), LookupOutcome.NotFound("https://example.invalid")), skipped = 0)
        return activity
    }

    /** The row of a number: the clickable ancestor of the text showing it. */
    private fun rowOf(activity: ScanActivity, number: String): View {
        var v: View = views(activity.window.decorView).first { it is TextView && it.text.toString() == number }
        while (!v.hasOnClickListeners()) v = v.parent as View
        return v
    }

    private fun openCard(activity: ScanActivity, number: String = "+380 91 000 00 00"): AlertDialog {
        rowOf(activity, number).performClick()
        return ShadowDialog.getLatestDialog() as AlertDialog
    }

    private fun clickAction(dialog: AlertDialog, label: Int) {
        val text = AppConfig.wrap(app).getString(label) // the dialog is in the language chosen in the app
        views(dialog.window!!.decorView).first { it is TextView && it.text.toString() == text }.performClick()
    }

    // ---- the card ---------------------------------------------------------------------------

    @Test
    fun scanResultUsesTheChosenLanguagesPluralForms() {
        val counts = listOf(0, 1, 2, 5, 11, 21, 22)
        val expected = mapOf(
            AppPrefs.LANG_EN to listOf("0 numbers", "1 number", "2 numbers", "5 numbers", "11 numbers", "21 numbers", "22 numbers"),
            AppPrefs.LANG_UK to listOf("0 номерів", "1 номер", "2 номери", "5 номерів", "11 номерів", "21 номер", "22 номери"),
        )
        for ((language, phrases) in expected) {
            AppPrefs.setLanguage(app, language)
            val resources = AppConfig.wrap(app).resources
            for ((count, phrase) in counts.zip(phrases)) {
                val line = resources.getQuantityString(R.plurals.scan_done, count, count)
                assertEquals(if (language == AppPrefs.LANG_EN) "Done: $phrase checked." else "Готово. Перевірено $phrase.", line)
            }
        }
    }

    @Test
    fun tappingARatedNumberShowsItsCardWithTheComments() {
        val dialog = openCard(scanScreen())
        assertTrue(dialog.isShowing)
        val shown = texts(dialog.window!!.decorView)
        assertTrue(shown.contains("НЕБЕЗПЕЧНИЙ"))
        assertTrue(shown.contains("Просять назвати код із SMS"))
        assertTrue(shown.contains("Дзвонять по кілька разів на день"))
        assertTrue(shown.contains("Власник: ТОВ «Приклад»"))
    }

    @Test
    fun theCardForAnUnknownNumberSaysSo() {
        val dialog = openCard(scanScreen(), "+48600000000")
        assertTrue(texts(dialog.window!!.decorView).contains("НЕМАЄ В БАЗІ"))
    }

    @Test
    fun theScreenTellsTheUserToTapANumber() {
        assertTrue(texts(scanScreen().window.decorView).any { it.contains("Торкніться номера") })
    }

    @Test
    fun theDialogOffersTheThreeActions() {
        val shown = texts(openCard(scanScreen()).window!!.decorView)
        assertTrue(shown.contains("Знайти в журналі дзвінків"))
        assertTrue(shown.contains("Заблокувати номер"))
        assertTrue(shown.contains("У винятки"))
    }

    // ---- actions ----------------------------------------------------------------------------

    @Test
    fun addToExceptionsPutsTheNumberOnTheListAndClosesTheCard() {
        val dialog = openCard(scanScreen())
        clickAction(dialog, R.string.history_add_exception)
        assertEquals(listOf("380910000000"), AppPrefs.ignoredNumbers(app))
        assertFalse(dialog.isShowing)
    }

    @Test
    fun blockPutsTheNumberOnTheBlocklistAndNextTimeOffersToUnblock() {
        val activity = scanScreen()
        clickAction(openCard(activity), R.string.action_block)
        assertTrue(AppPrefs.isBlocked(app, "+380910000000"))
        assertEquals(listOf("380910000000"), AppPrefs.blockedNumbers(app))

        val again = texts(openCard(activity).window!!.decorView)
        assertTrue(again.contains("Прибрати з чорного списку"))
        clickAction(ShadowDialog.getLatestDialog() as AlertDialog, R.string.action_unblock)
        assertFalse(AppPrefs.isBlocked(app, "+380910000000"))
    }

    @Test
    fun theCallLogOpensAndTheNumberIsCopiedForTheSearchBox() {
        val activity = scanScreen()
        clickAction(openCard(activity), R.string.action_call_log)

        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip!!
        assertEquals("+380910000000", clip.getItemAt(0).text.toString())
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
        assertEquals("vnd.android.cursor.dir/calls", intent.type)
    }

    @Test
    fun theCloseButtonDismissesTheCard() {
        val dialog = openCard(scanScreen())
        clickAction(dialog, R.string.card_close)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(dialog.isShowing)
    }

    // ---- layout and all the comments ---------------------------------------------------------

    @Test
    fun closeIsTheLastCentredButtonWithRoomAboveIt() {
        val dialog = openCard(scanScreen())
        val closeText = AppConfig.wrap(app).getString(R.string.card_close)
        val close = views(dialog.window!!.decorView).first { it is TextView && it.text.toString() == closeText } as TextView
        val content = close.parent as android.widget.LinearLayout
        assertEquals(content.childCount - 1, content.indexOfChild(close)) // under the card and the three action buttons
        assertEquals(android.view.Gravity.CENTER, close.gravity)
        val params = close.layoutParams as android.widget.LinearLayout.LayoutParams
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, params.width)
        assertTrue(params.topMargin >= app.resources.displayMetrics.density * 18)
        // no corner button of the system dialog any more
        assertTrue(dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.visibility != View.VISIBLE)
    }

    @Test
    fun everyCommentIsShownWholeAndNothingIsLeftOnTheSite() {
        val dialog = openCard(scanScreen(longInfo(25)))
        val shown = texts(dialog.window!!.decorView)
        for (i in 0 until 25) assertTrue("comment $i whole", shown.any { it.startsWith("Коментар №$i ") && it.endsWith("КІНЕЦЬ$i") })
        assertFalse(shown.any { it.startsWith("…і ще") }) // no "…and N more on the site" note
    }

    @Test
    fun commentsFromFurtherPagesAreAppendedToTheCard() {
        val card = ResultCardView(app, 400, onClose = null, onRetry = {}, onOpenSite = {}, style = CardStyle.EVERYTHING)
        val first = info()
        card.render(CardState.Done("+380 91 000 00 00", LookupOutcome.Found(first)))
        card.appendComments(listOf(PageComment(Level.NEUTRAL, Level.NEUTRAL.siteLabel, "Коментар з другої сторінки", "01.10.2026")))
        card.setLoadingMore(true)
        val shown = texts(card)
        assertTrue(shown.contains("Просять назвати код із SMS"))
        assertTrue(shown.contains("Коментар з другої сторінки"))
        assertTrue(shown.contains("Loading more comments…") || shown.contains("Завантажую ще коментарі…"))
        card.setLoadingMore(false)
        assertFalse(texts(card).any { it.contains("ще коментарі") || it.contains("Loading more") })
    }
}
