package dev.arrhub.jellyfin

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.arrhub.ui.ButtonRow
import dev.arrhub.ui.CapText
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.onColorFor

/** The picture gets darker towards the side the next episode is on. */
internal val NextShade = Brush.horizontalGradient(0f to Color(0x33000000), 0.55f to Color(0x77000000), 1f to Color(0xCC000000))

/**
 * "Skip intro", or the next episode with its picture and the seconds left, straight on the video. [selected] is the button
 * the remote's OK presses (0 or 1), or -1 for touch.
 */
@Composable
internal fun SkipPromptView(
    prompt: SkipPrompt, imageUrl: (String) -> String?, tv: Boolean, selected: Int,
    onAccept: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier,
) {
    when (prompt) {
        is SkipPrompt.Skip -> PromptButton(prompt.label, Glyph.Forward, white = true, tv = tv, modifier = modifier, onClick = onAccept)
        is SkipPrompt.UpNext -> CapText(1.15f) {
            Column(modifier.width(if (tv) 340.dp else 286.dp)) {
                AsyncImage(
                    imageUrl(prompt.next.id), null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(if (tv) 190.dp else 150.dp).clip(RoundedCornerShape(if (tv) 18.dp else 16.dp)).background(Color(0xFF26262A)),
                )
                Spacer(Modifier.height(if (tv) 14.dp else 12.dp))
                SlimText("Next episode in ${prompt.seconds}", if (tv) 17.sp else 15.5.sp, FontWeight.Medium, SoftOnPicture)
                SlimText(listOfNotNull(prompt.next.episode?.toString(), prompt.next.name).joinToString(". "), if (tv) 28.sp else 24.sp, FontWeight.Medium, OnPicture)
                Spacer(Modifier.height(if (tv) 14.dp else 12.dp))
                ButtonRow(gap = 10.dp) {
                    PromptButton("Play now", Glyph.Play, white = selected <= 0, tv = tv, onClick = onAccept)
                    PromptButton(if (prompt.inCredits) "Watch credits" else "Cancel", null, white = selected == 1, tv = tv, onClick = onDismiss)
                }
            }
        }
    }
}

@Composable
private fun PromptButton(label: String, icon: ImageVector?, white: Boolean, tv: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val fill = playerAccent
    val ink = if (white) onColorFor(fill) else OnPicture
    Row(
        modifier.height(if (tv) 54.dp else if (icon == Glyph.Forward) 50.dp else 52.dp).clip(RoundedCornerShape(16.dp))
            .background(if (white) fill else Color(0xB04D4D4F)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = if (tv) 18.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = ink)
        SlimText(label, if (tv) 17.sp else 16.5.sp, if (white) FontWeight.SemiBold else FontWeight.Medium, ink, fit = true)
    }
}
