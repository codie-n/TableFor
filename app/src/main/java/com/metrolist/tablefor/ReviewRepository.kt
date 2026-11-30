package com.metrolist.tablefor

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/** What the Review section reads and writes. The tests use a fake. */
interface ReviewRepository {
    /** The signed-in user's ID, or null when signed out. */
    fun userIds(): Flow<String?>

    /** Marks a group as finished, in a transaction. Throws if it can't reach the server. */
    suspend fun finishDinner(groupId: String, userId: String): FinishOutcome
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
        return db.runTransaction<FinishOutcome> { transaction ->
            val group = transaction.get(groupRef)
            val outcome = finishOutcome(
                status = group.get("status") as? String,
                memberIds = stringList(group.get("memberIds")),
                userId = userId
            )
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
    }

    /** Firestore, for a write by [userId], who has to be the signed-in user. */
    private fun requireFirestore(userId: String): FirebaseFirestore {
        check(userId.isNotBlank() && auth?.currentUser?.uid == userId) { "Not signed in as this user." }
        return checkNotNull(firestore) { "Firestore is unavailable." }
    }

    private fun stringList(value: Any?): List<String> =
        (value as? List<*>)?.filterIsInstance<String>() ?: emptyList()
}
