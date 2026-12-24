package dev.arrhub.ui

import androidx.compose.foundation.indication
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
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PhotoSizeSelectLarge
import androidx.compose.material3.DropdownMenu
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.transformations
import dev.arrhub.api.MediaItem

enum class LibraryView { LIST, GRID }

/** Small fits the most on screen, Large the fewest. */
/** Grid: on a 360-390 dp phone Small fits 4 columns, Medium 3 and Large 2 (the default). */
enum class ItemSize(val label: String, val gridMin: Dp, val posterWidth: Dp, val overviewLines: Int, val gridGap: Dp) {
    SMALL("Small", 70.dp, 40.dp, 0, 10.dp),
    MEDIUM("Medium", 96.dp, 56.dp, 2, 12.dp),
    LARGE("Large", 144.dp, 80.dp, 4, 16.dp),
}

/** New installs start on the poster grid at Large. */
data class LibraryLayout(val view: LibraryView = LibraryView.GRID, val size: ItemSize = ItemSize.LARGE)

/** The chosen layout, kept between launches. Each of list and grid remembers its own size. */
class LibraryLayoutPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("library_layout", Context.MODE_PRIVATE)

    fun load(): LibraryLayout {
        val view = runCatching { LibraryView.valueOf(prefs.getString("view", null)!!) }.getOrDefault(LibraryView.GRID)
        return LibraryLayout(view, sizeFor(view))
    }

    fun sizeFor(view: LibraryView): ItemSize =
        runCatching { ItemSize.valueOf(prefs.getString("size_${view.name}", null)!!) }.getOrDefault(if (view == LibraryView.GRID) ItemSize.LARGE else ItemSize.MEDIUM)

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

/**
 * Everything about what the library shows and how: which titles ([show] holds the chips), Unwatched only, a
 * filter by name, grid or list, the item size, and Refresh. Changes apply at once behind the sheet.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ViewSheet(
    onDismiss: () -> Unit, onRefresh: () -> Unit,
    layout: LibraryLayout, onLayout: (LibraryLayout) -> Unit, prefs: LibraryLayoutPrefs,
    query: String, onQuery: (String) -> Unit, placeholder: String,
    /** Null: Jellyfin isn't set up, so nothing knows what was watched. */
    unwatched: Boolean?, onUnwatched: (Boolean) -> Unit,
    show: @Composable () -> Unit,
) = AppSheet(onDismiss) { sheet ->
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SlimText("View", 20.sp, androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.weight(1f))
        OutlineSlim("Refresh", { sheet.close(onRefresh) }, height = 40.dp, corner = ButtonCorner, fontSize = 14.sp, pad = 14.dp, icon = Glyph.Refresh)
    }
    SlimHeading("Show", top = 12.dp)
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { show() }
    if (unwatched != null) SlimSwitchRow("Unwatched only", unwatched, onUnwatched, sub = "Works with Missing and On disk", height = 68.dp, divider = false)
    else androidx.compose.foundation.layout.Spacer(Modifier.size(16.dp))
    SlimFilterField(query, onQuery, placeholder)
    SlimHeading("Layout")
    SegmentedSwitch(
        listOf("Grid", "List"), if (layout.view == LibraryView.GRID) 0 else 1,
        { i -> (if (i == 0) LibraryView.GRID else LibraryView.LIST).let { v -> if (v != layout.view) onLayout(LibraryLayout(v, prefs.sizeFor(v))) } },
        fontSize = 14.sp,
    )
    SlimHeading("Item size")
    SegmentedSwitch(ItemSize.entries.map { it.label }, layout.size.ordinal, { onLayout(layout.copy(size = ItemSize.entries[it])) }, fontSize = 14.sp)
}

private val PosterShape = RoundedCornerShape(12.dp)

/** Poster tile for the grid view. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MediaTile(
    item: MediaItem, size: ItemSize, onClick: () -> Unit, jf: dev.arrhub.jellyfin.JfItem? = null, onPlay: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null, selected: Boolean? = null,
    /** A collection: how many of its movies are in the library, shown in the corner instead of the status dot. */
    count: Int? = null,
    /** Percent done while it downloads: said under the poster instead of the status. */
    downloading: Int? = null,
) {
    val cs = MaterialTheme.colorScheme
    // On phones the poster shows the tap, in its own rounded shape; TVs keep their focus ring on the whole tile.
    val tv = dev.arrhub.tv.LocalIsTv.current
    val taps = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val press = remember(cs.onSurface) { SoftPress(cs.onSurface, 12.dp) }
    Column(
        Modifier.combinedClickable(
            taps, indication = if (tv) androidx.compose.foundation.LocalIndication.current else null,
            onClick = onClick, onLongClick = onLongClick,
        ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Smooth scrolling on slower phones: no clipping per poster. The rounded corners are painted into the
        // poster once when it loads (BakedPoster, as on the TV), so each frame draws one opaque image, and the
        // grey placeholder only while it loads.
        val url = item.posterUrl
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                .let { if (url == null) it.background(cs.surfaceVariant, PosterShape) else it }
                .let { if (tv) it else it.indication(taps, press) },
            contentAlignment = Alignment.Center,
        ) {
            if (url != null) {
                val ctx = LocalContext.current
                val radius = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.toPx() }
                val bg = cs.background
                val request = remember(url, bg, radius) {
                    coil3.request.ImageRequest.Builder(ctx).data(url)
                        .transformations(dev.arrhub.tv.ui.BakedPoster(bg.toArgb(), radius)).build()
                }
                val placeholder = remember(cs.surfaceVariant, radius) { dev.arrhub.tv.ui.RoundRectPainter(cs.surfaceVariant, radius) }
                AsyncImage(
                    request, contentDescription = null, contentScale = ContentScale.FillBounds,
                    placeholder = placeholder, error = placeholder, modifier = Modifier.matchParentSize(),
                )
            } else {
                Text(item.title, Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium, maxLines = 4)
            }
            if (selected == true) Box(Modifier.matchParentSize().background(Color.White.copy(alpha = 0.28f), PosterShape))
            if (selected != null) SelectBadge(selected, Modifier.align(Alignment.TopStart).padding(6.dp))
            // Corner dot: green when on disk, red when missing, grey when unmonitored.
            val dot = when {
                !item.monitored && item.missing -> Color(0xFF9E9E9E)
                item.missing -> Color(0xFFE53935)
                else -> Color(0xFF43A047)
            }
            if (jf != null) {
                // Jellyfin-style: watched tick / unwatched count / progress bar, and a play button.
                dev.arrhub.jellyfin.JellyfinPosterBadge(jf, Modifier.matchParentSize(), progressInset = 12.dp, dot = size == ItemSize.SMALL)
                if (onPlay != null && size != ItemSize.SMALL) {
                    // A plain button: much less to compose per new row than Material's FilledIconButton.
                    val d = if (size == ItemSize.LARGE) 38.dp else 32.dp
                    Box(
                        Modifier.align(Alignment.BottomStart).padding(6.dp).size(d)
                            .clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.62f))
                            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Play", onClick = onPlay),
                        contentAlignment = Alignment.Center,
                    ) { Icon(dev.arrhub.ui.Glyph.Play, "Play", Modifier.size(d * 0.5f), tint = Color.White) }
                }
            } else if (count != null) {
                CountBadge(count, Modifier.align(Alignment.TopEnd).padding(6.dp))
            } else if (item.inLibrary && size == ItemSize.SMALL) {
                // Small has no text under the poster: the corner dot gives its state.
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(10.dp).background(dot, CircleShape))
            }
        }
        if (size != ItemSize.SMALL) {
            // Title and status written under the poster.
            androidx.compose.foundation.layout.Spacer(Modifier.size(2.dp))
            Text(
                item.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = if (size == ItemSize.LARGE) 15.sp else 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                ),
            )
            val status = if (downloading != null) "Downloading $downloading%" else posterStatus(item).let { s ->
                // "21/24 episodes" fills a smaller poster's width on its own; the year stays on the show's page.
                listOfNotNull(item.year?.takeIf { it > 0 && (size == ItemSize.LARGE || s?.endsWith("episodes") != true) }?.toString(), s).joinToString(" · ")
            }
            if (status.isNotEmpty()) Text(
                status, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = if (size == ItemSize.LARGE) 13.sp else 12.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
                color = if (downloading != null) cs.primary else cs.onSurfaceVariant,
            )
        }
    }
}


/** The tick box shown on posters, and beside rows, while picking several. */
@Composable
fun SelectBadge(selected: Boolean, modifier: Modifier = Modifier, onPicture: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier.size(25.dp).clip(shape)
            .background(if (selected) cs.primary else if (onPicture) Color.Black.copy(alpha = 0.45f) else Color.Transparent)
            .border(2.dp, if (selected) cs.primary else if (onPicture) Color.White else cs.onSurfaceVariant, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) androidx.compose.material3.Icon(dev.arrhub.ui.Glyph.Check, "Selected", Modifier.size(16.dp), tint = cs.onPrimary)
    }
}

/** Number of movies of a collection in the library, in the poster's corner (like Jellyfin's). */
@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier.background(cs.primary, RoundedCornerShape(7.dp)).padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) { Text("$count", style = MaterialTheme.typography.labelMedium, color = cs.onPrimary, maxLines = 1) }
}
