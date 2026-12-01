package com.metrolist.tablefor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The Profile tab's Trust Score. Never shows a no-show count. */
@Composable
fun TrustScore(reputation: Reputation?) {
    val color = MaterialTheme.colorScheme.onPrimaryContainer
    Column {
        Text(
            trustScoreTitle(reputation),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = color
        )
        Text(trustScoreDetail(reputation), style = MaterialTheme.typography.bodySmall, color = color.copy(alpha = 0.8f))
        categoryLine(reputation)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = color.copy(alpha = 0.8f))
        }
    }
}

/** A member card's score, or "New". */
@Composable
fun MemberScoreBadge(reputation: Reputation?) {
    Surface(shape = RoundedCornerShape(12.dp), color = Color(0xFFFFB300).copy(alpha = 0.15f)) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (shownScore(reputation) != null) {
                Icon(
                    Icons.Default.Star,
                    contentDescription = null,
                    tint = Color(0xFFFFB300),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(scoreLabel(reputation), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF8D6E63))
        }
    }
}

@Preview(name = "Trust Score", showBackground = true)
@Composable
private fun TrustScorePreview() {
    val rated = Reputation(4.6, 4.7, 4.5, 4.6, raterCount = 4, dinnerCount = 2)
    MaterialTheme {
        Column(modifier = Modifier.padding(12.dp)) {
            TrustScore(null)
            TrustScore(rated)
            MemberScoreBadge(null)
            MemberScoreBadge(rated)
        }
    }
}
