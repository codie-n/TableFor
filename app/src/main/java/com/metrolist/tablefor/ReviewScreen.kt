package com.metrolist.tablefor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date

/** The Rate tab: your finished dinners, or the one you opened. */
@Composable
fun ReviewScreen(viewModel: ReviewViewModel) {
    val openId = viewModel.openDinnerId
    if (openId == null) {
        DinnerList(
            dinners = viewModel.dinners,
            load = viewModel.dinnersLoad,
            membersToRate = viewModel::membersToRate,
            statusOf = viewModel::statusOf,
            onOpen = viewModel::openDinner
        )
        return
    }

    BackHandler { viewModel.closeDinner() }
    val dinner = viewModel.dinners.find { it.groupId == openId }
    if (dinner == null) {
        Column(modifier = Modifier.padding(16.dp)) {
            BackToDinners(viewModel::closeDinner)
            Notice(
                if (viewModel.dinnersLoad == DinnersLoad.Failed) "Couldn't load this dinner." else "Loading this dinner…"
            )
        }
        return
    }
    DinnerForm(
        title = dinnerTitle(dinner.restaurantName, viewModel.membersToRate(dinner)),
        date = dinnerDate(dinner.completedAtMillis),
        members = viewModel.membersToRate(dinner),
        saved = viewModel.savedRatingsOf(openId),
        form = viewModel.formOf(dinner),
        submitState = viewModel.submitStateOf(openId),
        onEdit = { memberId, change -> viewModel.editRating(openId, memberId, change) },
        onSubmit = { viewModel.submitRatings(openId) },
        onBack = viewModel::closeDinner
    )
}

/** The Rate tab's icon, with a dot while a dinner is still to rate. */
@Composable
fun RateTabIcon(item: NavigationItem, showDot: Boolean) {
    BadgedBox(badge = { if (showDot) Badge() }) {
        Icon(item.icon, contentDescription = item.title)
    }
}

// --- The list ---

@Composable
private fun DinnerList(
    dinners: List<FinishedDinner>,
    load: DinnersLoad,
    membersToRate: (FinishedDinner) -> List<TableMember>,
    statusOf: (FinishedDinner) -> DinnerStatus,
    onOpen: (String) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            HeaderCard(
                "Rate Dinner Companions",
                "Rate the people you had dinner with, to keep the community friendly and reliable."
            )
        }
        when {
            dinners.isNotEmpty() -> items(dinners, key = { it.groupId }) { dinner ->
                DinnerRow(
                    title = dinnerTitle(dinner.restaurantName, membersToRate(dinner)),
                    date = dinnerDate(dinner.completedAtMillis),
                    status = statusOf(dinner),
                    onClick = { onOpen(dinner.groupId) }
                )
            }
            load == DinnersLoad.Loading -> item { Notice("Loading your dinners…") }
            load == DinnersLoad.Failed -> item { Notice("Couldn't load your dinners.") }
            else -> item {
                Notice("No dinners to rate yet. They show up here after someone at the table taps \"We had dinner\".")
            }
        }
    }
}

@Composable
private fun DinnerRow(title: String, date: String?, status: DinnerStatus, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                if (date != null) Text(date, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
            Spacer(modifier = Modifier.width(12.dp))
            StatusLabel(status)
        }
    }
}

@Composable
private fun StatusLabel(status: DinnerStatus) {
    val label = when (status) {
        DinnerStatus.ToRate -> "To rate"
        DinnerStatus.Rated -> "Rated"
        DinnerStatus.Loading, DinnerStatus.Unknown -> return
    }
    val toRate = status == DinnerStatus.ToRate
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (toRate) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    ) {
        Text(
            label,
            color = if (toRate) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

// --- One dinner ---

@Composable
private fun DinnerForm(
    title: String,
    date: String?,
    members: List<TableMember>,
    saved: SavedRatings?,
    form: Map<String, MemberDraft>,
    submitState: SubmitState?,
    onEdit: (memberId: String, change: (MemberDraft) -> MemberDraft) -> Unit,
    onSubmit: () -> Unit,
    onBack: () -> Unit
) {
    val saving = submitState?.phase == SubmitPhase.Saving
    val loaded = saved as? SavedRatings.Loaded
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { BackToDinners(onBack) }
        item { HeaderCard(title, date) }

        if (loaded == null) {
            item {
                Notice(
                    if (saved == SavedRatings.Failed) "Couldn't load the ratings you already gave." else "Loading your ratings…"
                )
            }
        } else if (members.isEmpty()) {
            item { Notice("There's nobody else to rate at this dinner.") }
        } else {
            items(members, key = { it.id }) { member ->
                MemberCard(
                    member = member,
                    draft = form[member.id] ?: MemberDraft(),
                    enabled = !saving,
                    onEdit = { onEdit(member.id, it) }
                )
            }
            item {
                Column(modifier = Modifier.padding(bottom = 32.dp)) {
                    Button(
                        onClick = onSubmit,
                        enabled = !saving && isFormComplete(members, form),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                    ) {
                        Text(
                            if (loaded.byMember.isEmpty()) "Submit Ratings" else "Update ratings",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    submitState?.message?.let { message ->
                        Text(
                            message,
                            color = if (submitState.phase == SubmitPhase.Failed) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.secondary
                            },
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MemberCard(
    member: TableMember,
    draft: MemberDraft,
    enabled: Boolean,
    onEdit: (change: (MemberDraft) -> MemberDraft) -> Unit
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Text(member.name.take(1), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimary)
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(member.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            }

            if (!draft.noShow) {
                RatingCategory.entries.forEach { category ->
                    StarRow(
                        memberName = member.name,
                        category = category,
                        score = draft.score(category),
                        enabled = enabled,
                        onScore = { score -> onEdit { it.withScore(category, score) } }
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = draft.noShow,
                        enabled = enabled,
                        role = Role.Switch,
                        onValueChange = { noShow -> onEdit { it.copy(noShow = noShow) } }
                    )
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Didn't show up", fontSize = 14.sp)
                Switch(checked = draft.noShow, onCheckedChange = null, enabled = enabled)
            }

            OutlinedTextField(
                value = draft.notes,
                onValueChange = { note -> onEdit { it.copy(notes = editedNote(it.notes, note)) } },
                enabled = enabled,
                label = { Text("Private note (optional)") },
                supportingText = { Text("Other members can't see this. ${draft.notes.length}/$MAX_NOTE_LENGTH") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun StarRow(
    memberName: String,
    category: RatingCategory,
    score: Int?,
    enabled: Boolean,
    onScore: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(category.label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(category.hint, fontSize = 12.sp, color = Color.Gray)
        }
        (1..5).forEach { value ->
            val filled = value <= (score ?: 0)
            Box(
                modifier = Modifier
                    .size(width = 36.dp, height = 44.dp)
                    .clip(CircleShape)
                    .selectable(
                        selected = value == score,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { onScore(value) }
                    )
                    .semantics { contentDescription = "$memberName, ${category.label}: $value of 5" },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (filled) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = null,
                    tint = if (filled) Color(0xFFFFB300) else Color.Gray,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

// --- Shared pieces ---

@Composable
private fun BackToDinners(onBack: () -> Unit) {
    TextButton(onClick = onBack) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text("All dinners")
    }
}

@Composable
private fun HeaderCard(title: String, subtitle: String?) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                title,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun Notice(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Color.Gray, modifier = Modifier.padding(8.dp))
}

/** A dinner's date as the Rate tab shows it. The Match tab's card about a finished dinner uses it too. */
internal fun dinnerDate(completedAtMillis: Long?): String? =
    completedAtMillis?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) }

// --- Previews ---

private val previewMembers = listOf(TableMember("b", "Ben"), TableMember("c", "Chloe"))

@Preview(name = "Dinner list", showBackground = true)
@Composable
private fun DinnerListPreview() {
    MaterialTheme {
        DinnerList(
            dinners = listOf(
                FinishedDinner("g2", "To be decided", previewMembers, 1_796_000_000_000),
                FinishedDinner("g1", "Tanaka Ramen & Izakaya", previewMembers, 1_795_000_000_000)
            ),
            load = DinnersLoad.Loaded,
            membersToRate = { previewMembers },
            statusOf = { if (it.groupId == "g2") DinnerStatus.ToRate else DinnerStatus.Rated },
            onOpen = {}
        )
    }
}

@Preview(name = "No dinners", showBackground = true)
@Composable
private fun NoDinnersPreview() {
    MaterialTheme {
        DinnerList(
            dinners = emptyList(),
            load = DinnersLoad.Loaded,
            membersToRate = { emptyList() },
            statusOf = { DinnerStatus.Loading },
            onOpen = {}
        )
    }
}

@Preview(name = "Dinner form", showBackground = true, heightDp = 1000)
@Composable
private fun DinnerFormPreview() {
    MaterialTheme {
        DinnerForm(
            title = dinnerTitle("To be decided", previewMembers),
            date = "Nov 29, 2026",
            members = previewMembers,
            saved = SavedRatings.Loaded(emptyMap()),
            form = mapOf(
                "b" to MemberDraft(punctuality = 4, friendliness = 5),
                "c" to MemberDraft(noShow = true, notes = "Never replied in the chat.")
            ),
            submitState = SubmitState(SubmitPhase.SavedOnPhone),
            onEdit = { _, _ -> },
            onSubmit = {},
            onBack = {}
        )
    }
}
