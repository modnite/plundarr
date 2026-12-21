package dev.arrhub.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import dev.arrhub.tv.LocalIsTv
import kotlinx.coroutines.launch

/*
 * Tap highlights on phones follow the shape of what is tapped. Anything with its own shape clips to it before
 * clickable; the helpers here are for what has none: list rows, plain text and poster tiles.
 * TVs keep their focus ring, which already follows shapes, so these change nothing there.
 */

/**
 * Makes a row or text tappable with a rounded highlight. The highlight reaches [outset] past the content on both
 * sides (negative: stays that far inside, for rows that run edge to edge); the content itself doesn't move.
 */
@Composable
fun Modifier.softTap(tap: Modifier, outset: Dp = 8.dp, corner: Dp = 14.dp): Modifier =
    if (LocalIsTv.current) then(tap)
    else widen(outset).clip(RoundedCornerShape(corner)).then(tap).widen(-outset)

/** Lays the content out [by] wider on each side without changing the space it takes. */
private fun Modifier.widen(by: Dp): Modifier = layout { measurable, constraints ->
    val px = by.roundToPx()
    val placeable = measurable.measure(constraints.offset(horizontal = 2 * px))
    layout((placeable.width - 2 * px).coerceAtLeast(0), placeable.height) { placeable.place(-px, 0) }
}

/** Material's menu item with a rounded highlight inside the menu instead of a square one from edge to edge. */
@Composable
fun DropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    val tv = LocalIsTv.current
    androidx.compose.material3.DropdownMenuItem(
        text = text, onClick = onClick, leadingIcon = leadingIcon, trailingIcon = trailingIcon, enabled = enabled,
        modifier = if (tv) modifier else modifier.padding(horizontal = 6.dp).clip(RoundedCornerShape(10.dp)),
        // 6 + 6 is Material's own 12, so the text stays where it was.
        contentPadding = PaddingValues(horizontal = if (tv) 12.dp else 6.dp),
    )
}

/**
 * A soft fill with rounded corners while pressed. It draws its own shape, so a grid full of posters needs no
 * clipping (clipping every poster costs frames while scrolling).
 */
data class SoftPress(val color: Color, val corner: Dp) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Node(interactionSource, color, corner)

    private class Node(private val source: InteractionSource, private val color: Color, private val corner: Dp) :
        Modifier.Node(), DrawModifierNode {
        private val alpha = Animatable(0f)

        override fun onAttach() {
            coroutineScope.launch {
                source.interactions.collect { i ->
                    when (i) {
                        is PressInteraction.Press -> launch { alpha.animateTo(0.18f, tween(70)) { invalidateDraw() } }
                        // Fades from full strength, so a quick tap still shows.
                        is PressInteraction.Release -> launch {
                            alpha.snapTo(0.18f)
                            alpha.animateTo(0f, tween(260)) { invalidateDraw() }
                        }
                        is PressInteraction.Cancel -> launch { alpha.animateTo(0f, tween(150)) { invalidateDraw() } }
                    }
                }
            }
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            if (alpha.value > 0f) drawRoundRect(color.copy(alpha = alpha.value), cornerRadius = CornerRadius(corner.toPx()))
        }
    }
}
