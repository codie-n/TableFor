package com.metrolist.tablefor

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

// What the Match tab says: the group card, the times still to come, and the card about a finished dinner.
// Plain Kotlin: nothing here needs Android or Firebase.

/** Where the Match tab reads the time. Tests set their own. */
object MatchClock {
    @Volatile
    var nowMillis: () -> Long = { System.currentTimeMillis() }
}

// --- Fixed text ---

const val FIND_COMPANIONS_TEXT = "Get matched with up to 5 other people who are free when you are."

val HOW_MATCHING_WORKS = listOf(
    "1. Start Matching joins the fullest open group of fewer than 6 that's free at one of your times.",
    "2. If there isn't one, it starts a new group with your free times, and others can join you.",
    "3. Agree on a time and a place in the group chat. After dinner, tap \"We had dinner\" and rate each other."
)

const val MEMBERS_MATCHED_ON = "Matched on the times you're all free."

const val GROUP_TITLE_UNNAMED = "Your dinner group"
const val SUBTITLE_WAITING = "Waiting for others who are free at one of your times"
const val SUBTITLE_MATCHED = "Matched on the times you're all free"
const val CHAT_LINE = "Agree on a time and a place in the group chat."
const val TIMES_HEADING_SHARED = "Times you're all free"
const val TIMES_HEADING_YOURS = "Your free times"
const val TIMES_PASSED_LINE =
    "All of this group's times have passed. Leave the group and match again to find a new table."

const val LEAVE_BUTTON = "Leave group"
const val LEAVE_DIALOG_TITLE = "Leave this group?"
const val LEAVE_DIALOG_TEXT = "The others stay matched. Start Matching won't put you back in this group."
const val LEAVE_CONFIRM = "Leave"
const val LEAVE_CANCEL = "Stay"

const val RATE_YOUR_TABLE = "Rate your table"
const val NOT_NOW = "Not now"

/** At most this many times show on the card, then "+n more". */
const val MAX_TIME_CHIPS = 6

// --- The week, and which times are still to come ---

/** The day labels the Schedule tab shows, today first, as "EEE, MMM d" in the phone's language. */
const val DAY_LABEL_PATTERN = "EEE, MMM d"

/** The seven days of your current week, today first, and the time now in minutes after midnight. */
data class WeekNow(val dayLabels: List<String>, val minutesNow: Int)

fun weekNow(
    nowMillis: Long,
    timeZone: TimeZone = TimeZone.getDefault(),
    locale: Locale = Locale.getDefault()
): WeekNow {
    val calendar = Calendar.getInstance(timeZone, locale).apply { timeInMillis = nowMillis }
    val minutesNow = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
    val format = SimpleDateFormat(DAY_LABEL_PATTERN, locale).apply { this.timeZone = timeZone }
    val labels = (0..6).map {
        format.format(calendar.time).also { calendar.add(Calendar.DAY_OF_YEAR, 1) }
    }
    return WeekNow(labels, minutesNow)
}

/** "7:30 PM" as minutes after midnight, or null if it isn't a time written like that. */
fun minutesOf(time: String): Int? {
    val match = Regex("""(\d{1,2}):(\d{2})\s*([AaPp][Mm])""").matchEntire(time.trim()) ?: return null
    val hour = match.groupValues[1].toInt()
    val minute = match.groupValues[2].toInt()
    if (hour !in 1..12 || minute !in 0..59) return null
    val afternoon = match.groupValues[3].uppercase(Locale.ROOT) == "PM"
    return ((hour % 12) + if (afternoon) 12 else 0) * 60 + minute
}

/**
 * The shared times still to come, in their stored order, each once. A time is still to come if its day is one of
 * the seven days of [week], and if that's today, its time hasn't passed. A time on today that can't be read is kept.
 */
fun timesStillToCome(shared: List<AvailabilityCell>, week: WeekNow): List<AvailabilityCell> =
    shared.filter { cell ->
        when (week.dayLabels.indexOf(cell.dayLabel)) {
            -1 -> false
            0 -> (minutesOf(cell.timeSlot) ?: Int.MAX_VALUE) >= week.minutesNow
            else -> true
        }
    }.distinctBy { it.dayLabel to it.timeSlot }

/** A time as the Match tab writes it: "Fri @ 7:00 PM". */
fun timeChipLabel(cell: AvailabilityCell): String = "${cell.dayLabel.substringBefore(",")} @ ${cell.timeSlot}"

// --- The group card ---

enum class DetailKind { Cuisine, Area, Time, Address }

data class DetailLine(val kind: DetailKind, val value: String)

/** Everything the group card says. */
data class GroupCardText(
    val title: String,
    val subtitle: String,
    /** Null for no badge. */
    val badge: String?,
    /** Only the lines with a value. */
    val details: List<DetailLine>,
    /** "Agree on a time and a place in the group chat.", or null. */
    val chatLine: String?,
    val timesHeading: String,
    /** At most [MAX_TIME_CHIPS]. */
    val timeChips: List<String>,
    /** "+n more", or null. */
    val moreTimes: String?,
    /** The line saying every time has passed, or null while one is still to come. */
    val timesPassed: String?
)

/** Whether a restaurant, time or detail has been set: not blank, and not "To be decided". */
fun isSet(value: String): Boolean = value.isNotBlank() && value.trim() != "To be decided"

fun groupTitle(group: DinnerGroup): String =
    if (isSet(group.restaurantName)) group.restaurantName.trim() else GROUP_TITLE_UNNAMED

fun groupSubtitle(memberCount: Int): String = if (memberCount >= 2) SUBTITLE_MATCHED else SUBTITLE_WAITING

/** The badge: the group's real state, or null for a status the app doesn't show. */
fun groupBadge(status: String, memberCount: Int): String? = when (status) {
    STATUS_SCHEDULED -> "Scheduled"
    STATUS_FULL -> "Full"
    STATUS_OPEN -> when {
        memberCount >= MAX_GROUP_SIZE -> "Full"
        memberCount <= 1 -> "Waiting"
        else -> "Open · $memberCount of $MAX_GROUP_SIZE"
    }
    else -> null
}

fun groupDetails(group: DinnerGroup): List<DetailLine> = listOf(
    DetailLine(DetailKind.Cuisine, group.cuisine),
    DetailLine(DetailKind.Area, group.neighborhood),
    DetailLine(DetailKind.Time, group.timeString),
    DetailLine(DetailKind.Address, group.address)
).filter { isSet(it.value) }.map { it.copy(value = it.value.trim()) }

fun groupCardText(group: DinnerGroup, week: WeekNow): GroupCardText {
    val count = group.members.size
    val toCome = timesStillToCome(group.sharedAvailability, week)
    val nothingSetYet = !isSet(group.restaurantName) && !isSet(group.timeString)
    return GroupCardText(
        title = groupTitle(group),
        subtitle = groupSubtitle(count),
        badge = groupBadge(group.status, count),
        details = groupDetails(group),
        chatLine = if (count >= 2 && nothingSetYet) CHAT_LINE else null,
        timesHeading = if (count >= 2) TIMES_HEADING_SHARED else TIMES_HEADING_YOURS,
        timeChips = toCome.take(MAX_TIME_CHIPS).map(::timeChipLabel),
        moreTimes = (toCome.size - MAX_TIME_CHIPS).takeIf { it > 0 }?.let { "+$it more" },
        timesPassed = if (toCome.isEmpty()) TIMES_PASSED_LINE else null
    )
}

// --- A finished dinner ---

/**
 * The dinner the Match tab's card is about: your newest finished dinner, while it's still to rate and you haven't
 * hidden its card. Null if there's none.
 */
fun dinnerForFinishedCard(
    dinners: List<FinishedDinner>,
    statusOf: (FinishedDinner) -> DinnerStatus,
    hidden: Set<String>
): FinishedDinner? {
    val newest = newestFirst(dinners).firstOrNull() ?: return null
    return newest.takeIf { it.groupId !in hidden && statusOf(it) == DinnerStatus.ToRate }
}

/** Who finished it: you, someone named in the group's member entries, or someone whose name isn't there. */
fun finishedHeadline(dinner: FinishedDinner, userId: String?): String {
    val finisher = dinner.completedBy
    val name = dinner.finisherName?.trim()
    return when {
        finisher != null && finisher == userId -> "Your dinner is finished."
        !name.isNullOrEmpty() -> "$name marked your dinner as finished."
        else -> "Someone at your table marked your dinner as finished."
    }
}
