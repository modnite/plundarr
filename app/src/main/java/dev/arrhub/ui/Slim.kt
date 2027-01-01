package dev.arrhub.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import dev.arrhub.tv.LocalIsTv
import dev.arrhub.tv.tvPicture
import dev.arrhub.tv.tvOwnRing
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/*
 * Pieces of the slimmer interface (2026-12): the bottom sheet that View, More and the short choices open in,
 * its rows, the pill with a down arrow, and the two button sizes of the details pages.
 */

/** Text in the sizes the mockups use: size, weight, one line. */
@Composable
fun SlimText(
    text: String, size: TextUnit, weight: FontWeight = FontWeight.Medium, color: Color = Color.Unspecified,
    modifier: Modifier = Modifier, maxLines: Int = 1,
    /** For labels: one that is too wide is drawn a little smaller instead of cut off. */
    fit: Boolean = false,
) = Text(
    text, modifier = if (fit) modifier.fitWidth() else modifier, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
    style = MaterialTheme.typography.bodyLarge.copy(fontSize = size, fontWeight = weight, lineHeight = size * 1.25f, letterSpacing = if (size.value >= 26f) size * -0.017f else 0.sp),
    color = color,
)

/** Handed to a sheet's content: [close] slides the sheet away, then runs what was picked. */
class SheetScope internal constructor(val close: (then: () -> Unit) -> Unit) {
    /** TV: put this on the row the remote should start on; without it the first row takes focus. */
    val start = androidx.compose.ui.focus.FocusRequester()
}

/** TV: where the remote starts in a sheet, for the button that should have it. */
internal val LocalSheetStart = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.ui.focus.FocusRequester?> { null }

/** The panels open on a TV, the newest last. Only that one shows: a question takes the place of the panel it came from. */
private val openPanels = androidx.compose.runtime.mutableStateListOf<Any>()

/**
 * The TV's version of a sheet: a panel of the same glass floating at the right, over the dimmed page, as high as what is in
 * it. Back closes it. The remote starts on the current choice, or on the first row.
 */
@Composable
private fun TvSidePanel(
    onDismiss: () -> Unit, title: String?, trailing: (@Composable () -> Unit)?, sub: String?, picture: Any?, width: Dp,
    foot: (@Composable (SheetScope) -> Unit)?, content: @Composable ColumnScope.(SheetScope) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val sheet = remember { SheetScope { then -> onDismiss(); then() } }
    val page = rememberSoftPage()
    androidx.compose.runtime.DisposableEffect(sheet) { openPanels += sheet; onDispose { openPanels -= sheet } }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val window = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        androidx.compose.runtime.SideEffect {
            window?.setDimAmount(0f)
            window?.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val group = remember { androidx.compose.ui.focus.FocusRequester() }
        androidx.compose.runtime.LaunchedEffect(Unit) {
            // The rows exist a frame after the window opens.
            repeat(10) {
                androidx.compose.runtime.withFrameNanos { }
                if (runCatching { sheet.start.requestFocus() }.isSuccess || runCatching { group.requestFocus() }.isSuccess) return@LaunchedEffect
            }
        }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (openPanels.lastOrNull().let { it == null || it === sheet }) 1f else 0f }.background(Color.Black.copy(alpha = 0.5f)).padding(horizontal = 16.dp, vertical = 16.dp), contentAlignment = Alignment.CenterEnd) {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides cs.onSurface, LocalSheetStart provides sheet.start, LocalGlassArt provides null) {
                Column(Modifier.width(width).sheetGround(RoundedCornerShape(26.dp), page, floating = true).padding(horizontal = 18.dp, vertical = 22.dp).focusRequester(group).focusGroup()) {
                    if (title != null) Row(Modifier.fillMaxWidth().padding(start = if (picture != null) 6.dp else 14.dp, end = 14.dp, bottom = if (picture != null) 14.dp else 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (picture != null) coil3.compose.AsyncImage(picture, null, Modifier.size(54.dp, 81.dp).clip(RoundedCornerShape(10.dp)).background(cs.surfaceVariant), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            SlimText(title, if (picture != null) 23.sp else 24.sp, FontWeight.Medium, modifier = Modifier.fitWidth(0.62f, orWrap = true), maxLines = 2)
                            if (sub != null) SlimText(sub, 15.5.sp, FontWeight.Normal, cs.soft, fit = true)
                        }
                        trailing?.invoke()
                    }
                    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) { content(sheet) }
                    if (foot != null) ButtonRow(Modifier.fillMaxWidth().padding(top = 16.dp), gap = 10.dp) { foot(sheet) }
                }
            }
        }
    }
}

/** A TV row's tap and focus: flat white with dark text, pictures keeping their colours, no border. */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun Modifier.tvRowTap(corner: Dp = dev.arrhub.tv.TvCorner, onLongClick: (() -> Unit)? = null, onFocused: (() -> Unit)? = null, onClick: () -> Unit): Modifier {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    var focused by remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(focused) { if (focused) onFocused?.invoke() }
    return this.tvOwnRing().onFocusChanged { focused = it.isFocused }
        .tvFlat({ focused }, corner)
        .then(if (onLongClick != null) Modifier.holdOk({ focused }, onLongClick, onClick) else Modifier)
        .combinedClickable(source, indication = null, role = Role.Button, onLongClick = onLongClick, onClick = onClick)
}

/** Draws what follows highlighted while [on]: for controls that keep track of their own focus. */
@Composable
internal fun Modifier.tvFlat(on: () -> Boolean, corner: Dp = dev.arrhub.tv.TvCorner): Modifier {
    val fill = dev.arrhub.tv.tvHighlight(MaterialTheme.colorScheme)
    val rings = dev.arrhub.tv.LocalTvRingCount.current
    val self = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    return this.onPlaced { self[0] = it }.drawWithContent {
        if (!on()) { drawContent(); return@drawWithContent }
        val item = dev.arrhub.tv.flatShape(androidx.compose.ui.geometry.Rect(Offset.Zero, size), corner.toPx())
        with(dev.arrhub.tv.Highlight) { draw(item, fill, rings, self[0]) }
    }
}

/** Compose only knows a long press by touch: this tells a held OK button from a short press. */
@Composable
private fun Modifier.holdOk(focused: () -> Boolean, onHold: () -> Unit, onPress: () -> Unit): Modifier {
    val hold by androidx.compose.runtime.rememberUpdatedState(onHold)
    val press by androidx.compose.runtime.rememberUpdatedState(onPress)
    val state = remember { booleanArrayOf(false, false) } // down here, already handled as held
    return onPreviewKeyEvent { e ->
        val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
        if (!ok || !focused()) return@onPreviewKeyEvent false
        if (e.type == KeyEventType.KeyDown) {
            if (e.nativeKeyEvent.repeatCount == 0) { state[0] = true; state[1] = false }
            else if (state[0] && !state[1]) { state[1] = true; hold() }
        } else if (e.type == KeyEventType.KeyUp) {
            if (state[0] && !state[1]) press()
            state[0] = false
        }
        true
    }
}

/**
 * The one shape of every question and choice on a phone: a sheet of dark glass from the bottom, with its title, what
 * there is to say or choose, and its buttons under that. Swipe it down, tap outside or press Back to close it. On a TV
 * it is a panel along the right edge. [foot] holds the buttons, side by side; they stay in place when the rest scrolls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    sub: String? = null,
    picture: Any? = null,
    foot: (@Composable (SheetScope) -> Unit)? = null,
    tvWidth: Dp = 410.dp,
    content: @Composable ColumnScope.(SheetScope) -> Unit,
) {
    if (LocalIsTv.current) {
        TvSidePanel(onDismiss, title, trailing, sub, picture, tvWidth, foot, content)
        return
    }
    val cs = MaterialTheme.colorScheme
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val sheet = remember(state) {
        SheetScope { then -> scope.launch { runCatching { state.hide() } }.invokeOnCompletion { onDismiss(); then() } }
    }
    val page = rememberSoftPage()
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = state, sheetMaxWidth = 560.dp, shape = SheetShape,
        containerColor = Color.Transparent, contentColor = cs.onSurface, tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = 0.55f), dragHandle = null,
        contentWindowInsets = { androidx.compose.foundation.layout.WindowInsets(0) },
    ) {
        SheetBody(title, trailing, sub, picture, Modifier.sheetGround(SheetShape, page), if (foot != null) ({ foot(sheet) }) else null) { content(sheet) }
    }
}

internal val SheetShape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)

/** What is in a sheet: the title (with a small poster beside it when there is one), the content, the buttons. */
@Composable
internal fun SheetBody(
    title: String?, trailing: (@Composable () -> Unit)?, sub: String?, picture: Any?, modifier: Modifier,
    foot: (@Composable () -> Unit)?, content: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 24.dp)
            .navigationBarsPadding().imePadding().padding(bottom = 14.dp),
    ) {
        if (title != null) Row(Modifier.fillMaxWidth().padding(bottom = if (picture != null) 14.dp else if (sub != null) 8.dp else 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (picture != null) coil3.compose.AsyncImage(picture, null, Modifier.size(54.dp, 81.dp).clip(RoundedCornerShape(10.dp)).background(cs.surfaceVariant), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (picture != null) 4.dp else 2.dp)) {
                SlimText(title, 23.sp, FontWeight.Medium, modifier = Modifier.fitWidth(0.62f, orWrap = true), maxLines = 2)
                if (sub != null) SlimText(sub, 15.sp, FontWeight.Normal, cs.soft, fit = true)
            }
            trailing?.invoke()
        }
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()), content = content)
        if (foot != null) ButtonRow(Modifier.fillMaxWidth().padding(top = 16.dp), gap = 10.dp) { foot() }
    }
}

/** The text of a sheet or a page. */
@Composable
fun Prose(text: String, modifier: Modifier = Modifier, size: TextUnit = 16.5.sp, color: Color = MaterialTheme.colorScheme.subText, align: androidx.compose.ui.text.style.TextAlign? = null, maxLines: Int = Int.MAX_VALUE) =
    Text(text, maxLines = maxLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = if (LocalSheetStart.current != null) modifier.padding(horizontal = 14.dp) else modifier, color = color, textAlign = align, style = MaterialTheme.typography.bodyLarge.copy(fontSize = size, lineHeight = size * 1.5f))

/** The heading of a group inside sheets and pages. */
@Composable
fun SlimHeading(text: String, modifier: Modifier = Modifier, top: Dp = 14.dp, bottom: Dp = 6.dp) =
    SectionLabel(text, modifier.padding(top = top, bottom = bottom))

/**
 * One row of a list: an optional glyph or [picture], the title (with a grey line under it), then a value, a small arrow
 * or anything else. No lines between rows. [selected] fills it white: the current choice of a short list.
 */
@Composable
fun SlimRow(
    title: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    glyph: ImageVector? = null,
    glyphColor: Color = Color.Unspecified,
    sub: String? = null,
    subColor: Color = Color.Unspecified,
    value: String? = null,
    height: Dp = 0.dp,
    divider: Boolean = true,
    enabled: Boolean = true,
    /** The arrow at the end: on for rows that open something. */
    chevron: Boolean = false,
    selected: Boolean = false,
    /** Room beside the words, for a list whose current row is filled. */
    inset: Dp = 0.dp,
    picture: (@Composable () -> Unit)? = null, tvHeight: Dp = 0.dp,
    size: TextUnit = 17.sp,
    subSize: TextUnit = 14.5.sp,
    /** TV: the name a little heavier, for a list to pick from. */
    strong: Boolean = false,
    tvSize: TextUnit = 18.sp,
    trailing: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    if (LocalIsTv.current) {
        Row(
            modifier.fillMaxWidth().heightIn(min = if (tvHeight > 0.dp) tvHeight else if (picture != null) 88.dp else if (height > 0.dp) height else if (sub != null) 66.dp else 52.dp)
                .let { if (onClick != null && enabled) it.tvRowTap(onClick = onClick) else it }.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (picture != null) Box(Modifier.tvPicture(9.dp)) { picture() }
            else if (glyph != null) Icon(glyph, null, Modifier.size(22.dp), tint = if (glyphColor == Color.Unspecified) cs.onSurface else glyphColor)
            Column(Modifier.weight(1f).padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SlimText(title, tvSize, if (strong || sub != null || picture != null) FontWeight.Medium else FontWeight.Normal, if (enabled) Color.Unspecified else cs.onSurfaceVariant, fit = true)
                if (sub != null) SlimText(sub, 15.sp, FontWeight.Normal, if (subColor == Color.Unspecified) cs.onSurfaceVariant else subColor, Modifier.fitWidth(0.72f, orWrap = true), maxLines = 2)
            }
            if (value != null) SlimText(value, 15.5.sp, FontWeight.Normal, cs.onSurfaceVariant, Modifier.widthIn(max = 230.dp), fit = true)
            if (trailing != null) trailing()
            if (chevron) Icon(Glyph.ChevronRight, null, Modifier.size(16.dp), tint = cs.faint)
        }
        return
    }
    // On a small screen or with large text the name of the setting gets most of the row.
    val tight = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp / it.fontScale } < 300
    val ink = if (selected) onColorFor(LocalAccent.current) else if (enabled) cs.onSurface else cs.onSurfaceVariant
    val quiet = if (selected) ink.copy(alpha = 0.72f) else cs.onSurfaceVariant
    val shape = RoundedCornerShape(14.dp)
    val tap = if (onClick != null && enabled) Modifier.clickable(role = Role.Button, onClick = onClick) else null
    Row(
        modifier.fillMaxWidth().heightIn(min = if (height > 0.dp) height else if (sub != null) 62.dp else 50.dp)
            .let { if (selected) it.clip(shape).background(LocalAccent.current).then(tap ?: Modifier) else if (tap == null) it else if (inset > 0.dp) it.clip(shape).then(tap) else it.softTap(tap) }
            .padding(horizontal = if (selected && inset == 0.dp) 14.dp else inset),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (picture != null) picture()
        else if (glyph != null) Icon(glyph, null, Modifier.size(22.dp), tint = if (glyphColor == Color.Unspecified) ink else glyphColor)
        Column(Modifier.weight(1f).padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SlimText(title, size, if (selected && sub == null) FontWeight.SemiBold else if (sub != null || picture != null) FontWeight.Medium else FontWeight.Normal, ink, fit = true)
            if (sub != null) SlimText(sub, subSize, FontWeight.Normal, if (subColor == Color.Unspecified) quiet else subColor, Modifier.fitWidth(0.72f, orWrap = true), maxLines = 2)
        }
        if (value != null) SlimText(value, 15.sp, FontWeight.Normal, quiet, Modifier.widthIn(max = if (tight) 96.dp else 200.dp), fit = true)
        if (trailing != null) trailing()
        if (chevron) Icon(Glyph.ChevronRight, null, Modifier.size(16.dp), tint = if (selected) quiet else cs.faint)
    }
}

/** A [SlimRow] that is a switch: the whole row flips it. */
@Composable
fun SlimSwitchRow(
    title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
    glyph: ImageVector? = null, glyphColor: Color = Color.Unspecified, sub: String? = null,
    height: Dp = 0.dp, divider: Boolean = true, enabled: Boolean = true, inset: Dp = 0.dp, size: TextUnit = 17.sp, value: String? = null, tvSize: TextUnit = 18.sp,
) = SlimRow(
    title, onClick = { onChange(!checked) }, inset = inset, size = size, value = value, tvSize = tvSize, glyph = glyph, glyphColor = glyphColor, sub = sub, height = height, divider = divider, enabled = enabled,
    // TalkBack reads the row as one switch.
    modifier = modifier.semantics(mergeDescendants = true) {
        this[androidx.compose.ui.semantics.SemanticsProperties.ToggleableState] = androidx.compose.ui.state.ToggleableState(checked)
    },
    trailing = { AppSwitch(checked, null, enabled = enabled) },
)

/** A number between a minus and a plus: "− 10 s +". */
@Composable
fun Stepper(value: String, onLess: () -> Unit, onMore: () -> Unit, less: Boolean = true, more: Boolean = true, what: String = "") = Row(verticalAlignment = Alignment.CenterVertically) {
    val cs = MaterialTheme.colorScheme
    @Composable fun key(glyph: ImageVector, name: String, on: Boolean, press: () -> Unit) = Box(
        Modifier.size(44.dp, 40.dp).graphicsLayer { alpha = if (on) 1f else 0.4f }.glass(RoundedCornerShape(12.dp)).clickable(enabled = on, role = Role.Button, onClick = press)
            .semantics { contentDescription = "$what $name" },
        contentAlignment = Alignment.Center,
    ) { Icon(glyph, null, Modifier.size(18.dp), tint = cs.onSurface) }
    key(Glyph.Minus, "less", less, onLess)
    Box(Modifier.widthIn(min = 56.dp), contentAlignment = Alignment.Center) { SlimText(value, 16.5.sp, FontWeight.Medium) }
    key(Glyph.Plus, "more", more, onMore)
}

/** A short list to pick one from: the current one is white with a tick. */
@Composable
fun PickSheet(title: String, options: List<String>, selected: Int, onDismiss: () -> Unit, details: List<String?> = emptyList(), note: String? = null, onPick: (Int) -> Unit) =
    AppSheet(onDismiss, title, foot = if (LocalIsTv.current) null else ({ sheet -> SideButton("Cancel", { sheet.close {} }) })) { sheet ->
        PickRows(options, selected, details, if (LocalIsTv.current) sheet.start else null, if (LocalIsTv.current && options.size < 9 && details.none { it != null }) 54.dp else 0.dp) { i -> sheet.close { onPick(i) } }
        if (note != null) Prose(note, Modifier.padding(top = 10.dp), 15.sp)
    }

/** The rows of a choice: white with a tick is the current one (on a TV, where white is the remote, only the tick). */
@Composable
fun PickRows(options: List<String>, selected: Int, details: List<String?> = emptyList(), start: androidx.compose.ui.focus.FocusRequester? = null, height: Dp = 0.dp, onPick: (Int) -> Unit) {
    val tv = LocalIsTv.current
    options.forEachIndexed { i, o ->
        val sub = details.getOrNull(i)
        SlimRow(
            o, onClick = { onPick(i) }, modifier = (if (i == selected && start != null) Modifier.focusRequester(start) else Modifier).semantics { this.selected = i == selected },
            sub = sub, height = if (height > 0.dp) height else if (sub != null) 60.dp else 48.dp, divider = false, inset = 14.dp, selected = i == selected && !tv, strong = true,
            trailing = { if (i == selected) Icon(Glyph.Check, "Selected", Modifier.size(20.dp), tint = if (tv) MaterialTheme.colorScheme.onSurface else onColorFor(LocalAccent.current)) },
        )
    }
}

/** The button that opens a list, with a down arrow: "All movies". */
@Composable
fun DropPill(label: String, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, fontSize: TextUnit = 15.sp) =
    ActionButton(label, null, onClick, modifier.semantics { contentDescription = description }, after = Glyph.ChevronDown, pad = 11.dp)

/** The corner of the small buttons (the big ones have 16). */
val ButtonCorner = 13.dp

/**
 * The small button: glass, an icon and a word, 42 high. The one for headers and for the end of a row. [primary] makes it
 * white; [danger] is only for a TV, where the words turn red.
 */
@Composable
fun ActionButton(
    label: String, icon: ImageVector? = null, onClick: () -> Unit, modifier: Modifier = Modifier,
    primary: Boolean = false, enabled: Boolean = true, danger: Boolean = false, after: ImageVector? = null, pad: Dp = 14.dp, height: Dp = 42.dp,
) {
    if (LocalIsTv.current) {
        dev.arrhub.tv.ui.TvButton(label, onClick, modifier, icon = icon, enabled = enabled, after = after)
        return
    }
    GlassButton(label, onClick, modifier, icon, primary, enabled, height, ButtonCorner, 15.sp, 17.dp, 7.dp, pad, after)
}

/** White or glass, an icon and a word on one line. Every phone button is this one, in one of two sizes. */
@Composable
internal fun GlassButton(
    label: String, onClick: () -> Unit, modifier: Modifier, icon: ImageVector?, white: Boolean, enabled: Boolean,
    height: Dp, corner: Dp, fontSize: TextUnit, iconSize: Dp, gap: Dp, pad: Dp, after: ImageVector? = null,
) {
    val cs = MaterialTheme.colorScheme
    val fill = LocalAccent.current.let { if (it == Color.White && cs.background.luminance() > 0.5f) cs.primary else it }
    val shape = RoundedCornerShape(corner)
    // On a TV white is the remote, and the word gets bolder with it.
    val tv = LocalIsTv.current
    var on by remember { androidx.compose.runtime.mutableStateOf(false) }
    Row(
        modifier.height(height).graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .then(if (white) Modifier.clip(shape).background(fill) else Modifier.glass(shape))
            .then(if (tv && enabled) Modifier.onFocusChanged { on = it.isFocused }.tvRowTap(corner, onClick = onClick) else Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick))
            .padding(horizontal = pad),
        horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        val ink = if (white) onColorFor(fill) else cs.onSurface
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides ink) {
            if (icon != null) Icon(icon, null, Modifier.size(iconSize))
            if (tv && label.isNotEmpty()) dev.arrhub.tv.ui.SteadyLabel(label, fontSize, on, modifier = Modifier.weight(1f, fill = false))
            else if (label.isNotEmpty()) ButtonLabel(label, Modifier.weight(1f, fill = false), style = slimLabel(fontSize, if (white) FontWeight.SemiBold else FontWeight.Medium))
            if (after != null) Icon(after, null, Modifier.size(15.dp))
        }
    }
}

/** One of a few choices: white when chosen; on a TV, where white means the remote, a lighter grey and a tick. */
@Composable
fun SlimChip(label: String, selected: Boolean, onClick: () -> Unit) {
    if (!LocalIsTv.current) { ActionButton(label, null, onClick, Modifier.semantics { this.selected = selected }, primary = selected); return }
    ActionButton(label, if (selected) Glyph.Check else null, onClick, Modifier.semantics { this.selected = selected })
}

/** The main action of a page or a question: white, 54 high (58 for Play). Grey on a TV, where white is the remote. */
@Composable
fun MainButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, iconSize: Dp = 20.dp, enabled: Boolean = true, height: Dp = 54.dp) =
    if (LocalIsTv.current) dev.arrhub.tv.ui.TvButton(label, onClick, modifier, icon, height = 54.dp, enabled = enabled)
    else GlassButton(label, onClick, modifier, icon, true, enabled, height, 16.dp, if (height > 56.dp) 18.sp else 16.5.sp, iconSize, 10.dp, 12.dp)

/** The glass button beside or under the main one, as high as it. */
@Composable
fun SideButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, height: Dp = 54.dp) =
    if (LocalIsTv.current) dev.arrhub.tv.ui.TvButton(label, onClick, modifier, icon, height = 54.dp, enabled = enabled)
    else GlassButton(label, onClick, modifier, icon, false, enabled, height, 16.dp, if (height < 54.dp) 15.5.sp else 16.5.sp, 20.dp, if (height < 54.dp) 7.dp else 8.dp, if (height < 54.dp) 6.dp else 10.dp)

/** One action of a [GlassPanel]: an icon over its word. */
class PanelItem(val label: String, val icon: ImageVector, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * Actions that belong together share one sheet of glass, without boxes inside: "Manage" on a title's page. [columns]
 * across; a last line that isn't full keeps the same width per action.
 */
@Composable
fun GlassPanel(items: List<PanelItem>, modifier: Modifier = Modifier, columns: Int = 4, cell: Dp = 62.dp, plain: Boolean = false, pad: Dp = 6.dp, icon: Dp = 23.dp, fontSize: TextUnit = 13.5.sp) {
    val shape = RoundedCornerShape(20.dp)
    Column(modifier.fillMaxWidth().then(if (plain) Modifier else Modifier.glass(shape).padding(pad))) {
        CapText(1.18f) { items.chunked(columns).forEach { line ->
            Row(Modifier.fillMaxWidth()) {
                line.forEach { PanelCell(it, Modifier.weight(1f), cell, icon, fontSize) }
                repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
            }
        } }
    }
}

@Composable
fun PanelCell(item: PanelItem, modifier: Modifier = Modifier, height: Dp = 62.dp, icon: Dp = 23.dp, fontSize: TextUnit = 13.5.sp) = Column(
    modifier.height(height).graphicsLayer { alpha = if (item.enabled) 1f else 0.4f }.clip(RoundedCornerShape(14.dp))
        .then(if (LocalIsTv.current && item.enabled) Modifier.tvRowTap(onClick = item.onClick) else Modifier.clickable(enabled = item.enabled, role = Role.Button, onClick = item.onClick)).padding(horizontal = 2.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterVertically),
) {
    Icon(item.icon, null, Modifier.size(icon))
    ButtonLabel(item.label, style = slimLabel(fontSize, FontWeight.Medium))
}

/** On a TV a panel beside the page it belongs to. A page inside Settings, Activity or a title: a worded Back button, the title under it, and buttons that stay at the bottom. */
@Composable
fun SlimPage(
    title: String, onBack: () -> Unit, back: String = "Back", sub: String? = null, modifier: Modifier = Modifier, scroll: Boolean = true,
    action: (@Composable () -> Unit)? = null, foot: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit,
) = if (LocalIsTv.current) AppSheet(onBack, title, action, sub, foot = foot?.let { f -> { _ -> f() } }) { content() } else Column(modifier.fillMaxSize()) {
    WithoutBar()
    ScreenHeader(title, onBack, back, sub) { action?.invoke() }
    Column(
        Modifier.weight(1f).fillMaxWidth().readableWidth().then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = if (!scroll) 0.dp else if (foot == null) 20.dp + LocalNavSpace.current else 12.dp),
        content = content,
    )
    if (foot != null) ButtonRow(Modifier.readableWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp + LocalNavSpace.current).then(if (LocalNavSpace.current == 0.dp) Modifier.navigationBarsPadding() else Modifier).imePadding(), gap = 10.dp) { foot() }
}

/** A page opened from another one has the screen to itself: while this is shown the bottom bar is gone. */
@Composable
fun WithoutBar() {
    val pages = LocalPages.current ?: return
    androidx.compose.runtime.DisposableEffect(pages) { pages.intValue++; onDispose { pages.intValue-- } }
}

val LocalPages = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.MutableIntState?> { null }

/** What the bottom bar covers of the page under it, for the end of anything that scrolls. 0 where there is no bar. */
val LocalNavSpace = androidx.compose.runtime.compositionLocalOf { 0.dp }

@Composable
private fun slimLabel(size: TextUnit, weight: FontWeight) = MaterialTheme.typography.labelLarge.copy(fontSize = size, fontWeight = weight)

/** A field with a search glyph, for filtering what is on screen. */
@Composable
fun SlimFilterField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) =
    BarSearchField(value, onValueChange, modifier, placeholder, height = 52.dp)

/** A 4 dp progress line in the accent. */
@Composable
fun SlimBar(progress: Float, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    val shape = RoundedCornerShape(2.dp)
    Box(modifier.fillMaxWidth().height(height).background(if (MaterialTheme.colorScheme.background.luminance() < 0.5f) Color(0x4DFFFFFF) else MaterialTheme.colorScheme.outlineVariant, shape)) {
        Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(height).background(LocalAccent.current, shape))
    }
}

/** Status line with a dot in front: "On disk · 1h 26m left". */
@Composable
fun DotLine(text: String, dot: Color, modifier: Modifier = Modifier) = Row(
    modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    Box(Modifier.size(8.dp).background(dot, CircleShape))
    SlimText(text, 15.5.sp, FontWeight.Medium, fit = true)
}

/** The parrot, in the pose that goes with what the page says ([pose] is one of the parrot_ drawings). Smaller on a phone held sideways. */
@Composable
fun Parrot(pose: Int, modifier: Modifier = Modifier) {
    val small = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
    androidx.compose.foundation.Image(
        androidx.compose.ui.res.painterResource(pose), null,
        modifier.height(if (LocalIsTv.current) 196.dp else if (small) 104.dp else 163.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit,
    )
}

/** A page that says what is wrong or empty and what to do: the parrot or a glyph, a title, one or two lines if they are needed, then the buttons side by side. */
@Composable
fun MessagePage(title: String, text: String = "", modifier: Modifier = Modifier, glyph: ImageVector? = null, scroll: Boolean = true, parrot: Int? = null, buttons: (@Composable () -> Unit)? = null) = Column(
    modifier.fillMaxWidth().then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(horizontal = 20.dp, vertical = 24.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
) {
    val tv = LocalIsTv.current
    if (parrot != null) Parrot(parrot, Modifier.padding(bottom = if (tv) 16.dp else 20.dp))
    else if (glyph != null) Icon(glyph, null, Modifier.padding(bottom = 18.dp).size(if (tv) 60.dp else 54.dp))
    SlimText(title, if (tv) 30.sp else 24.sp, if (tv) FontWeight.Normal else FontWeight.Medium, fit = true)
    if (text.isBlank()) Spacer(Modifier.height(22.dp))
    else Prose(text, Modifier.widthIn(max = if (tv) 620.dp else 300.dp).padding(top = 8.dp, bottom = 24.dp), if (tv) 18.sp else 16.5.sp, align = androidx.compose.ui.text.style.TextAlign.Center)
    if (buttons != null) { if (tv) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { buttons() } else ButtonRow(Modifier.widthIn(max = 420.dp).fillMaxWidth(), gap = 10.dp, alone = 200.dp) { buttons() } }
}
