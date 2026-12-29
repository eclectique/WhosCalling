package ua.antispam.whocalls

/**
 * Danger scale used by the website, from harmless to dangerous. [siteLabel] is the Ukrainian
 * word the site prints (used for parsing); [labelRes] is the translated label shown to the user.
 */
enum class Level(val siteLabel: String, val labelRes: Int, val color: Int) {
    USEFUL("Корисний", R.string.level_useful, 0xFF2E9E4F.toInt()),
    SAFE("Безпечний", R.string.level_safe, 0xFF3E8F72.toInt()),
    NEUTRAL("Нейтральний", R.string.level_neutral, 0xFF2F80C4.toInt()),
    ANNOYING("Надокучливий", R.string.level_annoying, 0xFFE8821E.toInt()),
    DANGEROUS("Небезпечний", R.string.level_dangerous, 0xFFD0312D.toInt()),
    NONE("Оцінок немає", R.string.level_none, 0xFF6B7280.toInt());

    companion object {
        /** The site colours its progress bar with `progress-bar-rank1..5`. */
        fun fromRank(rank: Int?): Level? = when (rank) {
            1 -> USEFUL
            2 -> SAFE
            3 -> NEUTRAL
            4 -> ANNOYING
            5 -> DANGEROUS
            else -> null
        }

        fun fromPercent(percent: Int): Level = when {
            percent < 13 -> USEFUL
            percent < 38 -> SAFE
            percent < 63 -> NEUTRAL
            percent < 88 -> ANNOYING
            else -> DANGEROUS
        }

        fun fromLabel(text: String): Level? =
            entries.firstOrNull { it != NONE && it.siteLabel.equals(text.trim(), ignoreCase = true) }
    }
}

data class PageComment(
    val level: Level?,
    val rankText: String,
    val text: String,
    val date: String,
)

data class NumberInfo(
    val url: String,
    /** "Ступінь небезпеки", 0..100. */
    val percent: Int,
    val level: Level,
    val ratingCount: Int,
    val lastRatingDate: String?,
    val owner: String?,
    val comments: List<PageComment>,
    /** How many pages of comments the site has for this number (the page holds the first ~12; the rest is at `<url>/p/N`). */
    val pages: Int = 1,
)

sealed interface LookupOutcome {
    data class Found(val info: NumberInfo) : LookupOutcome

    /** The site has no page for this number (it shows a reCAPTCHA form instead). */
    data class NotFound(val url: String) : LookupOutcome

    data class Failure(val reason: Reason, val url: String?, val httpCode: Int = 0) : LookupOutcome {
        /** [BANNED]: the site has blocked this IP address (its own ban page), not a passing limit. */
        enum class Reason { BAD_NUMBER, NO_CONNECTION, PARSE_ERROR, RATE_LIMITED, HTTP_ERROR, BANNED }
    }
}

/** What the result card is currently showing. */
sealed interface CardState {
    data class Loading(val number: String) : CardState
    data class Done(val number: String, val outcome: LookupOutcome) : CardState
    data object Hidden : CardState
}
