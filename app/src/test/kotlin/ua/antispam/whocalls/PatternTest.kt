package ua.antispam.whocalls

import android.Manifest
import android.provider.ContactsContract
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The blocked-codes list also takes patterns: digits with `*` (any digits) and `?` (one digit). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PatternTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun withPhoneBook() {
        Robolectric.buildContentProvider(FakeContactsProvider::class.java).create(ContactsContract.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
    }

    // ---- what is accepted ----------------------------------------------------------------------------------

    @Test
    fun aPatternIsWrittenInInternationalFormAfterTheSameRulesAsAPrefix() {
        assertEquals("38044*123", AppPrefs.normalizePrefix("044*123"))
        assertEquals("38044*123", AppPrefs.normalizePrefix("+38044*123"))
        assertEquals("38044*123", AppPrefs.normalizePrefix("+380 44 * 123"))
        assertEquals("38067?????99", AppPrefs.normalizePrefix("+38067?????99"))
        assertEquals("48600*", AppPrefs.normalizePrefix("00 48 600*"))
        assertEquals("7495*12", AppPrefs.normalizePrefix("+7 495 * 12"))
    }

    @Test
    fun aPatternThatCouldSwallowACountryOrARegionIsRefused() {
        assertNull(AppPrefs.normalizePrefix("*")) // everything
        assertNull(AppPrefs.normalizePrefix("+7*")) // a whole country
        assertNull(AppPrefs.normalizePrefix("+380*")) // the user's own country
        assertNull(AppPrefs.normalizePrefix("0*")) // all of Ukraine
        assertNull(AppPrefs.normalizePrefix("+0*1234")) // no such code
        assertNull(AppPrefs.normalizePrefix("+" + "1".repeat(21) + "*")) // too long
        assertNull(AppPrefs.normalizePrefix("abc*")) // no digits at all
        assertEquals("38044*", AppPrefs.normalizePrefix("+38044*")) // exactly the minimum of five digits
    }

    @Test
    fun plainPrefixesAreAsBefore() {
        assertEquals("7", AppPrefs.normalizePrefix("+7"))
        assertEquals("38044", AppPrefs.normalizePrefix("044"))
        assertNull(AppPrefs.normalizePrefix("+380"))
        assertNull(AppPrefs.normalizePrefix("04"))
    }

    // ---- matching ------------------------------------------------------------------------------------------

    @Test
    fun aPrefixMatchesTheStartOfANumber() {
        assertTrue(AppPrefs.entryMatches("38044", "380441234567"))
        assertFalse(AppPrefs.entryMatches("38044", "380671234567"))
        assertFalse(AppPrefs.entryMatches("38044", "38043"))
    }

    @Test
    fun starStandsForAnyDigitsIncludingNone() {
        assertTrue(AppPrefs.entryMatches("38044*123", "380441234123"))
        assertTrue(AppPrefs.entryMatches("38044*123", "38044123"))
        assertFalse(AppPrefs.entryMatches("38044*123", "380441234567")) // must end in 123
        assertFalse(AppPrefs.entryMatches("38044*123", "380671234123"))
    }

    @Test
    fun questionMarkStandsForExactlyOneDigit() {
        assertTrue(AppPrefs.entryMatches("38067?????99", "380671234599"))
        assertFalse(AppPrefs.entryMatches("38067?????99", "38067123499")) // one digit short
        assertFalse(AppPrefs.entryMatches("38067?????99", "3806712345699")) // one digit too many
        assertFalse(AppPrefs.entryMatches("38067?????99", "380671234598"))
    }

    @Test
    fun aPatternMatchesTheWholeNumberNotAPart() {
        assertTrue(AppPrefs.entryMatches("38067*9", "380671234599"))
        assertFalse(AppPrefs.entryMatches("38067*9", "3806712345990")) // a trailing digit is not covered
        assertFalse(AppPrefs.entryMatches("38067*9", "1380671234599")) // nor a leading one
    }

    @Test
    fun runsOfStarsAreCollapsedWhenAPatternIsTyped() {
        assertEquals("1*9999", AppPrefs.normalizePrefix("+1***************9999"))
        assertEquals("38044*1*2", AppPrefs.normalizePrefix("044**1***2"))
    }

    @Test
    fun theMatcherAgreesWithTheObviousDefinition() {
        // The same meaning as the regex it replaced, checked on many small cases (the regex is only fine for short ones).
        val random = java.util.Random(7)
        val alphabet = "0123*?"
        repeat(20_000) {
            val entry = (1..random.nextInt(8) + 1).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
            if ('*' !in entry && '?' !in entry) return@repeat
            val key = (1..random.nextInt(10)).map { "0123"[random.nextInt(4)] }.joinToString("")
            val regex = Regex(entry.map { c -> if (c == '*') "\\d*" else if (c == '?') "\\d" else "$c" }.joinToString(""))
            assertEquals("$entry vs $key", regex.matches(key), AppPrefs.entryMatches(entry, key))
        }
        assertFalse(AppPrefs.entryMatches("38044*", "38044abc")) // wildcards stand for digits only
    }

    @Test
    fun aHostilePatternCannotHoldUpACall() {
        // Accepted by the old checks (20 characters, 5 digits) and took ~2.6 s with the regex; the stored form is not
        // collapsed here on purpose, as an older backup could still hold it.
        val hostile = listOf("1***************9999", "1?*?*?*?*?*?*?*?9999", "1*1*1*1*1*1*1*1*1*1*")
        val numbers = listOf("111111111111111", "199999999999998", "380671234567", "1".repeat(15) + "8")
        val started = System.nanoTime()
        repeat(100) { for (entry in hostile) for (number in numbers) AppPrefs.entryMatches(entry, number) }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("100 rounds took $ms ms", ms < 200) // ~2 ms per round at most, against seconds before
        assertTrue(AppPrefs.entryMatches("1***************9999", "1234569999"))
        assertFalse(AppPrefs.entryMatches("1***************9999", "123456999"))
    }

    // ---- how an entry is shown -----------------------------------------------------------------------------

    @Test
    fun entriesAreShownTheWayAPersonWritesThem() {
        assertEquals("044…", AppPrefs.describeEntry("38044"))
        assertEquals("+7…", AppPrefs.describeEntry("7"))
        assertEquals("044*123", AppPrefs.describeEntry("38044*123"))
        assertEquals("067?????99", AppPrefs.describeEntry("38067?????99"))
        assertEquals("+48600*", AppPrefs.describeEntry("48600*"))
    }

    // ---- the rule ------------------------------------------------------------------------------------------

    @Test
    fun aPatternBlocksOnlyTheNumbersItMatches() {
        withPhoneBook()
        assertTrue(AppPrefs.addBlockedPrefix(app, "067?????99"))
        assertEquals(CallPolicy.Verdict.PREFIX, CallPolicy.verdict(app, "+380671234599"))
        assertEquals(CallPolicy.Verdict.PREFIX, CallPolicy.verdict(app, "0671234599"))
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.verdict(app, "+380671234588"))
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.verdict(app, "+380501234599"))
    }

    @Test
    fun aContactIsSparedByAPatternLikeByAnyAutomaticRule() {
        withPhoneBook()
        assertTrue(AppPrefs.addBlockedPrefix(app, "050*2233"))
        assertEquals(CallPolicy.Verdict.PREFIX, CallPolicy.verdict(app, "+380509992233"))
        assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.verdict(app, "+380501112233")) // saved as a contact
    }

    @Test
    fun theSameEntryCannotBeAddedTwiceAndABadOneIsRefused() {
        assertTrue(AppPrefs.addBlockedPrefix(app, "044*123"))
        assertFalse(AppPrefs.addBlockedPrefix(app, "+38044*123"))
        assertFalse(AppPrefs.addBlockedPrefix(app, "+7*"))
        assertEquals(listOf("38044*123"), AppPrefs.blockedPrefixes(app))
    }

    // ---- the editor ----------------------------------------------------------------------------------------

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun texts(root: View) = views(root).filterIsInstance<TextView>().map { it.text.toString() }

    private fun add(activity: MainActivity, text: String) {
        val field = views(activity.window.decorView).filterIsInstance<EditText>().first { it.hint.toString().startsWith("Code or pattern") }
        field.setText(text)
        val add = AppConfig.wrap(app).getString(R.string.ignore_add)
        var row: View = field
        while (views(row).none { it is TextView && it.text.toString() == add }) row = row.parent as View
        views(row).first { it is TextView && it.text.toString() == add }.performClick()
    }

    private fun screen(): MainActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, MainActivity.Page.BLOCKING)).setup().get()
    }

    @Test
    fun aPatternCanBeTypedAndIsListedAsTyped() {
        val activity = screen()
        add(activity, "044*123")
        assertEquals(listOf("38044*123"), AppPrefs.blockedPrefixes(app))
        assertTrue(texts(activity.window.decorView).contains("044*123"))
    }

    @Test
    fun aTooBroadPatternIsRefusedWithAMessage() {
        val activity = screen()
        add(activity, "+7*")
        assertTrue(AppPrefs.blockedPrefixes(app).isEmpty())
        assertEquals(AppConfig.wrap(app).getString(R.string.toast_bad_prefix), org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun theHintExplainsPatterns() {
        val activity = screen()
        assertTrue(views(activity.window.decorView).filterIsInstance<EditText>().any { it.hint.toString() == "Code or pattern: +7, 044, 044*123" })
    }
}
