package com.metrolist.tablefor

import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which Firestore errors are refusals to try again, which mean you're offline, and which are something else. */
class FailureKindTest {

    private val refusals = listOf(Code.PERMISSION_DENIED, Code.ABORTED, Code.FAILED_PRECONDITION)

    private fun firestoreError(code: Code) = FirebaseFirestoreException("test", code)

    @Test
    fun `a refusal is tried again`() {
        for (code in refusals) assertEquals(code.name, FailureKind.Refused, failureKindOf(firestoreError(code)))
    }

    @Test
    fun `unavailable and network errors mean you're offline`() {
        assertEquals(FailureKind.Offline, failureKindOf(firestoreError(Code.UNAVAILABLE)))
        assertEquals(FailureKind.Offline, failureKindOf(FirebaseNetworkException("test")))
    }

    @Test
    fun `every other error is another failure`() {
        // OK isn't an error: an exception can't be made with it.
        val others = Code.values().toList() - refusals - Code.UNAVAILABLE - Code.OK
        for (code in others) assertEquals(code.name, FailureKind.Other, failureKindOf(firestoreError(code)))
        assertEquals(FailureKind.Other, failureKindOf(IllegalStateException("test")))
    }
}
