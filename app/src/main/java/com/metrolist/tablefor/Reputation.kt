package com.metrolist.tablefor

import java.util.Locale

// How someone's reputation is shown. Plain Kotlin: nothing here needs Android or Firebase.

/** How many different people have to rate someone before their score shows. */
const val MIN_RATERS_FOR_SCORE = 3

/** Someone's numbers, from their `reputation` document. Nobody has one until they've been rated. */
data class Reputation(
    val score: Double?,
    val punctuality: Double?,
    val friendliness: Double?,
    val reliability: Double?,
    val raterCount: Int,
    val dinnerCount: Int
)

/** The score to show, or null while someone is still "New". */
fun shownScore(reputation: Reputation?): String? =
    reputation?.takeIf { it.raterCount >= MIN_RATERS_FOR_SCORE }?.score?.let(::oneDecimal)

/** "4.6", or "New". */
fun scoreLabel(reputation: Reputation?): String = shownScore(reputation) ?: "New"

/** The Profile tab's headline: "Trust Score: 4.6 ★", or "Trust Score: New". */
fun trustScoreTitle(reputation: Reputation?): String =
    "Trust Score: " + (shownScore(reputation)?.let { "$it ★" } ?: "New")

/** The line under it: who the score comes from, or when it will show. */
fun trustScoreDetail(reputation: Reputation?): String {
    if (reputation == null || shownScore(reputation) == null) return "Shown after $MIN_RATERS_FOR_SCORE people rate you"
    return "From ${counted(reputation.raterCount, "person", "people")} over " +
        counted(reputation.dinnerCount, "dinner", "dinners")
}

/** "Punctuality 4.7 · Friendliness 4.5 · Reliability 4.6", or null while someone is still "New". */
fun categoryLine(reputation: Reputation?): String? {
    if (reputation == null || shownScore(reputation) == null) return null
    val averages = listOf(
        RatingCategory.Punctuality to reputation.punctuality,
        RatingCategory.Friendliness to reputation.friendliness,
        RatingCategory.Reliability to reputation.reliability
    )
    return averages
        .mapNotNull { (category, average) -> average?.let { "${category.label} ${oneDecimal(it)}" } }
        .joinToString(" · ")
        .ifEmpty { null }
}

/** A `reputation` document's fields, or null if they aren't numbers as the score script writes them. */
fun reputationFrom(fields: Map<String, Any?>): Reputation? {
    val raterCount = (fields["raterCount"] as? Number)?.toInt() ?: return null
    val dinnerCount = (fields["dinnerCount"] as? Number)?.toInt() ?: return null
    return Reputation(
        score = average(fields["score"]),
        punctuality = average(fields["punctuality"]),
        friendliness = average(fields["friendliness"]),
        reliability = average(fields["reliability"]),
        raterCount = raterCount,
        dinnerCount = dinnerCount
    )
}

// Firestore stores a whole average, such as 5, as a Long.
private fun average(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }

private fun oneDecimal(value: Double): String = String.format(Locale.US, "%.1f", value)

private fun counted(count: Int, one: String, many: String): String = "$count ${if (count == 1) one else many}"
