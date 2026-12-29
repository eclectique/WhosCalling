package ua.antispam.whocalls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** "Mobile · Kyivstar", "City · Kyiv", "Foreign · Poland": a description from the code of the number alone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NumberKindTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun describe(key: String?, language: String): String? {
        AppPrefs.setLanguage(app, language)
        return NumberKind.describe(AppConfig.wrap(app), key)
    }

    // ---- the kind ------------------------------------------------------------------------------------------

    @Test
    fun mobileNumbersNameTheOperatorTheCodeWasIssuedTo() {
        val expected = mapOf(
            "380671234567" to "Київстар", "380391234567" to "Київстар", "380681234567" to "Київстар", "380961234567" to "Київстар",
            "380971234567" to "Київстар", "380981234567" to "Київстар",
            "380501112233" to "Vodafone", "380661234567" to "Vodafone", "380951234567" to "Vodafone", "380991234567" to "Vodafone",
            "380631234567" to "lifecell", "380731234567" to "lifecell", "380931234567" to "lifecell",
            "380911234567" to "3Mob", "380921234567" to "Інтертелеком", "380941234567" to "Інтертелеком",
        )
        for ((key, operator) in expected) assertEquals(key, NumberKind.Kind.Mobile(operator), NumberKind.kindOf(key))
    }

    @Test
    fun cityNumbersNameTheRegion() {
        assertEquals(NumberKind.Kind.City("Київ" to "Kyiv"), NumberKind.kindOf("380441234567"))
        assertEquals(NumberKind.Kind.City("Львів" to "Lviv"), NumberKind.kindOf("380322345678"))
        assertEquals(NumberKind.Kind.City("Житомир" to "Zhytomyr"), NumberKind.kindOf("380412345678")) // a three-digit code
        assertEquals(NumberKind.Kind.City("Київська область" to "Kyiv region"), NumberKind.kindOf("380451234567"))
    }

    @Test
    fun specialAndForeignNumbers() {
        assertEquals(NumberKind.Kind.TollFree, NumberKind.kindOf("380800123456"))
        assertEquals(NumberKind.Kind.Premium, NumberKind.kindOf("380900123456"))
        assertEquals(NumberKind.Kind.UkrainianOther, NumberKind.kindOf("380891234567"))
        assertEquals(NumberKind.Kind.Foreign(listOf("PL")), NumberKind.kindOf("48600000000"))
        assertEquals(NumberKind.Kind.Foreign(listOf("RU", "KZ")), NumberKind.kindOf("79161234567"))
        assertEquals(NumberKind.Kind.Foreign(listOf("GB")), NumberKind.kindOf("442071234567"))
        assertEquals(NumberKind.Kind.Foreign(listOf("BY")), NumberKind.kindOf("375291234567")) // a three-digit calling code
    }

    @Test
    fun nothingIsGuessedForOddInput() {
        assertNull(NumberKind.kindOf(null))
        assertNull(NumberKind.kindOf(""))
        assertNull(NumberKind.kindOf("38067123")) // a truncated Ukrainian number
        assertNull(NumberKind.kindOf("999999999999")) // no such calling code
    }

    // ---- the words -------------------------------------------------------------------------------------------

    @Test
    fun ukrainianWording() {
        assertEquals("Мобільний · Київстар", describe("380671234567", AppPrefs.LANG_UK))
        assertEquals("Мобільний · Vodafone", describe("380501112233", AppPrefs.LANG_UK))
        assertEquals("Міський · Київ", describe("380441234567", AppPrefs.LANG_UK))
        assertEquals("Безкоштовний (0800)", describe("380800123456", AppPrefs.LANG_UK))
        assertEquals("Преміум (0900)", describe("380900123456", AppPrefs.LANG_UK))
        assertEquals("Український номер", describe("380891234567", AppPrefs.LANG_UK))
        assertEquals("Закордонний · Польща", describe("48600000000", AppPrefs.LANG_UK))
    }

    @Test
    fun englishWording() {
        assertEquals("Mobile · Kyivstar", describe("380671234567", AppPrefs.LANG_EN))
        assertEquals("Mobile · Intertelecom", describe("380921234567", AppPrefs.LANG_EN))
        assertEquals("City · Kyiv", describe("380441234567", AppPrefs.LANG_EN))
        assertEquals("Toll-free (0800)", describe("380800123456", AppPrefs.LANG_EN))
        assertEquals("Premium (0900)", describe("380900123456", AppPrefs.LANG_EN))
        assertEquals("Ukrainian number", describe("380891234567", AppPrefs.LANG_EN))
        assertEquals("Foreign · Poland", describe("48600000000", AppPrefs.LANG_EN))
        assertTrue(describe("79161234567", AppPrefs.LANG_EN)!!.startsWith("Foreign · Russia / Kazakhstan"))
    }

    @Test
    fun anUnknownNumberHasNoDescription() {
        assertNull(describe(null, AppPrefs.LANG_EN))
        assertNull(describe("999999999999", AppPrefs.LANG_UK))
    }
}
