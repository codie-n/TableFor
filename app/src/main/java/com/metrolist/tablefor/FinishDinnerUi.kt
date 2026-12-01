package com.metrolist.tablefor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** "We had dinner", on the group card. Nothing at all while the group can't be finished. */
@Composable
fun FinishDinnerButton(group: DinnerGroup, reviewViewModel: ReviewViewModel) {
    if (!canFinishDinner(group.status, group.members.map { it.id })) return
    FinishDinnerButton(
        state = reviewViewModel.finishState,
        groupId = group.groupId,
        onFinish = { reviewViewModel.finishDinner(group.groupId) }
    )
}

@Composable
private fun FinishDinnerButton(state: FinishState, groupId: String, onFinish: () -> Unit) {
    var confirming by rememberSaveable(groupId) { mutableStateOf(false) }
    val finishing = state is FinishState.Finishing
    val failure = (state as? FinishState.Failed)?.takeIf { it.groupId == groupId }

    Column(modifier = Modifier.padding(top = 8.dp)) {
        FilledTonalButton(
            onClick = { confirming = true },
            enabled = !finishing,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            if (finishing) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            } else {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(if (finishing) "Finishing…" else "We had dinner", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        if (failure != null) {
            Text(
                failure.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Did you have dinner?") },
            text = {
                Text(
                    "This finishes the dinner for everyone at the table, and it can't be undone. " +
                        "The group and its chat leave the Match tab, and you can all rate each other."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    onFinish()
                }) { Text("Yes, we had dinner") }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text("Not yet") }
            }
        )
    }
}

/** Once a dinner is finished: takes its group off the Match tab, then opens the Rate tab. */
@Composable
fun FinishDinnerEffect(
    reviewViewModel: ReviewViewModel,
    onFinished: (groupId: String) -> Unit
) {
    val state = reviewViewModel.finishState
    LaunchedEffect(state) {
        if (state is FinishState.Finished) {
            onFinished(state.groupId)
            reviewViewModel.onFinishShown()
        }
    }
}

/** Leaves the chat once its dinner is finished: a finished group's chat can't be reached. */
@Composable
fun LeaveChatWhenFinished(currentGroupId: String?, finishedDinners: List<FinishedDinner>, onExit: () -> Unit) {
    // Kept when the group goes, and not mistaken for one that's still loading.
    var chatGroupId by rememberSaveable { mutableStateOf(currentGroupId) }
    LaunchedEffect(currentGroupId, finishedDinners) {
        if (currentGroupId != null) chatGroupId = currentGroupId
        if (finishedDinners.any { it.groupId == chatGroupId }) onExit()
    }
}

@Preview(name = "We had dinner", showBackground = true)
@Composable
private fun FinishDinnerButtonPreview() {
    MaterialTheme {
        FinishDinnerButton(
            state = FinishState.Failed("group", ReviewViewModel.FINISH_FAILED),
            groupId = "group",
            onFinish = {}
        )
    }
}
