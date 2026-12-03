package com.metrolist.tablefor

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

// Matching's reads and writes in Firestore. The decisions are in Matching.kt; this only reads, writes, and turns
// Firestore's errors into a MatchingFailure.

private const val TAG = "Matching"

private fun logWarning(message: String, error: Throwable?) {
    android.util.Log.w(TAG, message, error)
}

/**
 * A dinner group document as matching reads it, or null if it doesn't exist or can't be read as a dinner group,
 * such as one whose `members` isn't a list, or that has a `groupId` field. Those are logged and left out.
 */
fun readGroupRecord(document: DocumentSnapshot): GroupRecord? {
    if (!document.exists()) return null
    return try {
        val stored = document.toObject(FirestoreDinnerGroup::class.java) ?: return null
        GroupRecord(stored.toDinnerGroup(), stored.memberIds, stored.createdAt?.toDate()?.time)
    } catch (e: RuntimeException) {
        logWarning("Skipped group ${document.id}: it can't be read as a dinner group", e)
        null
    }
}

/** The group in this document, or null if it can't be read. For the group listeners. */
fun DocumentSnapshot.toDinnerGroupOrNull(): DinnerGroup? = readGroupRecord(this)?.group

/** What kind of failure a Firestore error is. */
fun failureKindOf(error: Throwable): FailureKind = when {
    error is FirebaseFirestoreException -> when (error.code) {
        FirebaseFirestoreException.Code.PERMISSION_DENIED,
        FirebaseFirestoreException.Code.ABORTED,
        FirebaseFirestoreException.Code.FAILED_PRECONDITION -> FailureKind.Refused
        FirebaseFirestoreException.Code.UNAVAILABLE -> FailureKind.Offline
        else -> FailureKind.Other
    }
    error is FirebaseNetworkException -> FailureKind.Offline
    else -> FailureKind.Other
}

class FirestoreMatchingBackend(
    private val firestore: FirebaseFirestore,
    private val auth: FirebaseAuth
) : MatchingBackend {

    private val groups get() = firestore.collection("dinner_groups")

    override suspend fun currentGroup(userId: String): DinnerGroup? = translated {
        groups.whereArrayContains("memberIds", userId).get(Source.SERVER).await()
            .documents.mapNotNull { readGroupRecord(it)?.group }
            .firstOrNull { it.status in CURRENT_GROUP_STATUSES }
    }

    override suspend fun openGroups(): List<GroupRecord> = translated {
        groups.whereEqualTo("status", STATUS_OPEN).get(Source.SERVER).await()
            .documents.mapNotNull { readGroupRecord(it) }
    }

    override suspend fun create(member: GroupMember, freeSlots: List<AvailabilityCell>): DinnerGroup = translated {
        requireSignedIn(member.id)
        val document = groups.document()
        val group = newGroup(document.id, member, freeSlots)
        require(group.sharedAvailability.isNotEmpty()) { NO_FREE_TIMES_MESSAGE }
        // createdAt is left out, so the server sets it.
        document.set(FirestoreDinnerGroup.fromDinnerGroup(group)).await()
        group
    }

    override suspend fun join(
        groupId: String,
        member: GroupMember,
        freeSlots: List<AvailabilityCell>
    ): JoinResult = translated {
        requireSignedIn(member.id)
        val document = groups.document(groupId)
        firestore.runTransaction<JoinResult> { transaction ->
            val snapshot = transaction.get(document)
            val record = readGroupRecord(snapshot)
            when (val decision = joinDecision(record, member, freeSlots)) {
                is JoinDecision.Join -> {
                    transaction.update(document, joinFields(snapshot, member, decision))
                    JoinResult.Joined(decision.group)
                }
                JoinDecision.AlreadyIn -> JoinResult.Joined(record!!.group)
                is JoinDecision.Skip -> JoinResult.Skipped(decision.reason)
            }
        }.await()
    }

    override suspend fun leave(groupId: String, userId: String): LeaveResult = translated {
        requireSignedIn(userId)
        val document = groups.document(groupId)
        firestore.runTransaction<LeaveResult> { transaction ->
            val snapshot = transaction.get(document)
            when (val decision = leaveDecision(readGroupRecord(snapshot), userId)) {
                is LeaveDecision.Leave -> {
                    transaction.update(document, leaveFields(snapshot, userId, decision))
                    LeaveResult.Left
                }
                LeaveDecision.NotAMember -> LeaveResult.NotAMember
                LeaveDecision.CantLeave -> LeaveResult.CantLeave
            }
        }.await()
    }

    override suspend fun move(
        fromGroupId: String,
        toGroupId: String,
        member: GroupMember,
        freeSlots: List<AvailabilityCell>
    ): MoveResult = translated {
        requireSignedIn(member.id)
        val mineDocument = groups.document(fromGroupId)
        val targetDocument = groups.document(toGroupId)
        firestore.runTransaction<MoveResult> { transaction ->
            // Both reads come before any write, as a transaction requires.
            val mine = transaction.get(mineDocument)
            val target = transaction.get(targetDocument)
            when (val decision = moveDecision(readGroupRecord(mine), readGroupRecord(target), member, freeSlots)) {
                is MoveDecision.Move -> {
                    transaction.update(mineDocument, leaveFields(mine, member.id, decision.leave))
                    transaction.update(targetDocument, joinFields(target, member, decision.join))
                    MoveResult.Moved(decision.join.group)
                }
                is MoveDecision.AlreadyMoved -> MoveResult.Moved(decision.group)
                MoveDecision.Stay -> MoveResult.Stayed
                is MoveDecision.Skip -> MoveResult.Skipped(decision.reason)
            }
        }.await()
    }

    /**
     * A join's fields. The member entries and shared times already there are written back exactly as stored,
     * so the rules' comparisons with the stored lists hold.
     */
    private fun joinFields(snapshot: DocumentSnapshot, member: GroupMember, join: JoinDecision.Join): Map<String, Any> {
        val storedTimes = snapshot.get("sharedAvailability") as List<*>
        return mapOf(
            "memberIds" to join.memberIds,
            "members" to storedList(snapshot, "members") + memberEntry(member),
            "sharedAvailability" to join.keptTimes.map { storedTimes[it] },
            "status" to join.status
        )
    }

    /** A leave's fields: the stored lists without you, and the new status. */
    private fun leaveFields(snapshot: DocumentSnapshot, userId: String, leave: LeaveDecision.Leave): Map<String, Any> =
        mapOf(
            "memberIds" to leave.memberIds,
            "members" to storedList(snapshot, "members").filter { (it as? Map<*, *>)?.get("id") != userId },
            "status" to leave.status
        )

    private fun storedList(snapshot: DocumentSnapshot, field: String): List<Any?> =
        (snapshot.get(field) as? List<*>).orEmpty()

    private fun memberEntry(member: GroupMember): Map<String, Any> = mapOf(
        "id" to member.id,
        "name" to member.name,
        "role" to member.role,
        "rating" to member.rating.toDouble(),
        "diet" to member.diet
    )

    /** Matching writes only as the signed-in user. */
    private fun requireSignedIn(userId: String) {
        check(userId.isNotBlank() && auth.currentUser?.uid == userId) { "Not signed in as this user." }
    }

    private suspend fun <T> translated(block: suspend () -> T): T = try {
        block()
    } catch (e: FirebaseFirestoreException) {
        throw MatchingFailure(failureKindOf(e), e.message, e)
    } catch (e: FirebaseNetworkException) {
        throw MatchingFailure(FailureKind.Offline, e.message, e)
    }
}

/** The groups each account has left, kept in SharedPreferences on this phone. Signing out doesn't clear them. */
class SharedPrefsLeftGroups(private val context: () -> Context?) : LeftGroups {
    /** For when there's no context, as in previews: kept only while the app runs. */
    private val fallback = InMemoryLeftGroups()

    private fun prefs() = context()?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    override fun ids(userId: String): Set<String> {
        val prefs = prefs() ?: return fallback.ids(userId)
        return prefs.getStringSet(userId, null)?.toSet().orEmpty()
    }

    @Synchronized
    override fun add(userId: String, groupId: String) {
        if (userId.isBlank() || groupId.isBlank()) return
        val prefs = prefs() ?: return fallback.add(userId, groupId)
        // apply(): the change is seen at once, and written to disk off the main thread.
        prefs.edit().putStringSet(userId, ids(userId) + groupId).apply()
    }

    companion object {
        const val PREFS_NAME = "tablefor_left_groups"
    }
}

/** The app's matcher, on the default Firebase project. Null where there's no Firebase, as in previews. */
fun defaultMatcher(context: Context?): Matcher? {
    val firestore = try { FirebaseFirestore.getInstance() } catch (_: Throwable) { return null }
    val auth = try { FirebaseAuth.getInstance() } catch (_: Throwable) { return null }
    val appContext = context?.applicationContext
    return Matcher(
        backend = FirestoreMatchingBackend(firestore, auth),
        leftGroups = SharedPrefsLeftGroups {
            appContext ?: try { FirebaseApp.getInstance().applicationContext } catch (_: Throwable) { null }
        },
        log = ::logWarning
    )
}
