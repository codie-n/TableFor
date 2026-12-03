package com.metrolist.tablefor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Start Matching and Leave, against groups in memory, on virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class MatcherTest {

    private val backend = FakeMatchingBackend()
    private val left = InMemoryLeftGroups()
    private val pause = 300L
    private val matcher = Matcher(backend, left, retryPauseMillis = { pause })
    private val me = member("me")
    private val free = listOf(slot("Fri, Dec 4", "7:00 PM"), slot("Sat, Dec 5", "6:00 PM"))

    private suspend fun failureOf(block: suspend () -> Unit): Throwable {
        try {
            block()
        } catch (e: Throwable) {
            return e
        }
        fail("Expected it to throw")
        throw AssertionError()
    }

    /** Groups created by others at about the same moment: not there when you look for one to join, but there after you create yours. */
    private fun appearOnCreate(vararg records: GroupRecord) {
        backend.beforeCall = { call -> if (call == "create") backend.add(*records) }
    }

    private fun moves() = backend.calls.filter { it.startsWith("move:") }

    // --- Joining ---

    @Test
    fun `your current group comes first`() = runTest {
        backend.add(record("open", listOf("a")), record("mine", listOf("x", "me"), STATUS_FULL))
        val result = matcher.startMatching(me, free)
        assertEquals(MatchResult(backend.groups.getValue("mine").group, MatchedBy.Existing), result)
        assertEquals(listOf("current"), backend.calls)
    }

    @Test
    fun `the largest open group is tried first`() = runTest {
        backend.add(
            record("one", listOf("a")),
            record("three", listOf("b", "c", "d")),
            record("two", listOf("e", "f"))
        )
        val result = matcher.startMatching(me, free)
        assertEquals(MatchedBy.Joined, result.by)
        assertEquals("three", result.group.groupId)
        assertEquals(listOf("current", "open", "join:three"), backend.calls)
        assertEquals(listOf("b", "c", "d", "me"), backend.groups.getValue("three").memberIds)
    }

    @Test
    fun `a refused join is tried 3 times in all, then the next group`() = runTest {
        backend.add(record("big", listOf("a", "b")), record("small", listOf("c")))
        backend.refuseNext("join:big", 3)
        val result = matcher.startMatching(me, free)
        assertEquals("small", result.group.groupId)
        assertEquals(listOf("current", "open", "join:big", "join:big", "join:big", "join:small"), backend.calls)
        assertEquals(2 * pause, currentTime)
    }

    @Test
    fun `a join refused once gets in on the 2nd attempt`() = runTest {
        backend.add(record("g", listOf("a")))
        backend.refuseNext("join:g", 1)
        assertEquals(MatchedBy.Joined, matcher.startMatching(me, free).by)
        assertEquals(2, backend.count("join:g"))
        assertEquals(listOf("a", "me"), backend.groups.getValue("g").memberIds)
        assertEquals(pause, currentTime)
    }

    @Test
    fun `a join refused twice gets in on the 3rd attempt`() = runTest {
        backend.add(record("g", listOf("a")))
        backend.refuseNext("join:g", 2)
        assertEquals(MatchedBy.Joined, matcher.startMatching(me, free).by)
        assertEquals(3, backend.count("join:g"))
    }

    @Test
    fun `the pauses between attempts are short and random by default`() = runTest {
        backend.add(record("g", listOf("a")))
        backend.refuseNext("join:g", 2)
        Matcher(backend, left).startMatching(me, free)
        assertTrue(currentTime in 200L..1_000L)
    }

    @Test
    fun `a group that's become full, closed or has no shared time is skipped without trying again`() = runTest {
        backend.add(
            record("full", listOf("a", "b", "c", "d")),
            record("closed", listOf("e", "f", "g"), createdAt = 5_000),
            record("elsewhere", listOf("h", "i"), createdAt = 5_000)
        )
        backend.beforeCall = { call ->
            when (call) {
                "join:full" -> listOf("j", "k").forEach { backend.someoneJoins("full", it) }
                "join:closed" -> backend.groups["closed"] = record("closed", listOf("e", "f", "g"), STATUS_SCHEDULED)
                "join:elsewhere" -> backend.groups["elsewhere"] =
                    record("elsewhere", listOf("h", "i"), times = listOf(slot("Sun, Dec 6", "8:00 PM")), createdAt = 5_000)
            }
        }
        val result = matcher.startMatching(me, free)
        assertEquals(1, backend.count("join:full"))
        assertEquals(1, backend.count("join:closed"))
        assertEquals(1, backend.count("join:elsewhere"))
        assertEquals(MatchedBy.Created, result.by)
        assertEquals(STATUS_FULL, backend.groups.getValue("full").status)
    }

    @Test
    fun `when every group refuses, you get a new group`() = runTest {
        backend.add(record("g1", listOf("a", "b"), createdAt = 5_000), record("g2", listOf("c"), createdAt = 5_000))
        backend.refuseNext("join:g1", 3)
        backend.refuseNext("join:g2", 3)
        val result = matcher.startMatching(me, free)
        assertEquals(MatchResult(backend.groups.getValue("new1").group, MatchedBy.Created), result)
        assertEquals(listOf("me"), backend.groups.getValue("new1").memberIds)
        assertEquals(free, result.group.sharedAvailability)
        assertEquals(3, backend.count("join:g1"))
        assertEquals(3, backend.count("join:g2"))
    }

    @Test
    fun `a group you've left is never tried, but another account's left groups don't count`() = runTest {
        backend.add(record("left", listOf("a", "b", "c")), record("other", listOf("d")))
        left.add("me", "left")
        left.add("someone-else", "other")
        val result = matcher.startMatching(me, free)
        assertEquals("other", result.group.groupId)
        assertFalse("join:left" in backend.calls)
    }

    @Test
    fun `offline stops matching at once, with the offline message`() = runTest {
        backend.add(record("g1", listOf("a", "b")), record("g2", listOf("c")))
        backend.failNext("join:g1", MatchingFailure(FailureKind.Offline))
        val error = failureOf { matcher.startMatching(me, free) }
        assertEquals(OFFLINE_MESSAGE, matchingErrorMessage(error))
        assertEquals(listOf("current", "open", "join:g1"), backend.calls)
    }

    @Test
    fun `offline before anything is read stops at once too`() = runTest {
        backend.failNext("current", MatchingFailure(FailureKind.Offline))
        val error = failureOf { matcher.startMatching(me, free) }
        assertEquals(OFFLINE_MESSAGE, matchingErrorMessage(error))
        assertEquals(listOf("current"), backend.calls)
    }

    @Test
    fun `other errors aren't tried again`() = runTest {
        backend.add(record("g1", listOf("a", "b")), record("g2", listOf("c")))
        backend.failNext("join:g1", MatchingFailure(FailureKind.Other, "INTERNAL"))
        assertEquals(MATCHING_FAILED_MESSAGE, matchingErrorMessage(failureOf { matcher.startMatching(me, free) }))
        assertEquals(1, backend.count("join:g1"))
        assertFalse("join:g2" in backend.calls)

        backend.failNext("join:g1", IllegalStateException("Not signed in as this user."))
        assertEquals(MATCHING_FAILED_MESSAGE, matchingErrorMessage(failureOf { matcher.startMatching(me, free) }))
        assertEquals(2, backend.count("join:g1"))
    }

    @Test
    fun `cancellation is passed on, and isn't taken for a refusal`() = runTest {
        backend.add(record("g1", listOf("a", "b")), record("g2", listOf("c")))
        backend.failNext("join:g1", CancellationException("gone"))
        assertTrue(failureOf { matcher.startMatching(me, free) } is CancellationException)
        assertEquals(listOf("current", "open", "join:g1"), backend.calls)
    }

    // --- The move after a new group ---

    @Test
    fun `a new group of one moves into the earliest group that can take it`() = runTest {
        val opens = mutableListOf<Long>()
        appearOnCreate(record("second", listOf("a"), createdAt = 950), record("first", listOf("b"), createdAt = 900))
        val create = backend.beforeCall
        backend.beforeCall = { call ->
            create(call)
            if (call == "open") opens += currentTime
        }
        val result = matcher.startMatching(me, free)
        assertEquals(MatchedBy.Moved, result.by)
        assertEquals("first", result.group.groupId)
        assertEquals(listOf("b", "me"), backend.groups.getValue("first").memberIds)
        assertEquals(listOf("a"), backend.groups.getValue("second").memberIds)
        val mine = backend.groups.getValue("new1")
        assertEquals(STATUS_CANCELLED, mine.status)
        assertTrue(mine.memberIds.isEmpty())
        assertEquals(listOf(0L, SETTLE_MILLIS), opens)
        assertEquals(listOf("move:new1>first"), moves())
    }

    @Test
    fun `if someone joined your new group meanwhile, you stay`() = runTest {
        backend.beforeCall = { call ->
            if (call == "create") backend.add(record("earlier", listOf("b"), createdAt = 900))
            if (call == "open" && "new1" in backend.groups) backend.someoneJoins("new1", "c")
        }
        val result = matcher.startMatching(me, free)
        assertEquals(MatchedBy.Created, result.by)
        assertTrue(moves().isEmpty())
        assertEquals(listOf("me", "c"), backend.groups.getValue("new1").memberIds)
        assertEquals(listOf("b"), backend.groups.getValue("earlier").memberIds)
    }

    @Test
    fun `if someone joins your group just before the move, the move stays`() = runTest {
        backend.beforeCall = { call ->
            if (call == "create") backend.add(record("earlier", listOf("b"), createdAt = 900))
            if (call == "move:new1>earlier") backend.someoneJoins("new1", "c")
        }
        val result = matcher.startMatching(me, free)
        assertEquals(MatchedBy.Created, result.by)
        assertEquals(listOf("move:new1>earlier"), moves())
        assertEquals(listOf("me", "c"), backend.groups.getValue("new1").memberIds)
        assertEquals(listOf("b"), backend.groups.getValue("earlier").memberIds)
    }

    @Test
    fun `a target that can't take you any more is skipped for the next earlier one, without a pause`() = runTest {
        appearOnCreate(record("e1", listOf("a"), createdAt = 900), record("e2", listOf("b"), createdAt = 950))
        val create = backend.beforeCall
        backend.beforeCall = { call ->
            create(call)
            // e1 fills up after the look for earlier groups, just before the move into it.
            if (call == "move:new1>e1") listOf("c", "d", "e", "f", "g").forEach { backend.someoneJoins("e1", it) }
        }
        val result = matcher.startMatching(me, free)
        assertEquals(MatchedBy.Moved, result.by)
        assertEquals("e2", result.group.groupId)
        assertEquals(listOf("move:new1>e1", "move:new1>e2"), moves())
        assertEquals(STATUS_FULL, backend.groups.getValue("e1").status)
        assertEquals(SETTLE_MILLIS, currentTime)
    }

    @Test
    fun `a move whose reply was lost finds itself done when it runs again`() = runTest {
        appearOnCreate(record("e1", listOf("a"), createdAt = 900))
        val create = backend.beforeCall
        backend.beforeCall = { call ->
            create(call)
            // The move went through, but its reply never came, so it runs again on the groups as they are now.
            if (call == "move:new1>e1") {
                val mine = backend.groups.getValue("new1")
                backend.groups["new1"] = mine.copy(
                    group = mine.group.copy(members = emptyList(), status = STATUS_CANCELLED),
                    memberIds = emptyList()
                )
                backend.someoneJoins("e1", "me")
            }
        }
        val result = matcher.startMatching(me, free)
        assertEquals(MatchResult(backend.groups.getValue("e1").group, MatchedBy.Moved), result)
        assertEquals(listOf("move:new1>e1"), moves())
    }

    @Test
    fun `with only later groups, you stay`() = runTest {
        appearOnCreate(record("later", listOf("a"), createdAt = 2_000), record("also-later", listOf("b"), createdAt = 1_001))
        val result = matcher.startMatching(me, free)
        assertEquals(MatchedBy.Created, result.by)
        assertTrue(moves().isEmpty())
    }

    @Test
    fun `for the same creation time, the smaller ID is the earlier group`() = runTest {
        // Yours is "new1", created at 1000.
        appearOnCreate(record("zzz", listOf("a"), createdAt = 1_000), record("aaa", listOf("b"), createdAt = 1_000))
        val result = matcher.startMatching(me, free)
        assertEquals("aaa", result.group.groupId)
        assertEquals(listOf("move:new1>aaa"), moves())
    }

    @Test
    fun `full, left, no-overlap and undated groups are never moved into`() = runTest {
        left.add("me", "left")
        appearOnCreate(
            record("full", listOf("a", "b", "c", "d", "e", "f"), createdAt = 100),
            record("left", listOf("g"), createdAt = 200),
            record("elsewhere", listOf("h"), times = listOf(slot("Sun, Dec 6", "8:00 PM")), createdAt = 300),
            record("undated", listOf("i"), createdAt = null),
            record("ok", listOf("j"), createdAt = 990)
        )
        val result = matcher.startMatching(me, free)
        assertEquals("ok", result.group.groupId)
        assertEquals(listOf("move:new1>ok"), moves())
    }

    @Test
    fun `a refused move is tried 5 times in all, then the next earlier group`() = runTest {
        appearOnCreate(record("e1", listOf("a"), createdAt = 900), record("e2", listOf("b"), createdAt = 950))
        backend.refuseNext("move:new1>e1", 5)
        val result = matcher.startMatching(me, free)
        assertEquals("e2", result.group.groupId)
        assertEquals(List(5) { "move:new1>e1" } + "move:new1>e2", moves())
        // A pause before each new attempt at e1, and none before the first attempt at e2.
        assertEquals(SETTLE_MILLIS + 4 * pause, currentTime)
    }

    @Test
    fun `if no earlier group takes you, you stay in yours`() = runTest {
        appearOnCreate(record("e1", listOf("a"), createdAt = 900))
        backend.refuseNext("move:new1>e1", 5)
        val result = matcher.startMatching(me, free)
        assertEquals(MatchResult(backend.groups.getValue("new1").group, MatchedBy.Created), result)
        assertEquals(listOf("me"), backend.groups.getValue("new1").memberIds)
    }

    @Test
    fun `a move that fails for another reason leaves you in your group`() = runTest {
        appearOnCreate(record("e1", listOf("a"), createdAt = 900), record("e2", listOf("b"), createdAt = 950))
        backend.failNext("move:new1>e1", MatchingFailure(FailureKind.Offline))
        val result = matcher.startMatching(me, free)
        assertEquals(MatchedBy.Created, result.by)
        assertEquals(listOf("move:new1>e1"), moves())
    }

    @Test
    fun `a failed look for earlier groups leaves you in your group`() = runTest {
        backend.beforeCall = { call ->
            if (call == "create") {
                backend.add(record("e1", listOf("a"), createdAt = 900))
                backend.failNext("open", MatchingFailure(FailureKind.Offline))
            }
        }
        assertEquals(MatchedBy.Created, matcher.startMatching(me, free).by)
        assertTrue(moves().isEmpty())
    }

    @Test
    fun `there's no move after a join, or for your current group`() = runTest {
        // "early" is tried first and refused, so you join "g", created later than "early".
        backend.add(record("early", listOf("b"), createdAt = 1), record("g", listOf("a"), createdAt = 5_000))
        backend.refuseNext("join:early", 3)
        val result = matcher.startMatching(me, free)
        assertEquals(MatchResult(backend.groups.getValue("g").group, MatchedBy.Joined), result)
        assertEquals(1, backend.count("open"))
        assertTrue(moves().isEmpty())
        assertEquals(0L + 2 * pause, currentTime)

        backend.calls.clear()
        assertEquals(MatchedBy.Existing, matcher.startMatching(me, free).by)
        assertEquals(listOf("current"), backend.calls)
    }

    @Test
    fun `cancellation during the wait or the move is passed on`() = runTest {
        appearOnCreate(record("e1", listOf("a"), createdAt = 900))
        val job = launch { matcher.startMatching(me, free) }
        advanceTimeBy(SETTLE_MILLIS / 2)
        runCurrent()
        job.cancel()
        runCurrent()
        assertTrue(job.isCancelled)
        assertEquals(1, backend.count("open"))

        backend.groups.clear()
        backend.calls.clear()
        appearOnCreate(record("e1", listOf("a"), createdAt = 900))
        backend.failNext("move:new2>e1", CancellationException("gone"))
        assertTrue(failureOf { matcher.startMatching(me, free) } is CancellationException)
    }

    // --- Leaving ---

    @Test
    fun `a refused leave is tried 5 times in all, then stops with the plain message`() = runTest {
        backend.add(record("g", listOf("me", "a")))
        backend.refuseNext("leave:g", 5)
        val error = failureOf { matcher.leave("g", "me") }
        assertEquals(LEAVE_FAILED_MESSAGE, leaveErrorMessage(error))
        assertEquals(5, backend.count("leave:g"))
        assertEquals(4 * pause, currentTime)
        assertEquals(listOf("me", "a"), backend.groups.getValue("g").memberIds)
        assertFalse("g" in left.ids("me"))
    }

    @Test
    fun `a leave refused 4 times gets through on the 5th`() = runTest {
        backend.add(record("g", listOf("me", "a")))
        backend.refuseNext("leave:g", 4)
        matcher.leave("g", "me")
        assertEquals(listOf("a"), backend.groups.getValue("g").memberIds)
        assertEquals(STATUS_OPEN, backend.groups.getValue("g").status)
        assertEquals(setOf("g"), left.ids("me"))
    }

    @Test
    fun `a leave that can't happen, or fails another way, isn't tried again`() = runTest {
        backend.add(record("scheduled", listOf("me", "a"), STATUS_SCHEDULED), record("g", listOf("me", "a")))
        assertEquals(LEAVE_FAILED_MESSAGE, leaveErrorMessage(failureOf { matcher.leave("scheduled", "me") }))
        assertEquals(1, backend.count("leave:scheduled"))

        backend.failNext("leave:g", MatchingFailure(FailureKind.Offline))
        assertEquals(LEAVE_FAILED_MESSAGE, leaveErrorMessage(failureOf { matcher.leave("g", "me") }))
        assertEquals(1, backend.count("leave:g"))
        assertTrue(left.ids("me").isEmpty())
    }

    @Test
    fun `the groups you leave are remembered for your account, and Start Matching skips them`() = runTest {
        backend.add(record("g", listOf("a", "me")), record("small", listOf("b"), createdAt = 5_000))
        matcher.leave("g", "me")
        assertEquals(setOf("g"), left.ids("me"))
        assertTrue(left.ids("other").isEmpty())

        // A group you're no longer in counts as left too.
        matcher.leave("small", "me")
        assertEquals(setOf("g", "small"), left.ids("me"))

        backend.calls.clear()
        val result = Matcher(backend, left, retryPauseMillis = { pause }).startMatching(me, free)
        assertEquals(MatchedBy.Created, result.by)
        assertFalse(backend.calls.any { it == "join:g" || it == "join:small" })

        // Someone else is still put in them.
        assertEquals("g", Matcher(backend, left).startMatching(member("other"), free).group.groupId)
    }

    @Test
    fun `the last one out cancels the group`() = runTest {
        backend.add(record("g", listOf("me")))
        matcher.leave("g", "me")
        assertEquals(STATUS_CANCELLED, backend.groups.getValue("g").status)
        assertTrue(backend.groups.getValue("g").memberIds.isEmpty())
    }
}
