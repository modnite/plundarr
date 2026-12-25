package dev.arrhub.tv

import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.findRootCoordinates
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

/** Settings pages that swap their own content call this on a TV, so the remote lands on what is now showing. */
val LocalPaneRefocus = staticCompositionLocalOf<() -> Unit> { {} }

/** What the remote's highlight needs to know: how many items draw it themselves right now, and the pictures and shapes on screen. */
class TvRingCount {
    val count = androidx.compose.runtime.mutableIntStateOf(0)
    /** Parts that say what shape the control around them has (see [tvRingShape]). Read only while drawing. */
    internal val shapes = mutableSetOf<RingShape>()
    /** Pictures (see [tvPicture]). Read only while drawing. */
    internal val pictures = mutableSetOf<PictureNode>()
}
val LocalTvRingCount = staticCompositionLocalOf { TvRingCount() }

/** The corner of every button, row and field on a TV. */
val TvCorner = 14.dp

/**
 * Keeps a picture's own colours while the item it sits in is highlighted: the highlight turns text and icons
 * around (light on dark becomes dark on light), which would make a negative of a poster. [corner] is the
 * picture's own rounding. Does nothing on phones.
 */
@Composable
fun Modifier.tvPicture(corner: androidx.compose.ui.unit.Dp = 0.dp): Modifier =
    if (!LocalIsTv.current) this else this then PictureElement(LocalTvRingCount.current, corner)

private data class PictureElement(val rings: TvRingCount, val corner: androidx.compose.ui.unit.Dp) : androidx.compose.ui.node.ModifierNodeElement<PictureNode>() {
    override fun create() = PictureNode(rings, corner)
    override fun update(node: PictureNode) { node.corner = corner }
}

internal class PictureNode(private val rings: TvRingCount, var corner: androidx.compose.ui.unit.Dp) : Modifier.Node(), androidx.compose.ui.node.LayoutAwareModifierNode {
    var coords: androidx.compose.ui.layout.LayoutCoordinates? = null
    override fun onAttach() { rings.pictures += this }
    override fun onDetach() { rings.pictures -= this; coords = null }
    override fun onPlaced(coordinates: androidx.compose.ui.layout.LayoutCoordinates) { coords = coordinates }
}

/** Turns brightness around and keeps the hue: white text becomes black, a dark button white, a red label stays red. */
private val turned: androidx.compose.ui.graphics.ColorFilter = run {
    val k = 1.2f // a little over 1, so the greys of buttons and rows end up fully white (or black on the light theme)
    val r = 0.213f * (1 + k); val g = 0.715f * (1 + k); val b = 0.072f * (1 + k); val o = k * 255f
    androidx.compose.ui.graphics.ColorFilter.colorMatrix(
        androidx.compose.ui.graphics.ColorMatrix(floatArrayOf(
            1 - r, -g, -b, 0f, o,
            -r, 1 - g, -b, 0f, o,
            -r, -g, 1 - b, 0f, o,
            0f, 0f, 0f, 1f, 0f,
        )),
    )
}

/** The highlight's colour: white on dark themes, near black on the light one. */
fun tvHighlight(cs: androidx.compose.material3.ColorScheme): Color = if (cs.background.luminance() < 0.5f) Color.White else Color(0xFF111114)

/**
 * The one highlight of the TV app: [item] is filled flat and everything in it is drawn turned around on top,
 * except pictures. No borders. [self] is where this draws, to find the pictures inside.
 */
internal fun ContentDrawScope.drawHighlighted(item: androidx.compose.ui.graphics.Path, fill: Color, rings: TvRingCount, self: androidx.compose.ui.layout.LayoutCoordinates?) {
    val area = item.getBounds()
    drawPath(item, fill)
    val at = self?.takeIf { it.isAttached }
    val tol = 1.dp.toPx()
    val root = at?.findRootCoordinates()
    val pictures = if (at == null) emptyList() else rings.pictures.mapNotNull { p ->
        // A panel or dialog is a window of its own: the pictures of the page behind it don't count.
        val c = p.coords?.takeIf { it.isAttached && it.findRootCoordinates() === root } ?: return@mapNotNull null
        val b = at.localBoundingBoxOf(c, clipBounds = false)
        if (b.width <= 0f || b.left < area.left - tol || b.top < area.top - tol || b.right > area.right + tol || b.bottom > area.bottom + tol) return@mapNotNull null
        androidx.compose.ui.graphics.Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(b, CornerRadius(p.corner.toPx()))) }
    }
    val canvas = drawContext.canvas
    canvas.save()
    canvas.clipPath(item)
    pictures.forEach { canvas.clipPath(it, androidx.compose.ui.graphics.ClipOp.Difference) }
    canvas.saveLayer(area, androidx.compose.ui.graphics.Paint().apply { colorFilter = turned })
    drawContent()
    canvas.restore()
    canvas.restore()
    pictures.forEach {
        canvas.save()
        canvas.clipPath(it)
        drawContent()
        canvas.restore()
    }
}

/** [drawHighlighted] for other files' draw blocks. */
internal object Highlight {
    fun ContentDrawScope.draw(item: androidx.compose.ui.graphics.Path, fill: Color, rings: TvRingCount, self: androidx.compose.ui.layout.LayoutCoordinates?) = drawHighlighted(item, fill, rings, self)
}

internal fun flatShape(area: androidx.compose.ui.geometry.Rect, corner: Float) = androidx.compose.ui.graphics.Path().apply {
    addRoundRect(androidx.compose.ui.geometry.RoundRect(area, CornerRadius(minOf(corner, area.height / 2))))
}

/** A control's shape for the TV ring: [corner] in dp, or null for the usual one. */
internal class RingShape(val corner: androidx.compose.ui.unit.Dp?) {
    var coords: androidx.compose.ui.layout.LayoutCoordinates? = null
}

/**
 * Tells the TV focus ring the real shape of the control this sits in, so the highlight follows it. On a text field it gives
 * the field's corner radius; null is the usual [TvCorner]. Does nothing on phones.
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
 * from the sofa. Put this on a container: whichever child has focus is highlighted like everything else
 * ([drawHighlighted]), unless that child already does it itself.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun Modifier.tvFocusRing(): Modifier = composed {
    if (!LocalIsTv.current) return@composed this
    val fill = tvHighlight(MaterialTheme.colorScheme)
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
            // The control's own shape when it told us (button labels, text fields): the biggest marked part
            // inside the focused item wins.
            val tol = 1.dp.toPx()
            val root = s.findRootCoordinates()
            val marked = others.shapes.mapNotNull { m ->
                val c = m.coords?.takeIf { it.isAttached && it.findRootCoordinates() === root } ?: return@mapNotNull null
                val mb = s.localBoundingBoxOf(c, clipBounds = false)
                if (mb.left >= b.left - tol && mb.top >= b.top - tol && mb.right <= b.right + tol && mb.bottom <= b.bottom + tol) m to mb.width * mb.height else null
            }.maxByOrNull { it.second }?.first
            drawHighlighted(flatShape(b, (marked?.corner ?: TvCorner).toPx()), fill, others, s)
        }
}

fun Context.isTv(): Boolean {
    val ui = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    return ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
        packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
}

/**
 * On a TV, makes the focused item easy to see from the sofa: anything clickable turns flat white with dark
 * text when the remote is on it, with no border. Material buttons get the same from tvFocusRing().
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
    val ring = tvHighlight(MaterialTheme.colorScheme)
    val active = remember { TvRingCount() }
    val indication = remember(ring) { TvFocusIndication(ring, active) }
    val ripple = remember(ring) {
        RippleConfiguration(
            color = ring,
            rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0f, hoveredAlpha = 0.08f, pressedAlpha = 0.24f),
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

/** Flat highlight while focused, a slight fade while pressed. */
data class TvFocusIndication(val color: Color, val active: TvRingCount = TvRingCount()) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Node(interactionSource, color, active)

    private class Node(private val source: InteractionSource, private val color: Color, private val active: TvRingCount) :
        Modifier.Node(), DrawModifierNode, androidx.compose.ui.node.LayoutAwareModifierNode {
        private val focuses = mutableSetOf<FocusInteraction.Focus>()
        private val presses = mutableSetOf<PressInteraction.Press>()
        private var counted = false
        private var self: androidx.compose.ui.layout.LayoutCoordinates? = null

        override fun onPlaced(coordinates: androidx.compose.ui.layout.LayoutCoordinates) { self = coordinates }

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

        // Tells tvFocusRing() that this item highlights itself, so it doesn't do it again.
        private fun setCounted(on: Boolean) {
            if (on == counted) return
            counted = on
            active.count.intValue += if (on) 1 else -1
        }

        override fun ContentDrawScope.draw() {
            if (focuses.isEmpty()) { drawContent(); return }
            val item = flatShape(androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset.Zero, size), TvCorner.toPx())
            drawHighlighted(item, color, active, self)
            if (presses.isNotEmpty()) drawPath(item, Color.Gray.copy(alpha = 0.3f))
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

/** Opens a field's keyboard from somewhere else on the page (see [tvTextInput]). */
class TvTyping { var start: () -> Unit = {} }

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
fun Modifier.tvTextInput(source: MutableInteractionSource? = null, press: ((type: () -> Unit) -> Unit)? = null, control: TvTyping? = null): Modifier = composed {
    if (!LocalIsTv.current) return@composed this
    var editing by remember { mutableStateOf(false) }
    if (control != null) androidx.compose.runtime.SideEffect { control.start = { editing = true } }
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
        .clickable(source ?: remember { MutableInteractionSource() }, indication = if (source != null) null else LocalIndication.current) { if (press != null) press { editing = true } else editing = true }
        // Applies to the text field's own focus target below: only focusable while editing.
        .focusProperties { canFocus = editing }
        .focusRequester(inner)
}
