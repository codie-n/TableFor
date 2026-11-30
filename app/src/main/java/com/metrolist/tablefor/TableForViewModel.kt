package com.metrolist.tablefor

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class TableForViewModel @JvmOverloads constructor(
    application: Application? = null,
    private val firebaseRepository: FirebaseRepository? = FirebaseRepository(application?.applicationContext)
) : ViewModel() {

    var isLoggedIn by mutableStateOf(firebaseRepository?.isLoggedIn == true)
        private set

    var authError by mutableStateOf<String?>(null)
        private set

    var isAuthLoading by mutableStateOf(false)
        private set

    var currentUserId by mutableStateOf(firebaseRepository?.currentUserId ?: "")
        private set

    var profile by mutableStateOf(UserProfile())
        private set

    var availabilityGrid by mutableStateOf<List<AvailabilityCell>>(emptyList())
        private set

    var dinnerGroup by mutableStateOf<DinnerGroup?>(null)
        private set

    var isMatching by mutableStateOf(false)
        private set

    var matchingMessage by mutableStateOf<String?>(null)
        private set

    var chatMessages by mutableStateOf<List<ChatMessage>>(
        listOf(
            ChatMessage("1", "Sarah Jenkins", "Hey everyone! Excited for dinner on Friday at Tanaka's", "6:45 PM", false),
            ChatMessage("2", "Marcus Vance", "Me too! Are we all good with meeting in front of the place?", "6:50 PM", false),
            ChatMessage("3", "Alex Chen", "Sounds great! See you all there.", "6:52 PM", true)
        )
    )
        private set

    var memberRatings by mutableStateOf<List<MemberRating>>(emptyList())
        private set

    private var lastLocalScheduleChangeTime = 0L
    private var profileJob: Job? = null
    private var availabilityJob: Job? = null
    private var groupJob: Job? = null
    private var chatJob: Job? = null

    init {
        generateUpcomingWeekGrid()
        initRatings()
        observeAuthState()
        ensureAuthOnStartup()
    }

    private fun ensureAuthOnStartup() {
        val repo = firebaseRepository ?: return
        if (!repo.isLoggedIn) {
            viewModelScope.launch {
                try {
                    val uid = repo.signInAnonymously()
                    currentUserId = uid
                    profile = profile.copy(id = uid)
                    isLoggedIn = true
                } catch (e: Exception) {
                    android.util.Log.e("TableForViewModel", "Startup anonymous sign-in failed", e)
                }
            }
        }
    }

    private fun observeAuthState() {
        val repo = firebaseRepository ?: return
        viewModelScope.launch {
            repo.getAuthState().collect { user ->
                if (user != null) {
                    currentUserId = user.uid
                    profile = profile.copy(id = user.uid)
                    isLoggedIn = true
                    listenToFirebaseData()
                } else if (repo.currentUser != null) {
                    val uid = repo.currentUser!!.uid
                    currentUserId = uid
                    profile = profile.copy(id = uid)
                    isLoggedIn = true
                    listenToFirebaseData()
                }
            }
        }
    }

    fun signUp(email: String, password: String, confirmPassword: String, name: String) {
        authError = null
        if (email.isBlank() || password.isBlank() || name.isBlank()) {
            authError = "Please fill in all fields."
            return
        }
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()) {
            authError = "Please enter a valid email address."
            return
        }
        if (password.length < 6) {
            authError = "Password must be at least 6 characters long."
            return
        }
        if (password != confirmPassword) {
            authError = "Passwords do not match."
            return
        }

        val repo = firebaseRepository ?: return
        isAuthLoading = true
        viewModelScope.launch {
            try {
                val newProfile = repo.signUp(email, password, name)
                profile = newProfile
                currentUserId = newProfile.id
                isLoggedIn = true
                authError = null
                lastLocalScheduleChangeTime = 0L
                listenToFirebaseData()
            } catch (e: Exception) {
                authError = parseAuthException(e)
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun signIn(email: String, password: String) {
        authError = null
        if (email.isBlank() || password.isBlank()) {
            authError = "Please enter both email and password."
            return
        }
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()) {
            authError = "Please enter a valid email address."
            return
        }

        val repo = firebaseRepository ?: return
        isAuthLoading = true
        viewModelScope.launch {
            try {
                val loggedInProfile = repo.signIn(email, password)
                profile = loggedInProfile
                currentUserId = loggedInProfile.id
                isLoggedIn = true
                authError = null
                lastLocalScheduleChangeTime = 0L
                listenToFirebaseData()
            } catch (e: Exception) {
                authError = parseAuthException(e)
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun signOut() {
        profileJob?.cancel()
        availabilityJob?.cancel()
        groupJob?.cancel()
        chatJob?.cancel()

        firebaseRepository?.signOut()
        isLoggedIn = false
        currentUserId = ""
        profile = UserProfile()
        authError = null
        lastLocalScheduleChangeTime = 0L
        generateUpcomingWeekGrid()
    }

    fun clearAuthError() {
        authError = null
    }

    private fun parseAuthException(e: Exception): String {
        val msg = e.localizedMessage ?: e.message ?: ""
        return when {
            msg.contains("does not exist in the database", ignoreCase = true) ->
                "User account does not exist in the database. Please sign up first."

            msg.contains("already exists", ignoreCase = true) ||
            msg.contains("already in use", ignoreCase = true) ||
            msg.contains("email-already-in-use", ignoreCase = true) ||
            e is com.google.firebase.auth.FirebaseAuthUserCollisionException ->
                "An account with this email address already exists. Please sign in instead."

            msg.contains("badly formatted", ignoreCase = true) ||
            msg.contains("invalid email", ignoreCase = true) ->
                "Please enter a valid email address."

            msg.contains("wrong-password", ignoreCase = true) ||
            msg.contains("INVALID_LOGIN_CREDENTIALS", ignoreCase = true) ||
            msg.contains("user-not-found", ignoreCase = true) ||
            msg.contains("Invalid email or password", ignoreCase = true) ||
            e is com.google.firebase.auth.FirebaseAuthInvalidCredentialsException ||
            e is com.google.firebase.auth.FirebaseAuthInvalidUserException ->
                "Invalid email or password."

            msg.contains("API key not valid", ignoreCase = true) || msg.contains("API_KEY_NOT_VALID", ignoreCase = true) ->
                "Invalid Firebase API key in app/google-services.json. Please update with a valid API key from Firebase Console."

            msg.contains("at least 6 characters", ignoreCase = true) || msg.contains("weak password", ignoreCase = true) ->
                "Password must be at least 6 characters long."

            else -> msg.ifBlank { "Invalid email or password." }
        }
    }

    private fun seedFirebaseData() {
        val repo = firebaseRepository ?: return
        viewModelScope.launch {
            try {
                repo.seedInitialData(
                    profile = profile,
                    availabilityGrid = availabilityGrid,
                    dinnerGroup = dinnerGroup,
                    chatMessages = chatMessages,
                    memberRatings = memberRatings
                )
            } catch (_: Exception) {}
        }
    }

    private fun listenToFirebaseData() {
        val repo = firebaseRepository ?: return
        val activeUserId = currentUserId.ifEmpty { return }

        profileJob?.cancel()
        availabilityJob?.cancel()
        groupJob?.cancel()
        chatJob?.cancel()

        profileJob = viewModelScope.launch {
            repo.getUserProfile(activeUserId)
                .catch { /* Fallback to local profile */ }
                .collect { remoteProfile ->
                    if (remoteProfile != null) {
                        profile = remoteProfile
                    }
                }
        }

        availabilityJob = viewModelScope.launch {
            repo.getAvailability(activeUserId)
                .catch { /* Fallback to local schedule */ }
                .collect { remoteCells ->
                    val now = System.currentTimeMillis()
                    if (now - lastLocalScheduleChangeTime > 2000L) {
                        if (remoteCells.isNotEmpty()) {
                            availabilityGrid = remoteCells
                        } else {
                            if (availabilityGrid.isEmpty()) {
                                generateUpcomingWeekGrid()
                            }
                            repo.saveAvailability(userId = activeUserId, cells = availabilityGrid)
                        }
                    }
                }
        }

        groupJob = viewModelScope.launch {
            repo.getUserGroupForUser(activeUserId)
                .catch { /* Fallback */ }
                .collect { remoteGroup ->
                    if (remoteGroup != null) {
                        dinnerGroup = remoteGroup
                        listenToGroupUpdates(remoteGroup.groupId)
                        listenToChatMessages(remoteGroup.groupId)
                        initRatings()
                    }
                }
        }
    }

    private var groupUpdatesJob: Job? = null

    private fun listenToGroupUpdates(groupId: String) {
        groupUpdatesJob?.cancel()
        val repo = firebaseRepository ?: return
        groupUpdatesJob = viewModelScope.launch {
            repo.getDinnerGroup(groupId)
                .catch { /* Ignore errors */ }
                .collect { remoteGroup ->
                    if (remoteGroup != null) {
                        dinnerGroup = remoteGroup
                        initRatings()
                    }
                }
        }
    }

    private fun listenToChatMessages(groupId: String) {
        chatJob?.cancel()
        val repo = firebaseRepository ?: return
        val activeUserId = currentUserId.ifEmpty { profile.id }
        chatJob = viewModelScope.launch {
            repo.getChatMessages(groupId, activeUserId)
                .catch { /* Fallback */ }
                .collect { remoteMessages ->
                    if (remoteMessages.isNotEmpty()) {
                        chatMessages = remoteMessages
                    }
                }
        }
    }

    private fun generateUpcomingWeekGrid() {
        val timeSlots = listOf("5:00 PM", "5:30 PM", "6:00 PM", "6:30 PM", "7:00 PM", "7:30 PM", "8:00 PM", "8:30 PM", "9:00 PM", "9:30 PM", "10:00 PM")
        val calendar = Calendar.getInstance()
        val dateFormat = SimpleDateFormat("EEE, MMM d", Locale.getDefault())
        
        val cells = mutableListOf<AvailabilityCell>()
        for (dayIdx in 0..6) {
            val dayLabel = dateFormat.format(calendar.time)
            for (timeSlot in timeSlots) {
                val isAvail = (dayIdx == 3 || dayIdx == 4) && (timeSlot == "7:00 PM" || timeSlot == "8:00 PM")
                cells.add(AvailabilityCell(dayIndex = dayIdx, dayLabel = dayLabel, timeSlot = timeSlot, isAvailable = isAvail))
            }
            calendar.add(Calendar.DAY_OF_YEAR, 1)
        }
        availabilityGrid = cells
    }

    private fun initRatings() {
        dinnerGroup?.let { group ->
            memberRatings = group.members.filter { it.id != "1" }.map { member ->
                MemberRating(memberId = member.id, memberName = member.name)
            }
        }
    }

    fun updateProfile(newProfile: UserProfile) {
        profile = newProfile
        dinnerGroup = dinnerGroup?.let { group ->
            val updatedMembers = group.members.map { member ->
                if (member.id == "1") {
                    member.copy(
                        name = newProfile.name,
                        rating = newProfile.trustRating,
                        diet = newProfile.diets.joinToString(", ").ifEmpty { "None" }
                    )
                } else {
                    member
                }
            }
            group.copy(members = updatedMembers)
        }

        firebaseRepository?.let { repo ->
            viewModelScope.launch {
                try {
                    repo.saveUserProfile(newProfile)
                } catch (_: Exception) {}
            }
        }
    }

    fun toggleAvailability(dayIndex: Int, timeSlot: String, dayLabel: String = "") {
        lastLocalScheduleChangeTime = System.currentTimeMillis()
        val targetLabel = dayLabel.ifEmpty {
            availabilityGrid.find { it.dayIndex == dayIndex }?.dayLabel ?: ""
        }
        var foundMatch = false
        val updatedGrid = availabilityGrid.map { cell ->
            val matchesDay = (cell.dayIndex == dayIndex) || (targetLabel.isNotEmpty() && cell.dayLabel == targetLabel)
            if (matchesDay && cell.timeSlot == timeSlot) {
                foundMatch = true
                cell.copy(isAvailable = !cell.isAvailable)
            } else {
                cell
            }
        }

        val finalGrid = if (foundMatch) {
            updatedGrid
        } else {
            updatedGrid + AvailabilityCell(
                dayIndex = dayIndex,
                dayLabel = targetLabel,
                timeSlot = timeSlot,
                isAvailable = true
            )
        }
        availabilityGrid = finalGrid

        val userId = currentUserId
        firebaseRepository?.let { repo ->
            viewModelScope.launch {
                try {
                    repo.saveAvailability(userId = userId, cells = finalGrid)
                } catch (_: Exception) {}
            }
        }
    }

    fun sendMessage(text: String) {
        if (text.isBlank()) return
        val currentTimestamp = SimpleDateFormat("h:mm a", Locale.getDefault()).format(java.util.Date())
        val newMsg = ChatMessage(
            id = System.currentTimeMillis().toString(),
            senderName = profile.name,
            text = text,
            timestamp = currentTimestamp,
            isMe = true,
            isRead = false
        )
        chatMessages = chatMessages + newMsg

        val groupId = dinnerGroup?.groupId ?: return
        val activeUserId = currentUserId.ifEmpty { profile.id }
        firebaseRepository?.let { repo ->
            viewModelScope.launch {
                try {
                    repo.sendMessage(groupId = groupId, senderId = activeUserId, message = newMsg)
                } catch (e: Exception) {
                    android.util.Log.e("TableForViewModel", "Error sending message to Firebase", e)
                }
            }
        }
    }

    fun markMessageAsRead(messageId: String) {
        val groupId = dinnerGroup?.groupId ?: return
        chatMessages = chatMessages.map { msg ->
            if (msg.id == messageId) msg.copy(isRead = true) else msg
        }
        firebaseRepository?.let { repo ->
            viewModelScope.launch {
                try {
                    repo.markMessageAsRead(groupId, messageId)
                } catch (e: Exception) {
                    android.util.Log.e("TableForViewModel", "Error marking message as read", e)
                }
            }
        }
    }

    fun updateRating(memberId: String, punctuality: Int, friendliness: Int, reliability: Int, notes: String) {
        val updatedRatings = memberRatings.map { rating ->
            if (rating.memberId == memberId) {
                rating.copy(punctuality = punctuality, friendliness = friendliness, reliability = reliability, notes = notes)
            } else {
                rating
            }
        }
        memberRatings = updatedRatings

        val targetRating = updatedRatings.find { it.memberId == memberId } ?: return
        val groupId = dinnerGroup?.groupId ?: return
        firebaseRepository?.let { repo ->
            viewModelScope.launch {
                try {
                    repo.submitRating(groupId = groupId, rating = targetRating)
                } catch (_: Exception) {}
            }
        }
    }

    fun startMatching() {
        val repo = firebaseRepository ?: return
        isMatching = true
        matchingMessage = "Joining dinner group..."

        viewModelScope.launch {
            try {
                val activeUserId = repo.ensureAuthenticatedUserId()
                currentUserId = activeUserId
                profile = profile.copy(id = activeUserId)

                repo.saveUserProfile(profile)
                repo.saveAvailability(activeUserId, availabilityGrid)

                val userMember = GroupMember(
                    id = activeUserId,
                    name = profile.name.ifEmpty { "Alex Chen" },
                    role = "You",
                    rating = profile.trustRating,
                    diet = profile.diets.joinToString(", ").ifEmpty { "None" }
                )

                val existingGroups = try { repo.getAllDinnerGroups() } catch (_: Exception) { emptyList() }
                val targetGroup = existingGroups.find { g -> g.groupId == "group_101" } 
                    ?: existingGroups.firstOrNull() 
                    ?: DinnerGroup(
                        groupId = "group_101",
                        restaurantName = "Trattoria Bella",
                        cuisine = "Italian",
                        neighborhood = "Downtown",
                        address = "142 5th Ave, New York, NY 10011",
                        timeString = "Thursday, 7:00 PM",
                        members = listOf(
                            GroupMember("2", "Sarah Jenkins", "Student @ NYU", 4.9f, "None"),
                            GroupMember("3", "Marcus Vance", "Software Engineer", 4.7f, "Vegan"),
                            GroupMember("4", "Elena Rostova", "Designer", 5.0f, "Gluten-Free")
                        )
                    )

                var updatedMembers = (targetGroup.members.filter { it.id != activeUserId } + userMember).distinctBy { it.id }.take(6)
                if (updatedMembers.size < 3) {
                    val candidatePool = listOf(
                        GroupMember("cand_2", "Sarah Jenkins", "Student @ UHM", 4.9f, "None"),
                        GroupMember("cand_3", "Marcus Vance", "Software Engineer", 4.7f, "Vegan"),
                        GroupMember("cand_4", "Elena Rostova", "Designer", 5.0f, "Gluten-Free")
                    )
                    for (cand in candidatePool) {
                        if (updatedMembers.none { it.id == cand.id } && updatedMembers.size < 3) {
                            updatedMembers = updatedMembers + cand
                        }
                    }
                }

                val finalGroup = targetGroup.copy(members = updatedMembers)
                repo.saveDinnerGroup(finalGroup)
                dinnerGroup = finalGroup
                listenToGroupUpdates(finalGroup.groupId)
                listenToChatMessages(finalGroup.groupId)
                initRatings()
                matchingMessage = null
            } catch (e: Exception) {
                android.util.Log.e("TableForViewModel", "Error joining group_101", e)
                matchingMessage = "Matching failed: ${e.localizedMessage ?: e.message ?: "Unknown error"}"
            } finally {
                isMatching = false
            }
        }
    }

    fun leaveGroup() {
        val repo = firebaseRepository ?: return
        val activeUserId = currentUserId.ifEmpty { profile.id }
        val currentGroup = dinnerGroup ?: return

        viewModelScope.launch {
            try {
                repo.leaveDinnerGroup(currentGroup.groupId, activeUserId)
            } catch (e: Exception) {
                android.util.Log.e("TableForViewModel", "Error leaving group", e)
            } finally {
                dinnerGroup = null
                chatMessages = emptyList()
            }
        }
    }
}
