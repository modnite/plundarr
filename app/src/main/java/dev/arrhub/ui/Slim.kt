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
import dev.arrhub.tv.tvOwnRing
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
    style = MaterialTheme.typography.bodyLarge.copy(fontSize = size, fontWeight = weight, lineHeight = size * 1.25f, letterSpacing = 0.sp),
    color = color,
)

/** Handed to a sheet's content: [close] slides the sheet away, then runs what was picked. */
class SheetScope internal constructor(val close: (then: () -> Unit) -> Unit) {
    /** TV: put this on the row the remote should start on; without it the first row takes focus. */
    val start = androidx.compose.ui.focus.FocusRequester()
}

/** True inside a TV side panel, whose rows need no lines between them. */
private val LocalInPanel = androidx.compose.runtime.staticCompositionLocalOf { false }

/**
 * The TV's version of a sheet: a panel along the right edge over the dimmed page (440 px of the 1280 px
 * mockup). Back closes it. The remote starts on the current choice, or on the first row.
 */
@Composable
private fun TvSidePanel(onDismiss: () -> Unit, title: String?, trailing: (@Composable () -> Unit)?, content: @Composable ColumnScope.(SheetScope) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val sheet = remember { SheetScope { then -> onDismiss(); then() } }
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
        Row(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), horizontalArrangement = Arrangement.End) {
            Row(Modifier.width(344.dp).fillMaxHeight().background(cs.surfaceContainer)) {
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides cs.onSurface, LocalInPanel provides true) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, top = 30.dp, bottom = 27.dp).focusRequester(group).focusGroup()) {
                        if (title != null) Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 10.dp).heightIn(min = 33.dp), verticalAlignment = Alignment.CenterVertically) {
                            SlimText(title, 23.sp, FontWeight.Bold, modifier = Modifier.weight(1f))
                            trailing?.invoke()
                        }
                        content(sheet)
                    }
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
 * A sheet from the bottom: page-coloured, 24 dp top corners, a hairline on top and a small handle. Swipe it
 * down, tap outside or press Back to close it. On a TV it is a panel along the right edge.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.(SheetScope) -> Unit,
) {
    if (LocalIsTv.current) { TvSidePanel(onDismiss, title, trailing, content); return }
    val cs = MaterialTheme.colorScheme
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val sheet = remember(state) {
        SheetScope { then -> scope.launch { runCatching { state.hide() } }.invokeOnCompletion { onDismiss(); then() } }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = state, sheetMaxWidth = 560.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = cs.background, contentColor = cs.onSurface, tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = 0.6f), dragHandle = null,
    ) {
        Column(
            Modifier.fillMaxWidth()
                // The hairline follows the rounded top; the sides fall outside the sheet.
                .drawWithContent {
                    drawContent()
                    val w = 1.dp.toPx()
                    drawRoundRect(
                        cs.outlineVariant, topLeft = Offset(-w / 2, w / 2), size = Size(size.width + w, size.height + 80.dp.toPx()),
                        cornerRadius = CornerRadius(24.dp.toPx()), style = Stroke(w),
                    )
                }
                .padding(top = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(36.dp, 4.dp).background(cs.outlineVariant, RoundedCornerShape(2.dp)))
            Spacer(Modifier.height(12.dp))
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
                if (title != null) Row(Modifier.fillMaxWidth().heightIn(min = if (trailing != null) 40.dp else 36.dp), verticalAlignment = Alignment.CenterVertically) {
                    SlimText(title, 20.sp, FontWeight.Bold, modifier = Modifier.weight(1f), fit = true)
                    trailing?.invoke()
                }
                content(sheet)
            }
        }
    }
}

/** Small grey heading inside sheets and pages (14 semibold). */
@Composable
fun SlimHeading(text: String, modifier: Modifier = Modifier, top: Dp = 18.dp, bottom: Dp = 10.dp) =
    SectionLabel(text, modifier.padding(top = top, bottom = bottom))

/**
 * One row: an optional 40 dp soft tile with a glyph, the title (with a grey line under it), then a value, a
 * chevron or anything else. A hairline under it unless it is the last one.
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
    height: Dp = 64.dp,
    divider: Boolean = true,
    enabled: Boolean = true,
    /** The arrow at the end: on for rows that open something. */
    chevron: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    if (LocalIsTv.current) {
        // The TV mockup's row: a plain glyph and larger text; a line under it on pages, none in the side panel.
        Column(modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = (if (height >= 64.dp) 50.dp else 44.dp))
                    .let { if (onClick != null && enabled) it.tvRowTap(onClick = onClick) else it }.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (glyph != null) Icon(glyph, null, Modifier.size(18.dp), tint = if (glyphColor == Color.Unspecified) cs.onSurfaceVariant else glyphColor)
                Column(Modifier.weight(1f).padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SlimText(title, 16.sp, FontWeight.SemiBold, if (enabled) Color.Unspecified else cs.onSurfaceVariant, fit = true)
                    if (sub != null) SlimText(sub, 13.sp, FontWeight.Medium, if (subColor == Color.Unspecified) cs.onSurfaceVariant else subColor, Modifier.fitWidth(0.68f, orWrap = true), maxLines = 2)
                }
                if (value != null) SlimText(value, 14.sp, FontWeight.Medium, cs.onSurfaceVariant, Modifier.widthIn(max = 190.dp), fit = true)
                if (trailing != null) trailing()
                if (chevron) Icon(Glyph.ChevronRight, null, Modifier.size(15.dp), tint = cs.onSurfaceVariant)
            }
            if (divider && !LocalInPanel.current) HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
        }
        return
    }
    // On a small screen or with large text the name of the setting gets most of the row.
    val tight = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp / it.fontScale } < 300
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = height - if (divider) 1.dp else 0.dp)
                .let { if (onClick != null && enabled) it.softTap(Modifier.clickable(role = Role.Button, onClick = onClick)) else it },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (glyph != null) Box(
                Modifier.size(40.dp).background(cs.surfaceContainer, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center,
            ) { Icon(glyph, null, Modifier.size(22.dp), tint = if (glyphColor == Color.Unspecified) cs.onSurface else glyphColor) }
            Column(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                SlimText(title, 16.sp, FontWeight.SemiBold, if (enabled) Color.Unspecified else cs.onSurfaceVariant, fit = true)
                if (sub != null) SlimText(sub, 13.sp, FontWeight.Medium, if (subColor == Color.Unspecified) cs.onSurfaceVariant else subColor, Modifier.fitWidth(0.68f, orWrap = true), maxLines = 2)
            }
            if (value != null) SlimText(value, 14.sp, FontWeight.SemiBold, cs.onSurfaceVariant, Modifier.widthIn(max = if (tight) 96.dp else 170.dp), fit = true)
            if (trailing != null) trailing()
            if (chevron) Icon(Glyph.ChevronRight, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
        }
        if (divider) HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
    }
}

/** A [SlimRow] that is a switch: the whole row flips it. */
@Composable
fun SlimSwitchRow(
    title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
    glyph: ImageVector? = null, glyphColor: Color = Color.Unspecified, sub: String? = null,
    height: Dp = 64.dp, divider: Boolean = true, enabled: Boolean = true,
) = SlimRow(
    title, onClick = { onChange(!checked) }, glyph = glyph, glyphColor = glyphColor, sub = sub, height = height, divider = divider, enabled = enabled,
    // TalkBack reads the row as one switch.
    modifier = modifier.semantics(mergeDescendants = true) {
        this[androidx.compose.ui.semantics.SemanticsProperties.ToggleableState] = androidx.compose.ui.state.ToggleableState(checked)
    },
    trailing = { AppSwitch(checked, null, enabled = enabled) },
)

/** A short list to pick one from: a tick on the current one. */
@Composable
fun PickSheet(title: String, options: List<String>, selected: Int, onDismiss: () -> Unit, details: List<String?> = emptyList(), onPick: (Int) -> Unit) =
    AppSheet(onDismiss, title) { sheet ->
        Spacer(Modifier.height(4.dp))
        options.forEachIndexed { i, o ->
            SlimRow(
                o, onClick = { sheet.close { onPick(i) } }, modifier = if (i == selected) Modifier.focusRequester(sheet.start) else Modifier, sub = details.getOrNull(i), height = if (details.getOrNull(i) != null) 60.dp else 52.dp,
                divider = i != options.lastIndex,
                trailing = { if (i == selected) Icon(Glyph.Check, "Selected", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary) },
            )
        }
    }

/** The button that opens a list, with a down arrow: "All movies". */
@Composable
fun DropPill(label: String, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, fontSize: TextUnit = 14.sp) {
    Row(
        modifier.height(40.dp).clip(RoundedCornerShape(ButtonCorner)).background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description }
            .padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SlimText(label, fontSize, FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false), fit = true)
        Icon(Glyph.ChevronDown, null, Modifier.size(16.dp))
    }
}

/** The corner of the small buttons (the big ones on a title's page have 12). */
val ButtonCorner = 10.dp

/**
 * A plain button with an optional icon: a filled rectangle, no outline. The one to use for anything you can press on a
 * page or in a row of actions, on the phone and the TV. [danger] makes the words red, for something that deletes.
 */
@Composable
fun ActionButton(
    label: String, icon: ImageVector? = null, onClick: () -> Unit, modifier: Modifier = Modifier,
    primary: Boolean = false, enabled: Boolean = true, danger: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    if (LocalIsTv.current) {
        dev.arrhub.tv.ui.TvButton(label, onClick, modifier, icon = icon, color = if (danger) cs.error else null, primary = primary, enabled = enabled)
        return
    }
    OutlineSlim(
        label, onClick, modifier, enabled, height = 40.dp, corner = ButtonCorner, fontSize = 14.sp, pad = 14.dp, icon = icon,
        fill = if (primary) LocalAccent.current else cs.surfaceVariant, ink = if (danger) cs.error else if (primary) onColorFor(LocalAccent.current) else cs.onSurface,
    )
}

/** One of a few choices: filled white when chosen; on a TV, where white means the remote, a lighter grey and a tick. */
@Composable
fun SlimChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val tv = LocalIsTv.current
    Surface(
        onClick = onClick, shape = RoundedCornerShape(ButtonCorner), color = if (!selected) cs.surfaceVariant else if (tv) cs.surfaceContainerHighest else cs.onSurface,
        contentColor = if (selected && !tv) cs.surface else cs.onSurface,
        modifier = Modifier.height(40.dp).semantics { this.selected = selected },
    ) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (selected && tv) Icon(Glyph.Check, null, Modifier.size(16.dp))
            SlimText(label, 14.sp, if (selected) FontWeight.Bold else FontWeight.Medium, fit = true)
        }
    }
}

/** The light button (light on dark, dark on light): "Upgrade all", "Manual import". Grey like the others on a TV. */
@Composable
fun InvertedButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, height: Dp = 44.dp, corner: Dp = 12.dp, fontSize: TextUnit = 14.sp, pad: Dp = 16.dp) {
    val cs = MaterialTheme.colorScheme
    val tv = LocalIsTv.current
    val alpha = if (enabled) 1f else 0.4f
    Surface(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(if (tv) ButtonCorner else corner), modifier = modifier.height(height),
        color = if (tv) cs.surfaceVariant.copy(alpha = alpha) else cs.onSurface.copy(alpha = alpha), contentColor = if (tv) cs.onSurface.copy(alpha = alpha) else cs.surface,
    ) { Box(Modifier.padding(horizontal = pad), contentAlignment = Alignment.Center) { ButtonLabel(label, style = slimLabel(fontSize, FontWeight.Bold)) } }
}

/** The grey partner of [InvertedButton]: filled, no outline. */
@Composable
fun OutlineSlim(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, height: Dp = 44.dp, corner: Dp = 12.dp, fontSize: TextUnit = 14.sp, pad: Dp = 14.dp, icon: ImageVector? = null,
    fill: Color = MaterialTheme.colorScheme.surfaceVariant, ink: Color = MaterialTheme.colorScheme.onSurface,
) {
    val alpha = if (enabled) 1f else 0.4f
    Surface(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(if (LocalIsTv.current) ButtonCorner else corner), modifier = modifier.height(height),
        color = fill.copy(alpha = fill.alpha * alpha), contentColor = ink.copy(alpha = alpha),
    ) {
        Row(Modifier.padding(horizontal = pad), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.size(if (height >= 52.dp) 20.dp else 18.dp))
            if (label.isNotEmpty()) ButtonLabel(label, style = slimLabel(fontSize, FontWeight.SemiBold))
        }
    }
}

/** The page's main button: the accent (white unless you picked a colour), 52 high. Grey on a TV, where white is the remote. */
@Composable
fun MainButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, iconSize: Dp = 18.dp, enabled: Boolean = true) {
    val tv = LocalIsTv.current
    val fill = if (tv) MaterialTheme.colorScheme.surfaceVariant else LocalAccent.current
    val ink = if (tv) MaterialTheme.colorScheme.onSurface else onColorFor(fill)
    Surface(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(if (tv) ButtonCorner else 12.dp), modifier = modifier.height(52.dp),
        color = if (enabled) fill else fill.copy(alpha = 0.4f), contentColor = ink,
    ) {
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.size(iconSize))
            ButtonLabel(label, style = slimLabel(16.sp, FontWeight.Bold))
        }
    }
}

/** The grey button beside the main one, as high as it. */
@Composable
fun SideButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true) =
    OutlineSlim(label, onClick, modifier, enabled, height = 52.dp, fontSize = 15.sp, icon = icon)

@Composable
private fun slimLabel(size: TextUnit, weight: FontWeight) = MaterialTheme.typography.labelLarge.copy(fontSize = size, fontWeight = weight)

/** A 48 dp soft field with a search glyph, for filtering what is on screen. */
@Composable
fun SlimFilterField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, color = cs.onSurface)
    BasicTextField(
        value, onValueChange, singleLine = true, textStyle = style, cursorBrush = SolidColor(cs.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        modifier = modifier.fillMaxWidth().semantics { contentDescription = placeholder },
        decorationBox = { inner ->
            Row(
                Modifier.fillMaxWidth().height(48.dp).background(cs.surfaceContainer, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Glyph.Search, null, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(placeholder, style = style, color = cs.onSurfaceVariant, maxLines = 1)
                    inner()
                }
                if (value.isNotEmpty()) PlainIconButton(Glyph.Close, "Clear", { onValueChange("") }, tint = cs.onSurfaceVariant)
            }
        },
    )
}

/** A 4 dp progress line in the accent. */
@Composable
fun SlimBar(progress: Float, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    val shape = RoundedCornerShape(2.dp)
    Box(modifier.fillMaxWidth().height(height).background(if (MaterialTheme.colorScheme.background.luminance() < 0.5f) Color(0xFF444444) else MaterialTheme.colorScheme.outlineVariant, shape)) {
        Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(height).background(LocalAccent.current, shape))
    }
}

/** Status line with a dot in front: "On disk · 1h 26m left". */
@Composable
fun DotLine(text: String, dot: Color, modifier: Modifier = Modifier) = Row(
    modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    Box(Modifier.size(8.dp).background(dot, CircleShape))
    SlimText(text, 14.sp, FontWeight.SemiBold, fit = true)
}

/** A page that says what is wrong and what to do: title, one or two lines, then the buttons. */
@Composable
fun MessagePage(title: String, text: String, modifier: Modifier = Modifier, buttons: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 24.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
) {
    Text(title, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    Text(
        text, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp), color = MaterialTheme.colorScheme.subText,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.widthIn(max = 420.dp).padding(bottom = 12.dp),
    )
    buttons()
}
