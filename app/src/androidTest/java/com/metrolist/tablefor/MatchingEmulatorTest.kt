package com.metrolist.tablefor

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real matching code and its Firestore backend, run by several simulated users at once against the Firestore
 * and Auth emulators with the repo's firestore.rules. Each scenario runs [ROUNDS] times, from empty emulators, and
 * every group is checked after each round. Results are logged under [EmulatorHarness.TAG].
 */
@RunWith(AndroidJUnit4::class)
class MatchingEmulatorTest {

    private lateinit var harness: EmulatorHarness

    private val week = weekNow(System.currentTimeMillis())
    private val shared = AvailabilityCell(1, week.dayLabels[1], "7:00 PM", true)

    @Before
    fun setUp() {
        harness = EmulatorHarness()
        runBlocking { harness.reset() }
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) runBlocking { harness.reset() }
    }

    private fun rounds(scenario: String, body: suspend (round: Int) -> String) = runBlocking {
        for (round in 1..ROUNDS) {
            val result = withTimeout(180_000) { body(round) }
            Log.i(EmulatorHarness.TAG, "$scenario, round $round: $result")
            harness.reset()
        }
    }

    private fun <T> List<Result<T>>.allSucceeded(): List<T> {
        forEach { assertTrue("Failed: ${it.exceptionOrNull()}", it.isSuccess) }
        return map { it.getOrThrow() }
    }

    private fun Map<String, Any?>.memberIds(): List<String> = (this["memberIds"] as List<*>).map { it as String }

    private fun refusals(users: List<EmulatorHarness.SimUser>) = users.sumOf { it.refusals.get() }

    @Test
    fun fiveJoinAnOpenGroupOfOneAtOnce() = rounds("5 join a group of one") {
        val owner = harness.newUser("Owner")
        val created = owner.matcher.startMatching(owner.member, listOf(shared))
        assertEquals(MatchedBy.Created, created.by)
        val groupId = created.group.groupId

        val joiners = (1..5).map { harness.newUser("Joiner $it") }
        val results = harness.together(joiners) { it.matcher.startMatching(it.member, listOf(shared)) }.allSucceeded()

        assertEquals(List(5) { groupId }, results.map { it.group.groupId })
        val group = harness.checkEveryGroup().getValue(groupId)
        assertEquals(STATUS_FULL, group["status"])
        assertEquals((listOf(owner) + joiners).map { it.uid }.toSet(), group.memberIds().toSet())
        "all 5 in, FULL with 6; ${results.groupingBy { it.by }.eachCount()}; ${refusals(joiners)} refusals"
    }

    @Test
    fun threeLeaveWhileThreeJoin() = rounds("3 leave while 3 join") {
        val members = (1..4).map { harness.newUser("Member $it") }
        val groupId = members[0].matcher.startMatching(members[0].member, listOf(shared)).group.groupId
        for (member in members.drop(1)) {
            assertEquals(groupId, member.matcher.startMatching(member.member, listOf(shared)).group.groupId)
        }
        val leavers = members.take(3)
        val joiners = (1..3).map { harness.newUser("Joiner $it") }

        val results = harness.together(leavers + joiners) { user ->
            if (user in leavers) {
                user.matcher.leave(groupId, user.uid)
                null
            } else {
                user.matcher.startMatching(user.member, listOf(shared))
            }
        }.allSucceeded()

        assertEquals(List(3) { groupId }, results.drop(3).map { it!!.group.groupId })
        val group = harness.checkEveryGroup().getValue(groupId)
        assertEquals(STATUS_OPEN, group["status"])
        assertEquals((listOf(members[3]) + joiners).map { it.uid }.toSet(), group.memberIds().toSet())
        "all 6 succeeded; the group has its 4th member and the 3 who joined; " +
            "${results.drop(3).groupingBy { it!!.by }.eachCount()}; ${refusals(leavers + joiners)} refusals"
    }

    @Test
    fun eightWhoShareOneTimeTapAtOnce() = rounds("8 tap at once") {
        val users = (1..8).map { harness.newUser("Diner $it") }
        val results = harness.together(users) { it.matcher.startMatching(it.member, listOf(shared)) }.allSucceeded()

        val groups = harness.checkEveryGroup()
        val live = groups.filterValues { it["status"] == STATUS_OPEN || it["status"] == STATUS_FULL }
        users.zip(results).forEach { (user, result) ->
            val theirs = live.filterValues { user.uid in it.memberIds() }.keys
            assertEquals("${user.name} is in exactly one group", 1, theirs.size)
            assertEquals("${user.name} was shown the group they're in", theirs.single(), result.group.groupId)
        }
        val sizes = live.values.map { it.memberIds().size }.sortedDescending()
        assertTrue("At most one group of one: $sizes", sizes.count { it == 1 } <= 1)
        "group sizes $sizes; ${results.groupingBy { it.by }.eachCount()}; ${refusals(users)} refusals"
    }

    @Test
    fun twoWhoShareNoTimeStayApart() = rounds("2 with no shared time") {
        val a = harness.newUser("A")
        val b = harness.newUser("B")
        val times = mapOf(
            a to listOf(AvailabilityCell(1, week.dayLabels[1], "7:00 PM", true)),
            b to listOf(AvailabilityCell(2, week.dayLabels[2], "8:00 PM", true))
        )
        val results = harness.together(listOf(a, b)) { it.matcher.startMatching(it.member, times.getValue(it)) }
            .allSucceeded()

        assertEquals(listOf(MatchedBy.Created, MatchedBy.Created), results.map { it.by })
        val groups = harness.checkEveryGroup()
        assertEquals(2, groups.size)
        assertEquals(setOf(listOf(a.uid), listOf(b.uid)), groups.values.map { it.memberIds() }.toSet())
        assertTrue(groups.values.all { it["status"] == STATUS_OPEN })
        assertEquals(groups.keys, results.map { it.group.groupId }.toSet())
        "two groups of one, neither moved"
    }

    @Test
    fun groupsThatCantBeReadAreSkipped() = rounds("unreadable groups") {
        val a = harness.newUser("A")
        val b = harness.newUser("B")
        val c = harness.newUser("C")
        val time = mapOf("dayIndex" to 1, "dayLabel" to shared.dayLabel, "timeSlot" to shared.timeSlot, "isAvailable" to true)
        val hourAgo = EmulatorHarness.timestampAgo(3_600_000)
        // Both OPEN, older than any other group, and free at the shared time.
        harness.createWithRulesOff(
            "dinner_groups", "bad-members",
            mapOf(
                "restaurantName" to "To be decided", "status" to "OPEN", "memberIds" to listOf("someone"),
                "members" to "not a list", "sharedAvailability" to listOf(time), "createdAt" to hourAgo
            )
        )
        harness.createWithRulesOff(
            "dinner_groups", "bad-groupid",
            mapOf(
                "groupId" to "bad-groupid", "restaurantName" to "To be decided", "status" to "OPEN",
                "memberIds" to listOf(b.uid),
                "members" to listOf(mapOf("id" to b.uid, "name" to "B", "role" to "Member", "rating" to 5.0, "diet" to "None")),
                "sharedAvailability" to listOf(time), "createdAt" to hourAgo
            )
        )
        val bad = setOf("bad-members", "bad-groupid")
        val before = harness.allGroups()

        val created = a.matcher.startMatching(a.member, listOf(shared))
        assertEquals(MatchedBy.Created, created.by)
        val groupId = created.group.groupId

        val results = harness.together(listOf(b, c)) { it.matcher.startMatching(it.member, listOf(shared)) }.allSucceeded()
        assertEquals(listOf(groupId, groupId), results.map { it.group.groupId })

        // B's listeners, with a group that can't be read listing B.
        val repository = b.repository()
        val shown = withTimeout(15_000) { repository.getUserGroupForUser(b.uid).first { it?.groupId == groupId } }
        assertEquals(3, shown?.members?.size)
        assertEquals(groupId, withTimeout(15_000) { repository.getDinnerGroup(groupId).first() }?.groupId)
        assertNull(withTimeoutOrNull(3_000) { repository.getDinnerGroup("bad-groupid").first() })

        val after = harness.checkEveryGroup(except = bad)
        bad.forEach { assertEquals("$it is unchanged", before[it], after[it]) }
        assertEquals(setOf(a.uid, b.uid, c.uid), after.getValue(groupId).memberIds().toSet())
        "both unreadable groups skipped and unchanged; B and C joined A; B's listeners work"
    }

    @Test
    fun aGroupYouLeftIsNotOfferedAgain() = rounds("left group") {
        val a = harness.newUser("A")
        val b = harness.newUser("B")
        val groupId = a.matcher.startMatching(a.member, listOf(shared)).group.groupId
        assertEquals(groupId, b.matcher.startMatching(b.member, listOf(shared)).group.groupId)
        b.matcher.leave(groupId, b.uid)

        val again = b.newMatcher().startMatching(b.member, listOf(shared))
        assertNotEquals(groupId, again.group.groupId)
        assertEquals(MatchedBy.Created, again.by)
        val groups = harness.checkEveryGroup()
        assertEquals(listOf(a.uid), groups.getValue(groupId).memberIds())
        assertEquals(listOf(b.uid), groups.getValue(again.group.groupId).memberIds())
        "B left, matched again with a new matcher, and got a new group, not A's"
    }

    companion object {
        const val ROUNDS = 5
    }
}
