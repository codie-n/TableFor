package com.metrolist.tablefor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Where "We had dinner" stands. */
sealed interface FinishState {
    data object Idle : FinishState
    data class Finishing(val groupId: String) : FinishState

    /** The group is finished. Lasts until the app has moved to the Rate tab. */
    data class Finished(val groupId: String) : FinishState
    data class Failed(val groupId: String, val message: String) : FinishState
}

class ReviewViewModel(
    private val repository: ReviewRepository = FirestoreReviewRepository()
) : ViewModel() {

    var userId by mutableStateOf<String?>(null)
        private set

    var finishState by mutableStateOf<FinishState>(FinishState.Idle)
        private set

    /** Counts changes of user, so work started for one user never touches the next one's screen. */
    private var session = 0

    init {
        viewModelScope.launch {
            repository.userIds().distinctUntilChanged().collectLatest { newUserId ->
                switchUser(newUserId)
            }
        }
    }

    private fun switchUser(newUserId: String?) {
        session++
        userId = newUserId
        finishState = FinishState.Idle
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
            if (session == startedIn) finishState = result
        }
    }

    /** The app has moved to the Rate tab. */
    fun onFinishShown() {
        if (finishState is FinishState.Finished) finishState = FinishState.Idle
    }

    companion object {
        const val FINISH_FAILED =
            "Couldn't mark this dinner as finished, so your group hasn't changed. Check your connection and try again."
        const val FINISH_NOT_A_MEMBER = "You're no longer in this group, so you can't finish its dinner."
        const val FINISH_TOO_FEW = "A dinner needs at least $MIN_MEMBERS_TO_FINISH people, so your group hasn't changed."
        const val FINISH_NOT_CURRENT = "This group is no longer open, so its dinner can't be finished."
    }
}
