package dev.arrhub.ui

import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.zIndex

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PhotoSizeSelectLarge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.arrhub.api.MediaItem

enum class LibraryView { LIST, GRID }

/** Small fits the most on screen, Large the fewest. */
enum class ItemSize(val label: String, val gridMin: Dp, val posterWidth: Dp, val overviewLines: Int) {
    SMALL("Small", 92.dp, 40.dp, 0),
    MEDIUM("Medium", 124.dp, 56.dp, 2),
    LARGE("Large", 168.dp, 80.dp, 4),
}

data class LibraryLayout(val view: LibraryView = LibraryView.LIST, val size: ItemSize = ItemSize.MEDIUM)

/** The chosen layout, kept between launches. Each of list and grid remembers its own size. */
class LibraryLayoutPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("library_layout", Context.MODE_PRIVATE)

    fun load(): LibraryLayout {
        val view = runCatching { LibraryView.valueOf(prefs.getString("view", null)!!) }.getOrDefault(LibraryView.LIST)
        return LibraryLayout(view, sizeFor(view))
    }

    fun sizeFor(view: LibraryView): ItemSize =
        runCatching { ItemSize.valueOf(prefs.getString("size_${view.name}", null)!!) }.getOrDefault(ItemSize.MEDIUM)

    fun save(layout: LibraryLayout) {
        prefs.edit()
            .putString("view", layout.view.name)
            .putString("size_${layout.view.name}", layout.size.name)
            .apply()
    }
}

@Composable
fun rememberLibraryLayoutPrefs(): LibraryLayoutPrefs {
    val ctx = LocalContext.current.applicationContext
    return remember(ctx) { LibraryLayoutPrefs(ctx) }
}

/** Toolbar buttons: switch list/grid, and pick the size from a menu. */
@Composable
fun LayoutControls(layout: LibraryLayout, prefs: LibraryLayoutPrefs, onChange: (LibraryLayout) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val other = if (layout.view == LibraryView.LIST) LibraryView.GRID else LibraryView.LIST
    IconButton(onClick = { onChange(LibraryLayout(other, prefs.sizeFor(other))) }) {
        Icon(
            if (other == LibraryView.GRID) Icons.Filled.GridView else Icons.AutoMirrored.Filled.ViewList,
            contentDescription = if (other == LibraryView.GRID) "Show as grid" else "Show as list",
        )
    }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.PhotoSizeSelectLarge, "Item size") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            ItemSize.entries.forEach { s ->
                DropdownMenuItem(
                    text = { Text(s.label) },
                    leadingIcon = { RadioButton(selected = s == layout.size, onClick = null) },
                    onClick = { menu = false; onChange(layout.copy(size = s)) },
                )
            }
        }
    }
}

/** Poster tile for the grid view. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MediaTile(
    item: MediaItem, size: ItemSize, onClick: () -> Unit, jf: dev.arrhub.jellyfin.JfItem? = null, onPlay: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null, selected: Boolean? = null,
) {
    Column(
        Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .let { if (selected == true) it.border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else it },
            contentAlignment = Alignment.Center,
        ) {
            if (selected != null) SelectBadge(selected, Modifier.align(Alignment.TopStart).padding(6.dp).zIndex(2f))
            if (item.posterUrl != null) {
                AsyncImage(
                    model = item.posterUrl, contentDescription = null,
                    contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize(),
                )
            } else {
                Text(item.title, Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium, maxLines = 4)
            }
            // Corner dot: green when on disk, red when missing, grey when unmonitored.
            val dot = when {
                !item.monitored && item.missing -> Color(0xFF9E9E9E)
                item.missing -> Color(0xFFE53935)
                else -> Color(0xFF43A047)
            }
            if (jf != null) {
                // Jellyfin-style: watched tick / unwatched count / progress bar, and a play button.
                dev.arrhub.jellyfin.JellyfinPosterBadge(jf, Modifier.matchParentSize())
                if (onPlay != null && size != ItemSize.SMALL) {
                    androidx.compose.material3.FilledIconButton(
                        onClick = onPlay,
                        modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).size(if (size == ItemSize.LARGE) 40.dp else 32.dp),
                        colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
                            containerColor = Color.White, contentColor = Color(0xFF0B0B10),
                        ),
                    ) { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.PlayArrow, "Play") }
                }
            } else {
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(10.dp).clip(CircleShape).background(dot))
            }
        }
        if (size != ItemSize.SMALL) {
            Text(
                item.title, style = MaterialTheme.typography.labelLarge,
                maxLines = if (size == ItemSize.LARGE) 2 else 1, overflow = TextOverflow.Ellipsis,
            )
            if (size == ItemSize.LARGE) {
                Row {
                    Text(
                        listOfNotNull(item.year?.toString(), item.status).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}


/** Round tick shown on posters in selection mode. */
@Composable
fun SelectBadge(selected: Boolean, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier.size(26.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .background(if (selected) cs.primary else Color.Black.copy(alpha = 0.45f))
            .border(2.dp, if (selected) cs.primary else Color.White.copy(alpha = 0.85f), androidx.compose.foundation.shape.CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Check, "Selected", Modifier.size(16.dp), tint = cs.onPrimary)
    }
}
