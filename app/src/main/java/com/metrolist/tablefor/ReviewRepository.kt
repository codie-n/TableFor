package com.metrolist.tablefor

import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

/** What the Review section reads and writes. The tests use a fake. */
interface ReviewRepository {
    /** The signed-in user's ID, or null when signed out. */
    fun userIds(): Flow<String?>

    /** Marks a group as finished, in a transaction. Throws if it can't reach the server. */
    suspend fun finishDinner(groupId: String, userId: String): FinishOutcome

    /** The finished dinners this user was at, in no particular order. */
    fun finishedDinners(userId: String): Flow<List<FinishedDinner>>

    /** The ratings this user gave at one dinner, by the member they're about. */
    fun myRatings(groupId: String, userId: String): Flow<Map<String, MemberDraft>>

    /** Writes one dinner's ratings in a single batch. Returns once the server confirms, throws if it refuses. */
    suspend fun submitRatings(groupId: String, userId: String, documents: List<RatingDocument>)

    /** Someone's reputation, or null while they have none. */
    fun reputation(userId: String): Flow<Reputation?>
}

/** The Firebase implementation. With no Firebase it's signed out, and it writes nothing. */
class FirestoreReviewRepository(
    private val firestore: FirebaseFirestore? = try { FirebaseFirestore.getInstance() } catch (_: Throwable) { null },
    private val auth: FirebaseAuth? = try { FirebaseAuth.getInstance() } catch (_: Throwable) { null }
) : ReviewRepository {

    override fun userIds(): Flow<String?> = callbackFlow {
        val firebaseAuth = auth
        if (firebaseAuth == null) {
            trySend(null)
            awaitClose { }
            return@callbackFlow
        }
        val listener = FirebaseAuth.AuthStateListener { trySend(it.currentUser?.uid) }
        firebaseAuth.addAuthStateListener(listener)
        awaitClose { firebaseAuth.removeAuthStateListener(listener) }
    }

    override suspend fun finishDinner(groupId: String, userId: String): FinishOutcome {
        val db = requireFirestore(userId)
        val groupRef = db.collection("dinner_groups").document(groupId)
        return try {
            finishInTransaction(db, groupRef, userId)
        } catch (e: FirebaseFirestoreException) {
            // If another member finished it between the read and the write, the rules refuse this one.
            if (e.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw e
            val now = outcomeOf(groupRef.get(Source.SERVER).await(), userId)
            if (now == FinishOutcome.Finished) throw e else now
        }
    }

    private fun outcomeOf(group: DocumentSnapshot, userId: String): FinishOutcome = finishOutcome(
        status = group.get("status") as? String,
        memberIds = stringList(group.get("memberIds")),
        userId = userId
    )

    private suspend fun finishInTransaction(
        db: FirebaseFirestore,
        groupRef: DocumentReference,
        userId: String
    ): FinishOutcome =
        db.runTransaction<FinishOutcome> { transaction ->
            val outcome = outcomeOf(transaction.get(groupRef), userId)
            if (outcome == FinishOutcome.Finished) {
                transaction.update(
                    groupRef,
                    mapOf(
                        "status" to STATUS_COMPLETED,
                        "completedAt" to FieldValue.serverTimestamp(),
                        "completedBy" to userId
                    )
                )
            }
            outcome
        }.await()

    override fun finishedDinners(userId: String): Flow<List<FinishedDinner>> {
        // The same query as the Match tab's, with the status checked here, so it needs no new index.
        val query = firestore?.collection("dinner_groups")?.whereArrayContains("memberIds", userId)
        return snapshots(query).map { snapshot ->
            snapshot.documents.filter { it.get("status") == STATUS_COMPLETED }.map(::finishedDinner)
        }
    }

    override fun myRatings(groupId: String, userId: String): Flow<Map<String, MemberDraft>> {
        // The rules only allow reading your own ratings, so the query has to ask for just those.
        val query = firestore?.collection("dinner_groups")?.document(groupId)?.collection("ratings")
            ?.whereEqualTo("raterUserId", userId)
        return snapshots(query).map { snapshot ->
            snapshot.documents.mapNotNull { document ->
                val fields = document.data ?: return@mapNotNull null
                val targetId = fields["targetUserId"] as? String ?: return@mapNotNull null
                savedRating(fields)?.let { targetId to it }
            }.toMap()
        }
    }

    override suspend fun submitRatings(groupId: String, userId: String, documents: List<RatingDocument>) {
        val db = requireFirestore(userId)
        val ratings = db.collection("dinner_groups").document(groupId).collection("ratings")
        val batch = db.batch()
        for (document in documents) {
            batch.set(
                ratings.document(document.id),
                document.fields + ("submittedAt" to FieldValue.serverTimestamp())
            )
        }
        batch.commit().await()
    }

    override fun reputation(userId: String): Flow<Reputation?> = callbackFlow {
        val registration = firestore?.collection("reputation")?.document(userId)
            ?.addSnapshotListener { document, error ->
                if (error != null) close(error) else trySend(document?.data?.let(::reputationFrom))
            }
        awaitClose { registration?.remove() }
    }

    private fun snapshots(query: Query?): Flow<QuerySnapshot> = callbackFlow {
        val registration = query?.addSnapshotListener { snapshot, error ->
            if (error != null) close(error) else if (snapshot != null) trySend(snapshot)
        }
        awaitClose { registration?.remove() }
    }

    private fun finishedDinner(group: DocumentSnapshot): FinishedDinner {
        val names = (group.get("members") as? List<*>).orEmpty()
            .filterIsInstance<Map<*, *>>()
            .associate { (it["id"] as? String).orEmpty() to (it["name"] as? String).orEmpty() }
        val completedAt =
            group.get("completedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) as? Timestamp
        val completedBy = group.get("completedBy") as? String
        return FinishedDinner(
            groupId = group.id,
            restaurantName = group.get("restaurantName") as? String ?: "",
            members = tableMembers(stringList(group.get("memberIds")), names),
            completedAtMillis = completedAt?.toDate()?.time,
            completedBy = completedBy,
            finisherName = completedBy?.let { names[it] }?.takeIf { it.isNotBlank() }
        )
    }

    /** Firestore, for a write by [userId], who has to be the signed-in user. */
    private fun requireFirestore(userId: String): FirebaseFirestore {
        check(userId.isNotBlank() && auth?.currentUser?.uid == userId) { "Not signed in as this user." }
        return checkNotNull(firestore) { "Firestore is unavailable." }
    }

    private fun stringList(value: Any?): List<String> =
        (value as? List<*>)?.filterIsInstance<String>() ?: emptyList()
}
