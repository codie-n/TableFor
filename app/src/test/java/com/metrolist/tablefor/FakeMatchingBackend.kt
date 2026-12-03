package com.metrolist.tablefor

/** A member with this ID, named after it. */
fun member(id: String) = GroupMember(id, id.uppercase(), "Member", 5f, "None")

/** A free (or shared) time. */
fun slot(day: String, time: String, free: Boolean = true) = AvailabilityCell(0, day, time, free)

/** A group record whose member entries match its IDs. */
fun record(
    id: String,
    memberIds: List<String>,
    status: String = STATUS_OPEN,
    times: List<AvailabilityCell> = listOf(slot("Fri, Dec 4", "7:00 PM")),
    createdAt: Long? = 100
) = GroupRecord(
    DinnerGroup(groupId = id, members = memberIds.map(::member), status = status, sharedAvailability = times),
    memberIds,
    createdAt
)

/**
 * The groups in memory, changed with the same decisions as the Firestore backend. A test can make any call
 * fail, and change the groups between calls, as other people would.
 */
class FakeMatchingBackend : MatchingBackend {
    val groups = linkedMapOf<String, GroupRecord>()

    /** Every call, in order: "current", "open", "create", "join:g", "leave:g", "move:from>to". */
    val calls = mutableListOf<String>()

    /** What the next calls of an operation throw, in order, by the call's name as in [calls]. */
    private val failures = mutableMapOf<String, ArrayDeque<Throwable>>()

    /** Runs before each call, with its name, so a test can change the groups as someone else would. */
    var beforeCall: (String) -> Unit = {}

    /** The creation time of the next group created. */
    var nextCreatedAt = 1_000L
    private var created = 0

    fun add(vararg records: GroupRecord) = records.forEach { groups[it.id] = it }

    fun failNext(call: String, vararg errors: Throwable) {
        failures.getOrPut(call) { ArrayDeque() }.addAll(errors)
    }

    fun refuseNext(call: String, times: Int) =
        failNext(call, *Array(times) { MatchingFailure(FailureKind.Refused, "refused") })

    fun count(call: String) = calls.count { it == call }

    private fun enter(call: String) {
        calls += call
        beforeCall(call)
        failures[call]?.removeFirstOrNull()?.let { throw it }
    }

    override suspend fun currentGroup(userId: String): DinnerGroup? {
        enter("current")
        return groups.values.firstOrNull { userId in it.memberIds && it.status in CURRENT_GROUP_STATUSES }?.group
    }

    override suspend fun openGroups(): List<GroupRecord> {
        enter("open")
        return groups.values.filter { it.status == STATUS_OPEN }
    }

    override suspend fun create(member: GroupMember, freeSlots: List<AvailabilityCell>): DinnerGroup {
        enter("create")
        val group = newGroup("new${++created}", member, freeSlots)
        groups[group.groupId] = GroupRecord(group, listOf(member.id), nextCreatedAt++)
        return group
    }

    override suspend fun join(groupId: String, member: GroupMember, freeSlots: List<AvailabilityCell>): JoinResult {
        enter("join:$groupId")
        val record = groups[groupId]
        return when (val decision = joinDecision(record, member, freeSlots)) {
            is JoinDecision.Join -> {
                groups[groupId] = record!!.copy(group = decision.group, memberIds = decision.memberIds)
                JoinResult.Joined(decision.group)
            }
            JoinDecision.AlreadyIn -> JoinResult.Joined(record!!.group)
            is JoinDecision.Skip -> JoinResult.Skipped(decision.reason)
        }
    }

    override suspend fun leave(groupId: String, userId: String): LeaveResult {
        enter("leave:$groupId")
        val record = groups[groupId]
        return when (val decision = leaveDecision(record, userId)) {
            is LeaveDecision.Leave -> {
                groups[groupId] = record!!.without(userId, decision)
                LeaveResult.Left
            }
            LeaveDecision.NotAMember -> LeaveResult.NotAMember
            LeaveDecision.CantLeave -> LeaveResult.CantLeave
        }
    }

    override suspend fun move(
        fromGroupId: String,
        toGroupId: String,
        member: GroupMember,
        freeSlots: List<AvailabilityCell>
    ): MoveResult {
        enter("move:$fromGroupId>$toGroupId")
        val mine = groups[fromGroupId]
        val target = groups[toGroupId]
        return when (val decision = moveDecision(mine, target, member, freeSlots)) {
            is MoveDecision.Move -> {
                groups[fromGroupId] = mine!!.without(member.id, decision.leave)
                groups[toGroupId] = target!!.copy(group = decision.join.group, memberIds = decision.join.memberIds)
                MoveResult.Moved(decision.join.group)
            }
            is MoveDecision.AlreadyMoved -> MoveResult.Moved(decision.group)
            MoveDecision.Stay -> MoveResult.Stayed
            is MoveDecision.Skip -> MoveResult.Skipped(decision.reason)
        }
    }

    private fun GroupRecord.without(userId: String, leave: LeaveDecision.Leave) = copy(
        group = group.copy(members = group.members.filter { it.id != userId }, status = leave.status),
        memberIds = leave.memberIds
    )

    /** Someone else joins a group, as matching would. */
    fun someoneJoins(groupId: String, userId: String) {
        val record = groups.getValue(groupId)
        val decision = joinDecision(record, member(userId), record.group.sharedAvailability) as JoinDecision.Join
        groups[groupId] = record.copy(group = decision.group, memberIds = decision.memberIds)
    }
}
