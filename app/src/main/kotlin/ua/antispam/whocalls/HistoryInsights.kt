package ua.antispam.whocalls

/** What the call history says about repeat callers: how often a number called and which ones are worth blocking. */
internal object HistoryInsights {
    /** A number that keeps calling and is rated high: [calls] entries in the history, [percent] / [level] from its latest rating. */
    class Suggestion(val number: String, val calls: Int, val percent: Int, val level: Level?)

    const val MIN_CALLS = 3
    const val MIN_PERCENT = 60
    const val MAX_SUGGESTIONS = 3

    /** How many entries of the history belong to [key]. */
    fun callCount(entries: List<HistoryEntry>, key: String): Int = if (key.isEmpty()) 0 else entries.count { it.number == key }

    /**
     * Numbers that called at least [minCalls] times, whose latest rating is at least [minPercent], and that are not already
     * blocked or on the exceptions list; the most frequent first. [entries] are newest first, as the history keeps them.
     */
    fun suggestions(
        entries: List<HistoryEntry>,
        blocked: Set<String>,
        ignored: Set<String>,
        minCalls: Int = MIN_CALLS,
        minPercent: Int = MIN_PERCENT,
        max: Int = MAX_SUGGESTIONS,
    ): List<Suggestion> = entries
        .filter { it.number.isNotEmpty() && it.number !in blocked && it.number !in ignored }
        .groupBy { it.number }
        .mapNotNull { (number, calls) ->
            val rated = calls.asSequence()
                .filter { it.kind == HistoryEntry.Kind.FOUND && it.ratings > 0 && it.level != null && it.ratedAt > 0 }
                .maxByOrNull { it.ratedAt } ?: return@mapNotNull null
            if (calls.size >= minCalls && rated.percent >= minPercent) Suggestion(number, calls.size, rated.percent, rated.level) else null
        }
        .sortedWith(compareByDescending<Suggestion> { it.calls }.thenByDescending { it.percent }.thenBy { it.number })
        .take(max)
}
