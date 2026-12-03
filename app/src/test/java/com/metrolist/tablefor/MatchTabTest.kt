package com.metrolist.tablefor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** What the Match tab says: the week, the times still to come, the group card and the finished-dinner card. */
class MatchTabTest {

    private val honolulu = TimeZone.getTimeZone("Pacific/Honolulu")

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance(honolulu, Locale.US).apply {
            clear()
            set(year, month - 1, day, hour, minute)
        }.timeInMillis

    /** Thursday Dec 3 2026 at 6:15 PM. */
    private val week = weekNow(at(2026, 12, 3, 18, 15), honolulu, Locale.US)

    private fun weekAt(hour: Int, minute: Int) = week.copy(minutesNow = hour * 60 + minute)

    private fun group(
        members: Int,
        status: String = STATUS_OPEN,
        restaurant: String = "To be decided",
        time: String = "To be decided",
        times: List<AvailabilityCell> = listOf(slot("Fri, Dec 4", "7:00 PM"))
    ) = DinnerGroup(
        groupId = "g",
        restaurantName = restaurant,
        timeString = time,
        members = List(members) { member("m$it") },
        status = status,
        sharedAvailability = times
    )

    // --- The week ---

    @Test
    fun `the week is today and the next six days, labelled as the Schedule tab labels them`() {
        assertEquals(
            listOf("Thu, Dec 3", "Fri, Dec 4", "Sat, Dec 5", "Sun, Dec 6", "Mon, Dec 7", "Tue, Dec 8", "Wed, Dec 9"),
            week.dayLabels
        )
        assertEquals(18 * 60 + 15, week.minutesNow)

        val newYear = weekNow(at(2026, 12, 29, 9, 0), honolulu, Locale.US)
        assertEquals("Tue, Dec 29", newYear.dayLabels.first())
        assertEquals("Fri, Jan 1", newYear.dayLabels[3])
        assertEquals("Mon, Jan 4", newYear.dayLabels.last())
    }

    @Test
    fun `the app's times are read as minutes after midnight`() {
        assertEquals(17 * 60, minutesOf("5:00 PM"))
        assertEquals(17 * 60 + 30, minutesOf("5:30 PM"))
        assertEquals(22 * 60, minutesOf("10:00 PM"))
        assertEquals(12 * 60 + 30, minutesOf("12:30 PM"))
        assertEquals(0, minutesOf("12:00 AM"))
        assertEquals(9 * 60 + 5, minutesOf(" 9:05 am "))
        assertNull(minutesOf("19:00"))
        assertNull(minutesOf("13:00 PM"))
        assertNull(minutesOf("To be decided"))
    }

    // --- Times still to come ---

    @Test
    fun `earlier days, and days outside the week, aren't still to come`() {
        val times = listOf(
            slot("Wed, Dec 2", "7:00 PM"),
            slot("Mon, Nov 30", "9:00 PM"),
            slot("Thu, Dec 10", "7:00 PM"),
            slot("Wed, Dec 9", "10:00 PM"),
            slot("Fri, Dec 4", "5:00 PM")
        )
        assertEquals(listOf(times[3], times[4]), timesStillToCome(times, week))
    }

    @Test
    fun `today's times are still to come until their minute has passed`() {
        val six = slot("Thu, Dec 3", "6:00 PM")
        val seven = slot("Thu, Dec 3", "7:00 PM")
        val ten = slot("Thu, Dec 3", "10:00 PM")
        assertEquals(listOf(seven, ten), timesStillToCome(listOf(six, seven, ten), week))
        assertEquals(listOf(seven, ten), timesStillToCome(listOf(six, seven, ten), weekAt(19, 0)))
        assertEquals(listOf(ten), timesStillToCome(listOf(six, seven, ten), weekAt(19, 1)))
        assertEquals(emptyList<AvailabilityCell>(), timesStillToCome(listOf(six, seven, ten), weekAt(22, 1)))
        // Tomorrow's earliest time is still to come late tonight.
        assertEquals(1, timesStillToCome(listOf(slot("Fri, Dec 4", "5:00 PM")), weekAt(23, 59)).size)
    }

    @Test
    fun `times keep their stored order, and each comes once`() {
        val sat = slot("Sat, Dec 5", "6:00 PM")
        val fri = slot("Fri, Dec 4", "7:00 PM")
        val tue = slot("Tue, Dec 8", "5:30 PM")
        val result = timesStillToCome(listOf(sat, fri, sat, tue, fri.copy(dayIndex = 3)), week)
        assertEquals(listOf(sat, fri, tue), result)
    }

    // --- The group card ---

    @Test
    fun `the title is the restaurant once there is one`() {
        assertEquals("Tanaka Ramen", groupCardText(group(2, restaurant = "Tanaka Ramen"), week).title)
        assertEquals("Your dinner group", groupCardText(group(2, restaurant = ""), week).title)
        assertEquals("Your dinner group", groupCardText(group(2, restaurant = "  "), week).title)
        assertEquals("Your dinner group", groupCardText(group(2, restaurant = "To be decided"), week).title)
    }

    @Test
    fun `the subtitle and badge say whether you're waiting, and how full the group is`() {
        fun card(members: Int, status: String = STATUS_OPEN) = groupCardText(group(members, status), week)

        assertEquals("Waiting for others who are free at one of your times", card(1).subtitle)
        assertEquals("Waiting", card(1).badge)
        assertEquals("Matched on the times you're all free", card(2).subtitle)
        assertEquals("Open · 2 of 6", card(2).badge)
        assertEquals("Open · 5 of 6", card(5).badge)
        assertEquals("Matched on the times you're all free", card(5).subtitle)
        assertEquals("Full", card(6).badge)
        assertEquals("Full", card(6, STATUS_FULL).badge)
        assertEquals("Full", card(4, STATUS_FULL).badge)
        assertEquals("Scheduled", card(3, STATUS_SCHEDULED).badge)
        assertEquals("Scheduled", card(6, STATUS_SCHEDULED).badge)
        assertNull(card(3, "SOMETHING_ELSE").badge)
        assertNull(card(1, STATUS_COMPLETED).badge)
        assertNull(card(0, STATUS_CANCELLED).badge)
    }

    @Test
    fun `only the details with a value show, in the card's order`() {
        val all = group(3, restaurant = "Tanaka Ramen", time = "Fri at 7:00 PM").copy(
            cuisine = "Japanese",
            neighborhood = " Kaimukī ",
            address = "1234 Waialae Ave"
        )
        assertEquals(
            listOf(
                DetailLine(DetailKind.Cuisine, "Japanese"),
                DetailLine(DetailKind.Area, "Kaimukī"),
                DetailLine(DetailKind.Time, "Fri at 7:00 PM"),
                DetailLine(DetailKind.Address, "1234 Waialae Ave")
            ),
            groupCardText(all, week).details
        )

        val some = group(3).copy(cuisine = "Thai", neighborhood = "", address = "To be decided")
        assertEquals(listOf(DetailLine(DetailKind.Cuisine, "Thai")), groupCardText(some, week).details)
        assertTrue(groupCardText(group(3), week).details.isEmpty())
    }

    @Test
    fun `with two or more and no restaurant or time yet, the card says to agree on them in the chat`() {
        assertEquals("Agree on a time and a place in the group chat.", groupCardText(group(2), week).chatLine)
        assertEquals(CHAT_LINE, groupCardText(group(6, STATUS_FULL), week).chatLine)
        assertNull(groupCardText(group(1), week).chatLine)
        assertNull(groupCardText(group(2, restaurant = "Tanaka Ramen"), week).chatLine)
        assertNull(groupCardText(group(2, time = "Fri at 7:00 PM"), week).chatLine)
    }

    @Test
    fun `the times are yours for a group of one, and shared for more`() {
        assertEquals("Your free times", groupCardText(group(1), week).timesHeading)
        assertEquals("Times you're all free", groupCardText(group(2), week).timesHeading)
        assertEquals(listOf("Fri @ 7:00 PM"), groupCardText(group(2), week).timeChips)
    }

    @Test
    fun `at most 6 times show, then how many more`() {
        val days = week.dayLabels.drop(1)
        val eight = days.map { slot(it, "7:00 PM") } + slot(days[0], "8:00 PM") + slot(days[0], "9:00 PM")
        val card = groupCardText(group(1, times = eight), week)
        assertEquals(
            listOf("Fri @ 7:00 PM", "Sat @ 7:00 PM", "Sun @ 7:00 PM", "Mon @ 7:00 PM", "Tue @ 7:00 PM", "Wed @ 7:00 PM"),
            card.timeChips
        )
        assertEquals("+2 more", card.moreTimes)
        assertNull(card.timesPassed)

        val six = groupCardText(group(1, times = eight.take(6)), week)
        assertEquals(6, six.timeChips.size)
        assertNull(six.moreTimes)

        val seven = groupCardText(group(1, times = eight.take(7)), week)
        assertEquals("+1 more", seven.moreTimes)
    }

    @Test
    fun `when every time has passed, the card says so and suggests matching again`() {
        val passed = listOf(slot("Mon, Nov 30", "7:00 PM"), slot("Thu, Dec 3", "6:00 PM"))
        val card = groupCardText(group(2, times = passed), week)
        assertTrue(card.timeChips.isEmpty())
        assertNull(card.moreTimes)
        assertEquals(
            "All of this group's times have passed. Leave the group and match again to find a new table.",
            card.timesPassed
        )
        assertEquals(TIMES_PASSED_LINE, groupCardText(group(1, times = emptyList()), week).timesPassed)
    }

    @Test
    fun `the Match tab's fixed text is the decided wording`() {
        assertEquals("Get matched with up to 5 other people who are free when you are.", FIND_COMPANIONS_TEXT)
        assertEquals(
            listOf(
                "1. Start Matching joins the fullest open group of fewer than 6 that's free at one of your times.",
                "2. If there isn't one, it starts a new group with your free times, and others can join you.",
                "3. Agree on a time and a place in the group chat. After dinner, tap \"We had dinner\" and rate each other."
            ),
            HOW_MATCHING_WORKS
        )
        assertEquals("Matched on the times you're all free.", MEMBERS_MATCHED_ON)
    }

    // --- A finished dinner ---

    private fun dinner(id: String, at: Long?, completedBy: String? = "b", finisherName: String? = "Ben") =
        FinishedDinner(id, "To be decided", listOf(TableMember("me", "Me"), TableMember("b", "Ben")), at, completedBy, finisherName)

    @Test
    fun `the card is about your newest finished dinner, while it's still to rate and not hidden`() {
        val old = dinner("old", 1)
        val new = dinner("new", 2)
        val undated = dinner("undated", null)
        val toRate = { _: FinishedDinner -> DinnerStatus.ToRate }

        assertEquals(new, dinnerForFinishedCard(listOf(old, undated, new), toRate, emptySet()))
        assertNull(dinnerForFinishedCard(emptyList(), toRate, emptySet()))
        assertNull(dinnerForFinishedCard(listOf(old, new), toRate, setOf("new")))
        assertEquals(old, dinnerForFinishedCard(listOf(old), toRate, setOf("new")))

        val newRated = { d: FinishedDinner -> if (d.groupId == "new") DinnerStatus.Rated else DinnerStatus.ToRate }
        assertNull(dinnerForFinishedCard(listOf(old, new), newRated, emptySet()))
        val newLoading = { d: FinishedDinner -> if (d.groupId == "new") DinnerStatus.Loading else DinnerStatus.ToRate }
        assertNull(dinnerForFinishedCard(listOf(old, new), newLoading, emptySet()))
    }

    @Test
    fun `the card says who finished the dinner`() {
        assertEquals("Ben marked your dinner as finished.", finishedHeadline(dinner("g", 1), "me"))
        assertEquals("Your dinner is finished.", finishedHeadline(dinner("g", 1, completedBy = "me", finisherName = "Me"), "me"))
        assertEquals(
            "Someone at your table marked your dinner as finished.",
            finishedHeadline(dinner("g", 1, finisherName = null), "me")
        )
        assertEquals(
            "Someone at your table marked your dinner as finished.",
            finishedHeadline(dinner("g", 1, finisherName = "  "), "me")
        )
        assertEquals(
            "Someone at your table marked your dinner as finished.",
            finishedHeadline(dinner("g", 1, completedBy = null, finisherName = null), "me")
        )
    }
}
