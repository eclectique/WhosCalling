package ua.antispam.whocalls

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The own blocklist as a plain CSV/text file: one number per line (international form, with a header line), so it can be
 * kept, edited in a spreadsheet or moved to another phone. Reading is forgiving: the first field of every line is taken
 * as a number in any common spelling, quotes and a header line are ignored, and what is not a number is counted. A field
 * with a letter in it is never a number: spreadsheets turn long numbers into "3.80956E+11", whose digits are another number.
 */
internal object BlocklistCsv {
    const val MIME = "text/csv"
    const val MAX_NUMBERS = 2_000

    /** Some spreadsheets start a UTF-8 file with a byte-order mark; it is not part of the first field. */
    private val BOM = 0xFEFF.toChar()

    class Parsed(val numbers: List<String>, val skipped: Int, val limitReached: Boolean)

    fun fileName(now: Long = System.currentTimeMillis()): String =
        "antispam-blocklist-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now)) + ".csv"

    fun export(numbers: List<String>): String = (listOf("number") + numbers.map { "+$it" }).joinToString("\r\n") + "\r\n"

    fun parse(text: String): Parsed {
        val keys = LinkedHashSet<String>()
        var skipped = 0
        var limitReached = false
        text.removePrefix(BOM.toString()).lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEachIndexed { index, line ->
            val first = line.split(',', ';', '\t').first().trim().trim('"').trim()
            val key = if (first.any { it.isLetter() }) null else NumberNormalizer.key(first)
            when {
                key != null -> if (keys.size < MAX_NUMBERS) {
                    keys += key
                } else if (key !in keys) {
                    skipped++
                    limitReached = true
                }
                index == 0 && first.all { it.isLetter() } -> Unit // the header line ("number")
                else -> skipped++
            }
        }
        return Parsed(keys.toList(), skipped, limitReached)
    }
}
