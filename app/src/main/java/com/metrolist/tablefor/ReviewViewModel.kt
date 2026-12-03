package com.metrolist.tablefor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Where "We had dinner" stands. */
sealed interface FinishState {
    data object Idle : FinishState
    data class Finishing(val groupId: String) : FinishState

    /** The group is finished. Lasts until the app has moved to the Rate tab. */
    data class Finished(val groupId: String) : FinishState
    data class Failed(val groupId: String, val message: String) : FinishState
}

enum class DinnersLoad { Loading, Loaded, Failed }

class ReviewViewModel(
    private val repository: ReviewRepository = FirestoreReviewRepository()
) : ViewModel() {

    var userId by mutableStateOf<String?>(null)
        private set

    var finishState by mutableStateOf<FinishState>(FinishState.Idle)
        private set

    /** The finished dinners you were at, newest first. */
    var dinners by mutableStateOf<List<FinishedDinner>>(emptyList())
        private set

    var dinnersLoad by mutableStateOf(DinnersLoad.Loading)
        private set

    /** The dinner open on the Rate tab, or null for the list. It may not have arrived in [dinners] yet. */
    var openDinnerId by mutableStateOf<String?>(null)
        private set

    /** Reputations by user ID. Someone with none, or not loaded, isn't in it. */
    var reputations by mutableStateOf<Map<String, Reputation>>(emptyMap())
        private set

    /** Finished dinners whose card on the Match tab was hidden with "Not now", until the app restarts or the user changes. */
    var hiddenFinishedCards by mutableStateOf<Set<String>>(emptySet())
        private set

    private val reputationJobs = mutableMapOf<String, Job>()

    private var savedRatings by mutableStateOf<Map<String, SavedRatings>>(emptyMap())
    private var drafts by mutableStateOf(ReviewDrafts())
    private var submits by mutableStateOf<Map<String, SubmitState>>(emptyMap())

    /** The latest Submit of each dinner. Only that one updates the screen. */
    private val latestSubmits = mutableMapOf<String, Int>()
    private var submitCount = 0

    /** Counts changes of user, so work started for one user never touches the next one's screen. */
    private var session = 0

    init {
        viewModelScope.launch {
            repository.userIds().distinctUntilChanged().collectLatest { newUserId ->
                switchUser(newUserId)
                if (newUserId != null) followDinners(newUserId)
            }
        }
    }

    private fun switchUser(newUserId: String?) {
        session++
        userId = newUserId
        finishState = FinishState.Idle

        dinners = emptyList()
        dinnersLoad = DinnersLoad.Loading
        openDinnerId = null
        savedRatings = emptyMap()
        drafts = drafts.forUser(newUserId)
        submits = emptyMap()
        latestSubmits.clear()

        reputationJobs.values.forEach { it.cancel() }
        reputationJobs.clear()
        reputations = emptyMap()

        hiddenFinishedCards = emptySet()
    }

    /** Follows this user's finished dinners, and for each of them the ratings they gave, until cancelled. */
    private suspend fun followDinners(activeUserId: String) = coroutineScope {
        val ratingJobs = mutableMapOf<String, Job>()
        repository.finishedDinners(activeUserId)
            .retrying("the finished dinners") { dinnersLoad = DinnersLoad.Failed }
            .collect { finished ->
                dinners = newestFirst(finished)
                dinnersLoad = DinnersLoad.Loaded

                val groupIds = finished.map { it.groupId }.toSet()
                for (gone in ratingJobs.keys - groupIds) {
                    ratingJobs.remove(gone)?.cancel()
                    savedRatings = savedRatings - gone
                }
                for (groupId in groupIds - ratingJobs.keys) {
                    ratingJobs[groupId] = launch { followRatings(groupId, activeUserId) }
                }
            }
    }

    /** A listener that fails, say before the rules are deployed, is started again after a while. */
    private fun <T> Flow<T>.retrying(what: String, onFailure: () -> Unit): Flow<T> = retryWhen { e, _ ->
        android.util.Log.w("ReviewViewModel", "Couldn't load $what", e)
        onFailure()
        delay(RETRY_AFTER_MILLIS)
        true
    }

    private suspend fun followRatings(groupId: String, activeUserId: String) {
        repository.myRatings(groupId, activeUserId)
            .retrying("your ratings for group $groupId") {
                savedRatings = savedRatings + (groupId to SavedRatings.Failed)
            }
            .collect { savedRatings = savedRatings + (groupId to SavedRatings.Loaded(it)) }
    }

    // --- Scores ---

    /** Follows the reputation of these people, and stops following anyone else's. */
    fun followReputations(userIds: Set<String>) {
        if (userId == null) return
        val wanted = userIds.filter { it.isNotBlank() }.toSet()
        for (gone in reputationJobs.keys - wanted) {
            reputationJobs.remove(gone)?.cancel()
            reputations = reputations - gone
        }
        for (id in wanted - reputationJobs.keys) {
            reputationJobs[id] = viewModelScope.launch {
                repository.reputation(id)
                    .retrying("the reputation of $id") { }
                    .collect { reputation ->
                        reputations = if (reputation == null) reputations - id else reputations + (id to reputation)
                    }
            }
        }
    }

    // --- We had dinner ---

    fun finishDinner(groupId: String) {
        val activeUserId = userId ?: return
        if (finishState is FinishState.Finishing) return

        val startedIn = session
        finishState = FinishState.Finishing(groupId)
        viewModelScope.launch {
            val result = try {
                when (repository.finishDinner(groupId, activeUserId)) {
                    FinishOutcome.Finished, FinishOutcome.AlreadyFinished -> FinishState.Finished(groupId)
                    FinishOutcome.NotAMember -> FinishState.Failed(groupId, FINISH_NOT_A_MEMBER)
                    FinishOutcome.TooFewMembers -> FinishState.Failed(groupId, FINISH_TOO_FEW)
                    FinishOutcome.NotCurrent -> FinishState.Failed(groupId, FINISH_NOT_CURRENT)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ReviewViewModel", "Couldn't finish group $groupId", e)
                FinishState.Failed(groupId, FINISH_FAILED)
            }
            if (session == startedIn) {
                if (result is FinishState.Finished) openDinner(groupId)
                finishState = result
            }
        }
    }

    /** The app has moved to the Rate tab. */
    fun onFinishShown() {
        if (finishState is FinishState.Finished) finishState = FinishState.Idle
    }

    // --- The Rate tab ---

    /** Whether any dinner is still to rate, for the dot on the tab. */
    val hasDinnersToRate: Boolean
        get() = dinners.any { statusOf(it) == DinnerStatus.ToRate }

    fun membersToRate(dinner: FinishedDinner): List<TableMember> =
        rateableMembers(dinner.members, userId.orEmpty())

    fun statusOf(dinner: FinishedDinner): DinnerStatus =
        dinnerStatus(membersToRate(dinner), savedRatings[dinner.groupId])

    fun savedRatingsOf(groupId: String): SavedRatings? = savedRatings[groupId]

    fun submitStateOf(groupId: String): SubmitState? = submits[groupId]

    fun formOf(dinner: FinishedDinner): Map<String, MemberDraft> =
        drafts.form(dinner.groupId, membersToRate(dinner), savedByMember(dinner.groupId))

    private fun savedByMember(groupId: String): Map<String, MemberDraft> =
        (savedRatings[groupId] as? SavedRatings.Loaded)?.byMember.orEmpty()

    fun openDinner(groupId: String) {
        openDinnerId = groupId
    }

    // --- The Match tab's card about a finished dinner ---

    /** The finished dinner the Match tab's card is about, or null for no card. */
    val finishedCardDinner: FinishedDinner?
        get() = dinnerForFinishedCard(dinners, ::statusOf, hiddenFinishedCards)

    /** "Not now": hides the card for this dinner. */
    fun hideFinishedCard(groupId: String) {
        hiddenFinishedCards = hiddenFinishedCards + groupId
    }

    /** Back to the list. The thanks don't come back with the dinner. */
    fun closeDinner() {
        val groupId = openDinnerId ?: return
        openDinnerId = null
        if (submits[groupId]?.phase == SubmitPhase.Saved) submits = submits - groupId
    }

    /** Applies a change to one member's card, as it is now. */
    fun editRating(groupId: String, memberId: String, change: (MemberDraft) -> MemberDraft) {
        // Only once your saved ratings are in: a change made before that would start from an empty card.
        if (savedRatings[groupId] !is SavedRatings.Loaded) return
        val state = submits[groupId]
        if (state?.phase == SubmitPhase.Saving) return

        drafts = drafts.edit(groupId, memberId, savedByMember(groupId)[memberId], change)
        if (state != null) submits = submits + (groupId to state.copy(editedSince = true))
    }

    /** Saves the whole dinner in one batch. Nothing is written before this. */
    fun submitRatings(groupId: String) {
        val activeUserId = userId ?: return
        val dinner = dinners.find { it.groupId == groupId } ?: return
        if (savedRatings[groupId] !is SavedRatings.Loaded) return
        if (submits[groupId]?.phase == SubmitPhase.Saving) return

        val members = membersToRate(dinner)
        val form = formOf(dinner)
        if (!isFormComplete(members, form)) return
        val documents = ratingDocuments(groupId, activeUserId, members, form)

        val startedIn = session
        val submitId = ++submitCount
        latestSubmits[groupId] = submitId
        fun show(phase: SubmitPhase) {
            if (session != startedIn || latestSubmits[groupId] != submitId) return
            val editedSince = submits[groupId]?.editedSince == true && phase != SubmitPhase.Saving
            submits = submits + (groupId to SubmitState(phase, editedSince))
        }

        show(SubmitPhase.Saving)
        // Firestore keeps a write it can't send yet, so this can take as long as the phone is offline.
        val write = viewModelScope.async {
            try {
                repository.submitRatings(groupId, activeUserId, documents)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ReviewViewModel", "Couldn't save the ratings for group $groupId", e)
                false
            }
        }
        viewModelScope.launch {
            val soon = withTimeoutOrNull(SAVED_ON_PHONE_AFTER_MILLIS) { write.await() }
            if (soon == null) show(SubmitPhase.SavedOnPhone)

            val saved = soon ?: write.await()
            show(if (saved) SubmitPhase.Saved else SubmitPhase.Failed)
            // Not for an older Submit: what's on the phone by now is the newer one, which can still be refused.
            if (saved && session == startedIn && latestSubmits[groupId] == submitId) {
                drafts = drafts.withoutSaved(groupId, savedByMember(groupId))
            }
        }
    }

    companion object {
        /** How long Submit waits for the server before saying the ratings are on this phone. */
        const val SAVED_ON_PHONE_AFTER_MILLIS = 3_000L

        const val RETRY_AFTER_MILLIS = 30_000L

        const val FINISH_FAILED =
            "Couldn't mark this dinner as finished, so your group hasn't changed. Check your connection and try again."
        const val FINISH_NOT_A_MEMBER = "You're no longer in this group, so you can't finish its dinner."
        const val FINISH_TOO_FEW = "A dinner needs at least $MIN_MEMBERS_TO_FINISH people, so your group hasn't changed."
        const val FINISH_NOT_CURRENT = "This group is no longer open, so its dinner can't be finished."
    }
}
