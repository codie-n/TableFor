package com.metrolist.tablefor

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** The groups each account has left, as kept on the phone. */
@RunWith(AndroidJUnit4::class)
class LeftGroupsTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun eachAccountHasItsOwnListAndItOutlivesTheStore() {
        quietAnalytics()
        val ana = "test-${UUID.randomUUID()}"
        val ben = "test-${UUID.randomUUID()}"

        val store = SharedPrefsLeftGroups { context }
        store.add(ana, "g1")
        store.add(ana, "g2")
        store.add(ben, "g3")

        // A new store, as after the app restarts or another account signs in on this phone.
        val later = SharedPrefsLeftGroups { context }
        assertEquals(setOf("g1", "g2"), later.ids(ana))
        assertEquals(setOf("g3"), later.ids(ben))
        assertTrue(later.ids("test-${UUID.randomUUID()}").isEmpty())

        context.getSharedPreferences(SharedPrefsLeftGroups.PREFS_NAME, 0).edit().remove(ana).remove(ben).commit()
    }
}
