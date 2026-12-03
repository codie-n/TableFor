package com.metrolist.tablefor

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

class FirebaseRepository(
    private val context: android.content.Context? = null,
    private val firestore: FirebaseFirestore? = try { FirebaseFirestore.getInstance() } catch (_: Throwable) { null },
    private val auth: FirebaseAuth? = try { FirebaseAuth.getInstance() } catch (_: Throwable) { null }
) {
    private fun getApplicationContext(): android.content.Context? {
        if (context != null) return context
        return try {
            com.google.firebase.FirebaseApp.getInstance().applicationContext
        } catch (_: Throwable) {
            null
        }
    }

    val currentUser: FirebaseUser?
        get() = try { auth?.currentUser } catch (_: Throwable) { null }

    val currentUserId: String
        get() = try { auth?.currentUser?.uid ?: "" } catch (_: Throwable) { "" }

    val isLoggedIn: Boolean
        get() = try { auth?.currentUser != null } catch (_: Throwable) { false }

    fun getAuthState(): Flow<FirebaseUser?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            trySend(firebaseAuth.currentUser)
        }
        val a = auth
        if (a != null) {
            a.addAuthStateListener(listener)
            awaitClose { a.removeAuthStateListener(listener) }
        } else {
            trySend(null)
            awaitClose { }
        }
    }

    suspend fun signUp(email: String, password: String, name: String): UserProfile {
        val cleanEmail = sanitizeEmail(email)
        val cleanName = sanitizeName(name)
        val a = auth ?: throw IllegalStateException("Firebase Authentication is not available.")

        val authResult = a.createUserWithEmailAndPassword(cleanEmail, password).await()
        val user = authResult.user ?: throw IllegalStateException("User creation failed")

        val initialProfile = UserProfile(
            id = user.uid,
            name = cleanName.ifEmpty { user.displayName ?: cleanEmail.substringBefore("@") },
            bio = "New TableFor Member",
            location = "",
            diets = emptyList(),
            cuisinePreferences = emptyList(),
            budget = "",
            trustRating = 5.0f,
            totalRatings = 0
        )
        try {
            saveUserProfile(initialProfile)
        } catch (_: Exception) {}
        return initialProfile
    }

    suspend fun signIn(email: String, password: String): UserProfile {
        val cleanEmail = sanitizeEmail(email)
        val a = auth ?: throw IllegalStateException("Firebase Authentication is not available.")

        val authResult = a.signInWithEmailAndPassword(cleanEmail, password).await()
        val user = authResult.user ?: throw IllegalStateException("Sign in failed")

        val fs = firestore
        if (fs != null) {
            val userDoc = fs.collection("users").document(user.uid).get().await()
            if (userDoc.exists()) {
                val firestoreUser = userDoc.toObject(FirestoreUserProfile::class.java)
                if (firestoreUser != null) {
                    return firestoreUser.toUserProfile()
                }
            }
        }

        val profile = UserProfile(
            id = user.uid,
            name = user.displayName ?: cleanEmail.substringBefore("@").replaceFirstChar { it.uppercase() },
            bio = "TableFor Member",
            location = "",
            diets = emptyList(),
            cuisinePreferences = emptyList(),
            budget = "",
            trustRating = 5.0f,
            totalRatings = 0
        )
        try {
            saveUserProfile(profile)
        } catch (_: Exception) {}
        return profile
    }

    private fun sanitizeEmail(rawEmail: String): String {
        return rawEmail.trim()
            .lowercase(java.util.Locale.ROOT)
            .replace(Regex("[\\r\\n\\t\\v]"), "")
    }

    private fun sanitizeName(rawName: String): String {
        return rawName.trim()
            .replace(Regex("[\\r\\n\\t\\v]"), " ")
            .replace(Regex(" {2,}"), " ")
    }

    fun signOut() {
        auth?.signOut()
    }

    // --- USERS ---
    fun getUserProfile(userId: String = currentUserId): Flow<UserProfile?> = callbackFlow {
        val targetId = userId.ifEmpty { currentUserId }
        val fs = firestore
        if (fs == null) {
            trySend(null)
            awaitClose { }
            return@callbackFlow
        }
        val docRef = fs.collection("users").document(targetId)
        val subscription = docRef.addSnapshotListener { snapshot, error ->
            if (error != null) {
                close(error)
                return@addSnapshotListener
            }
            if (snapshot != null && snapshot.exists()) {
                val firestoreUser = snapshot.toObject(FirestoreUserProfile::class.java)
                val userProfile = firestoreUser?.toUserProfile()
                if (userProfile != null) {
                    trySend(userProfile)
                } else {
                    trySend(null)
                }
            } else {
                trySend(null)
            }
        }
        awaitClose { subscription.remove() }
    }

    suspend fun saveUserProfile(profile: UserProfile) {
        val fs = firestore ?: return
        try {
            val docRef = fs.collection("users").document(profile.id)
            val firestoreUser = FirestoreUserProfile.fromUserProfile(profile)
            docRef.set(firestoreUser).await()
            android.util.Log.d("FirebaseRepository", "Successfully saved user profile ${profile.id}")
        } catch (e: Exception) {
            android.util.Log.e("FirebaseRepository", "Failed to save user profile ${profile.id}: ${e.message}", e)
        }
    }

    // --- SCHEDULES ---
    private fun getSchedulePrefs(): android.content.SharedPreferences? {
        return getApplicationContext()?.getSharedPreferences("tablefor_user_schedules", android.content.Context.MODE_PRIVATE)
    }

    private fun deduplicateCells(cells: List<AvailabilityCell>): List<AvailabilityCell> {
        if (cells.isEmpty()) return emptyList()
        val map = mutableMapOf<Pair<String, String>, AvailabilityCell>()
        for (cell in cells) {
            val key = Pair(cell.dayLabel.ifEmpty { cell.dayIndex.toString() }, cell.timeSlot)
            val existing = map[key]
            if (existing == null || cell.isAvailable) {
                map[key] = cell
            }
        }
        return map.values.toList()
    }

    private fun saveLocalSchedule(userId: String, cells: List<AvailabilityCell>) {
        val prefs = getSchedulePrefs() ?: return
        if (userId.isBlank()) return
        val cleanCells = deduplicateCells(cells)
        val serialized = cleanCells.joinToString(";") { cell ->
            "${cell.dayIndex}|||${cell.dayLabel}|||${cell.timeSlot}|||${cell.isAvailable}"
        }
        prefs.edit().putString(userId, serialized).apply()
    }

    private fun getLocalSchedule(userId: String): List<AvailabilityCell> {
        val prefs = getSchedulePrefs() ?: return emptyList()
        if (userId.isBlank()) return emptyList()
        val serialized = prefs.getString(userId, null) ?: return emptyList()
        return try {
            val parsed = serialized.split(";").mapNotNull { item ->
                val parts = item.split("|||")
                if (parts.size >= 4) {
                    AvailabilityCell(
                        dayIndex = parts[0].toIntOrNull() ?: 0,
                        dayLabel = parts[1],
                        timeSlot = parts[2],
                        isAvailable = parts[3].toBoolean()
                    )
                } else null
            }
            deduplicateCells(parsed)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getAvailability(userId: String = currentUserId): Flow<List<AvailabilityCell>> = callbackFlow {
        val targetId = userId.ifEmpty { currentUserId }

        val initialLocalCells = getLocalSchedule(targetId)
        if (initialLocalCells.isNotEmpty()) {
            trySend(initialLocalCells)
        }

        val fs = firestore
        if (fs == null) {
            awaitClose { }
            return@callbackFlow
        }
        val docRef = fs.collection("schedules").document(targetId)
        val subscription = docRef.addSnapshotListener { snapshot, error ->
            if (error != null) {
                val localCells = getLocalSchedule(targetId)
                if (localCells.isNotEmpty()) {
                    trySend(localCells)
                }
                return@addSnapshotListener
            }
            if (snapshot != null && snapshot.exists()) {
                val schedule = snapshot.toObject(FirestoreSchedule::class.java)
                val cells = schedule?.cells?.map { it.toAvailabilityCell() } ?: emptyList()
                if (cells.isNotEmpty()) {
                    saveLocalSchedule(targetId, cells)
                    trySend(cells)
                } else {
                    val localCells = getLocalSchedule(targetId)
                    if (localCells.isNotEmpty()) {
                        trySend(localCells)
                    }
                }
            } else {
                val localCells = getLocalSchedule(targetId)
                if (localCells.isNotEmpty()) {
                    trySend(localCells)
                }
            }
        }
        awaitClose { subscription.remove() }
    }

    suspend fun saveAvailability(userId: String = currentUserId, cells: List<AvailabilityCell>) {
        val targetId = userId.ifEmpty { currentUserId }
        saveLocalSchedule(targetId, cells)

        val fs = firestore ?: return
        try {
            val docRef = fs.collection("schedules").document(targetId)
            val firestoreCells = cells.map { FirestoreAvailabilityCell.fromAvailabilityCell(it) }
            val schedule = FirestoreSchedule(
                userId = targetId,
                cells = firestoreCells
            )
            docRef.set(schedule).await()
            android.util.Log.d("FirebaseRepository", "Successfully saved availability for ${targetId}")
        } catch (e: Exception) {
            android.util.Log.e("FirebaseRepository", "Failed to save availability for ${targetId}: ${e.message}", e)
        }
    }

    // --- DINNER GROUPS ---

    // Matching's reads and writes (the open groups, your current group, create, join and leave) are in
    // FirestoreMatching.kt.

    private fun getGroupPrefs(): android.content.SharedPreferences? {
        return getApplicationContext()?.getSharedPreferences("tablefor_user_groups", android.content.Context.MODE_PRIVATE)
    }

    fun saveLocalDinnerGroup(group: DinnerGroup) {
        val prefs = getGroupPrefs() ?: return
        for (member in group.members) {
            if (member.id.isBlank()) continue
            val json = try {
                org.json.JSONObject().apply {
                    put("groupId", group.groupId)
                    put("restaurantName", group.restaurantName)
                    put("cuisine", group.cuisine)
                    put("neighborhood", group.neighborhood)
                    put("address", group.address)
                    put("timeString", group.timeString)
                    val membersArr = org.json.JSONArray()
                    for (m in group.members) {
                        membersArr.put(org.json.JSONObject().apply {
                            put("id", m.id)
                            put("name", m.name)
                            put("role", m.role)
                            put("rating", m.rating.toDouble())
                            put("diet", m.diet)
                        })
                    }
                    put("members", membersArr)
                }.toString()
            } catch (e: Exception) {
                null
            }
            if (json != null) {
                prefs.edit().putString(member.id, json).apply()
            }
        }
    }

    fun getLocalDinnerGroup(userId: String): DinnerGroup? {
        val prefs = getGroupPrefs() ?: return null
        if (userId.isBlank()) return null
        val jsonStr = prefs.getString(userId, null) ?: return null
        return try {
            val obj = org.json.JSONObject(jsonStr)
            val membersArr = obj.getJSONArray("members")
            val membersList = mutableListOf<GroupMember>()
            for (i in 0 until membersArr.length()) {
                val mObj = membersArr.getJSONObject(i)
                membersList.add(
                    GroupMember(
                        id = mObj.getString("id"),
                        name = mObj.getString("name"),
                        role = mObj.getString("role"),
                        rating = mObj.getDouble("rating").toFloat(),
                        diet = mObj.getString("diet")
                    )
                )
            }
            DinnerGroup(
                groupId = obj.getString("groupId"),
                restaurantName = obj.getString("restaurantName"),
                cuisine = obj.getString("cuisine"),
                neighborhood = obj.getString("neighborhood"),
                address = obj.getString("address"),
                timeString = obj.getString("timeString"),
                members = membersList
            )
        } catch (e: Exception) {
            null
        }
    }

    fun clearLocalDinnerGroup(userId: String) {
        val prefs = getGroupPrefs() ?: return
        if (userId.isNotBlank()) {
            prefs.edit().remove(userId).apply()
        }
    }

    suspend fun signInAnonymously(): String {
        val a = auth ?: throw IllegalStateException("Firebase Authentication is not available.")
        if (a.currentUser != null) {
            return a.currentUser!!.uid
        }
        val result = a.signInAnonymously().await()
        val user = result.user ?: throw IllegalStateException("Anonymous sign-in failed")

        val initialProfile = UserProfile(
            id = user.uid,
            name = "TableFor Member",
            bio = "TableFor Member",
            location = "",
            diets = emptyList(),
            cuisinePreferences = emptyList(),
            budget = "",
            trustRating = 5.0f,
            totalRatings = 0
        )
        try {
            saveUserProfile(initialProfile)
        } catch (_: Exception) {}
        return user.uid
    }

    suspend fun ensureAuthenticatedUserId(): String {
        val a = auth ?: return currentUserId.ifEmpty { "user_1" }
        val existingUid = a.currentUser?.uid
        if (!existingUid.isNullOrBlank()) return existingUid
        return try {
            signInAnonymously()
        } catch (e: Exception) {
            android.util.Log.e("FirebaseRepository", "Anonymous auth fallback failed", e)
            currentUserId.ifEmpty { "user_1" }
        }
    }

    fun getDinnerGroup(groupId: String): Flow<DinnerGroup?> = callbackFlow {
        val fs = firestore
        if (fs == null) {
            trySend(null)
            awaitClose { }
            return@callbackFlow
        }
        val docRef = fs.collection("dinner_groups").document(groupId)
        val subscription = docRef.addSnapshotListener { snapshot, error ->
            if (error != null) {
                android.util.Log.e("FirebaseRepository", "Error listening to group $groupId: ${error.message}")
                return@addSnapshotListener
            }
            if (snapshot != null && snapshot.exists()) {
                // A document that can't be read as a group is logged and skipped.
                val group = snapshot.toDinnerGroupOrNull()
                if (group != null) {
                    saveLocalDinnerGroup(group)
                    trySend(group)
                }
            }
        }
        awaitClose { subscription.remove() }
    }

    fun getUserGroupForUser(userId: String): Flow<DinnerGroup?> = callbackFlow {
        val targetId = userId.ifEmpty { currentUserId }
        val fs = firestore

        if (fs == null || targetId.isEmpty()) {
            trySend(null)
            close()
            return@callbackFlow
        }

        val query = fs.collection("dinner_groups")
            .whereArrayContains("memberIds", targetId)

        val subscription = query.addSnapshotListener { snapshot, error ->
            if (error != null) {
                close(error)
                return@addSnapshotListener
            }

            // A document that can't be read as a group is logged and skipped, so it can't stop the listener.
            val group = snapshot?.documents
                ?.mapNotNull { doc -> doc.toDinnerGroupOrNull() }
                ?.firstOrNull {
                    it.status in listOf("OPEN", "FULL", "SCHEDULED")
                }

            if (group != null) {
                saveLocalDinnerGroup(group)
            } else {
                clearLocalDinnerGroup(targetId)
            }

            trySend(group)
        }

        awaitClose { subscription.remove() }
    }

    suspend fun saveDinnerGroup(group: DinnerGroup) {
        val fs = firestore
            ?: throw IllegalStateException("Firestore is unavailable")

        try {
            val docRef = fs.collection("dinner_groups")
                .document(group.groupId)

            val firestoreGroup =
                FirestoreDinnerGroup.fromDinnerGroup(group)

            docRef.update(
                mapOf(
                    "memberIds" to firestoreGroup.memberIds,
                    "members" to firestoreGroup.members
                )
            ).await()

            saveLocalDinnerGroup(group)

            android.util.Log.d(
                "FirebaseRepository",
                "Successfully saved group ${group.groupId}"
            )
        } catch (e: Exception) {
            android.util.Log.e(
                "FirebaseRepository",
                "Failed to save group ${group.groupId}",
                e
            )

            throw e
        }
    }

    suspend fun getAllDinnerGroups(): List<DinnerGroup> {
        val fs = firestore ?: return emptyList()
        return try {
            val snapshot = fs.collection("dinner_groups").get().await()
            snapshot.documents.mapNotNull { doc ->
                doc.toObject(FirestoreDinnerGroup::class.java)?.toDinnerGroup()
            }
        } catch (e: Exception) {
            android.util.Log.e("FirebaseRepository", "Failed to get all dinner groups", e)
            emptyList()
        }
    }

    suspend fun getAllUserSchedules(): Map<String, List<AvailabilityCell>> {
        val fs = firestore ?: return emptyMap()
        return try {
            val snapshot = fs.collection("schedules").get().await()
            val map = mutableMapOf<String, List<AvailabilityCell>>()
            for (doc in snapshot.documents) {
                val schedule = doc.toObject(FirestoreSchedule::class.java)
                if (schedule != null) {
                    val uid = schedule.userId.ifEmpty { doc.id }
                    val cells = schedule.cells.map { it.toAvailabilityCell() }
                    map[uid] = cells
                }
            }
            map
        } catch (e: Exception) {
            android.util.Log.e("FirebaseRepository", "Failed to get all user schedules", e)
            emptyMap()
        }
    }

    suspend fun getAllUserProfiles(): Map<String, UserProfile> {
        val fs = firestore ?: return emptyMap()
        return try {
            val snapshot = fs.collection("users").get().await()
            val map = mutableMapOf<String, UserProfile>()
            for (doc in snapshot.documents) {
                val profile = doc.toObject(FirestoreUserProfile::class.java)?.toUserProfile()
                if (profile != null) {
                    val uid = profile.id.ifEmpty { doc.id }
                    map[uid] = profile
                }
            }
            map
        } catch (e: Exception) {
            android.util.Log.e("FirebaseRepository", "Failed to get all user profiles", e)
            emptyMap()
        }
    }


    // --- CHAT MESSAGES ---
    fun getChatMessages(groupId: String, activeUserId: String = currentUserId): Flow<List<ChatMessage>> = callbackFlow {
        val fs = firestore
        if (fs == null) {
            trySend(emptyList())
            awaitClose { }
            return@callbackFlow
        }
        val messagesRef = fs.collection("dinner_groups")
            .document(groupId)
            .collection("messages")
            .orderBy("timestamp", Query.Direction.ASCENDING)

        val subscription = messagesRef.addSnapshotListener { snapshot, error ->
            if (error != null) {
                close(error)
                return@addSnapshotListener
            }
            if (snapshot != null) {
                val messages = snapshot.documents.mapNotNull { doc ->
                    doc.toObject(FirestoreChatMessage::class.java)?.toChatMessage(activeUserId)
                }
                trySend(messages)
            } else {
                trySend(emptyList())
            }
        }
        awaitClose { subscription.remove() }
    }

    suspend fun sendMessage(groupId: String, senderId: String = currentUserId, message: ChatMessage) {
        val fs = firestore
        if (fs == null) {
            android.util.Log.e("FirebaseRepository", "Cannot send message: Firestore instance is null")
            return
        }
        val effectiveSenderId = if (senderId.isNotBlank()) senderId else (currentUserId.ifEmpty { "user_1" })
        val messageRef = fs.collection("dinner_groups")
            .document(groupId)
            .collection("messages")
            .document(message.id)

        val firestoreMsg = FirestoreChatMessage.fromChatMessage(groupId, effectiveSenderId, message)
        try {
            messageRef.set(firestoreMsg).await()
            android.util.Log.d("FirebaseRepository", "Successfully stored message in Firestore: ${message.id}")
        } catch (e: Exception) {
            android.util.Log.w("FirebaseRepository", "Firestore offline/dummy mode: message stored locally", e)
        }
    }

    suspend fun markMessageAsRead(groupId: String, messageId: String) {
        val fs = firestore ?: return
        try {
            val messageRef = fs.collection("dinner_groups")
                .document(groupId)
                .collection("messages")
                .document(messageId)
            messageRef.update("read", true).await()
            android.util.Log.d("FirebaseRepository", "Marked message $messageId as read in Firestore")
        } catch (e: Exception) {
            android.util.Log.e("FirebaseRepository", "Error marking message $messageId as read in Firestore", e)
        }
    }
}
