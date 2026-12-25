package dev.arrhub.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.transformations
import dev.arrhub.api.MediaItem

enum class LibraryView { LIST, GRID }

/** Posters: three across, two across, or one wide picture each. In the list it is the size of the rows. */
enum class ItemSize(val label: String, val columns: Int) { SMALL("S", 3), MEDIUM("M", 2), LARGE("L", 1) }

data class LibraryLayout(val view: LibraryView = LibraryView.GRID, val size: ItemSize = ItemSize.MEDIUM)

/** The chosen layout, kept between launches. Each of list and grid remembers its own size. */
class LibraryLayoutPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("library_layout", Context.MODE_PRIVATE)

    fun load(): LibraryLayout {
        val view = runCatching { LibraryView.valueOf(prefs.getString("view", null)!!) }.getOrDefault(LibraryView.GRID)
        return LibraryLayout(view, sizeFor(view))
    }

    // "look_": the sizes before the redesign meant something else (two across was called Large).
    fun sizeFor(view: LibraryView): ItemSize =
        runCatching { ItemSize.valueOf(prefs.getString("look_${view.name}", null)!!) }.getOrDefault(ItemSize.MEDIUM)

    fun save(layout: LibraryLayout) {
        prefs.edit().putString("view", layout.view.name).putString("look_${layout.view.name}", layout.size.name).apply()
    }
}

@Composable
fun rememberLibraryLayoutPrefs(): LibraryLayoutPrefs {
    val ctx = LocalContext.current.applicationContext
    return remember(ctx) { LibraryLayoutPrefs(ctx) }
}

/** What the library shows and how: which titles, posters or a list, how big, and Refresh. Changes apply at once behind the sheet. */
@Composable
fun ViewSheet(
    onDismiss: () -> Unit, onRefresh: () -> Unit, movies: Boolean, options: List<LibShow>, show: LibShow, onShow: (LibShow) -> Unit,
    layout: LibraryLayout, onLayout: (LibraryLayout) -> Unit, prefs: LibraryLayoutPrefs,
) = AppSheet(
    onDismiss, if (movies) "Which movies?" else "Which shows?",
    foot = { sheet ->
        MainButton("Done", { sheet.close {} }, icon = Glyph.Check)
        SideButton("Refresh", { sheet.close(onRefresh) }, icon = Glyph.Refresh)
    },
) {
    PickRows(options.map { it.name(movies) }, options.indexOf(show)) { onShow(options[it]) }
    SlimHeading("Show them as", bottom = 8.dp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SegmentedSwitch(
            listOf("Posters", "List"), if (layout.view == LibraryView.GRID) 0 else 1,
            { i -> (if (i == 0) LibraryView.GRID else LibraryView.LIST).let { v -> if (v != layout.view) onLayout(LibraryLayout(v, prefs.sizeFor(v))) } }, Modifier.weight(1f),
        )
        SegmentedSwitch(ItemSize.entries.map { it.label }, layout.size.ordinal, { onLayout(layout.copy(size = ItemSize.entries[it])) }, Modifier.width(150.dp))
    }
}

private val PosterShape = RoundedCornerShape(12.dp)

/** A poster with the title and one line under it. [selected] is null when nothing is being picked. */
@Composable
fun MediaTile(item: MediaItem, status: String, onClick: () -> Unit, modifier: Modifier = Modifier, small: Boolean = false, selected: Boolean? = null, ratio: Float = 155f / 204f) {
    val cs = MaterialTheme.colorScheme
    val taps = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val press = remember(cs.onSurface) { SoftPress(cs.onSurface, 12.dp) }
    Column(modifier.clickable(taps, indication = null, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)) {
        // Smooth scrolling on slower phones: no clipping per poster. The rounded corners are painted into the poster once
        // when it loads (BakedPoster, as on the TV), so each frame draws one opaque image.
        val url = item.posterUrl
        Box(
            Modifier.fillMaxWidth().aspectRatio(ratio).let { if (url == null) it.background(cs.surfaceVariant, PosterShape) else it }.indication(taps, press),
            contentAlignment = Alignment.Center,
        ) {
            if (url != null) {
                val ctx = LocalContext.current
                val radius = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.toPx() }
                val bg = cs.background
                val request = remember(url, bg, radius) {
                    coil3.request.ImageRequest.Builder(ctx).data(url).transformations(dev.arrhub.tv.ui.BakedPoster(bg.toArgb(), radius)).build()
                }
                val placeholder = remember(cs.surfaceVariant, radius) { dev.arrhub.tv.ui.RoundRectPainter(cs.surfaceVariant, radius) }
                AsyncImage(request, contentDescription = null, contentScale = ContentScale.FillBounds, placeholder = placeholder, error = placeholder, modifier = Modifier.matchParentSize())
            } else Text(item.title, Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium, maxLines = 4)
            if (selected != null) SelectBadge(selected, Modifier.align(Alignment.TopEnd).padding(if (small) 6.dp else 8.dp))
        }
        TileWords(item.title, status, small)
    }
}

@Composable
internal fun TileWords(title: String, status: String, small: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    // What needs noticing is white, the rest grey.
    val loud = status.startsWith("Downloading") || status == "Missing"
    SlimText(title, if (small) 14.sp else 16.sp, FontWeight.Medium, modifier = Modifier.padding(top = 8.dp), fit = true)
    if (status.isNotEmpty()) SlimText(status, if (small) 13.sp else 14.sp, FontWeight.Normal, if (loud) cs.onSurface else cs.onSurfaceVariant, Modifier.padding(top = 1.dp), fit = true)
}

/** The round mark shown on posters, and beside rows, while picking several: white with a tick when chosen. */
@Composable
fun SelectBadge(selected: Boolean, modifier: Modifier = Modifier, onPicture: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier.size(32.dp).background(if (selected) LocalAccent.current else if (onPicture) Color(0x99000000) else cs.glass, CircleShape)
            .semantics { contentDescription = if (selected) "Chosen" else "Not chosen" },
        contentAlignment = Alignment.Center,
    ) { if (selected) Icon(Glyph.Check, null, Modifier.size(18.dp), tint = onColorFor(LocalAccent.current)) }
}
