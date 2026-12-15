package dev.arrhub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.arrhub.api.MediaItem

/*
 * The streaming-app look shared by phone and TV: backdrop heroes, white primary pills,
 * translucent secondary pills, dark cards with 14dp corners, and accent colours kept for status.
 */

object Stream {
    val edge = 20.dp
    val card = RoundedCornerShape(14.dp)
    val poster = RoundedCornerShape(12.dp)
}

/** Card fill (#16161E on the dark theme). */
@Composable
fun cardColor(): Color = MaterialTheme.colorScheme.surfaceContainer

/** Status colours: green on disk, red missing, grey unmonitored. Softer tints for chip backgrounds. */
object StatusColors {
    val good = Color(0xFF8FD18F)
    val bad = Color(0xFFF08A8A)
    val idle = Color(0xFFB4B4C2)
    val warn = Color(0xFFE9B04A)
}

/** Primary button: the accent filled, dark label (the one filled button of a screen, e.g. Play). */
@Composable
fun PrimaryPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    height: Dp = 52.dp,
) {
    val accent = LocalAccent.current
    val ink = if (accent.luminance() > 0.45f) Color(0xFF0B0B10) else Color.White
    Surface(
        onClick = onClick, enabled = enabled, shape = appButtonShape(),
        color = if (enabled) accent else accent.copy(alpha = 0.4f), contentColor = ink,
        modifier = modifier,
    ) {
        PillContent(label, icon, height, FontWeight.Bold)
    }
}

/** Secondary button: a hairline outline with no fill. */
@Composable
fun SecondaryPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    height: Dp = 46.dp,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Surface(
        onClick = onClick, enabled = enabled, shape = appButtonShape(),
        color = Color.Transparent, contentColor = contentColor, border = appHairline(),
        modifier = modifier,
    ) {
        PillContent(label, icon, height, FontWeight.SemiBold)
    }
}

@Composable
private fun PillContent(label: String, icon: ImageVector?, height: Dp, weight: FontWeight) {
    Row(
        Modifier.heightIn(min = height).padding(horizontal = 22.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        ButtonLabel(label, style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp, fontWeight = weight))
    }
}

/** Round icon button: solid dark over pictures (readable on any backdrop), a hairline outline elsewhere. */
@Composable
fun RoundIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    overImage: Boolean = false,
    size: Dp = 44.dp,
    content: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, shape = CircleShape,
        color = if (overImage) Color(0xFF0B0B10) else Color.Transparent,
        contentColor = if (overImage) Color(0xFFF4F4F6) else cs.onSurface,
        border = if (overImage) null else appHairline(),
        modifier = modifier.size(size),
    ) {
        Box(contentAlignment = Alignment.Center) { content?.invoke() ?: Icon(icon, description, Modifier.size(21.dp)) }
    }
}

/** Row heading: bold title with an optional quiet action on the right ("See all", "2 items"). */
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, trailing: String? = null, onTrailing: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(horizontal = Stream.edge), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailing != null) {
            val m = if (onTrailing != null) Modifier.clip(CircleShape).clickable(onClick = onTrailing).padding(horizontal = 8.dp, vertical = 6.dp) else Modifier
            ButtonLabel(trailing, m, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Outline action button for the details page row (Monitored, Search, Files, Remove): label only, 48 dp. */
@Composable
fun ActionTile(
    @Suppress("UNUSED_PARAMETER") icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick, enabled = enabled, shape = appButtonShape(), color = Color.Transparent, contentColor = color,
        border = appHairline(), modifier = modifier.height(48.dp),
    ) {
        Box(Modifier.fillMaxSize().padding(horizontal = 2.dp), contentAlignment = Alignment.Center) {
            ButtonLabel(label, color = if (enabled) color else color.copy(alpha = 0.4f), style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold))
        }
    }
}

/** Small rounded status chip ("Downloaded", "4K", "★ 7.4"). */
@Composable
fun StatusChip(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.3f
    val fg = if (dark) color else androidx.compose.ui.graphics.lerp(color, Color.Black, 0.45f)
    ButtonLabel(
        text,
        Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = if (dark) 0.14f else 0.18f)).padding(horizontal = 8.dp, vertical = 4.dp),
        color = fg, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
    )
}

/** Facts as hairline rows: the name in grey on the left, the value on the right (Quality, Size, Video, Audio…). */
@Composable
fun InfoCard(facts: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    if (facts.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth()) {
        androidx.compose.material3.HorizontalDivider(color = cs.outlineVariant)
        facts.forEachIndexed { i, (k, v) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(k, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = cs.onSurfaceVariant)
                Text(v, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
            }
            if (i < facts.lastIndex) androidx.compose.material3.HorizontalDivider(color = cs.outlineVariant)
        }
    }
}

/** Selectable pill used for filters and season pickers: white when on, translucent when off. */
@Composable
fun PillChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    // Minimalist chips: the chosen one inverted (light on dark), the others a hairline outline with no fill.
    Surface(
        onClick = onClick, shape = CircleShape,
        color = if (selected) cs.onSurface else androidx.compose.ui.graphics.Color.Transparent,
        contentColor = if (selected) cs.surface else cs.onSurface, modifier = modifier,
        border = if (selected) null else androidx.compose.foundation.BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Box(Modifier.heightIn(min = 36.dp).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
            ButtonLabel(label, style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 13.sp, fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Medium,
            ))
        }
    }
}

/** Full-bleed backdrop that fades into the page at the bottom. Falls back to a soft gradient with no picture. */
@Composable
fun BackdropImage(url: String?, modifier: Modifier = Modifier, fade: Float = 0.45f) {
    val bg = MaterialTheme.colorScheme.background
    Box(modifier) {
        // The soft gradient only when there's no picture: under a picture it was a full-width layer drawn for nothing.
        if (url != null) AsyncImage(url, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        else Box(Modifier.matchParentSize().background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.surfaceContainerHighest, bg))))
        // Darkens the top a touch so the floating buttons and status bar read, and fades into the page below.
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to bg.copy(alpha = 0.35f), 0.25f to bg.copy(alpha = 0f), fade to bg.copy(alpha = 0f), 1f to bg)))
    }
}

/** Rounded poster with the title as a fallback when there's no picture. */
@Composable
fun PosterImage(item: MediaItem, modifier: Modifier = Modifier, overlay: (@Composable androidx.compose.foundation.layout.BoxScope.() -> Unit)? = null) {
    Box(modifier.clip(Stream.poster).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        if (item.posterUrl != null) {
            AsyncImage(item.posterUrl, item.title, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        } else {
            Text(item.title, Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        overlay?.invoke(this)
    }
}

/** A thin rounded progress line in a status colour. */
@Composable
fun ThinProgress(progress: Float, color: Color, modifier: Modifier = Modifier, height: Dp = 3.dp) {
    Box(modifier.fillMaxWidth().height(height).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f))) {
        Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(height).clip(CircleShape).background(color))
    }
}

/** Chips that wrap to a new line instead of squeezing. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipFlow(content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }

/** Runtime as "2h 04m" / "48m". */
fun runtimeText(minutes: Int): String = if (minutes >= 60) "%dh %02dm".format(minutes / 60, minutes % 60) else "${minutes}m"
