package dev.arrhub.jellyfin

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage

private val Panel = Color(0xE60B0B10)
private val Dark = Color(0xFF101014)

/**
 * "Skip intro" and the "Next episode in 5" card, bottom right over the picture. [selected] is the button the
 * remote's centre key presses (0 or 1), or -1 for touch.
 */
@Composable
internal fun SkipPromptView(
    prompt: SkipPrompt, imageUrl: (String) -> String?, tv: Boolean, selected: Int,
    onAccept: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier,
) {
    when (prompt) {
        is SkipPrompt.Skip -> PromptButton(prompt.label, filled = true, tv = tv, modifier = modifier, onClick = onAccept)
        is SkipPrompt.UpNext -> Row(
            modifier.width(if (tv) 490.dp else 376.dp).clip(RoundedCornerShape(16.dp)).background(Panel)
                // Taps between the buttons don't fall through to the player.
                .clickable(interactionSource = null, indication = null) {}
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AsyncImage(
                imageUrl(prompt.next.id), null, contentScale = ContentScale.Crop,
                modifier = Modifier.width(if (tv) 150.dp else 104.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.08f)),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    "Next episode in ${prompt.seconds}", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                    style = if (tv) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                )
                Text(
                    listOfNotNull(prompt.next.episodeLabel, prompt.next.name).joinToString(" \u00b7 "),
                    color = Color.White.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = if (tv) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PromptButton("Play now", filled = selected <= 0, tv = tv, small = true, onClick = onAccept)
                    PromptButton(if (prompt.inCredits) "Watch credits" else "Cancel", filled = selected == 1, tv = tv, small = true, onClick = onDismiss)
                }
            }
        }
    }
}

@Composable
private fun PromptButton(label: String, filled: Boolean, tv: Boolean, modifier: Modifier = Modifier, small: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier.height(if (small) 36.dp else if (tv) 52.dp else 44.dp).clip(CircleShape)
            .background(if (filled) Color.White else Color.White.copy(alpha = 0.16f))
            .clickable(onClick = onClick).padding(horizontal = if (small) 14.dp else 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, color = if (filled) Dark else Color.White, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
            style = if (small) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleSmall,
        )
    }
}
