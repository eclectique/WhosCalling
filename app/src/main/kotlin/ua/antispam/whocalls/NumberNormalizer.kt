package ua.antispam.whocalls

/**
 * Turns whatever the phone reports ("+380 95 000-14-63", "0950001463", "00380950001463", ...)
 * into the forms the website uses in `/nomer/<number>` URLs.
 *
 * The site keeps *separate* pages for `0XXXXXXXXX` and `380XXXXXXXXX`, and a number may exist
 * under only one of them, so Ukrainian numbers yield two candidates (national form first).
 */
object NumberNormalizer {
    private const val MIN_DIGITS = 7
    private const val MAX_DIGITS = 15

    /**
     * Calls to an extra line can arrive with a service prefix "818" in front of the full Ukrainian number
     * (818 380 67 123 45 67). It is cut off so the real number is looked up. The length checks keep genuine
     * numbers safe: Japanese numbers (+81 8x…) are at most 12 digits, the stripped shapes are 15 and 13.
     */
    private const val EXTRA_LINE_PREFIX = "818"

    /** Digits only, "00" and the extra-line prefix dropped; null for hidden numbers and short service codes. */
    fun canonicalDigits(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        // An internet call can report "380441234567@sip2.example.com": the digits of the host are not part of the number.
        var digits = raw.substringBefore('@').filter { it in '0'..'9' }
        if (digits.startsWith("00")) digits = digits.drop(2)
        if (hasExtraLinePrefix(digits)) digits = digits.drop(EXTRA_LINE_PREFIX.length)
        return digits.takeIf { it.length in MIN_DIGITS..MAX_DIGITS }
    }

    private fun hasExtraLinePrefix(digits: String) = when {
        digits.length == 15 && digits.startsWith(EXTRA_LINE_PREFIX + "380") -> true // 818 + 380XXXXXXXXX
        digits.length == 13 && digits.startsWith(EXTRA_LINE_PREFIX + "0") -> true // 818 + 0XXXXXXXXX
        else -> false
    }

    /** Stable key for "is this the same call as before". */
    fun key(raw: String?): String? {
        val d = canonicalDigits(raw) ?: return null
        return when {
            d.length == 10 && d.startsWith("0") -> "38$d"
            else -> d
        }
    }

    /** `/nomer/` path segments to try, in priority order. */
    fun candidates(raw: String?): List<String> {
        val d = canonicalDigits(raw) ?: return emptyList()
        return when {
            d.length == 12 && d.startsWith("380") -> listOf("0" + d.drop(3), d)
            d.length == 10 && d.startsWith("0") -> listOf(d, "38$d")
            else -> listOf(d)
        }
    }

    /** Ukrainian mobile operator codes (the two digits after +380) that start with 3-6; everything else there is a city code. */
    internal val MOBILE_CODES_3_TO_6 = setOf("39", "50", "63", "66", "67", "68")

    /**
     * A Ukrainian city (landline) number: [key] is +380 and nine digits, and its area code starts with 3, 4, 5 or 6
     * (044 Kyiv, 032 Lviv, 048 Odesa, 056 Dnipro, 057 Kharkiv, 0412 Zhytomyr ...) without being a mobile operator code
     * (039, 050, 063, 066, 067, 068). Mobile numbers (09x, 073), toll-free and premium numbers (0800, 0900) and every
     * foreign number are not landlines. The 9-digit length keeps odd shapes out.
     */
    fun isUkrainianLandline(key: String?): Boolean {
        if (key == null || key.length != 12 || !key.startsWith("380")) return false
        val area = key.substring(3, 5)
        return area[0] in '3'..'6' && area !in MOBILE_CODES_3_TO_6
    }

    /** Human-readable form for the card, e.g. "+380 95 000 14 63". */
    fun pretty(raw: String?): String {
        val key = key(raw) ?: return raw?.trim().orEmpty()
        return if (key.length == 12 && key.startsWith("380")) {
            val r = key.drop(3)
            "+380 ${r.substring(0, 2)} ${r.substring(2, 5)} ${r.substring(5, 7)} ${r.substring(7, 9)}"
        } else {
            "+$key"
        }
    }
}
