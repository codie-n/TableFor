package com.metrolist.tablefor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

// The Match tab's cards, from plain data: the group card, the members, Leave, and the card about a finished
// dinner. Nothing here needs Firebase; the text comes from MatchTab.kt.

private val leaveRed = Color(0xFFD32F2F)

/** Your current week and the time now, from [MatchClock], read again every minute so passed times drop off. */
@Composable
fun rememberWeekNow(): WeekNow {
    val nowMillis by produceState(MatchClock.nowMillis()) {
        while (true) {
            delay(60_000L)
            value = MatchClock.nowMillis()
        }
    }
    return remember(nowMillis / 60_000L) { weekNow(nowMillis) }
}

/** Your group: what it's called, its state, what's known, and the times you share. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupCard(
    text: GroupCardText,
    onOpenChat: () -> Unit,
    finishButton: @Composable () -> Unit = {}
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Restaurant, contentDescription = null, tint = Color.White)
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = text.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = text.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                        )
                    }
                }
                if (text.badge != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primary) {
                        Text(
                            text = text.badge,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            maxLines = 1
                        )
                    }
                }
            }

            if (text.details.isNotEmpty() || text.chatLine != null) Spacer(modifier = Modifier.height(12.dp))
            text.details.forEach { DetailText(it) }
            text.chatLine?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text(text.timesHeading, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(6.dp))
            if (text.timesPassed != null) {
                Text(
                    text.timesPassed,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    text.timeChips.forEach { label ->
                        SuggestionChip(
                            onClick = {},
                            label = { Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                            icon = {
                                Icon(
                                    Icons.Default.Schedule,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        )
                    }
                    text.moreTimes?.let { more ->
                        SuggestionChip(onClick = {}, label = { Text(more, fontSize = 12.sp) })
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onOpenChat,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Group Chat", modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open Group Chat", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            finishButton()
        }
    }
}

@Composable
private fun DetailText(line: DetailLine) {
    val style = MaterialTheme.typography.bodyMedium
    when (line.kind) {
        DetailKind.Cuisine -> Text("🍽️ ${line.value}", style = style, fontWeight = FontWeight.Medium)
        DetailKind.Area -> Text("📍 ${line.value}", style = style, fontWeight = FontWeight.Medium)
        DetailKind.Time -> Text(
            "⏰ ${line.value}",
            style = style,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        DetailKind.Address -> Text(
            "📍 Address: ${line.value}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
        )
    }
}

/** The heading over the member cards. */
@Composable
fun MembersHeader(memberCount: Int) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                "Table Group Members ($memberCount/$MAX_GROUP_SIZE)",
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(MEMBERS_MATCHED_ON, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
    }
}

/** One member, with their score at the card's right edge. A long name wraps, then shortens. */
@Composable
fun MemberCard(member: GroupMember, reputation: Reputation?) {
    val displayDiet = if (member.diet == "None" || member.diet.isBlank()) "Standard" else member.diet
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    member.name.take(1),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    fontSize = 18.sp
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    member.name,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    "${member.role} • Diet: $displayDiet",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            MemberScoreBadge(reputation)
        }
    }
}

/** "Leave group", which asks first. [onLeave] runs only on "Leave". */
@Composable
fun LeaveGroupButton(onLeave: () -> Unit, enabled: Boolean = true) {
    var confirming by rememberSaveable { mutableStateOf(false) }

    OutlinedButton(
        onClick = { confirming = true },
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = leaveRed),
        border = BorderStroke(1.dp, if (enabled) leaveRed else leaveRed.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
    ) {
        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text(LEAVE_BUTTON, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(LEAVE_DIALOG_TITLE) },
            text = { Text(LEAVE_DIALOG_TEXT) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    onLeave()
                }) { Text(LEAVE_CONFIRM, color = leaveRed) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text(LEAVE_CANCEL) }
            }
        )
    }
}

/** A finished dinner still to rate, above Start Matching. */
@Composable
fun FinishedDinnerCard(
    headline: String,
    title: String,
    date: String?,
    onRate: () -> Unit,
    onNotNow: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Star, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    headline,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            if (date != null) {
                Text(
                    date,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onRate, shape = RoundedCornerShape(16.dp)) {
                    Text(RATE_YOUR_TABLE, fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = onNotNow) { Text(NOT_NOW) }
            }
        }
    }
}

/** What matching or leaving is doing, or why it didn't work. */
@Composable
fun MatchingMessageCard(message: String) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
            Spacer(modifier = Modifier.width(10.dp))
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

// --- Previews and sample data ---

/** A fixed week for previews: Thursday Dec 3 2026 to Wednesday Dec 9, at 6:15 PM. */
val sampleWeek = WeekNow(
    listOf("Thu, Dec 3", "Fri, Dec 4", "Sat, Dec 5", "Sun, Dec 6", "Mon, Dec 7", "Tue, Dec 8", "Wed, Dec 9"),
    minutesNow = 18 * 60 + 15
)

private fun sampleTime(day: String, time: String) = AvailabilityCell(0, day, time, true)

private val sampleMembers = listOf(
    GroupMember("a", "Ana", "Member", 5f, "Vegetarian"),
    GroupMember("b", "Ben", "Member", 5f, "None"),
    GroupMember("c", "Chloe Montgomery-Abernathy Featherstonehaugh", "Member", 5f, "None"),
    GroupMember("d", "Dev", "Member", 5f, "Halal"),
    GroupMember("e", "Eli", "Member", 5f, "None"),
    GroupMember("f", "Fatima", "Member", 5f, "None")
)

/** Sample groups for previews and the UI tests. */
fun sampleGroup(memberCount: Int, status: String = STATUS_OPEN, restaurant: String = "To be decided"): DinnerGroup =
    DinnerGroup(
        groupId = "sample",
        restaurantName = restaurant,
        members = sampleMembers.take(memberCount),
        status = status,
        sharedAvailability = listOf(
            sampleTime("Thu, Dec 3", "6:00 PM"),
            sampleTime("Thu, Dec 3", "7:00 PM"),
            sampleTime("Fri, Dec 4", "7:00 PM"),
            sampleTime("Sat, Dec 5", "6:30 PM"),
            sampleTime("Sat, Dec 5", "7:00 PM"),
            sampleTime("Sun, Dec 6", "8:00 PM"),
            sampleTime("Mon, Dec 7", "5:30 PM"),
            sampleTime("Tue, Dec 8", "9:00 PM")
        ).take(if (memberCount == 1) 8 else 2)
    )

/** A sample group whose times have all passed. */
fun samplePastGroup(): DinnerGroup = sampleGroup(2).copy(
    sharedAvailability = listOf(sampleTime("Mon, Nov 30", "7:00 PM"), sampleTime("Thu, Dec 3", "5:30 PM"))
)

@Preview(name = "Group of one", showBackground = true)
@Composable
private fun GroupOfOnePreview() {
    MaterialTheme { GroupCard(groupCardText(sampleGroup(1), sampleWeek), onOpenChat = {}) }
}

@Preview(name = "Group of two", showBackground = true)
@Composable
private fun GroupOfTwoPreview() {
    MaterialTheme { GroupCard(groupCardText(sampleGroup(2), sampleWeek), onOpenChat = {}) }
}

@Preview(name = "Full group", showBackground = true)
@Composable
private fun FullGroupPreview() {
    MaterialTheme { GroupCard(groupCardText(sampleGroup(6, STATUS_FULL), sampleWeek), onOpenChat = {}) }
}

@Preview(name = "Times passed", showBackground = true)
@Composable
private fun TimesPassedPreview() {
    MaterialTheme { GroupCard(groupCardText(samplePastGroup(), sampleWeek), onOpenChat = {}) }
}

@Preview(name = "With a restaurant", showBackground = true)
@Composable
private fun WithRestaurantPreview() {
    val group = sampleGroup(3, restaurant = "Tanaka Ramen & Izakaya").copy(
        cuisine = "Japanese",
        neighborhood = "Kaimukī",
        address = "1234 Waialae Ave",
        timeString = "Fri, Dec 4 at 7:00 PM"
    )
    MaterialTheme { GroupCard(groupCardText(group, sampleWeek), onOpenChat = {}) }
}

@Preview(name = "Members and Leave", showBackground = true)
@Composable
private fun MembersPreview() {
    MaterialTheme {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(12.dp)) {
            MembersHeader(3)
            MemberCard(sampleMembers[0], Reputation(4.6, 4.7, 4.5, 4.6, raterCount = 4, dinnerCount = 2))
            MemberCard(sampleMembers[2], null)
            LeaveGroupButton(onLeave = {})
        }
    }
}

@Preview(name = "Finished dinner", showBackground = true)
@Composable
private fun FinishedDinnerPreview() {
    MaterialTheme {
        FinishedDinnerCard(
            headline = "Ana marked your dinner as finished.",
            title = "Dinner with Ana and Ben",
            date = "Dec 3, 2026",
            onRate = {},
            onNotNow = {}
        )
    }
}
