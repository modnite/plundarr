package dev.arrhub.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Keeps a one-line label whole: when it is wider than its room it is drawn a little smaller, down to [min] of its size.
 * Only below that does the text itself cut off, or take the next line when it is a sentence that may ([orWrap]).
 */
internal fun Modifier.fitWidth(min: Float = 0.6f, orWrap: Boolean = false): Modifier = layout { m, c ->
    val natural = if (c.hasBoundedWidth) m.maxIntrinsicWidth(c.maxHeight) else 0
    if (natural <= c.maxWidth || (orWrap && natural * min > c.maxWidth)) {
        val p = m.measure(c)
        return@layout layout(p.width, p.height) { p.place(0, 0) }
    }
    val p = m.measure(Constraints(maxWidth = minOf(natural, (c.maxWidth / min).toInt()), maxHeight = c.maxHeight))
    val scale = minOf(1f, c.maxWidth / p.width.toFloat())
    // The height stays, so a smaller label sits in the middle of its line and nothing around it moves.
    layout(c.maxWidth, p.height) {
        p.placeWithLayer(0, 0) { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, 0.5f) }
    }
}

/** Lets a sideways list run to the edges of the screen from inside a page's own [by] of room. */
internal fun bleed(by: Dp = 20.dp): Modifier = Modifier.layout { m, c ->
    val px = by.roundToPx()
    val p = m.measure(c.copy(minWidth = 0, maxWidth = if (c.hasBoundedWidth) c.maxWidth + 2 * px else c.maxWidth))
    layout((p.width - 2 * px).coerceAtLeast(0), p.height) { p.place(-px, 0) }
}

/**
 * Buttons side by side across the page. Equal widths when every label fits, otherwise each as wide as its label needs,
 * and when even that is too much the last ones move to the next line. A label never wraps or gets cut.
 * A single button is at most [alone] wide, in the middle.
 */
@Composable
internal fun ButtonRow(modifier: Modifier = Modifier, gap: Dp = 8.dp, alone: Dp = Dp.Infinity, content: @Composable () -> Unit) =
    Layout(content, modifier) { items, c ->
        val g = gap.roundToPx()
        val need = items.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val room = if (c.hasBoundedWidth) c.maxWidth else need.sum() + g * (items.size - 1)
        val lines = splitRow(need, room, g)
        val placed = lines.map { line ->
            val widths = if (items.size == 1 && alone != Dp.Infinity) listOf(maxOf(need[0], alone.roundToPx()).coerceAtMost(room)) else shareRow(line.map { need[it] }, room, g)
            line.mapIndexed { i, at -> items[at].measure(Constraints.fixedWidth(widths[i])) }
        }
        val heights = placed.map { l -> l.maxOf { it.height } }
        layout(room, heights.sum() + g * (lines.size - 1).coerceAtLeast(0)) {
            var y = 0
            placed.forEachIndexed { n, l ->
                var x = if (items.size == 1) (room - l[0].width) / 2 else 0
                l.forEach { p -> p.placeRelative(x, y + (heights[n] - p.height) / 2); x += p.width + g }
                y += heights[n] + g
            }
        }
    }

/** Which button goes on which line. */
internal fun splitRow(need: List<Int>, room: Int, gap: Int): List<List<Int>> {
    val lines = mutableListOf<MutableList<Int>>()
    var used = 0
    need.forEachIndexed { i, w ->
        if (lines.isEmpty() || used + gap + w > room) { lines += mutableListOf(i); used = w }
        else { lines.last() += i; used += gap + w }
    }
    return lines
}

/** The widths on one line: the same for all when that fits, otherwise what each needs plus an even share of the rest. */
internal fun shareRow(need: List<Int>, room: Int, gap: Int): List<Int> {
    val free = room - gap * (need.size - 1)
    val even = free / need.size
    if (need.all { it <= even }) return need.map { even }
    val extra = ((free - need.sum()) / need.size.toFloat()).coerceAtLeast(0f).toInt()
    return need.map { minOf(it + extra, free) }
}

/** Where the width is fixed, large text grows only up to [most] times, so that no word beside it has to shrink. */
@Composable
internal fun CapText(most: Float, content: @Composable () -> Unit) {
    val d = androidx.compose.ui.platform.LocalDensity.current
    if (d.fontScale <= most) content()
    else androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, most), content = content)
}
