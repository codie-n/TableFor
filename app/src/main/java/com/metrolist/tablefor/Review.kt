package com.metrolist.tablefor

// Rating a finished dinner: who you rate, when a form is complete, what's written, and how drafts change.
// Plain Kotlin: nothing here needs Android or Firebase.

const val MAX_NOTE_LENGTH = 500
const val MAX_MEMBER_NAME_LENGTH = 100

enum class RatingCategory(val label: String, val hint: String) {
    Punctuality("Punctuality", "On time?"),
    Friendliness("Friendliness", "Good company?"),
    Reliability("Reliability", "Paid their share?")
}

/** Someone at the table. */
data class TableMember(val id: String, val name: String)

/**
 * A dinner you were at that's finished. [members] is everyone at the table, you included. [completedBy] is who
 * tapped "We had dinner", and [finisherName] their name in the group's member entries, or null if it isn't there.
 */
data class FinishedDinner(
    val groupId: String,
    val restaurantName: String,
    val members: List<TableMember>,
    val completedAtMillis: Long?,
    val completedBy: String? = null,
    val finisherName: String? = null
)

/** Where a dinner stands on your list. */
enum class DinnerStatus { Loading, ToRate, Rated, Unknown }

/** The ratings you've already given at one dinner, by the member they're about. */
sealed interface SavedRatings {
    data class Loaded(val byMember: Map<String, MemberDraft>) : SavedRatings
    data object Failed : SavedRatings
}

/** One member's card: three scores that start empty, or a no-show, and a private note. */
data class MemberDraft(
    val punctuality: Int? = null,
    val friendliness: Int? = null,
    val reliability: Int? = null,
    val noShow: Boolean = false,
    val notes: String = ""
) {
    val isComplete: Boolean
        get() = noShow || RatingCategory.entries.all { (score(it) ?: 0) in 1..5 }

    fun score(category: RatingCategory): Int? = when (category) {
        RatingCategory.Punctuality -> punctuality
        RatingCategory.Friendliness -> friendliness
        RatingCategory.Reliability -> reliability
    }

    fun withScore(category: RatingCategory, score: Int): MemberDraft = when (category) {
        RatingCategory.Punctuality -> copy(punctuality = score)
        RatingCategory.Friendliness -> copy(friendliness = score)
        RatingCategory.Reliability -> copy(reliability = score)
    }

    /** What saving this draft keeps: a trimmed note, and no scores for a no-show. */
    fun asSaved(): MemberDraft {
        val note = cappedNote(notes.trim())
        return if (noShow) MemberDraft(noShow = true, notes = note) else copy(notes = note)
    }
}

/** A rating's document ID and fields, all but `submittedAt`, which the server sets. */
data class RatingDocument(val id: String, val fields: Map<String, Any?>)

// --- Who and what ---

/** The members you rate: everyone in the group but you, each once. Nobody, if you aren't in it. */
fun rateableMembers(members: List<TableMember>, userId: String): List<TableMember> {
    if (members.none { it.id == userId }) return emptyList()
    return members.filter { it.id != userId && it.id.isNotBlank() }.distinctBy { it.id }
}

/** The people in [memberIds], who are the group's members, with their names from the group's entries. */
fun tableMembers(memberIds: List<String>, names: Map<String, String>): List<TableMember> =
    memberIds.distinct().map { id ->
        TableMember(id, names[id]?.takeIf { it.isNotBlank() } ?: "Table member")
    }

/** Newest first. A dinner without a finish time goes last. */
fun newestFirst(dinners: List<FinishedDinner>): List<FinishedDinner> =
    dinners.sortedWith(
        compareByDescending<FinishedDinner> { it.completedAtMillis ?: Long.MIN_VALUE }.thenBy { it.groupId }
    )

/** The restaurant, once groups have one, and until then who was there. */
fun dinnerTitle(restaurantName: String, others: List<TableMember>): String {
    if (restaurantName.isNotBlank() && restaurantName != "To be decided") return restaurantName
    val names = others.map { it.name }
    return when {
        names.isEmpty() -> "Dinner"
        names.size == 1 -> "Dinner with ${names[0]}"
        else -> "Dinner with ${names.dropLast(1).joinToString(", ")} and ${names.last()}"
    }
}

fun dinnerStatus(members: List<TableMember>, saved: SavedRatings?): DinnerStatus = when (saved) {
    null -> DinnerStatus.Loading
    SavedRatings.Failed -> DinnerStatus.Unknown
    is SavedRatings.Loaded ->
        if (members.all { it.id in saved.byMember }) DinnerStatus.Rated else DinnerStatus.ToRate
}

/** A rating read back, or null if it isn't one this form could have saved (such as an old slider rating). */
fun savedRating(fields: Map<String, Any?>): MemberDraft? {
    val noShow = fields["noShow"] as? Boolean ?: return null
    val notes = fields["notes"] as? String ?: ""
    if (noShow) return MemberDraft(noShow = true, notes = notes)

    fun score(name: String): Int? = (fields[name] as? Long)?.takeIf { it in 1L..5L }?.toInt()
    return MemberDraft(score("punctuality"), score("friendliness"), score("reliability"), notes = notes)
        .takeIf { it.isComplete }
}

// --- The form ---

/** Whether Submit is enabled: there's someone to rate, and every one of them is complete. */
fun isFormComplete(members: List<TableMember>, form: Map<String, MemberDraft>): Boolean =
    members.isNotEmpty() && members.all { form[it.id]?.isComplete == true }

/** The documents one Submit writes, all in one batch. */
fun ratingDocuments(
    groupId: String,
    raterId: String,
    members: List<TableMember>,
    form: Map<String, MemberDraft>
): List<RatingDocument> {
    require(isFormComplete(members, form)) { "Every member needs three scores or a no-show." }
    require(members.none { it.id == raterId }) { "You can't rate yourself." }
    return members.map { member ->
        val draft = form.getValue(member.id).asSaved()
        RatingDocument(
            id = "${groupId}_${raterId}_${member.id}",
            fields = mapOf(
                "groupId" to groupId,
                "raterUserId" to raterId,
                "targetUserId" to member.id,
                "memberName" to wholeCharacters(member.name, MAX_MEMBER_NAME_LENGTH),
                "noShow" to draft.noShow,
                "punctuality" to draft.punctuality,
                "friendliness" to draft.friendliness,
                "reliability" to draft.reliability,
                "notes" to draft.notes
            )
        )
    }
}

/** The note after typing or pasting: capped, and once it's full nothing more goes in, so its end isn't lost. */
fun editedNote(current: String, new: String): String =
    if (current.length >= MAX_NOTE_LENGTH && new.length > current.length) current else cappedNote(new)

fun cappedNote(note: String): String = wholeCharacters(note, MAX_NOTE_LENGTH)

/** The first [max] chars, without cutting a character (such as an emoji) in half. */
private fun wholeCharacters(text: String, max: Int): String {
    if (text.length <= max) return text
    val cut = text.take(max)
    return if (cut.last().isHighSurrogate()) cut.dropLast(1) else cut
}

// --- Drafts ---

/** Your changes to one card: what it looks like now, and the saved rating it started from. */
data class MemberEdit(val base: MemberDraft, val draft: MemberDraft) {
    /** The card over what's saved now: what you changed is yours, and the rest follows the saved rating. */
    fun over(saved: MemberDraft?): MemberDraft {
        val now = saved ?: return draft
        fun <T> pick(field: (MemberDraft) -> T): T =
            if (field(draft) != field(base)) field(draft) else field(now)
        // Giving stars says they showed up, so it isn't undone by a no-show saved elsewhere.
        val scored = RatingCategory.entries.any { draft.score(it) != base.score(it) }
        return MemberDraft(
            punctuality = pick { it.punctuality },
            friendliness = pick { it.friendliness },
            reliability = pick { it.reliability },
            noShow = if (scored) draft.noShow else pick { it.noShow },
            notes = pick { it.notes }
        )
    }
}

/**
 * What you've changed and not yet saved, per dinner and member. It's laid over the saved ratings, so nothing
 * that happens to the group or the saved ratings undoes it.
 */
data class ReviewDrafts(
    val userId: String? = null,
    val edits: Map<String, Map<String, MemberEdit>> = emptyMap()
) {
    /** The drafts for this user: these, or none if they're someone else's. */
    fun forUser(newUserId: String?): ReviewDrafts =
        if (newUserId != null && newUserId == userId) this else ReviewDrafts(newUserId)

    /** What the form shows for each member: your changes, over what you saved or an empty card. */
    fun form(groupId: String, members: List<TableMember>, saved: Map<String, MemberDraft>): Map<String, MemberDraft> =
        members.associate { it.id to card(groupId, it.id, saved[it.id]) }

    private fun card(groupId: String, memberId: String, saved: MemberDraft?): MemberDraft =
        edits[groupId]?.get(memberId)?.over(saved) ?: saved ?: MemberDraft()

    /** Applies a change to a card, as the form shows it now. */
    fun edit(
        groupId: String,
        memberId: String,
        saved: MemberDraft?,
        change: (MemberDraft) -> MemberDraft
    ): ReviewDrafts {
        val ofDinner = edits[groupId].orEmpty()
        val base = ofDinner[memberId]?.base ?: saved ?: MemberDraft()
        val edit = MemberEdit(base, change(card(groupId, memberId, saved)))
        return copy(edits = edits + (groupId to (ofDinner + (memberId to edit))))
    }

    /** Forgets the changes that are now saved. */
    fun withoutSaved(groupId: String, saved: Map<String, MemberDraft>): ReviewDrafts {
        val left = edits[groupId].orEmpty().filter { (memberId, edit) ->
            edit.over(saved[memberId]).asSaved() != saved[memberId]
        }
        return copy(edits = if (left.isEmpty()) edits - groupId else edits + (groupId to left))
    }
}

// --- Saving ---

enum class SubmitPhase { Saving, Saved, SavedOnPhone, Failed }

/** Where a dinner's latest Submit stands, and whether the form has changed since. */
data class SubmitState(val phase: SubmitPhase, val editedSince: Boolean = false) {
    val message: String?
        get() = when (phase) {
            SubmitPhase.Saving -> "Saving…"
            SubmitPhase.Saved -> if (editedSince) null else "Thank you! Your ratings are saved."
            SubmitPhase.SavedOnPhone -> if (editedSince) {
                "The ratings you submitted are saved on this phone and will sync when you're back online. " +
                    "Your changes since then aren't saved yet."
            } else {
                "Your ratings are saved on this phone and will sync when you're back online."
            }
            SubmitPhase.Failed -> "Your ratings couldn't be saved. They're still here, so you can try again."
        }
}
