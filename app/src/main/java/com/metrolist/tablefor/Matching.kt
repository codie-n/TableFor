package com.metrolist.tablefor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.random.Random

// Matching: which group to try, when to try again, the move after a new group, the groups you've left,
// and what to say when it doesn't work. Plain Kotlin: nothing here needs Android or Firebase.
// FirestoreMatching.kt reads and writes for it, and the tests use a fake.

const val STATUS_OPEN = "OPEN"
const val STATUS_FULL = "FULL"
const val STATUS_SCHEDULED = "SCHEDULED"
const val STATUS_CANCELLED = "CANCELLED"

/** A group is FULL at this many members. */
const val MAX_GROUP_SIZE = 6

/** Attempts per group for a join, for a leave, and per target for the move after a new group. */
const val JOIN_ATTEMPTS = 3
const val LEAVE_ATTEMPTS = 5
const val MOVE_ATTEMPTS = 5

/** How long a new group of one waits before looking for an earlier group to move into. */
const val SETTLE_MILLIS = 1_500L

/** The random pause before each new attempt, in milliseconds. */
val RETRY_PAUSE_MILLIS = 100L..500L

fun randomRetryPause(random: Random = Random.Default): Long =
    random.nextLong(RETRY_PAUSE_MILLIS.first, RETRY_PAUSE_MILLIS.last + 1)

// --- Messages ---

const val NO_FREE_TIMES_MESSAGE = "Please select at least one available time slot."
const val OFFLINE_MESSAGE = "You're offline. Connect and tap Start Matching again."
const val LEAVE_FAILED_MESSAGE = "Couldn't leave the group just now. Try again in a moment."
const val MATCHING_FAILED_MESSAGE = "Matching didn't work this time. Try again in a moment."

/** What Start Matching says when it stops with [error]. The details go only to the log. */
fun matchingErrorMessage(error: Throwable): String =
    if (error is MatchingFailure && error.kind == FailureKind.Offline) OFFLINE_MESSAGE else MATCHING_FAILED_MESSAGE

/** What Leave says when it stops with [error], whatever it was: you're still in the group. */
@Suppress("UNUSED_PARAMETER")
fun leaveErrorMessage(error: Throwable): String = LEAVE_FAILED_MESSAGE

// --- What matching reads, and how a read or write can fail ---

/** A dinner group as matching reads it: the group, its member IDs as stored, and when it was created. */
data class GroupRecord(
    val group: DinnerGroup,
    val memberIds: List<String>,
    val createdAtMillis: Long? = null
) {
    val id: String get() = group.groupId
    val status: String get() = group.status
}

enum class FailureKind {
    /** PERMISSION_DENIED, ABORTED or FAILED_PRECONDITION: someone else changed the group first. Worth another try. */
    Refused,

    /** The server can't be reached. */
    Offline,

    /** Anything else. Not tried again. */
    Other
}

/** A read or write the server refused, or couldn't take. */
class MatchingFailure(val kind: FailureKind, message: String? = null, cause: Throwable? = null) :
    Exception(message ?: kind.name, cause)

enum class SkipReason { Gone, Malformed, NotOpen, Full, NoSharedTime, AlreadyMember }

// --- Joining ---

sealed interface JoinDecision {
    /** You're in this group already. */
    data object AlreadyIn : JoinDecision

    /** It can't take you now. Trying it again won't help. */
    data class Skip(val reason: SkipReason) : JoinDecision

    /**
     * Join it: add yourself, keep the shared times at [keptTimes] (positions in its stored list, in order),
     * and set [status]. [group] and [memberIds] are the group afterwards.
     */
    data class Join(
        val keptTimes: List<Int>,
        val status: String,
        val group: DinnerGroup,
        val memberIds: List<String>
    ) : JoinDecision
}

/** Whether a group's member IDs and member entries agree. If they don't, the rules refuse any join or leave. */
fun isWellFormed(record: GroupRecord): Boolean =
    record.memberIds.size == record.group.members.size &&
        record.memberIds.distinct().size == record.memberIds.size &&
        record.memberIds.toSet() == record.group.members.map { it.id }.toSet()

/** Positions of the group's shared times that are also among your free times, each time once. */
fun sharedTimePositions(groupTimes: List<AvailabilityCell>, freeSlots: List<AvailabilityCell>): List<Int> {
    val free = freeSlots.filter { it.isAvailable }.map { it.dayLabel to it.timeSlot }.toSet()
    val seen = mutableSetOf<Pair<String, String>>()
    return groupTimes.indices.filter { i ->
        val cell = groupTimes[i]
        val key = cell.dayLabel to cell.timeSlot
        cell.isAvailable && key in free && seen.add(key)
    }
}

/**
 * Whether you can join this group, as it is now, and what joining writes. The overlap rule is as before:
 * the group keeps only the shared times that are among yours, and it's FULL at [MAX_GROUP_SIZE].
 */
fun joinDecision(record: GroupRecord?, member: GroupMember, freeSlots: List<AvailabilityCell>): JoinDecision {
    if (record == null) return JoinDecision.Skip(SkipReason.Gone)
    if (!isWellFormed(record)) return JoinDecision.Skip(SkipReason.Malformed)
    if (member.id in record.memberIds) return JoinDecision.AlreadyIn
    if (record.status != STATUS_OPEN) return JoinDecision.Skip(SkipReason.NotOpen)
    if (record.memberIds.size >= MAX_GROUP_SIZE) return JoinDecision.Skip(SkipReason.Full)

    val kept = sharedTimePositions(record.group.sharedAvailability, freeSlots)
    if (kept.isEmpty()) return JoinDecision.Skip(SkipReason.NoSharedTime)

    val memberIds = record.memberIds + member.id
    val status = if (memberIds.size >= MAX_GROUP_SIZE) STATUS_FULL else STATUS_OPEN
    val group = record.group.copy(
        members = record.group.members + member,
        status = status,
        sharedAvailability = kept.map { record.group.sharedAvailability[it] }
    )
    return JoinDecision.Join(kept, status, group, memberIds)
}

/** The groups Start Matching tries, largest first: open, with room, a time you share, and not one you've left. */
fun joinCandidates(
    open: List<GroupRecord>,
    member: GroupMember,
    freeSlots: List<AvailabilityCell>,
    left: Set<String>
): List<GroupRecord> =
    open.filter { it.id !in left && joinDecision(it, member, freeSlots) is JoinDecision.Join }
        .sortedByDescending { it.memberIds.size }

/** A new group: OPEN, with only you in it, and your free times as its shared times. */
fun newGroup(groupId: String, member: GroupMember, freeSlots: List<AvailabilityCell>): DinnerGroup =
    DinnerGroup(
        groupId = groupId,
        restaurantName = "To be decided",
        cuisine = "",
        neighborhood = "",
        address = "",
        timeString = "To be decided",
        members = listOf(member),
        status = STATUS_OPEN,
        sharedAvailability = freeSlots.filter { it.isAvailable }.distinctBy { it.dayLabel to it.timeSlot }
    )

// --- Leaving ---

sealed interface LeaveDecision {
    /** You're not in it, so there's nothing to do. */
    data object NotAMember : LeaveDecision

    /** It can't be left: it isn't OPEN or FULL, or its member lists don't agree. */
    data object CantLeave : LeaveDecision

    /** Leave it: take yourself out, and set [status]. */
    data class Leave(val status: String, val memberIds: List<String>) : LeaveDecision
}

/** Whether you can leave this group, and what leaving writes: OPEN again, or CANCELLED once nobody is left. */
fun leaveDecision(record: GroupRecord?, userId: String): LeaveDecision {
    if (record == null || userId !in record.memberIds) return LeaveDecision.NotAMember
    if (record.status != STATUS_OPEN && record.status != STATUS_FULL) return LeaveDecision.CantLeave
    if (!isWellFormed(record)) return LeaveDecision.CantLeave
    val remaining = record.memberIds.filter { it != userId }
    return LeaveDecision.Leave(if (remaining.isEmpty()) STATUS_CANCELLED else STATUS_OPEN, remaining)
}

// --- The move after a new group ---

/** Earlier means created earlier, and for the same time, the smaller document ID. Both need a creation time. */
fun isEarlier(a: GroupRecord, b: GroupRecord): Boolean {
    val aAt = a.createdAtMillis ?: return false
    val bAt = b.createdAtMillis ?: return false
    return aAt < bAt || (aAt == bAt && a.id < b.id)
}

/**
 * The groups a new group of one may move into, earliest first: OPEN, with room, a time you share, created
 * before yours, and not one you've left. None if [mine] has anyone else in it, or has no creation time.
 */
fun moveTargets(
    mine: GroupRecord,
    open: List<GroupRecord>,
    member: GroupMember,
    freeSlots: List<AvailabilityCell>,
    left: Set<String>
): List<GroupRecord> {
    if (mine.memberIds != listOf(member.id) || mine.createdAtMillis == null) return emptyList()
    return open.filter {
        it.id != mine.id && it.id !in left && isEarlier(it, mine) &&
            joinDecision(it, member, freeSlots) is JoinDecision.Join
    }.sortedWith(compareBy<GroupRecord> { it.createdAtMillis }.thenBy { it.id })
}

sealed interface MoveDecision {
    /** Your group isn't yours alone any more, or isn't OPEN: stay in it. */
    data object Stay : MoveDecision

    /** You're in the target already and not in yours: the move has happened, so there's nothing to write. */
    data class AlreadyMoved(val group: DinnerGroup) : MoveDecision

    /** This target can't take you. */
    data class Skip(val reason: SkipReason) : MoveDecision

    /** Leave yours, which is CANCELLED, and join theirs. */
    data class Move(val leave: LeaveDecision.Leave, val join: JoinDecision.Join) : MoveDecision
}

/** The move, decided on both groups as they are now. */
fun moveDecision(
    mine: GroupRecord?,
    target: GroupRecord?,
    member: GroupMember,
    freeSlots: List<AvailabilityCell>
): MoveDecision {
    // A move whose reply was lost runs again, and finds itself done.
    if (mine != null && member.id !in mine.memberIds && target != null && member.id in target.memberIds &&
        target.status in listOf(STATUS_OPEN, STATUS_FULL)
    ) {
        return MoveDecision.AlreadyMoved(target.group)
    }
    if (mine == null || mine.status != STATUS_OPEN || mine.memberIds != listOf(member.id) || !isWellFormed(mine)) {
        return MoveDecision.Stay
    }
    val leave = leaveDecision(mine, member.id) as? LeaveDecision.Leave ?: return MoveDecision.Stay
    return when (val join = joinDecision(target, member, freeSlots)) {
        is JoinDecision.Join -> MoveDecision.Move(leave, join)
        JoinDecision.AlreadyIn -> MoveDecision.Skip(SkipReason.AlreadyMember)
        is JoinDecision.Skip -> MoveDecision.Skip(join.reason)
    }
}

// --- What the matcher needs from the server ---

sealed interface JoinResult {
    data class Joined(val group: DinnerGroup) : JoinResult
    data class Skipped(val reason: SkipReason) : JoinResult
}

enum class LeaveResult { Left, NotAMember, CantLeave }

sealed interface MoveResult {
    data class Moved(val group: DinnerGroup) : MoveResult
    data object Stayed : MoveResult
    data class Skipped(val reason: SkipReason) : MoveResult
}

/**
 * Reads and writes dinner groups for matching. Every read is from the server, a group that can't be read is
 * left out, and every failure is a [MatchingFailure]. Each join, leave or move is one attempt, in one
 * transaction that reads the groups afresh and decides with [joinDecision], [leaveDecision] or [moveDecision].
 */
interface MatchingBackend {
    /** Your current group: an OPEN, FULL or SCHEDULED group that lists you, or null. */
    suspend fun currentGroup(userId: String): DinnerGroup?

    /** The OPEN groups. */
    suspend fun openGroups(): List<GroupRecord>

    /** Creates [newGroup] for you, and returns it. */
    suspend fun create(member: GroupMember, freeSlots: List<AvailabilityCell>): DinnerGroup

    suspend fun join(groupId: String, member: GroupMember, freeSlots: List<AvailabilityCell>): JoinResult

    suspend fun leave(groupId: String, userId: String): LeaveResult

    suspend fun move(
        fromGroupId: String,
        toGroupId: String,
        member: GroupMember,
        freeSlots: List<AvailabilityCell>
    ): MoveResult
}

/** The groups each account has left on this phone. */
interface LeftGroups {
    fun ids(userId: String): Set<String>
    fun add(userId: String, groupId: String)
}

class InMemoryLeftGroups : LeftGroups {
    private val byUser = mutableMapOf<String, Set<String>>()

    @Synchronized
    override fun ids(userId: String): Set<String> = byUser[userId].orEmpty()

    @Synchronized
    override fun add(userId: String, groupId: String) {
        byUser[userId] = ids(userId) + groupId
    }
}

// --- The matcher ---

/** How Start Matching found your group. */
enum class MatchedBy { Existing, Joined, Created, Moved }

data class MatchResult(val group: DinnerGroup, val by: MatchedBy)

/**
 * Start Matching and Leave. Start Matching takes your current group if you have one; otherwise it joins the
 * largest open group that shares one of your times, or else creates one, and a new group of one then moves into
 * an earlier group if it can. Refused writes are tried again, each time in a new transaction.
 */
class Matcher(
    private val backend: MatchingBackend,
    private val leftGroups: LeftGroups,
    private val retryPauseMillis: () -> Long = { randomRetryPause() },
    private val settleMillis: Long = SETTLE_MILLIS,
    private val log: (String, Throwable?) -> Unit = { _, _ -> }
) {
    /** Finds you a group. Throws [MatchingFailure] or another exception if it can't; cancellation is passed on. */
    suspend fun startMatching(member: GroupMember, freeSlots: List<AvailabilityCell>): MatchResult {
        val userId = member.id
        backend.currentGroup(userId)?.let { return MatchResult(it, MatchedBy.Existing) }

        val candidates = joinCandidates(backend.openGroups(), member, freeSlots, leftGroups.ids(userId))
        for (candidate in candidates) {
            val result = whileRefused(JOIN_ATTEMPTS, "Joining group ${candidate.id}") {
                backend.join(candidate.id, member, freeSlots)
            }
            when (result) {
                is JoinResult.Joined -> return MatchResult(result.group, MatchedBy.Joined)
                is JoinResult.Skipped -> log("Skipped group ${candidate.id}: ${result.reason}", null)
                null -> log("Gave up on group ${candidate.id} after $JOIN_ATTEMPTS attempts", null)
            }
        }

        val created = backend.create(member, freeSlots)
        delay(settleMillis)
        val moved = moveAfterCreate(created, member, freeSlots)
        return if (moved != null) MatchResult(moved, MatchedBy.Moved) else MatchResult(created, MatchedBy.Created)
    }

    /**
     * Moves you from the group you just created into the earliest one you can join, if you're still alone in
     * yours. Returns the group you moved into, or null to stay. Anything that goes wrong means you stay.
     */
    private suspend fun moveAfterCreate(
        created: DinnerGroup,
        member: GroupMember,
        freeSlots: List<AvailabilityCell>
    ): DinnerGroup? {
        try {
            val open = backend.openGroups()
            val mine = open.find { it.id == created.groupId } ?: return null
            val targets = moveTargets(mine, open, member, freeSlots, leftGroups.ids(member.id))
            for (target in targets) {
                val result = whileRefused(MOVE_ATTEMPTS, "Moving into group ${target.id}") {
                    backend.move(created.groupId, target.id, member, freeSlots)
                }
                when (result) {
                    is MoveResult.Moved -> return result.group
                    MoveResult.Stayed -> return null
                    is MoveResult.Skipped -> log("Didn't move into group ${target.id}: ${result.reason}", null)
                    null -> log("Gave up moving into group ${target.id} after $MOVE_ATTEMPTS attempts", null)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // You have a group already, so a failed move isn't a failed match.
            log("Stayed in group ${created.groupId}: the move failed", e)
        }
        return null
    }

    /** Takes you out of a group, and remembers that you left it. Throws if you're still in it. */
    suspend fun leave(groupId: String, userId: String) {
        val result = whileRefused(LEAVE_ATTEMPTS, "Leaving group $groupId") { backend.leave(groupId, userId) }
            ?: throw MatchingFailure(FailureKind.Refused, "Still refused after $LEAVE_ATTEMPTS attempts")
        if (result == LeaveResult.CantLeave) throw MatchingFailure(FailureKind.Other, "Group $groupId can't be left")
        leftGroups.add(userId, groupId)
    }

    /** Runs [attempt] up to [attempts] times while the server refuses it, pausing before each new one. Null if still refused. */
    private suspend fun <T : Any> whileRefused(attempts: Int, what: String, attempt: suspend () -> T): T? {
        for (n in 1..attempts) {
            if (n > 1) delay(retryPauseMillis())
            try {
                return attempt()
            } catch (e: MatchingFailure) {
                if (e.kind != FailureKind.Refused) throw e
                log("$what: refused, attempt $n of $attempts", e)
            }
        }
        return null
    }
}
