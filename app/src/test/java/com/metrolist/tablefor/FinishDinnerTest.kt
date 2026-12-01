package com.metrolist.tablefor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FinishDinnerTest {

    // --- When "We had dinner" shows ---

    @Test
    fun `shows for two or more members of an open, full or scheduled group`() {
        for (status in listOf("OPEN", "FULL", "SCHEDULED")) {
            assertTrue(status, canFinishDinner(status, listOf("a", "b")))
            assertTrue(status, canFinishDinner(status, listOf("a", "b", "c", "d", "e", "f")))
        }
    }

    @Test
    fun `doesn't show for one member, or none`() {
        assertFalse(canFinishDinner("OPEN", listOf("a")))
        assertFalse(canFinishDinner("OPEN", emptyList()))
    }

    @Test
    fun `the same member twice is still one member`() {
        assertFalse(canFinishDinner("OPEN", listOf("a", "a")))
    }

    @Test
    fun `doesn't show for a finished or cancelled group, or an unknown status`() {
        for (status in listOf("COMPLETED", "CANCELLED", "", "open")) {
            assertFalse(status, canFinishDinner(status, listOf("a", "b")))
        }
    }

    // --- What finishing comes to ---

    @Test
    fun `a member finishes an open, full or scheduled group of two`() {
        for (status in listOf("OPEN", "FULL", "SCHEDULED")) {
            assertEquals(FinishOutcome.Finished, finishOutcome(status, listOf("a", "b"), "a"))
        }
    }

    @Test
    fun `someone who left can't finish the group`() {
        assertEquals(FinishOutcome.NotAMember, finishOutcome("OPEN", listOf("b", "c"), "a"))
        assertEquals(FinishOutcome.NotAMember, finishOutcome("COMPLETED", listOf("b", "c"), "a"))
    }

    @Test
    fun `everyone else having left leaves too few`() {
        assertEquals(FinishOutcome.TooFewMembers, finishOutcome("OPEN", listOf("a"), "a"))
        assertEquals(FinishOutcome.TooFewMembers, finishOutcome("OPEN", listOf("a", "a"), "a"))
    }

    @Test
    fun `a group another member already finished counts as finished`() {
        assertEquals(FinishOutcome.AlreadyFinished, finishOutcome("COMPLETED", listOf("a", "b"), "a"))
    }

    @Test
    fun `a cancelled group, or one with no status, can't be finished`() {
        assertEquals(FinishOutcome.NotCurrent, finishOutcome("CANCELLED", listOf("a", "b"), "a"))
        assertEquals(FinishOutcome.NotCurrent, finishOutcome(null, listOf("a", "b"), "a"))
    }

    // --- The current group ---

    @Test
    fun `open, full and scheduled groups can be the current group`() {
        for (status in listOf("OPEN", "FULL", "SCHEDULED")) {
            assertTrue(status, isCurrentGroup(DinnerGroup(groupId = "g", status = status), emptySet()))
        }
    }

    @Test
    fun `a finished or cancelled group can't be the current group`() {
        for (status in listOf("COMPLETED", "CANCELLED")) {
            assertFalse(status, isCurrentGroup(DinnerGroup(groupId = "g", status = status), emptySet()))
        }
    }

    @Test
    fun `a late update can't bring a finished group back`() {
        val stale = DinnerGroup(groupId = "g", status = "OPEN")
        assertFalse(isCurrentGroup(stale, setOf("g")))
        assertTrue(isCurrentGroup(stale, setOf("another")))
    }
}
