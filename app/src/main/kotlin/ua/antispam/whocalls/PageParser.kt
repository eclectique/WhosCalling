package ua.antispam.whocalls

/**
 * Extracts the danger level and comments from a `/nomer/<number>` page of
 * telefonnyjdovidnyk.com.ua. Plain regex parsing keeps the app dependency-free; every
 * pattern below mirrors markup seen on the live site.
 */
object PageParser {
    private val PERCENT = Regex("""id="progress-bar-inner-text">\s*(\d{1,3})\s*%""")
    private val RANK = Regex("""id="progress-bar-inner"\s+class="progress-bar-rank(\d)""")
    private val COUNT = Regex("""id="count-comments">\s*(\d+)""")
    private val LAST_RATING =
        Regex("""Остання оцінка:\s*</strong>\s*</td>\s*<td[^>]*>\s*(\d{2}\.\d{2}\.\d{4})""")
    private val OWNER = Regex("""<span>\s*Цей номер належить[^:<]*:\s*([^<]+?)\s*</span>""")

    private val PAGE_LINK = Regex("""data-page=["'](\d+)["']""")

    private const val COMMENT_ITEM = "<div class=\"comment-item"
    private val COMMENT_RANK = Regex("""<strong class="rank r\d">(.*?)</strong>""", RegexOption.DOT_MATCHES_ALL)
    private val COMMENT_TEXT = Regex("""<p class="comment-text">(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
    private val COMMENT_DATE = Regex("""<span class="date">(.*?)</span>""", RegexOption.DOT_MATCHES_ALL)

    private val BR = Regex("""(?i)<br\s*/?>""")
    private val P_END = Regex("""(?i)</p\s*>""")
    private val TAG = Regex("""<[^>]*>""")
    private val SPACES = Regex("""[ \t ]+""")
    private val ENTITY = Regex("""&(#[xX][0-9a-fA-F]+|#\d+|[a-zA-Z]+);""")

    private val NAMED_ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "nbsp" to " ", "laquo" to "«", "raquo" to "»", "times" to "×",
        "hellip" to "…", "mdash" to "—", "ndash" to "–", "copy" to "©",
    )

    /** Returns null when [html] is not a number page (e.g. a captcha or error page). */
    fun parse(html: String, url: String): NumberInfo? {
        val percent = PERCENT.find(html)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)
            ?: return null
        val rank = RANK.find(html)?.groupValues?.get(1)?.toIntOrNull()
        val comments = parseComments(html)
        val count = COUNT.find(html)?.groupValues?.get(1)?.toIntOrNull() ?: comments.size
        val level = when {
            count == 0 -> Level.NONE
            else -> Level.fromRank(rank) ?: Level.fromPercent(percent)
        }
        return NumberInfo(
            url = url,
            percent = percent,
            level = level,
            ratingCount = count,
            lastRatingDate = LAST_RATING.find(html)?.groupValues?.get(1),
            owner = OWNER.find(html)?.groupValues?.get(1)?.let(::htmlToText)?.takeIf { it.isNotBlank() },
            comments = comments,
            pages = parsePages(html),
        )
    }

    /** The highest page number in the comments pagination (`data-page="2"` links); 1 when there is none. */
    internal fun parsePages(html: String): Int =
        PAGE_LINK.findAll(html).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull()?.coerceAtLeast(1) ?: 1

    internal fun parseComments(html: String): List<PageComment> =
        html.split(COMMENT_ITEM).drop(1).mapNotNull { part ->
            // Numbers without ratings get a placeholder "message from the site administrator".
            if (part.contains("comment-text-default")) return@mapNotNull null
            val rankText = COMMENT_RANK.find(part)?.groupValues?.get(1)?.let(::htmlToText).orEmpty()
            val text = COMMENT_TEXT.find(part)?.groupValues?.get(1)?.let(::htmlToText).orEmpty()
            val date = COMMENT_DATE.find(part)?.groupValues?.get(1)?.let(::htmlToText).orEmpty()
            if (rankText.isEmpty() && text.isEmpty()) {
                null
            } else {
                PageComment(Level.fromLabel(rankText), rankText, text, date)
            }
        }

    internal fun htmlToText(fragment: String): String {
        var s = fragment.replace(BR, "\n").replace(P_END, "\n").replace(TAG, "")
        s = decodeEntities(s)
        return s.lines()
            .joinToString("\n") { it.replace(SPACES, " ").trim() }
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    internal fun decodeEntities(s: String): String = ENTITY.replace(s) { m ->
        val name = m.groupValues[1]
        val codePoint = when {
            name.startsWith("#x") || name.startsWith("#X") -> name.drop(2).toIntOrNull(16)
            name.startsWith("#") -> name.drop(1).toIntOrNull()
            else -> null
        }
        when {
            codePoint != null && Character.isValidCodePoint(codePoint) -> String(Character.toChars(codePoint))
            codePoint == null -> NAMED_ENTITIES[name] ?: m.value
            else -> m.value
        }
    }
}
