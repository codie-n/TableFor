package com.metrolist.tablefor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The decisions matching makes on a group as it is now, and its messages. */
class MatchingTest {

    private val me = member("me")
    private val fri7 = slot("Fri, Dec 4", "7:00 PM")
    private val sat6 = slot("Sat, Dec 5", "6:00 PM")
    private val sun8 = slot("Sun, Dec 6", "8:00 PM")

    // --- Joining ---

    @Test
    fun `a group that's gone or whose member lists disagree can't be joined`() {
        assertEquals(JoinDecision.Skip(SkipReason.Gone), joinDecision(null, me, listOf(fri7)))

        val renamed = record("g", listOf("a", "b")).let { it.copy(group = it.group.copy(members = listOf(member("a")))) }
        assertEquals(JoinDecision.Skip(SkipReason.Malformed), joinDecision(renamed, me, listOf(fri7)))

        val twice = record("g", listOf("a", "a"))
        assertEquals(JoinDecision.Skip(SkipReason.Malformed), joinDecision(twice, me, listOf(fri7)))
    }

    @Test
    fun `a group you're in already counts as joined`() {
        assertEquals(JoinDecision.AlreadyIn, joinDecision(record("g", listOf("a", "me")), me, listOf(fri7)))
    }

    @Test
    fun `only an open group with room and a time you share can be joined`() {
        assertEquals(
            JoinDecision.Skip(SkipReason.NotOpen),
            joinDecision(record("g", listOf("a"), status = STATUS_SCHEDULED), me, listOf(fri7))
        )
        assertEquals(
            JoinDecision.Skip(SkipReason.Full),
            joinDecision(record("g", listOf("a", "b", "c", "d", "e", "f")), me, listOf(fri7))
        )
        assertEquals(
            JoinDecision.Skip(SkipReason.NoSharedTime),
            joinDecision(record("g", listOf("a"), times = listOf(sun8)), me, listOf(fri7, sat6))
        )
        assertEquals(
            JoinDecision.Skip(SkipReason.NoSharedTime),
            joinDecision(record("g", listOf("a")), me, listOf(slot("Fri, Dec 4", "7:00 PM", free = false)))
        )
    }

    @Test
    fun `joining adds you and keeps only the times you share, in their stored order, each once`() {
        val times = listOf(sat6, sun8, fri7, sat6, slot("Mon, Dec 7", "5:00 PM", free = false))
        val decision = joinDecision(record("g", listOf("a"), times = times), me, listOf(fri7, sat6))
        decision as JoinDecision.Join
        assertEquals(listOf(0, 2), decision.keptTimes)
        assertEquals(listOf(sat6, fri7), decision.group.sharedAvailability)
        assertEquals(listOf("a", "me"), decision.memberIds)
        assertEquals(listOf("a", "me"), decision.group.members.map { it.id })
        assertEquals(STATUS_OPEN, decision.status)
        assertEquals(STATUS_OPEN, decision.group.status)
    }

    @Test
    fun `the sixth member makes a group FULL`() {
        val five = joinDecision(record("g", listOf("a", "b", "c", "d")), me, listOf(fri7)) as JoinDecision.Join
        assertEquals(STATUS_OPEN, five.status)
        val six = joinDecision(record("g", listOf("a", "b", "c", "d", "e")), me, listOf(fri7)) as JoinDecision.Join
        assertEquals(STATUS_FULL, six.status)
        assertEquals(6, six.memberIds.size)
    }

    @Test
    fun `Start Matching tries the largest joinable groups first, and never one you've left`() {
        val open = listOf(
            record("one", listOf("a")),
            record("three", listOf("b", "c", "d")),
            record("left", listOf("e", "f", "g", "h")),
            record("elsewhere", listOf("i", "j"), times = listOf(sun8)),
            record("full", listOf("k", "l", "m", "n", "o", "p")),
            record("two", listOf("q", "r")),
            record("also-one", listOf("s"))
        )
        val candidates = joinCandidates(open, me, listOf(fri7), left = setOf("left"))
        assertEquals(listOf("three", "two", "one", "also-one"), candidates.map { it.id })
    }

    @Test
    fun `a new group has only you in it, with your free times`() {
        val group = newGroup("g", me, listOf(fri7, slot("Sat, Dec 5", "6:00 PM", free = false), fri7, sun8))
        assertEquals(STATUS_OPEN, group.status)
        assertEquals(listOf(me), group.members)
        assertEquals(listOf(fri7, sun8), group.sharedAvailability)
        assertEquals("To be decided", group.restaurantName)
        assertEquals("To be decided", group.timeString)
    }

    // --- Leaving ---

    @Test
    fun `leaving takes you out, and the last one out cancels the group`() {
        assertEquals(
            LeaveDecision.Leave(STATUS_OPEN, listOf("a")),
            leaveDecision(record("g", listOf("a", "me")), "me")
        )
        assertEquals(
            LeaveDecision.Leave(STATUS_CANCELLED, emptyList()),
            leaveDecision(record("g", listOf("me")), "me")
        )
        assertEquals(
            LeaveDecision.Leave(STATUS_OPEN, listOf("a", "b", "c", "d", "e")),
            leaveDecision(record("g", listOf("a", "b", "me", "c", "d", "e"), status = STATUS_FULL), "me")
        )
    }

    @Test
    fun `a group you're not in has nothing to leave, and only an open or full group can be left`() {
        assertEquals(LeaveDecision.NotAMember, leaveDecision(null, "me"))
        assertEquals(LeaveDecision.NotAMember, leaveDecision(record("g", listOf("a")), "me"))
        assertEquals(LeaveDecision.CantLeave, leaveDecision(record("g", listOf("a", "me"), STATUS_SCHEDULED), "me"))
        assertEquals(LeaveDecision.CantLeave, leaveDecision(record("g", listOf("a", "me"), STATUS_COMPLETED), "me"))
        val disagree = record("g", listOf("a", "me")).let { it.copy(group = it.group.copy(members = listOf(member("me")))) }
        assertEquals(LeaveDecision.CantLeave, leaveDecision(disagree, "me"))
    }

    // --- The move ---

    @Test
    fun `earlier is by creation time, then by ID, and a group without one is never earlier`() {
        assertTrue(isEarlier(record("z", listOf("a"), createdAt = 1), record("a", listOf("b"), createdAt = 2)))
        assertFalse(isEarlier(record("a", listOf("a"), createdAt = 2), record("z", listOf("b"), createdAt = 1)))
        assertTrue(isEarlier(record("a", listOf("a"), createdAt = 5), record("b", listOf("b"), createdAt = 5)))
        assertFalse(isEarlier(record("b", listOf("a"), createdAt = 5), record("a", listOf("b"), createdAt = 5)))
        assertFalse(isEarlier(record("a", listOf("a"), createdAt = 5), record("a", listOf("b"), createdAt = 5)))
        assertFalse(isEarlier(record("a", listOf("a"), createdAt = null), record("b", listOf("b"), createdAt = 5)))
        assertFalse(isEarlier(record("a", listOf("a"), createdAt = 1), record("b", listOf("b"), createdAt = null)))
    }

    @Test
    fun `a new group of one may move only into earlier groups it could join, earliest first`() {
        val mine = record("m", listOf("me"), createdAt = 1_000)
        val open = listOf(
            mine,
            record("later", listOf("a"), createdAt = 2_000),
            record("n", listOf("b"), createdAt = 1_000), // same time as yours, larger ID: later
            record("l", listOf("c"), createdAt = 1_000), // same time as yours, smaller ID: earlier
            record("b-second", listOf("d"), createdAt = 500),
            record("a-first", listOf("e"), createdAt = 500),
            record("earliest-but-left", listOf("f"), createdAt = 10),
            record("undated", listOf("g"), createdAt = null),
            record("full", listOf("h", "i", "j", "k", "o", "p"), createdAt = 20),
            record("elsewhere", listOf("q"), times = listOf(sun8), createdAt = 30)
        )
        val targets = moveTargets(mine, open, me, listOf(fri7), left = setOf("earliest-but-left"))
        assertEquals(listOf("a-first", "b-second", "l"), targets.map { it.id })
    }

    @Test
    fun `a group with anyone else in it, or without a creation time, doesn't move`() {
        val open = listOf(record("early", listOf("a"), createdAt = 1))
        assertTrue(moveTargets(record("m", listOf("me", "b"), createdAt = 5), open, me, listOf(fri7), emptySet()).isEmpty())
        assertTrue(moveTargets(record("m", listOf("me"), createdAt = null), open, me, listOf(fri7), emptySet()).isEmpty())
    }

    @Test
    fun `the move stays when your group has changed, and skips a target that can't take you`() {
        val mine = record("m", listOf("me"))
        val target = record("t", listOf("a"))
        assertEquals(MoveDecision.Stay, moveDecision(null, target, me, listOf(fri7)))
        assertEquals(MoveDecision.Stay, moveDecision(record("m", listOf("me", "b")), target, me, listOf(fri7)))
        assertEquals(MoveDecision.Stay, moveDecision(record("m", listOf("me"), STATUS_CANCELLED), target, me, listOf(fri7)))
        assertEquals(MoveDecision.Skip(SkipReason.Full), moveDecision(mine, record("t", listOf("a", "b", "c", "d", "e", "f")), me, listOf(fri7)))
        assertEquals(MoveDecision.Skip(SkipReason.Gone), moveDecision(mine, null, me, listOf(fri7)))
        assertEquals(MoveDecision.Skip(SkipReason.AlreadyMember), moveDecision(mine, record("t", listOf("a", "me")), me, listOf(fri7)))
    }

    @Test
    fun `the move cancels your group and joins theirs`() {
        val decision = moveDecision(record("m", listOf("me")), record("t", listOf("a")), me, listOf(fri7))
        decision as MoveDecision.Move
        assertEquals(LeaveDecision.Leave(STATUS_CANCELLED, emptyList()), decision.leave)
        assertEquals(listOf("a", "me"), decision.join.memberIds)
        assertEquals(STATUS_OPEN, decision.join.status)
    }

    @Test
    fun `a move that has happened already is found done, and writes nothing`() {
        val emptied = record("m", emptyList(), STATUS_CANCELLED)
        val target = record("t", listOf("a", "me"))
        assertEquals(MoveDecision.AlreadyMoved(target.group), moveDecision(emptied, target, me, listOf(fri7)))
        val full = record("t", listOf("a", "b", "c", "d", "e", "me"), STATUS_FULL)
        assertEquals(MoveDecision.AlreadyMoved(full.group), moveDecision(emptied, full, me, listOf(fri7)))
        // Not when the target is no longer a current group.
        val finished = record("t", listOf("a", "me"), STATUS_COMPLETED)
        assertEquals(MoveDecision.Stay, moveDecision(emptied, finished, me, listOf(fri7)))
    }

    // --- Pauses and messages ---

    @Test
    fun `the pause before another attempt is between 100 and 500 ms`() {
        val random = Random(42)
        val pauses = List(2_000) { randomRetryPause(random) }
        assertTrue(pauses.all { it in 100L..500L })
        assertTrue(pauses.distinct().size > 100)
    }

    @Test
    fun `each error has its plain message`() {
        assertEquals(
            "You're offline. Connect and tap Start Matching again.",
            matchingErrorMessage(MatchingFailure(FailureKind.Offline))
        )
        assertEquals(
            "Matching didn't work this time. Try again in a moment.",
            matchingErrorMessage(MatchingFailure(FailureKind.Refused))
        )
        assertEquals(MATCHING_FAILED_MESSAGE, matchingErrorMessage(MatchingFailure(FailureKind.Other)))
        assertEquals(MATCHING_FAILED_MESSAGE, matchingErrorMessage(IllegalStateException("Authentication failed.")))
        assertEquals(
            "Couldn't leave the group just now. Try again in a moment.",
            leaveErrorMessage(MatchingFailure(FailureKind.Refused))
        )
        assertEquals(LEAVE_FAILED_MESSAGE, leaveErrorMessage(MatchingFailure(FailureKind.Offline)))
        assertEquals("Please select at least one available time slot.", NO_FREE_TIMES_MESSAGE)
    }
}
