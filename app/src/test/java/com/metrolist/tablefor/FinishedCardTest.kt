package com.metrolist.tablefor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** The Match tab's card about a finished dinner, as ReviewViewModel gives it. */
class FinishedCardTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val repository = FakeReviewRepository(signedInAs = "a")
    private val stars = MemberDraft(punctuality = 4, friendliness = 5, reliability = 3)

    private fun dinner(id: String, at: Long) =
        FinishedDinner(id, "To be decided", listOf(TableMember("a", "Ana"), TableMember("b", "Ben")), at, "b", "Ben")

    @Test
    fun `the card shows your newest dinner still to rate, and goes once it's rated`() {
        val viewModel = ReviewViewModel(repository)
        repository.sendDinners("a", listOf(dinner("old", 1), dinner("new", 2)))
        assertNull(viewModel.finishedCardDinner) // the ratings you gave aren't in yet

        repository.sendRatings("old", "a", emptyMap())
        repository.sendRatings("new", "a", emptyMap())
        assertEquals("new", viewModel.finishedCardDinner?.groupId)
        assertEquals("Ben marked your dinner as finished.", finishedHeadline(viewModel.finishedCardDinner!!, viewModel.userId))

        repository.sendRatings("new", "a", mapOf("b" to stars))
        assertNull(viewModel.finishedCardDinner)
    }

    @Test
    fun `Not now hides it for that dinner only`() {
        val viewModel = ReviewViewModel(repository)
        repository.sendDinners("a", listOf(dinner("first", 1)))
        repository.sendRatings("first", "a", emptyMap())
        assertEquals("first", viewModel.finishedCardDinner?.groupId)

        viewModel.hideFinishedCard("first")
        assertNull(viewModel.finishedCardDinner)

        repository.sendDinners("a", listOf(dinner("first", 1), dinner("second", 2)))
        repository.sendRatings("second", "a", emptyMap())
        assertEquals("second", viewModel.finishedCardDinner?.groupId)
    }

    @Test
    fun `a change of user shows it again`() {
        val viewModel = ReviewViewModel(repository)
        repository.sendDinners("a", listOf(dinner("g", 1)))
        repository.sendRatings("g", "a", emptyMap())
        viewModel.hideFinishedCard("g")
        assertNull(viewModel.finishedCardDinner)

        repository.user.value = "b"
        assertEquals(emptySet<String>(), viewModel.hiddenFinishedCards)
        repository.user.value = "a"
        assertEquals("g", viewModel.finishedCardDinner?.groupId)
    }
}
