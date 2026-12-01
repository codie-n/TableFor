package com.metrolist.tablefor

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** A repository whose snapshots and answers the test sends by hand. */
class FakeReviewRepository(signedInAs: String? = "a") : ReviewRepository {
    val user = MutableStateFlow(signedInAs)

    private val dinners = mutableMapOf<String, MutableSharedFlow<List<FinishedDinner>?>>()
    private val ratings = mutableMapOf<String, MutableSharedFlow<Map<String, MemberDraft>?>>()

    private val reputationFlows = mutableMapOf<String, MutableSharedFlow<Reputation?>>()

    /** Each Submit waits for the test to confirm or refuse it. */
    class Submit(val groupId: String, val userId: String, val documents: List<RatingDocument>) {
        val answer = CompletableDeferred<Unit>()
    }

    val submits = mutableListOf<Submit>()

    /** Each "We had dinner" waits for the test too. */
    val finishes = mutableListOf<CompletableDeferred<FinishOutcome>>()

    override fun userIds(): Flow<String?> = user

    override suspend fun finishDinner(groupId: String, userId: String): FinishOutcome =
        CompletableDeferred<FinishOutcome>().also { finishes += it }.await()

    override fun finishedDinners(userId: String): Flow<List<FinishedDinner>> = orError(dinnersOf(userId))

    override fun myRatings(groupId: String, userId: String): Flow<Map<String, MemberDraft>> =
        orError(ratingsOf(groupId, userId))

    override suspend fun submitRatings(groupId: String, userId: String, documents: List<RatingDocument>) {
        Submit(groupId, userId, documents).also { submits += it }.answer.await()
    }

    override fun reputation(userId: String): Flow<Reputation?> = reputationOf(userId)

    fun sendReputation(userId: String, value: Reputation?) = reputationOf(userId).tryEmit(value)

    private fun reputationOf(userId: String) = reputationFlows.getOrPut(userId) { MutableSharedFlow(replay = 1) }

    /** Sends a snapshot of the finished dinners, or an error for null. */
    fun sendDinners(userId: String, value: List<FinishedDinner>?) = dinnersOf(userId).tryEmit(value)

    /** Sends a snapshot of the ratings this user gave, or an error for null. */
    fun sendRatings(groupId: String, userId: String, value: Map<String, MemberDraft>?) =
        ratingsOf(groupId, userId).tryEmit(value)

    private fun dinnersOf(userId: String) = dinners.getOrPut(userId) { MutableSharedFlow(replay = 1) }

    private fun ratingsOf(groupId: String, userId: String) =
        ratings.getOrPut("$groupId/$userId") { MutableSharedFlow(replay = 1) }

    private fun <T : Any> orError(source: Flow<T?>): Flow<T> = flow {
        source.collect { emit(it ?: throw IllegalStateException("The listener failed.")) }
    }
}

/** Runs viewModelScope on a test dispatcher with virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    private val dispatcher: TestDispatcher = UnconfinedTestDispatcher()
) : TestWatcher() {
    override fun starting(description: Description) = Dispatchers.setMain(dispatcher)
    override fun finished(description: Description) = Dispatchers.resetMain()

    fun advanceBy(millis: Long) {
        dispatcher.scheduler.advanceTimeBy(millis)
        dispatcher.scheduler.runCurrent()
    }
}
