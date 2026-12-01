package com.metrolist.tablefor

// When a dinner can be finished, and which groups can be your current group.
// Plain Kotlin: nothing here needs Android or Firebase.

const val STATUS_COMPLETED = "COMPLETED"

/** The statuses of a group you're still in. A COMPLETED or CANCELLED group isn't one. */
val CURRENT_GROUP_STATUSES = listOf("OPEN", "FULL", "SCHEDULED")

/** A dinner takes at least this many people. */
const val MIN_MEMBERS_TO_FINISH = 2

/** What came of "We had dinner". */
enum class FinishOutcome {
    /** The group is finished now. */
    Finished,

    /** Someone else at the table finished it first. */
    AlreadyFinished,

    /** You aren't in the group any more. */
    NotAMember,

    /** Fewer than [MIN_MEMBERS_TO_FINISH] members. */
    TooFewMembers,

    /** The group is gone, or cancelled. */
    NotCurrent
}

/** Whether the group card offers "We had dinner". */
fun canFinishDinner(status: String, memberIds: List<String>): Boolean =
    status in CURRENT_GROUP_STATUSES && memberIds.distinct().size >= MIN_MEMBERS_TO_FINISH

/** What finishing this group would come to. Only [FinishOutcome.Finished] changes anything. */
fun finishOutcome(status: String?, memberIds: List<String>, userId: String): FinishOutcome = when {
    userId !in memberIds -> FinishOutcome.NotAMember
    status == STATUS_COMPLETED -> FinishOutcome.AlreadyFinished
    status !in CURRENT_GROUP_STATUSES -> FinishOutcome.NotCurrent
    memberIds.distinct().size < MIN_MEMBERS_TO_FINISH -> FinishOutcome.TooFewMembers
    else -> FinishOutcome.Finished
}

/**
 * Whether a group may be shown as your current one. [finishedGroupIds] are the groups already seen
 * finished: a late update from before the finish must not bring one back.
 */
fun isCurrentGroup(group: DinnerGroup, finishedGroupIds: Set<String>): Boolean =
    group.status in CURRENT_GROUP_STATUSES && group.groupId !in finishedGroupIds
