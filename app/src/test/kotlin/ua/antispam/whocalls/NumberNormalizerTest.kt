package ua.antispam.whocalls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NumberNormalizerTest {
    @Test
    fun ukrainianE164_triesNationalFormFirst() {
        assertEquals(listOf("0950001463", "380950001463"), NumberNormalizer.candidates("+380950001463"))
    }

    @Test
    fun ukrainianNational_alsoTriesInternationalForm() {
        assertEquals(listOf("0950001463", "380950001463"), NumberNormalizer.candidates("095 000-14-63"))
    }

    @Test
    fun doubleZeroPrefix_isTreatedAsInternational() {
        assertEquals(listOf("0950001463", "380950001463"), NumberNormalizer.candidates("00380950001463"))
        assertEquals(listOf("48123456789"), NumberNormalizer.candidates("0048 123 456 789"))
    }

    @Test
    fun foreignNumber_isDigitsOnly() {
        assertEquals(listOf("48123456789"), NumberNormalizer.candidates("+48 123 456 789"))
    }

    @Test
    fun hiddenAndServiceNumbers_haveNoCandidates() {
        assertEquals(emptyList<String>(), NumberNormalizer.candidates(null))
        assertEquals(emptyList<String>(), NumberNormalizer.candidates(""))
        assertEquals(emptyList<String>(), NumberNormalizer.candidates("*111#"))
        assertEquals(emptyList<String>(), NumberNormalizer.candidates("112"))
        assertNull(NumberNormalizer.key("   "))
    }

    @Test
    fun sameNumberInDifferentSpellings_hasSameKey() {
        val keys = listOf("+380950001463", "0950001463", "380950001463", "00380950001463", "+38 (095) 000 14 63")
            .map { NumberNormalizer.key(it) }
        assertEquals(1, keys.toSet().size)
    }

    @Test
    fun extraLinePrefix818_isCutOffBeforeLookup() {
        val expected = listOf("0671234567", "380671234567")
        assertEquals(expected, NumberNormalizer.candidates("818380671234567"))
        assertEquals(expected, NumberNormalizer.candidates("+818 380 67 123 45 67"))
        assertEquals(expected, NumberNormalizer.candidates("00818380671234567"))
        assertEquals(expected, NumberNormalizer.candidates("8180671234567"))
    }

    @Test
    fun numberWithExtraLinePrefix_isTheSameCallerAsWithout() {
        assertEquals(NumberNormalizer.key("+380671234567"), NumberNormalizer.key("818380671234567"))
        assertEquals("+380 67 123 45 67", NumberNormalizer.pretty("818380671234567"))
    }

    @Test
    fun genuineNumbersStartingWith818_areLeftAlone() {
        // Japan (+81) mobile and landline numbers are at most 12 digits.
        assertEquals(listOf("818012345678"), NumberNormalizer.candidates("+81 80 1234 5678"))
        assertEquals(listOf("81831234567"), NumberNormalizer.candidates("+81 83 123 4567"))
        // A Ukrainian number that merely contains 818 later on is untouched.
        assertEquals(listOf("0678181234", "380678181234"), NumberNormalizer.candidates("0678181234"))
    }

    @Test
    fun pretty_formatsUkrainianAndForeignNumbers() {
        assertEquals("+380 95 000 14 63", NumberNormalizer.pretty("0950001463"))
        assertEquals("+380 95 000 14 63", NumberNormalizer.pretty("+380950001463"))
        assertEquals("+48123456789", NumberNormalizer.pretty("+48123456789"))
    }
}
