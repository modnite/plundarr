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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.composed
import androidx.compose.foundation.onFocusedBoundsChanged
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** True on Android TV / Google TV, where the app is driven by a D-pad remote instead of touch. */
val LocalIsTv = staticCompositionLocalOf { false }

/** How many items are drawing TvFocusIndication's ring right now (0 or 1 in practice). */
class TvRingCount {
    val count = androidx.compose.runtime.mutableIntStateOf(0)
    /** Parts that say what shape the control around them has (see [tvRingShape]). Read only while drawing. */
    internal val shapes = mutableSetOf<RingShape>()
}
val LocalTvRingCount = staticCompositionLocalOf { TvRingCount() }

/** A control's shape for the TV ring: [corner] in dp, or null for a pill with fully round ends. */
internal class RingShape(val corner: androidx.compose.ui.unit.Dp?) {
    var coords: androidx.compose.ui.layout.LayoutCoordinates? = null
}

/**
 * Tells the TV focus ring the real shape of the control this sits in, so the ring follows it instead of
 * guessing from the size. On a button's label it marks the whole button as a pill (every Material
 * button here is one); on a text field it gives the field's corner radius. Does nothing on phones.
 */
fun Modifier.tvRingShape(corner: androidx.compose.ui.unit.Dp?): Modifier = composed {
    if (!LocalIsTv.current) return@composed this
    val rings = LocalTvRingCount.current
    val shape = remember(corner) { RingShape(corner) }
    androidx.compose.runtime.DisposableEffect(shape) {
        rings.shapes += shape
        onDispose { rings.shapes -= shape }
    }
    this.onGloballyPositioned { shape.coords = it }
}

/**
 * For controls that draw their own focus ring: while one has focus, the page's [tvFocusRing] adds none.
 */
fun Modifier.tvOwnRing(): Modifier = composed {
    if (!LocalIsTv.current) return@composed this
    val rings = LocalTvRingCount.current
    var focused by remember { mutableStateOf(false) }
    androidx.compose.runtime.DisposableEffect(focused) {
        val counted = focused
        if (counted) rings.count.intValue++
        onDispose { if (counted) rings.count.intValue-- }
    }
    this.onFocusChanged { focused = it.hasFocus }
}

/**
 * Material buttons, chips and icon buttons show focus only as a faint ripple tint, which is hard to see
 * from the sofa. Put this on a container: it draws the same white ring around whichever child has
 * focus, unless that child already draws TvFocusIndication's ring itself.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun Modifier.tvFocusRing(): Modifier = composed {
    if (!LocalIsTv.current) return@composed this
    val ring = MaterialTheme.colorScheme.onSurface
    val others = LocalTvRingCount.current
    var self by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    var target by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    var moves by remember { mutableStateOf(0) }
    this.onGloballyPositioned { self = it }
        .onFocusedBoundsChanged { target = it; moves++ }
        .drawWithContent {
            drawContent()
            moves // re-draw when the focused item moves (scrolling)
            val s = self ?: return@drawWithContent
            val t = target ?: return@drawWithContent
            if (others.count.intValue > 0 || !s.isAttached || !t.isAttached) return@drawWithContent
            val b = s.localBoundingBoxOf(t, clipBounds = false)
            if (b.width <= 0f || b.height <= 0f) return@drawWithContent
            val w = 3.dp.toPx()
            val gap = 2.dp.toPx()
            // Drawn just outside the item, so it clears rounded corners of any shape.
            val left = b.left - gap - w / 2; val top = b.top - gap - w / 2
            val width = b.width + 2 * gap + w; val height = b.height + 2 * gap + w
            // The control's own shape when it told us (button labels, text fields): the biggest marked part
            // inside the focused item wins. Otherwise a guess from the size.
            val tol = 1.dp.toPx()
            val marked = others.shapes.mapNotNull { m ->
                val c = m.coords?.takeIf { it.isAttached } ?: return@mapNotNull null
                val mb = s.localBoundingBoxOf(c, clipBounds = false)
                if (mb.left >= b.left - tol && mb.top >= b.top - tol && mb.right <= b.right + tol && mb.bottom <= b.bottom + tol) m to mb.width * mb.height else null
            }.maxByOrNull { it.second }?.first
            val r = when {
                marked != null -> marked.corner?.let { it.toPx() + gap + w / 2 } ?: (height / 2)
                kotlin.math.abs(b.width - b.height) < 2f || (b.height <= 56.dp.toPx() && b.width <= 420.dp.toPx()) -> height / 2
                else -> 14.dp.toPx() + gap + w / 2
            }
            drawRoundRect(
                ring, topLeft = androidx.compose.ui.geometry.Offset(left, top),
                size = androidx.compose.ui.geometry.Size(width, height),
                cornerRadius = CornerRadius(r, r), style = Stroke(w),
            )
        }
}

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
    // The focus ring uses the text colour (white on dark themes), not the accent: it then shows up on
    // every surface, including accent-filled buttons, selected pills and colour swatches.
    val ring = MaterialTheme.colorScheme.onSurface
    val active = remember { TvRingCount() }
    val indication = remember(ring) { TvFocusIndication(ring, active) }
    val ripple = remember(ring) {
        RippleConfiguration(
            color = ring,
            rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.22f, hoveredAlpha = 0.08f, pressedAlpha = 0.24f),
        )
    }
    CompositionLocalProvider(
        LocalIsTv provides true,
        LocalIndication provides indication,
        LocalRippleConfiguration provides ripple,
        LocalTvRingCount provides active,
        content = content,
    )
}

/**
 * Ring while focused (no fill, so colours like theme swatches stay true), a light fill while pressed.
 * The ring follows the item's shape: circles and short pills get round ends, wide rows 12dp corners.
 */
data class TvFocusIndication(val color: Color, val active: TvRingCount = TvRingCount()) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Node(interactionSource, color, active)

    private class Node(private val source: InteractionSource, private val color: Color, private val active: TvRingCount) : Modifier.Node(), DrawModifierNode {
        private val focuses = mutableSetOf<FocusInteraction.Focus>()
        private val presses = mutableSetOf<PressInteraction.Press>()
        private var counted = false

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
                    setCounted(focuses.isNotEmpty())
                    invalidateDraw()
                }
            }
        }

        override fun onDetach() = setCounted(false)

        // Tells tvFocusRing() that this item draws its own ring, so it doesn't add a second one.
        private fun setCounted(on: Boolean) {
            if (on == counted) return
            counted = on
            active.count.intValue += if (on) 1 else -1
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            val focused = focuses.isNotEmpty()
            val pressed = presses.isNotEmpty()
            if (!focused && !pressed) return
            // Circles (swatches, icon buttons) and short pills (chips, segments) get round ends; wide rows and
            // cards get gentle 12dp corners so the ring hugs a rectangular row instead of turning it into a pill.
            val round = kotlin.math.abs(size.width - size.height) < 2f ||
                (size.height <= 56.dp.toPx() && size.width <= 420.dp.toPx())
            val r = if (round) size.minDimension / 2 else 12.dp.toPx()
            val corner = CornerRadius(r, r)
            if (pressed) drawRoundRect(color.copy(alpha = 0.2f), cornerRadius = corner)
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

/**
 * Keyboard options for text fields. On a TV the on-screen keyboard opens only when Centre/Enter is
 * pressed on the field, not as soon as the remote passes over it, so Up/Down can move past fields.
 */
@Composable
fun tvKeyboard(base: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default): androidx.compose.foundation.text.KeyboardOptions =
    if (LocalIsTv.current) base.copy(showKeyboardOnFocus = false) else base

/**
 * Text fields on a TV: the remote can pass over a field without opening the keyboard. Pass the field's
 * interactionSource as [source] so the field shows its normal focused look while the wrapper has focus. The field shows a
 * focus ring as one item; Centre/Enter starts editing (focus goes into the field and the keyboard opens);
 * leaving the field with the D-pad or Back ends editing. On phones this does nothing.
 *
 * Why not just showKeyboardOnFocus = false: TV keyboards (Gboard for TV) open as soon as any text field
 * starts an input session, which Compose does on focus. So the field itself mustn't take focus until asked.
 */
@OptIn(ExperimentalLayoutApi::class)
fun Modifier.tvTextInput(source: MutableInteractionSource? = null): Modifier = composed {
    if (!LocalIsTv.current) return@composed this
    var editing by remember { mutableStateOf(false) }
    val outer = remember { FocusRequester() }
    val inner = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(editing) {
        if (editing) {
            runCatching { inner.requestFocus() }
            delay(60)
            keyboard?.show()
        }
    }
    // Back closes the IME but leaves the field focused. Leave edit mode then, so focus sits on the
    // wrapper again and the D-pad moves on normally. Waits for the IME to have shown first.
    var imeSeen by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible, editing) {
        if (!editing) { imeSeen = false; return@LaunchedEffect }
        if (imeVisible) imeSeen = true
        else if (imeSeen) {
            imeSeen = false
            editing = false
            runCatching { outer.requestFocus() }
        }
    }
    this
        // Up/Down inside a single-line field are eaten as cursor moves, which traps focus.
        // While editing, they end editing and move focus out of the field instead.
        .onPreviewKeyEvent { e ->
            if (!editing || e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val dir = when (e.key) {
                Key.DirectionDown -> FocusDirection.Down
                Key.DirectionUp -> FocusDirection.Up
                else -> return@onPreviewKeyEvent false
            }
            keyboard?.hide()
            editing = false
            runCatching { outer.requestFocus() }
            focusManager.moveFocus(dir)
            true
        }
        // Observes the wrapper's focus; hasFocus stays true while the field inside is being edited.
        .onFocusChanged { if (!it.hasFocus) editing = false }
        .focusRequester(outer)
        // With [source] shared with the field, the field draws its own focused outline (exact shape and
        // size, label and helper text excluded), so no extra ring. Without it, the generic TV ring.
        // The field's own outline is the ring then: keep the page ring off it.
        .then(if (source != null) Modifier.tvOwnRing() else Modifier)
        .clickable(source ?: remember { MutableInteractionSource() }, indication = if (source != null) null else LocalIndication.current) { editing = true }
        // Applies to the text field's own focus target below: only focusable while editing.
        .focusProperties { canFocus = editing }
        .focusRequester(inner)
}
