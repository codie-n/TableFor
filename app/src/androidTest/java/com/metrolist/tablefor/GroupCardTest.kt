package com.metrolist.tablefor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Match tab's cards, from sample data, on a phone. Nothing here touches Firebase. */
@RunWith(AndroidJUnit4::class)
class GroupCardTest {

    @get:Rule
    val compose = createComposeRule()

    @Before
    fun setUp() = quietAnalytics()

    private fun showCard(group: DinnerGroup) = compose.setContent {
        MaterialTheme { GroupCard(groupCardText(group, sampleWeek), onOpenChat = {}) }
    }

    private fun shown(text: String) = compose.onNodeWithText(text).assertIsDisplayed()
    private fun absent(text: String) = compose.onNodeWithText(text).assertDoesNotExist()

    @Test
    fun aGroupOfOneIsWaiting() {
        showCard(sampleGroup(1))
        shown("Your dinner group")
        shown("Waiting")
        shown("Waiting for others who are free at one of your times")
        shown("Your free times")
        // It's 6:15 PM on Thursday in the sample week: 6:00 PM has passed, so 7 times are to come.
        absent("Thu @ 6:00 PM")
        shown("Thu @ 7:00 PM")
        shown("Mon @ 5:30 PM")
        absent("Tue @ 9:00 PM")
        shown("+1 more")
        absent(CHAT_LINE)
        absent("SCHEDULED")
        absent("To be decided")
    }

    @Test
    fun aGroupOfTwoIsOpenAndSharesItsTimes() {
        showCard(sampleGroup(2))
        shown("Your dinner group")
        shown("Open · 2 of 6")
        shown("Matched on the times you're all free")
        shown("Times you're all free")
        shown("Thu @ 7:00 PM")
        absent("Thu @ 6:00 PM")
        shown("Agree on a time and a place in the group chat.")
        absent("SCHEDULED")
    }

    @Test
    fun aFullGroupSaysSo() {
        showCard(sampleGroup(6, STATUS_FULL))
        shown("Full")
        shown("Matched on the times you're all free")
        shown(CHAT_LINE)
        absent("SCHEDULED")
    }

    @Test
    fun aGroupWhoseTimesHavePassedSuggestsMatchingAgain() {
        showCard(samplePastGroup())
        shown("All of this group's times have passed. Leave the group and match again to find a new table.")
        absent("Mon @ 7:00 PM")
        absent("Thu @ 5:30 PM")
    }

    @Test
    fun aGroupWithARestaurantShowsItsDetails() {
        showCard(
            sampleGroup(3, restaurant = "Tanaka Ramen & Izakaya").copy(
                cuisine = "Japanese",
                neighborhood = "Kaimukī",
                address = "1234 Waialae Ave",
                timeString = "Fri, Dec 4 at 7:00 PM"
            )
        )
        shown("Tanaka Ramen & Izakaya")
        shown("🍽️ Japanese")
        shown("📍 Kaimukī")
        shown("⏰ Fri, Dec 4 at 7:00 PM")
        shown("📍 Address: 1234 Waialae Ave")
        shown("Open · 3 of 6")
        absent(CHAT_LINE)
        absent("Your dinner group")
    }

    @Test
    fun aLongNameDoesNotPushTheScoreOffTheCard() {
        val longName = GroupMember("c", "Chloe Montgomery-Abernathy Featherstonehaugh-Worthington III", "Member", 5f, "None")
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.width(320.dp).testTag("card")) { MemberCard(longName, null) }
            }
        }
        shown("New")
        val card = compose.onNodeWithTag("card").getBoundsInRoot()
        val badge = compose.onNodeWithText("New").getBoundsInRoot()
        assertTrue("The score is inside the card: $badge in $card", badge.right <= card.right)
        // At the card's right edge: only the card's padding and the badge's own padding are to its right.
        assertTrue("The score is at the right edge: $badge in $card", card.right - badge.right <= 32.dp)
    }

    /** "Leave group" and its dialog, wired as the Match tab wires them. */
    @Composable
    private fun LeaveWithDialog(onLeave: () -> Unit) {
        var asking by remember { mutableStateOf(false) }
        LeaveGroupButton(onClick = { asking = true })
        if (asking) {
            LeaveGroupDialog(
                onLeave = {
                    asking = false
                    onLeave()
                },
                onStay = { asking = false }
            )
        }
    }

    @Test
    fun stayChangesNothingAndLeaveLeavesOnce() {
        var leaves = 0
        compose.setContent { MaterialTheme { LeaveWithDialog(onLeave = { leaves++ }) } }

        compose.onNodeWithText("Leave group").performClick()
        shown("Leave this group?")
        shown("The others stay matched. Start Matching won't put you back in this group.")
        compose.onNodeWithText("Stay").performClick()
        absent("Leave this group?")
        assertEquals(0, leaves)

        compose.onNodeWithText("Leave group").performClick()
        compose.onNodeWithText("Leave").performClick()
        absent("Leave this group?")
        compose.waitForIdle()
        assertEquals(1, leaves)
    }

    @Test
    fun theFinishedDinnerCardsButtons() {
        var rated = 0
        var hidden = 0
        compose.setContent {
            MaterialTheme {
                FinishedDinnerCard(
                    headline = "Ana marked your dinner as finished.",
                    title = "Dinner with Ana and Ben",
                    date = "Dec 3, 2026",
                    onRate = { rated++ },
                    onNotNow = { hidden++ }
                )
            }
        }
        shown("Ana marked your dinner as finished.")
        shown("Dinner with Ana and Ben")
        shown("Dec 3, 2026")

        compose.onNodeWithText("Rate your table").performClick()
        assertEquals(1, rated)
        assertEquals(0, hidden)

        compose.onNodeWithText("Not now").performClick()
        assertEquals(1, rated)
        assertEquals(1, hidden)
    }
}
