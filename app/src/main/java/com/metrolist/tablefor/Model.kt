package com.metrolist.tablefor

import kotlinx.serialization.Serializable

@Serializable
data class UserProfile(
    val id: String = "",
    val name: String = "",
    val bio: String = "",
    val location: String = "",
    val diets: List<String> = emptyList(),
    val cuisinePreferences: List<String> = emptyList(),
    val budget: String = "",
    val trustRating: Float = 5.0f,
    val totalRatings: Int = 0
)

@Serializable
data class AvailabilityCell(
    val dayIndex: Int, // 0 to 6 (representing upcoming 7 days)
    val dayLabel: String, // e.g., "Mon, Oct 13"
    val timeSlot: String, // e.g., "6:30 PM"
    val isAvailable: Boolean
)

@Serializable
data class DinnerGroup(
    val groupId: String = "",
    val restaurantName: String = "To be decided",
    val cuisine: String = "",
    val neighborhood: String = "",
    val address: String = "",
    val timeString: String = "To be decided",
    val members: List<GroupMember> = emptyList(),
    val status: String = "OPEN",
    val sharedAvailability: List<AvailabilityCell> = emptyList()
)

@Serializable
data class GroupMember(
    val id: String,
    val name: String,
    val role: String,
    val rating: Float,
    val diet: String
)

@Serializable
data class ChatMessage(
    val id: String,
    val senderName: String,
    val text: String,
    val timestamp: String,
    val isMe: Boolean,
    val isRead: Boolean = false
)

data class MemberRating(
    val memberId: String,
    val memberName: String,
    val punctuality: Int = 5,
    val friendliness: Int = 5,
    val reliability: Int = 5,
    val notes: String = ""
)
