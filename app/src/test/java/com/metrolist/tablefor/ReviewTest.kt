package com.metrolist.tablefor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewTest {

    private val ana = TableMember("a", "Ana")
    private val ben = TableMember("b", "Ben")
    private val chloe = TableMember("c", "Chloe")
    private val stars = MemberDraft(punctuality = 4, friendliness = 5, reliability = 3)
    private val noShow = MemberDraft(noShow = true)

    // --- Who you can rate ---

    @Test
    fun `you rate everyone at the table but yourself`() {
        assertEquals(listOf(ben, chloe), rateableMembers(listOf(ana, ben, chloe), "a"))
        assertEquals(listOf(ana, chloe), rateableMembers(listOf(ana, ben, chloe), "b"))
    }

    @Test
    fun `you rate nobody at a dinner you weren't at`() {
        assertTrue(rateableMembers(listOf(ana, ben), "x").isEmpty())
        assertTrue(rateableMembers(listOf(ana, ben), "").isEmpty())
    }

    @Test
    fun `each member once, and nobody without an ID`() {
        assertEquals(listOf(ben), rateableMembers(listOf(ana, ben, ben, TableMember("", "?")), "a"))
    }

    @Test
    fun `only the group's current members, whatever entries are left over`() {
        val names = mapOf("a" to "Ana", "b" to "Ben", "left" to "Someone who left")
        assertEquals(listOf(ana, ben), tableMembers(listOf("a", "b"), names))
    }

    @Test
    fun `a member without a name still gets a card`() {
        assertEquals(
            listOf(TableMember("a", "Table member"), TableMember("b", "Table member")),
            tableMembers(listOf("a", "b"), mapOf("b" to " "))
        )
    }

    // --- The list ---

    @Test
    fun `newest first, and without a time last`() {
        fun dinner(id: String, at: Long?) = FinishedDinner(id, "", emptyList(), at)
        assertEquals(
            listOf("new", "old", "unknown"),
            newestFirst(listOf(dinner("unknown", null), dinner("old", 1), dinner("new", 2))).map { it.groupId }
        )
    }

    @Test
    fun `a dinner is to rate until everyone else is rated`() {
        val members = listOf(ben, chloe)
        assertEquals(DinnerStatus.Loading, dinnerStatus(members, null))
        assertEquals(DinnerStatus.Unknown, dinnerStatus(members, SavedRatings.Failed))
        assertEquals(DinnerStatus.ToRate, dinnerStatus(members, SavedRatings.Loaded(emptyMap())))
        assertEquals(DinnerStatus.ToRate, dinnerStatus(members, SavedRatings.Loaded(mapOf("b" to stars))))
        assertEquals(DinnerStatus.Rated, dinnerStatus(members, SavedRatings.Loaded(mapOf("b" to stars, "c" to noShow))))
    }

    @Test
    fun `a dinner is named after its restaurant, or who was there`() {
        assertEquals("Tanaka Ramen", dinnerTitle("Tanaka Ramen", listOf(ben)))
        assertEquals("Dinner with Ben", dinnerTitle("To be decided", listOf(ben)))
        assertEquals("Dinner with Ana, Ben and Chloe", dinnerTitle("", listOf(ana, ben, chloe)))
        assertEquals("Dinner", dinnerTitle("", emptyList()))
    }

    // --- Completeness ---

    @Test
    fun `a card starts empty and incomplete`() {
        val empty = MemberDraft()
        assertTrue(RatingCategory.entries.all { empty.score(it) == null })
        assertFalse(empty.isComplete)
    }

    @Test
    fun `a card needs all three scores`() {
        assertTrue(stars.isComplete)
        assertFalse(stars.copy(punctuality = null).isComplete)
        assertFalse(stars.copy(friendliness = null).isComplete)
        assertFalse(stars.copy(reliability = null).isComplete)
        assertFalse(stars.copy(reliability = 0).isComplete)
        assertFalse(stars.copy(reliability = 6).isComplete)
    }

    @Test
    fun `a no-show needs no scores, and a note alone isn't enough`() {
        assertTrue(noShow.isComplete)
        assertFalse(MemberDraft(notes = "Lovely").isComplete)
    }

    @Test
    fun `submit needs every member to be complete`() {
        val members = listOf(ben, chloe)
        assertFalse(isFormComplete(members, emptyMap()))
        assertFalse(isFormComplete(members, mapOf("b" to stars)))
        assertFalse(isFormComplete(members, mapOf("b" to stars, "c" to MemberDraft(punctuality = 5))))
        assertTrue(isFormComplete(members, mapOf("b" to stars, "c" to noShow)))
        assertFalse(isFormComplete(emptyList(), emptyMap()))
    }

    // --- The batch ---

    @Test
    fun `one document per member, named after the group, the rater and the target`() {
        val documents = ratingDocuments("g", "a", listOf(ben, chloe), mapOf("b" to stars, "c" to noShow))
        assertEquals(listOf("g_a_b", "g_a_c"), documents.map { it.id })
        assertEquals(
            mapOf(
                "groupId" to "g",
                "raterUserId" to "a",
                "targetUserId" to "b",
                "memberName" to "Ben",
                "noShow" to false,
                "punctuality" to 4,
                "friendliness" to 5,
                "reliability" to 3,
                "notes" to ""
            ),
            documents[0].fields
        )
    }

    @Test
    fun `a no-show has null scores, even with stars given before`() {
        val fields = ratingDocuments("g", "a", listOf(ben), mapOf("b" to stars.copy(noShow = true, notes = "Hm"))).single().fields
        assertEquals(true, fields["noShow"])
        for (score in listOf("punctuality", "friendliness", "reliability")) {
            assertTrue(score in fields)
            assertNull(fields[score])
        }
        assertEquals("Hm", fields["notes"])
    }

    @Test
    fun `a note is trimmed, then capped at 500`() {
        fun savedNote(note: String) =
            ratingDocuments("g", "a", listOf(ben), mapOf("b" to stars.copy(notes = note))).single().fields["notes"] as String

        assertEquals("On time", savedNote("  On time\n"))
        assertEquals("", savedNote("   "))
        assertEquals("x".repeat(500), savedNote("  " + "x".repeat(600)))
        assertEquals("x".repeat(500), savedNote("x".repeat(500)))
    }

    @Test
    fun `capping a note doesn't cut an emoji in half`() {
        assertEquals("x".repeat(499), cappedNote("x".repeat(499) + "🍜"))
        assertEquals("x".repeat(498) + "🍜", cappedNote("x".repeat(498) + "🍜"))
    }

    @Test
    fun `a long name is capped at 100, which is all the rules allow`() {
        val fields = ratingDocuments("g", "a", listOf(TableMember("b", "n".repeat(150))), mapOf("b" to stars)).single().fields
        assertEquals("n".repeat(100), fields["memberName"])
    }

    @Test
    fun `an incomplete form, or a rating of yourself, makes no batch`() {
        assertThrows(IllegalArgumentException::class.java) {
            ratingDocuments("g", "a", listOf(ben, chloe), mapOf("b" to stars))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ratingDocuments("g", "a", listOf(ana), mapOf("a" to stars))
        }
    }

    // --- Reading back ---

    @Test
    fun `what's saved reads back the same`() {
        assertEquals(
            MemberDraft(4, 5, 3, notes = "Hi"),
            savedRating(mapOf("noShow" to false, "punctuality" to 4L, "friendliness" to 5L, "reliability" to 3L, "notes" to "Hi"))
        )
        assertEquals(
            MemberDraft(noShow = true),
            savedRating(mapOf("noShow" to true, "punctuality" to null, "friendliness" to null, "reliability" to null, "notes" to ""))
        )
    }

    @Test
    fun `an old slider rating, or a broken one, isn't a saved rating`() {
        val scores = mapOf("punctuality" to 5L, "friendliness" to 5L, "reliability" to 5L, "notes" to "")
        assertNull(savedRating(scores))
        assertNull(savedRating(scores + ("noShow" to "yes")))
        assertNull(savedRating(scores + ("noShow" to false) + ("reliability" to 6L)))
        assertNull(savedRating(scores + ("noShow" to false) + ("reliability" to null)))
        assertNull(savedRating(scores + ("noShow" to false) + ("reliability" to 4.5)))
    }

    // --- Drafts ---

    private val drafts = ReviewDrafts("a")

    /** Changes a member's card to this draft, with nothing saved. */
    private fun ReviewDrafts.set(memberId: String, draft: MemberDraft, saved: MemberDraft? = null) =
        edit("g", memberId, saved) { draft }

    @Test
    fun `the form fills from the saved ratings`() {
        val form = drafts.form("g", listOf(ben, chloe), mapOf("b" to stars))
        assertEquals(stars, form["b"])
        assertEquals(MemberDraft(), form["c"])
    }

    @Test
    fun `a change lies over the saved rating, and only for that member and dinner`() {
        val saved = mapOf("b" to stars, "c" to noShow)
        val edited = drafts.edit("g", "b", stars) { it.withScore(RatingCategory.Friendliness, 1) }
        assertEquals(stars.copy(friendliness = 1), edited.form("g", listOf(ben, chloe), saved)["b"])
        assertEquals(noShow, edited.form("g", listOf(ben, chloe), saved)["c"])
        assertEquals(stars, edited.form("another", listOf(ben), saved)["b"])
    }

    @Test
    fun `changes add up`() {
        val edited = drafts
            .edit("g", "b", null) { it.withScore(RatingCategory.Punctuality, 4) }
            .edit("g", "b", null) { it.withScore(RatingCategory.Friendliness, 5) }
            .edit("g", "b", null) { it.withScore(RatingCategory.Reliability, 3) }
        assertEquals(stars, edited.form("g", listOf(ben), emptyMap())["b"])
    }

    @Test
    fun `a group update leaves the draft alone`() {
        val edited = drafts.set("b", stars)
        val before = edited.form("g", listOf(ben), emptyMap())
        // Someone else's entry appears and Ben's name changes.
        val after = edited.form("g", listOf(TableMember("b", "Benjamin"), chloe), emptyMap())
        assertEquals(before["b"], after["b"])
        assertEquals(MemberDraft(), after["c"])
    }

    @Test
    fun `saved ratings arriving later fill what you haven't touched, and nothing else`() {
        val saved = mapOf("b" to stars.copy(notes = "From my other phone"))
        val edited = drafts.edit("g", "b", null) { it.withScore(RatingCategory.Punctuality, 1) }
        assertEquals(stars.copy(punctuality = 1, notes = "From my other phone"), edited.form("g", listOf(ben), saved)["b"])
        assertTrue(drafts.set("b", noShow).form("g", listOf(ben), saved).getValue("b").noShow)
    }

    @Test
    fun `stars you've given aren't hidden by a no-show saved elsewhere`() {
        assertEquals(stars, drafts.set("b", stars).form("g", listOf(ben), mapOf("b" to noShow))["b"])
        val oneStar = drafts.edit("g", "b", null) { it.withScore(RatingCategory.Punctuality, 4) }
        assertEquals(MemberDraft(punctuality = 4), oneStar.form("g", listOf(ben), mapOf("b" to noShow))["b"])
    }

    @Test
    fun `clearing a saved note stays cleared`() {
        val saved = stars.copy(notes = "Hi")
        val edited = drafts.edit("g", "b", saved) { it.copy(notes = "") }
        assertEquals(stars, edited.form("g", listOf(ben), mapOf("b" to saved))["b"])
    }

    @Test
    fun `drafts stay for the same user, and go on sign-out or a change of user`() {
        val edited = drafts.set("b", stars)
        assertEquals(edited, edited.forUser("a"))
        assertEquals(ReviewDrafts("b"), edited.forUser("b"))
        assertEquals(ReviewDrafts(null), edited.forUser(null))
        assertTrue(edited.forUser(null).forUser("a").edits.isEmpty())
    }

    @Test
    fun `a saved change is forgotten, and a later one is kept`() {
        val edited = drafts.set("b", stars.copy(notes = " Hi ")).set("c", stars)
        val left = edited.withoutSaved("g", mapOf("b" to stars.copy(notes = "Hi"), "c" to noShow))
        assertEquals(setOf("c"), left.edits.getValue("g").keys)
        assertTrue(edited.withoutSaved("g", mapOf("b" to stars.copy(notes = "Hi"), "c" to stars)).edits.isEmpty())
    }

    @Test
    fun `a full note takes no more, so its end isn't lost`() {
        val full = "a".repeat(499) + "z"
        assertEquals(full, editedNote(full, "x$full"))
        assertEquals("a".repeat(499), editedNote(full, "a".repeat(499)))
        assertEquals("x".repeat(500), editedNote("", "x".repeat(600)))
        assertEquals("ab", editedNote("a", "ab"))
    }

    // --- What Submit says ---

    @Test
    fun `it thanks you only for what's on screen`() {
        assertEquals("Saving…", SubmitState(SubmitPhase.Saving).message)
        assertTrue(SubmitState(SubmitPhase.Saved).message!!.startsWith("Thank you"))
        assertNull(SubmitState(SubmitPhase.Saved, editedSince = true).message)
        assertTrue(SubmitState(SubmitPhase.SavedOnPhone).message!!.contains("will sync when you're back online"))
        assertTrue(SubmitState(SubmitPhase.SavedOnPhone, editedSince = true).message!!.contains("aren't saved yet"))
        assertTrue(SubmitState(SubmitPhase.Failed).message!!.contains("couldn't be saved"))
    }
}
