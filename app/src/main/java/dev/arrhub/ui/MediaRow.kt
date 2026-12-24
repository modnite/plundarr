package dev.arrhub.ui

import androidx.compose.foundation.combinedClickable

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.arrhub.api.formatBytesPublic
import dev.arrhub.api.long
import dev.arrhub.api.MediaItem

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MediaRow(
    item: MediaItem,
    onClick: (() -> Unit)? = null,
    size: ItemSize = ItemSize.MEDIUM,
    onPosterClick: (() -> Unit)? = null,
    jf: dev.arrhub.jellyfin.JfItem? = null,
    onLongClick: (() -> Unit)? = null,
    selected: Boolean? = null,
    /** Search results as in the mockup: a 44dp thumbnail, the title, then "year · status"; no summary. */
    compact: Boolean = false,
    downloading: Int? = null,
    trailing: @Composable () -> Unit = {},
) {
    val w = if (compact) 44.dp else size.posterWidth
    val h = w * 1.5f
    Row(
        Modifier
            .let { if (onClick != null) it.softTap(Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick), outset = (-8).dp) else it }
            .let { if (selected == true) it.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)) else it }
            .padding(horizontal = 20.dp, vertical = if (size == ItemSize.SMALL) 6.dp else if (compact) 8.dp else 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected != null) SelectBadge(selected, onPicture = false)
        Box(
            Modifier.size(width = w, height = h).clip(RoundedCornerShape(if (size == ItemSize.LARGE) 10.dp else 6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .let { m -> if (onPosterClick != null) m.clickable(onClick = onPosterClick) else m },
        ) {
            if (item.posterUrl != null) {
                AsyncImage(
                    model = item.posterUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(width = w, height = h),
                )
            }
            if (jf != null) dev.arrhub.jellyfin.JellyfinPosterBadge(jf, Modifier.matchParentSize())
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 2.dp)) {
            Text(
                if (compact) item.title else titleWithYear(item.title, item.year),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = if (size == ItemSize.SMALL) 15.sp else 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                ),
                maxLines = if (size == ItemSize.SMALL) 1 else 2, overflow = TextOverflow.Ellipsis,
            )
            if (jf != null) {
                val state = when {
                    jf.isSeries && (jf.unplayed ?: 0) > 0 -> "${jf.unplayed} unwatched"
                    jf.canResume -> "In progress"
                    jf.played -> "Watched"
                    else -> "Ready to watch"
                }
                // Jellyfin purple is a little light for small text on the light theme: a deeper shade there.
                Text(state, style = MaterialTheme.typography.labelMedium, color = if (LocalIsDark.current) dev.arrhub.jellyfin.JellyfinAccent else androidx.compose.ui.graphics.Color(0xFF7E3F96))
            }
            val line = if (downloading != null) "Downloading $downloading%" else if (compact) listOfNotNull(item.year?.takeIf { it > 0 }?.toString(), posterStatus(item)).joinToString(" · ")
                // The list has room for the size too; a show's status already carries it.
                else listOfNotNull(item.status.ifBlank { null }, item.raw.long("sizeOnDisk")?.takeIf { item.inLibrary && it > 0 }?.let(::formatBytesPublic)).joinToString(" · ")
            if (line.isNotBlank()) {
                Text(line, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp), color = if (downloading != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!compact && size.overviewLines > 0) item.overview?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.subText, maxLines = size.overviewLines, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing()
    }
}

/** "Title (2021)", unless the title already ends with its year, as Sonarr names some shows ("A Different World (2026)"). */
fun titleWithYear(title: String, year: Int?): String =
    if (year == null || year <= 0 || title.trimEnd().endsWith("($year)")) title else "$title ($year)"

/** The status under a poster. A show's size doesn't fit there; the list and the details have it. */
internal fun posterStatus(item: MediaItem): String? =
    (if (item.inLibrary) item.status.replace(Regex(" · [\\d.,]+ [KMGT]?B$"), "")
    // A collection's missing movies stand under a "Not in your library" heading; the line would only be cut off.
    else item.status.takeIf { it != "Not in your library" }.orEmpty()).ifBlank { null }
