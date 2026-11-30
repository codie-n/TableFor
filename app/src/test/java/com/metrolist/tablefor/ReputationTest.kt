package com.metrolist.tablefor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class ReputationTest {

    private val rated = Reputation(
        score = 4.5666, punctuality = 4.7, friendliness = 4.5, reliability = 4.5, raterCount = 3, dinnerCount = 2
    )

    @Test
    fun `new until three different people have rated you`() {
        for (reputation in listOf(null, rated.copy(raterCount = 0), rated.copy(raterCount = 2))) {
            assertNull(shownScore(reputation))
            assertEquals("New", scoreLabel(reputation))
            assertEquals("Trust Score: New", trustScoreTitle(reputation))
            assertEquals("Shown after 3 people rate you", trustScoreDetail(reputation))
            assertNull(categoryLine(reputation))
        }
    }

    @Test
    fun `from three people on, the score to one decimal`() {
        assertEquals("4.6", scoreLabel(rated))
        assertEquals("Trust Score: 4.6 ★", trustScoreTitle(rated))
        assertEquals("5.0", scoreLabel(rated.copy(score = 5.0)))
        assertEquals("4.0", scoreLabel(rated.copy(score = 3.95)))
        assertEquals("4.6", scoreLabel(rated.copy(raterCount = 40)))
    }

    @Test
    fun `how many people over how many dinners`() {
        assertEquals("From 3 people over 2 dinners", trustScoreDetail(rated))
        assertEquals("From 5 people over 1 dinner", trustScoreDetail(rated.copy(raterCount = 5, dinnerCount = 1)))
    }

    @Test
    fun `the category line has the three averages to one decimal`() {
        assertEquals("Punctuality 4.7 · Friendliness 4.5 · Reliability 4.5", categoryLine(rated))
        assertEquals(
            "Punctuality 5.0 · Friendliness 4.3 · Reliability 3.7",
            categoryLine(rated.copy(punctuality = 5.0, friendliness = 13 / 3.0, reliability = 11 / 3.0))
        )
    }

    @Test
    fun `someone without a score is new, however many raters they have`() {
        assertEquals("New", scoreLabel(rated.copy(score = null)))
        assertEquals("Shown after 3 people rate you", trustScoreDetail(rated.copy(score = null)))
    }

    @Test
    fun `a decimal point in every language`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("4.6", scoreLabel(rated))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `a document reads as the score script writes it`() {
        assertEquals(
            Reputation(4.5, 5.0, 4.5, 4.0, raterCount = 3, dinnerCount = 2),
            reputationFrom(
                mapOf(
                    "score" to 4.5, "punctuality" to 5L, "friendliness" to 4.5, "reliability" to 4L,
                    "ratingCount" to 4L, "raterCount" to 3L, "dinnerCount" to 2L, "noShowCount" to 1L
                )
            )
        )
    }

    @Test
    fun `someone with no-shows only reads as new`() {
        val noShows = reputationFrom(
            mapOf(
                "score" to null, "punctuality" to null, "friendliness" to null, "reliability" to null,
                "ratingCount" to 0L, "raterCount" to 0L, "dinnerCount" to 0L, "noShowCount" to 3L
            )
        )
        assertEquals("New", scoreLabel(noShows))
        assertEquals("Shown after 3 people rate you", trustScoreDetail(noShows))
    }

    @Test
    fun `a broken document is no reputation, rather than a crash`() {
        assertNull(reputationFrom(emptyMap()))
        assertNull(reputationFrom(mapOf("raterCount" to "3", "dinnerCount" to 2L)))
        assertEquals("New", scoreLabel(reputationFrom(mapOf("score" to "5", "raterCount" to 3L, "dinnerCount" to 1L))))
    }
}
