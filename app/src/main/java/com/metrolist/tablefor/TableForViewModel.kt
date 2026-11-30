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

    var chatMessages by mutableStateOf<List<ChatMessage>>(emptyList())
        private set

    var memberRatings by mutableStateOf<List<MemberRating>>(emptyList())
        private set

    private var lastLocalScheduleChangeTime = 0L
    private var profileJob: Job? = null
    private var availabilityJob: Job? = null
    private var groupJob: Job? = null
    private var chatJob: Job? = null

    /** Groups known to be finished, which can't become the current group again. */
    private val finishedGroupIds = mutableSetOf<String>()

    init {
        generateUpcomingWeekGrid()
        initRatings()
        observeAuthState()
        ensureAuthOnStartup()
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(60_000L)

                if (isLoggedIn) {
                    refreshAvailabilityGrid()
                }
            }
        }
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

                    if (currentUserId != user.uid) {
                        resetUserState()
                    }

                    currentUserId = user.uid
                    profile = profile.copy(id = user.uid)
                    isLoggedIn = true

                    listenToFirebaseData()

                } else {
                    resetUserState()
                    currentUserId = ""
                    isLoggedIn = false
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
        resetUserState()

        firebaseRepository?.signOut()

        isLoggedIn = false
        currentUserId = ""
        authError = null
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
                .catch { e ->
                    android.util.Log.e(
                        "TableForViewModel",
                        "Error loading availability",
                        e
                    )
                }
                .collect { remoteCells ->

                    if (currentUserId != activeUserId) {
                        return@collect
                    }

                    val now = System.currentTimeMillis()

                    if (now - lastLocalScheduleChangeTime > 2000L) {

                        val updatedGrid =
                            buildUpcomingWeekGrid(remoteCells)

                        availabilityGrid = updatedGrid

                        if (updatedGrid != remoteCells) {
                            repo.saveAvailability(
                                userId = activeUserId,
                                cells = updatedGrid
                            )
                        }
                    }
                }
        }


        groupJob = viewModelScope.launch {
            repo.getUserGroupForUser(activeUserId)
                .catch { e ->
                    android.util.Log.e(
                        "TableForViewModel",
                        "Error loading user group",
                        e
                    )
                }
                .collect { remoteGroup ->
                    if (currentUserId != activeUserId) {
                        return@collect
                    }

                    if (remoteGroup != null &&
                        remoteGroup.members.any { it.id == activeUserId } &&
                        isCurrentGroup(remoteGroup, finishedGroupIds)
                    ) {
                        dinnerGroup = remoteGroup
                        listenToGroupUpdates(remoteGroup.groupId)
                        listenToChatMessages(remoteGroup.groupId)
                        initRatings()
                    } else {
                        groupUpdatesJob?.cancel()
                        chatJob?.cancel()

                        dinnerGroup = null
                        chatMessages = emptyList()
                        memberRatings = emptyList()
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
                    if (remoteGroup?.status == STATUS_COMPLETED) {
                        onGroupFinished(remoteGroup.groupId)
                    } else if (remoteGroup != null && isCurrentGroup(remoteGroup, finishedGroupIds)) {
                        dinnerGroup = remoteGroup
                        initRatings()
                    }
                }
        }
    }

    /** A finished group leaves the Match tab, whichever listener hears about it first. */
    fun onGroupFinished(groupId: String) {
        finishedGroupIds += groupId
        if (dinnerGroup?.groupId != groupId) return

        groupUpdatesJob?.cancel()
        chatJob?.cancel()

        dinnerGroup = null
        chatMessages = emptyList()
        memberRatings = emptyList()
    }

    private fun listenToChatMessages(groupId: String) {
        chatJob?.cancel()
        val repo = firebaseRepository ?: return
        val activeUserId = currentUserId.ifEmpty { profile.id }
        chatJob = viewModelScope.launch {
            repo.getChatMessages(groupId, activeUserId)
                .catch { /* Fallback */ }
                .collect { remoteMessages ->
                    chatMessages = remoteMessages
                }
        }
    }



    private fun buildUpcomingWeekGrid(
        existingCells: List<AvailabilityCell> = emptyList()
    ): List<AvailabilityCell> {
        val timeSlots = listOf(
            "5:00 PM",
            "5:30 PM",
            "6:00 PM",
            "6:30 PM",
            "7:00 PM",
            "7:30 PM",
            "8:00 PM",
            "8:30 PM",
            "9:00 PM",
            "9:30 PM",
            "10:00 PM"
        )

        val calendar = Calendar.getInstance()
        val dateFormat = SimpleDateFormat(
            "EEE, MMM d",
            Locale.getDefault()
        )

        val existingAvailability = existingCells.associateBy {
            it.dayLabel to it.timeSlot
        }

        val cells = mutableListOf<AvailabilityCell>()

        for (dayIdx in 0..6) {
            val dayLabel = dateFormat.format(calendar.time)

            for (timeSlot in timeSlots) {
                val existingCell =
                    existingAvailability[dayLabel to timeSlot]

                cells.add(
                    AvailabilityCell(
                        dayIndex = dayIdx,
                        dayLabel = dayLabel,
                        timeSlot = timeSlot,
                        isAvailable = existingCell?.isAvailable ?: false
                    )
                )
            }

            calendar.add(Calendar.DAY_OF_YEAR, 1)
        }

        return cells
    }

    private fun generateUpcomingWeekGrid() {
        availabilityGrid = buildUpcomingWeekGrid()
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

        if (isMatching) return

        isMatching = true
        matchingMessage = "Finding a dinner group..."

        viewModelScope.launch {
            try {
                val activeUserId = repo.ensureAuthenticatedUserId()

                check(repo.currentUserId == activeUserId &&
                        activeUserId.isNotBlank()) {
                    "Authentication failed."
                }

                currentUserId = activeUserId
                profile = profile.copy(id = activeUserId)

                refreshAvailabilityGrid()

                val availableSlots = availabilityGrid.filter {
                    it.isAvailable
                }

                require(availableSlots.isNotEmpty()) {
                    "Please select at least one available time slot."
                }

                repo.saveUserProfile(profile)
                repo.saveAvailability(activeUserId, availabilityGrid)

                val userMember = GroupMember(
                    id = activeUserId,
                    name = profile.name.ifEmpty { "TableFor Member" },
                    role = "Member",
                    rating = profile.trustRating,
                    diet = profile.diets.joinToString(", ")
                        .ifEmpty { "None" }
                )

                // Check whether the user already belongs to a group
                var matchedGroup = repo.findExistingGroup(activeUserId)

                if (matchedGroup == null) {

                    // Retrieve open groups, prioritizing larger groups
                    val openGroups = repo.getOpenGroups()
                        .sortedByDescending { it.members.size }

                    // Attempt to join a compatible group
                    for (group in openGroups) {
                        val joinedGroup = repo.joinDinnerGroup(
                            groupId = group.groupId,
                            member = userMember,
                            availability = availableSlots
                        )

                        if (joinedGroup != null) {
                            matchedGroup = joinedGroup
                            break
                        }
                    }
                }

                // Create a group if no compatible group was found
                val finalGroup = matchedGroup
                    ?: repo.createDinnerGroup(
                        member = userMember,
                        availability = availableSlots
                    )

                chatMessages = emptyList()
                dinnerGroup = finalGroup

                listenToGroupUpdates(finalGroup.groupId)
                listenToChatMessages(finalGroup.groupId)

                initRatings()

                matchingMessage = null

            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e(
                    "TableForViewModel",
                    "Error matching dinner group",
                    e
                )

                matchingMessage =
                    "Matching failed: ${e.localizedMessage ?: "Unknown error"}"

            } finally {
                isMatching = false
            }
        }
    }



    fun leaveGroup() {
        val repo = firebaseRepository ?: return
        val activeUserId = currentUserId
        val currentGroup = dinnerGroup ?: return

        if (isMatching) return

        isMatching = true
        matchingMessage = "Leaving dinner group..."

        viewModelScope.launch {
            try {
                repo.leaveDinnerGroup(
                    currentGroup.groupId,
                    activeUserId
                )

                if (currentUserId != activeUserId) {
                    return@launch
                }

                groupUpdatesJob?.cancel()
                chatJob?.cancel()

                dinnerGroup = null
                chatMessages = emptyList()
                memberRatings = emptyList()

                matchingMessage = null

            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e(
                    "TableForViewModel",
                    "Error leaving group",
                    e
                )

                matchingMessage =
                    "Failed to leave group: ${e.localizedMessage}"

            } finally {
                isMatching = false
            }
        }
    }


    private fun resetUserState() {
        profileJob?.cancel()
        availabilityJob?.cancel()
        groupJob?.cancel()
        chatJob?.cancel()
        groupUpdatesJob?.cancel()

        finishedGroupIds.clear()
        dinnerGroup = null
        chatMessages = emptyList()
        memberRatings = emptyList()

        isMatching = false
        matchingMessage = null

        profile = UserProfile()
        lastLocalScheduleChangeTime = 0L

        generateUpcomingWeekGrid()
    }

    fun refreshAvailabilityGrid() {
        availabilityGrid = buildUpcomingWeekGrid(availabilityGrid)
    }
}
