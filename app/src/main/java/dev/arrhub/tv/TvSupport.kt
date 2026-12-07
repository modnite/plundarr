package dev.arrhub.tv

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** True on Android TV / Google TV, where the app is driven by a D-pad remote instead of touch. */
val LocalIsTv = staticCompositionLocalOf { false }

fun Context.isTv(): Boolean {
    val ui = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    return ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
        packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
}

/**
 * On a TV, makes the focused item easy to see from the sofa: anything clickable gets an accent
 * outline when the remote's focus is on it, and Material buttons get a stronger focus tint.
 * On phones and tablets nothing changes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvProviders(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val tv = remember(ctx) { ctx.isTv() }
    if (!tv) {
        content()
        return
    }
    val accent = MaterialTheme.colorScheme.primary
    val indication = remember(accent) { TvFocusIndication(accent) }
    val ripple = remember(accent) {
        RippleConfiguration(
            color = accent,
            rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.32f, hoveredAlpha = 0.08f, pressedAlpha = 0.24f),
        )
    }
    CompositionLocalProvider(
        LocalIsTv provides true,
        LocalIndication provides indication,
        LocalRippleConfiguration provides ripple,
        content = content,
    )
}

/** Accent outline plus a light fill while focused, a slightly stronger fill while pressed. */
data class TvFocusIndication(val color: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Node(interactionSource, color)

    private class Node(private val source: InteractionSource, private val color: Color) : Modifier.Node(), DrawModifierNode {
        private val focuses = mutableSetOf<FocusInteraction.Focus>()
        private val presses = mutableSetOf<PressInteraction.Press>()

        override fun onAttach() {
            coroutineScope.launch {
                source.interactions.collect { i ->
                    when (i) {
                        is FocusInteraction.Focus -> focuses += i
                        is FocusInteraction.Unfocus -> focuses -= i.focus
                        is PressInteraction.Press -> presses += i
                        is PressInteraction.Release -> presses -= i.press
                        is PressInteraction.Cancel -> presses -= i.press
                    }
                    invalidateDraw()
                }
            }
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            val focused = focuses.isNotEmpty()
            val pressed = presses.isNotEmpty()
            if (!focused && !pressed) return
            val r = minOf(16.dp.toPx(), size.minDimension / 2)
            val corner = CornerRadius(r, r)
            drawRoundRect(color.copy(alpha = if (pressed) 0.22f else 0.12f), cornerRadius = corner)
            if (focused) {
                val w = 3.dp.toPx()
                drawRoundRect(
                    color, topLeft = androidx.compose.ui.geometry.Offset(w / 2, w / 2),
                    size = androidx.compose.ui.geometry.Size(size.width - w, size.height - w),
                    cornerRadius = CornerRadius(maxOf(0f, r - w / 2), maxOf(0f, r - w / 2)), style = Stroke(w),
                )
            }
        }
    }
}

/** What the remote's search/mic button, or a "search Plundarr for …" voice request, asked for. */
sealed interface SearchRequest {
    /** Open the Add tab and start listening. */
    data object Listen : SearchRequest
    /** Open the Add tab and search for this text. */
    data class Query(val text: String) : SearchRequest
}

/** Hand-off from MainActivity (key presses, search intents) to the Add tab. Consumed once. */
object PendingSearch {
    val request = MutableStateFlow<SearchRequest?>(null)
    fun post(r: SearchRequest) { request.value = r }
    fun consume(): SearchRequest? = request.value.also { request.value = null }
}
