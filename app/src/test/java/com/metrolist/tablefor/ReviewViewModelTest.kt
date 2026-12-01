package com.metrolist.tablefor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReviewViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val repository = FakeReviewRepository(signedInAs = "a")
    private val stars = MemberDraft(punctuality = 4, friendliness = 5, reliability = 3)

    private fun dinner(id: String, at: Long = 1, members: List<String> = listOf("a", "b")) =
        FinishedDinner(id, "To be decided", members.map { TableMember(it, it.uppercase()) }, at)

    /** Signed in as "a", with dinner "g" open and nothing rated yet. */
    private fun openDinner(saved: Map<String, MemberDraft> = emptyMap()): ReviewViewModel {
        val viewModel = ReviewViewModel(repository)
        repository.sendDinners("a", listOf(dinner("g")))
        repository.sendRatings("g", "a", saved)
        viewModel.openDinner("g")
        return viewModel
    }

    private fun ReviewViewModel.form() = formOf(dinners.first { it.groupId == "g" })
    private fun ReviewViewModel.phase() = submitStateOf("g")?.phase

    // --- The list and the dot ---

    @Test
    fun `dinners come newest first, with a status each and a dot while one is to rate`() {
        val viewModel = ReviewViewModel(repository)
        assertEquals(DinnersLoad.Loading, viewModel.dinnersLoad)
        repository.sendDinners("a", listOf(dinner("old", 1), dinner("new", 2)))
        assertEquals(listOf("new", "old"), viewModel.dinners.map { it.groupId })
        assertEquals(DinnerStatus.Loading, viewModel.statusOf(viewModel.dinners[0]))
        assertFalse(viewModel.hasDinnersToRate)

        repository.sendRatings("new", "a", mapOf("b" to stars))
        assertFalse(viewModel.hasDinnersToRate)
        repository.sendRatings("old", "a", emptyMap())
        assertTrue(viewModel.hasDinnersToRate)
        assertEquals(DinnerStatus.Rated, viewModel.statusOf(viewModel.dinners[0]))
        assertEquals(DinnerStatus.ToRate, viewModel.statusOf(viewModel.dinners[1]))

        repository.sendRatings("old", "a", mapOf("b" to stars))
        assertFalse(viewModel.hasDinnersToRate)
    }

    @Test
    fun `a list that can't load says so`() {
        val viewModel = ReviewViewModel(repository)
        repository.sendDinners("a", null)
        assertEquals(DinnersLoad.Failed, viewModel.dinnersLoad)
    }

    @Test
    fun `when your ratings can't load, the dinner isn't marked and can't be overwritten`() {
        val viewModel = ReviewViewModel(repository)
        repository.sendDinners("a", listOf(dinner("g")))
        repository.sendRatings("g", "a", null)
        assertEquals(DinnerStatus.Unknown, viewModel.statusOf(viewModel.dinners[0]))
        viewModel.editRating("g", "b") { stars }
        viewModel.submitRatings("g")
        assertTrue(repository.submits.isEmpty())
    }

    // --- The form ---

    @Test
    fun `it can't be changed until your saved ratings are in`() {
        val viewModel = ReviewViewModel(repository)
        repository.sendDinners("a", listOf(dinner("g")))
        viewModel.editRating("g", "b") { MemberDraft(punctuality = 1) }
        repository.sendRatings("g", "a", mapOf("b" to stars))
        assertEquals(stars, viewModel.form()["b"])
    }

    @Test
    fun `nothing is written before Submit, and an incomplete form can't be submitted`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { MemberDraft(punctuality = 4) }
        viewModel.submitRatings("g")
        assertTrue(repository.submits.isEmpty())
        assertNull(viewModel.submitStateOf("g"))
    }

    @Test
    fun `a draft survives a group update and going back to the list`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { stars }
        repository.sendDinners("a", listOf(dinner("g"), dinner("another", 2)))
        viewModel.closeDinner()
        assertNull(viewModel.openDinnerId)
        viewModel.openDinner("g")
        assertEquals(stars, viewModel.form()["b"])
    }

    @Test
    fun `a long note is capped while typing`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { it.copy(notes = editedNote(it.notes, "x".repeat(600))) }
        assertEquals(500, viewModel.form().getValue("b").notes.length)
    }

    // --- Submit ---

    @Test
    fun `submit writes one batch, says it's saving, and thanks you once it's confirmed`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { stars }
        viewModel.submitRatings("g")
        assertEquals(listOf("g_a_b"), repository.submits.single().documents.map { it.id })
        assertEquals(SubmitPhase.Saving, viewModel.phase())

        repository.submits.single().answer.complete(Unit)
        assertEquals(SubmitPhase.Saved, viewModel.phase())
    }

    @Test
    fun `without an answer for 3 seconds it's saved on the phone, then thanks you when it syncs`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { stars }
        viewModel.submitRatings("g")
        main.advanceBy(2_999)
        assertEquals(SubmitPhase.Saving, viewModel.phase())
        main.advanceBy(1)
        assertEquals(SubmitPhase.SavedOnPhone, viewModel.phase())
        main.advanceBy(60_000)
        assertEquals(SubmitPhase.SavedOnPhone, viewModel.phase())

        repository.submits.single().answer.complete(Unit)
        assertEquals(SubmitPhase.Saved, viewModel.phase())
    }

    @Test
    fun `a refusal says so and keeps the form`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { stars }
        viewModel.submitRatings("g")
        repository.sendRatings("g", "a", mapOf("b" to stars)) // the phone's copy
        repository.submits.single().answer.completeExceptionally(IllegalStateException("refused"))
        repository.sendRatings("g", "a", emptyMap()) // rolled back
        assertEquals(SubmitPhase.Failed, viewModel.phase())
        assertEquals(stars, viewModel.form()["b"])
    }

    @Test
    fun `a refusal after it was saved on the phone says so too`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { stars }
        viewModel.submitRatings("g")
        main.advanceBy(3_000)
        repository.submits.single().answer.completeExceptionally(IllegalStateException("refused"))
        assertEquals(SubmitPhase.Failed, viewModel.phase())
        assertEquals(stars, viewModel.form()["b"])
    }

    @Test
    fun `only the latest Submit updates the screen`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { stars }
        viewModel.submitRatings("g")
        main.advanceBy(3_000)
        viewModel.editRating("g", "b") { stars.copy(punctuality = 1) }
        viewModel.submitRatings("g")
        assertEquals(SubmitPhase.Saving, viewModel.phase())

        repository.submits[0].answer.complete(Unit)
        assertEquals(SubmitPhase.Saving, viewModel.phase())
        repository.submits[1].answer.complete(Unit)
        assertEquals(SubmitPhase.Saved, viewModel.phase())
    }

    @Test
    fun `an older Submit's confirmation doesn't drop the newer one's draft`() {
        val newer = stars.copy(punctuality = 1)
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { stars }
        viewModel.submitRatings("g")
        main.advanceBy(3_000)
        viewModel.editRating("g", "b") { newer }
        viewModel.submitRatings("g")
        repository.sendRatings("g", "a", mapOf("b" to newer)) // the phone's copy, with both
        repository.submits[0].answer.complete(Unit)
        repository.submits[1].answer.completeExceptionally(IllegalStateException("refused"))
        repository.sendRatings("g", "a", mapOf("b" to stars)) // the newer one rolled back
        assertEquals(SubmitPhase.Failed, viewModel.phase())
        assertEquals(newer, viewModel.form()["b"])
    }

    @Test
    fun `once confirmed, the form follows what's saved`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { stars }
        viewModel.submitRatings("g")
        repository.sendRatings("g", "a", mapOf("b" to stars))
        repository.submits.single().answer.complete(Unit)
        val fromAnotherPhone = stars.copy(punctuality = 2)
        repository.sendRatings("g", "a", mapOf("b" to fromAnotherPhone))
        assertEquals(fromAnotherPhone, viewModel.form()["b"])
    }

    @Test
    fun `a listener that failed is tried again`() {
        val viewModel = ReviewViewModel(repository)
        repository.sendDinners("a", null)
        assertEquals(DinnersLoad.Failed, viewModel.dinnersLoad)
        repository.sendDinners("a", listOf(dinner("g")))
        main.advanceBy(ReviewViewModel.RETRY_AFTER_MILLIS)
        assertEquals(DinnersLoad.Loaded, viewModel.dinnersLoad)

        repository.sendRatings("g", "a", null)
        assertEquals(DinnerStatus.Unknown, viewModel.statusOf(viewModel.dinners[0]))
        repository.sendRatings("g", "a", emptyMap())
        main.advanceBy(ReviewViewModel.RETRY_AFTER_MILLIS)
        assertEquals(DinnerStatus.ToRate, viewModel.statusOf(viewModel.dinners[0]))
    }

    @Test
    fun `one dinner's Submit doesn't hide another's`() {
        val viewModel = openDinner()
        repository.sendDinners("a", listOf(dinner("g"), dinner("h", 2)))
        repository.sendRatings("h", "a", emptyMap())
        viewModel.editRating("g", "b") { stars }
        viewModel.submitRatings("g")
        viewModel.editRating("h", "b") { stars }
        viewModel.submitRatings("h")
        repository.submits[0].answer.completeExceptionally(IllegalStateException("refused"))
        repository.submits[1].answer.complete(Unit)
        assertEquals(SubmitPhase.Failed, viewModel.submitStateOf("g")?.phase)
        assertEquals(SubmitPhase.Saved, viewModel.submitStateOf("h")?.phase)
    }

    @Test
    fun `the form can't change while it's saving, and a second tap doesn't submit twice`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { stars }
        viewModel.submitRatings("g")
        viewModel.editRating("g", "b") { stars.copy(punctuality = 1) }
        viewModel.submitRatings("g")
        assertEquals(1, repository.submits.size)
        assertEquals(stars, viewModel.form()["b"])
    }

    @Test
    fun `the thanks go once the form changes, and don't come back with the dinner`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { stars }
        viewModel.submitRatings("g")
        repository.submits.single().answer.complete(Unit)
        viewModel.editRating("g", "b") { stars.copy(punctuality = 1) }
        assertNull(viewModel.submitStateOf("g")?.message)
        viewModel.closeDinner()
        assertNull(viewModel.submitStateOf("g"))
    }

    @Test
    fun `saved ratings can be changed, and Submit overwrites them`() {
        val viewModel = openDinner(saved = mapOf("b" to stars))
        viewModel.editRating("g", "b") { it.withScore(RatingCategory.Punctuality, 1) }
        viewModel.submitRatings("g")
        val document = repository.submits.single().documents.single()
        assertEquals("g_a_b", document.id)
        assertEquals(1, document.fields["punctuality"])
        assertEquals(5, document.fields["friendliness"])
    }

    // --- Changing user ---

    @Test
    fun `signing out clears everything, and signing back in starts empty`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { stars }
        repository.user.value = null
        assertNull(viewModel.userId)
        assertNull(viewModel.openDinnerId)
        assertTrue(viewModel.dinners.isEmpty())

        repository.user.value = "a"
        assertEquals(MemberDraft(), viewModel.form()["b"])
    }

    @Test
    fun `another user sees none of the last one's drafts, and their late answers change nothing`() {
        val viewModel = openDinner()
        viewModel.editRating("g", "b") { stars }
        viewModel.submitRatings("g")
        repository.user.value = "b"
        repository.sendDinners("b", listOf(dinner("g")))
        repository.sendRatings("g", "b", emptyMap())
        repository.submits.single().answer.completeExceptionally(IllegalStateException("refused"))
        assertNull(viewModel.submitStateOf("g"))
        assertEquals(mapOf("a" to MemberDraft()), viewModel.form())
    }

    // --- Scores ---

    @Test
    fun `it follows the reputations asked for, and forgets the rest`() {
        val score = Reputation(4.5, 4.5, 4.5, 4.5, raterCount = 3, dinnerCount = 1)
        val viewModel = ReviewViewModel(repository)
        viewModel.followReputations(setOf("a", "b", ""))
        repository.sendReputation("a", score)
        repository.sendReputation("b", score)
        assertEquals(setOf("a", "b"), viewModel.reputations.keys)

        viewModel.followReputations(setOf("a", "c"))
        assertEquals(setOf("a"), viewModel.reputations.keys)
        repository.sendReputation("b", score.copy(score = 1.0))
        assertEquals(setOf("a"), viewModel.reputations.keys)

        repository.sendReputation("a", null)
        assertTrue(viewModel.reputations.isEmpty())
    }

    @Test
    fun `a change of user clears the reputations, and they can be followed again`() {
        val score = Reputation(4.5, 4.5, 4.5, 4.5, raterCount = 3, dinnerCount = 1)
        val viewModel = ReviewViewModel(repository)
        viewModel.followReputations(setOf("a"))
        repository.sendReputation("a", score)
        repository.user.value = "b"
        assertTrue(viewModel.reputations.isEmpty())
        viewModel.followReputations(setOf("a", "b"))
        assertEquals(mapOf("a" to score), viewModel.reputations)
    }

    // --- We had dinner ---

    @Test
    fun `finishing opens that dinner`() {
        val viewModel = ReviewViewModel(repository)
        viewModel.finishDinner("g")
        assertEquals(FinishState.Finishing("g"), viewModel.finishState)
        repository.finishes.single().complete(FinishOutcome.Finished)
        assertEquals(FinishState.Finished("g"), viewModel.finishState)
        assertEquals("g", viewModel.openDinnerId)

        viewModel.onFinishShown()
        assertEquals(FinishState.Idle, viewModel.finishState)
    }

    @Test
    fun `a dinner someone else just finished opens too`() {
        val viewModel = ReviewViewModel(repository)
        viewModel.finishDinner("g")
        repository.finishes.single().complete(FinishOutcome.AlreadyFinished)
        assertEquals(FinishState.Finished("g"), viewModel.finishState)
    }

    @Test
    fun `without a connection it says so, and opens nothing`() {
        val viewModel = ReviewViewModel(repository)
        viewModel.finishDinner("g")
        repository.finishes.single().completeExceptionally(IllegalStateException("offline"))
        assertEquals(FinishState.Failed("g", ReviewViewModel.FINISH_FAILED), viewModel.finishState)
        assertNull(viewModel.openDinnerId)
    }

    @Test
    fun `a second tap while finishing does nothing, and a failure can be tried again`() {
        val viewModel = ReviewViewModel(repository)
        viewModel.finishDinner("g")
        viewModel.finishDinner("g")
        assertEquals(1, repository.finishes.size)
        repository.finishes[0].complete(FinishOutcome.TooFewMembers)
        assertEquals(FinishState.Failed("g", ReviewViewModel.FINISH_TOO_FEW), viewModel.finishState)
        viewModel.finishDinner("g")
        assertEquals(2, repository.finishes.size)
    }

    @Test
    fun `an answer for the last user changes nothing for the next one`() {
        val viewModel = ReviewViewModel(repository)
        viewModel.finishDinner("g")
        repository.user.value = "b"
        repository.finishes.single().complete(FinishOutcome.Finished)
        assertEquals(FinishState.Idle, viewModel.finishState)
        assertNull(viewModel.openDinnerId)
    }
}
