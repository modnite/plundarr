package dev.arrhub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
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
import dev.arrhub.auth.ArrService

/*
 * The phone's frame: the bottom bar (Movies, Shows, Activity, Search, Settings), headers with a worded Back button,
 * tabs and rows. No lines and no shadows.
 */

/** A 44 dp round icon button with no fill, for headers. */
@Composable
fun PlainIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Color.Unspecified) {
    Box(
        modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(24.dp), tint = if (tint == Color.Unspecified) LocalContentColor.current else tint) }
}

/** A round grey button with no outline, for the remote's playback buttons. */
@Composable
fun RoundButton(description: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 56.dp, enabled: Boolean = true, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier.size(size).alpha(if (enabled) 1f else 0.4f).clip(CircleShape).background(cs.surfaceVariant)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { CompositionLocalProvider(LocalContentColor provides cs.onSurface) { content() } }
}

/** The library's header: its name, and at the end what is shown and Select. */
@Composable
fun LibraryHeader(title: String, tools: (@Composable RowScope.() -> Unit)? = null) = CapText(1.08f) {
    Row(
    Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp).heightIn(min = 42.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    SlimText(title, if (tools == null) 30.sp else 27.sp, FontWeight.Normal, modifier = Modifier.weight(1f), fit = true)
    tools?.invoke(this)
    }
}

/**
 * Header of a screen. Where the bottom bar leads: the title with its button at the end. Any other page: a worded Back
 * button (it names where it goes), the page's own button at the end of that line, and the title under it.
 */
@Composable
fun ScreenHeader(title: String, onBack: (() -> Unit)?, back: String = "Back", sub: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp)) {
        if (onBack != null) Row(Modifier.fillMaxWidth().heightIn(min = 42.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { BackButton(back, onBack) }
            actions()
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 42.dp).padding(top = if (onBack != null) 10.dp else 0.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SlimText(title, 30.sp, FontWeight.Normal, modifier = Modifier.weight(1f), fit = true)
            if (onBack == null) actions()
        }
        if (sub != null) SlimText(sub, 15.5.sp, FontWeight.Normal, cs.onSurfaceVariant, Modifier.padding(top = 2.dp), fit = true)
    }
}

/** Goes back, and says where to. */
@Composable
fun BackButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) =
    ActionButton(label, Glyph.Back, onClick, modifier.semantics { contentDescription = if (label == "Back") label else "Back to $label" })

/** Two to four options side by side; the chosen one is white, or a lighter grey on a TV, where white means the remote. */
@Composable
fun SegmentedSwitch(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, fontSize: TextUnit = 16.sp, even: Boolean = false, start: FocusRequester? = null, height: androidx.compose.ui.unit.Dp = 46.dp) {
    val cs = MaterialTheme.colorScheme
    val tv = dev.arrhub.tv.LocalIsTv.current
    val white = if (cs.background.luminance() > 0.5f) cs.primary else LocalAccent.current
    Row(modifier.fillMaxWidth().then(Modifier.glass(RoundedCornerShape(17.dp)).padding(5.dp))) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            if (tv) {
                // White is the remote; the current one is a lighter grey with a tick.
                var focused by remember { androidx.compose.runtime.mutableStateOf(false) }
                Row(
                    Modifier.weight(1f).height(height).then(if (on && start != null) Modifier.focusRequester(start) else Modifier).semantics { this.selected = on }
                        .then(if (on) Modifier.background(cs.onSurface.copy(alpha = 0.15f), RoundedCornerShape(12.dp)) else Modifier)
                        .onFocusChanged { focused = it.isFocused }.tvRowTap(12.dp) { onSelect(i) },
                    horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (on) Icon(Glyph.Check, null, Modifier.size(16.dp), tint = cs.onSurface)
                    dev.arrhub.tv.ui.SteadyLabel(label, if (height < 46.dp) 14.5.sp else 16.5.sp, on || focused, cs.onSurface)
                }
                return@forEachIndexed
            }
            Box(
                // A long word gets more of the width, so that it isn't drawn smaller than the others.
                Modifier.weight(if (even) 1f else 1f + (label.length - 6).coerceIn(0, 12) * 0.08f).height(height).clip(RoundedCornerShape(12.dp))
                    .then(if (on) Modifier.background(white) else Modifier)
                    .clickable(role = Role.Tab) { onSelect(i) }.semantics { this.selected = on },
                contentAlignment = Alignment.Center,
            ) {
                ButtonLabel(
                    label, Modifier.padding(horizontal = 4.dp), color = if (on) onColorFor(white) else cs.onSurface,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = fontSize, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium),
                )
            }
        }
    }
}

/** Words to switch between, the open one white: the seasons of a show, the parts of Activity. Scrolls sideways when they don't fit. */
@Composable
fun TextTabs(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, size: TextUnit = 16.5.sp, gap: Dp = 24.dp) {
    val cs = MaterialTheme.colorScheme
    val state = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (selected - 1).coerceAtLeast(0))
    val tab: @Composable (Int) -> Unit = { i ->
        val on = i == selected
        Box(
            Modifier.height(36.dp).softTap(Modifier.clickable(role = Role.Tab) { onSelect(i) }, outset = 8.dp).semantics { this.selected = on },
            contentAlignment = Alignment.Center,
        ) { SlimText(options[i], size, if (on) FontWeight.SemiBold else FontWeight.Medium, if (on) cs.onSurface else cs.onSurfaceVariant, fit = true) }
    }
    // Three words always fit, a little smaller if need be; only a longer list scrolls.
    if (options.size <= 3) Row(modifier.fitWidth(0.5f), horizontalArrangement = Arrangement.spacedBy(gap)) { options.indices.forEach { tab(it) } }
    else androidx.compose.foundation.lazy.LazyRow(modifier, state, horizontalArrangement = Arrangement.spacedBy(gap)) { items(options.size) { tab(it) } }
}

/** The search field of Search and add: a grey box with the search icon, and the mic for voice search. */
@Composable
fun BarSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Search or add",
    onSearch: (() -> Unit)? = null,
    onMic: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    height: Dp = 56.dp,
) {
    val cs = MaterialTheme.colorScheme
    val ink = cs.onSurface
    val frame = Modifier.height(height).glass(RoundedCornerShape(16.dp))
    val row: @Composable (@Composable () -> Unit) -> Unit = { text ->
        Row(Modifier.fillMaxWidth().fillMaxHeight().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(dev.arrhub.ui.Glyph.Search, null, Modifier.size(21.dp), tint = ink)
            Spacer(Modifier.width(12.dp))
            Box(Modifier.weight(1f)) { text() }
            if (value.isNotEmpty()) WordButton("Clear") { onValueChange("") }
            else if (onMic != null) PlainIconButton(dev.arrhub.ui.Glyph.Mic, "Say a name", onMic, tint = ink)
            else Spacer(Modifier.width(12.dp))
        }
    }
    val textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = if (height >= 56.dp) 18.sp else 17.sp, lineHeight = 22.sp, color = cs.onSurface)
    BasicTextField(
        value = value, onValueChange = onValueChange, singleLine = true, textStyle = textStyle,
        cursorBrush = SolidColor(ink),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }),
        modifier = modifier.then(frame).semantics { contentDescription = "Search and add" }
            .let { if (focusRequester != null) it.focusRequester(focusRequester) else it },
        decorationBox = { inner ->
            row {
                if (value.isEmpty()) FittingPlaceholder(placeholder, textStyle)
                inner()
            }
        },
    )
}

/** The field's placeholder, never cut off: with big system fonts or a narrow phone it drops to "Search". */
@Composable
private fun FittingPlaceholder(text: String, style: androidx.compose.ui.text.TextStyle) {
    val short = remember(text) { androidx.compose.runtime.mutableStateOf(false) }
    Text(
        if (short.value) text.substringBefore(' ') else text, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1, softWrap = false,
        onTextLayout = { if (!short.value && it.hasVisualOverflow) short.value = true },
    )
}

/** One place in the phone's bottom bar. [badge] sits on the icon's corner. */
class BarItem(val label: String, val icon: ImageVector, val description: String = label, val badge: @Composable () -> Unit = {}, val onClick: () -> Unit)

/** A word inside a field that does something: Clear, Show, Hide. */
@Composable
fun WordButton(label: String, onClick: () -> Unit) = Box(
    Modifier.height(44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center,
) { SlimText(label, 15.5.sp, FontWeight.SemiBold, MaterialTheme.colorScheme.soft) }

/** The height of the bottom bar above the system's own. */
val PhoneBarHeight = 72.dp

/** The phone's bottom bar: every place with its name, on a fade instead of a line, so the page runs on under it. */
@Composable
fun PhoneBottomBar(items: List<BarItem>, selected: Int, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val ground = cs.background
    Row(
        modifier.fillMaxWidth()
            .drawBehind { drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(0f to ground.copy(alpha = 0f), 0.26f to ground.copy(alpha = 0.92f), 0.4f to ground, 1f to ground)) }
            .navigationBarsPadding().height(PhoneBarHeight).padding(start = 6.dp, end = 6.dp, top = 9.dp),
    ) {
        items.forEachIndexed { i, item ->
            val on = i == selected
            val ink = if (on) cs.onSurface else cs.onSurfaceVariant
            Column(
                Modifier.weight(1f).fillMaxHeight().softTap(Modifier.clickable(role = Role.Tab, onClick = item.onClick), outset = (-2).dp)
                    .semantics(mergeDescendants = true) { contentDescription = item.description; this.selected = on }.padding(top = 9.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
            ) {
                Box {
                    Icon(item.icon, null, Modifier.size(23.dp), tint = ink)
                    Box(Modifier.align(Alignment.TopEnd).offset(x = 11.dp, y = (-7).dp)) { item.badge() }
                }
                SlimText(item.label, 12.5.sp, if (on) FontWeight.SemiBold else FontWeight.Medium, ink, Modifier.padding(horizontal = 2.dp), fit = true)
            }
        }
    }
}

/** The Activity button's icon: a list with a clock. */
val ActivityIcon: ImageVector get() = dev.arrhub.ui.Glyph.Activity

/** The heading of a group: "Downloading", "This week", "Theme". */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) = SlimText(
    text, 14.5.sp, FontWeight.Medium, MaterialTheme.colorScheme.soft, modifier, fit = true,
)

/** The same row as [SlimRow], for pages that keep their own edges. */
@Composable
fun SettingsRow(
    title: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    value: String? = null,
    titleColor: Color = Color.Unspecified,
    supportingColor: Color = Color.Unspecified,
    divider: Boolean = true,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
) = SlimRow(
    title, onClick, modifier.padding(horizontal = 20.dp).let { if (onClick == null) it.tvFocusable() else it }, glyph = icon, glyphColor = titleColor, sub = supporting, subColor = supportingColor,
    value = value, divider = divider, trailing = trailing,
)

/** A button at the end of a header: "Send test". */
@Composable
fun HeaderButton(label: String, onClick: () -> Unit) = ActionButton(label, onClick = onClick)

/** A small count bubble in the accent (the Queue badge, "Queue 3"). */
@Composable
fun CountBubble(count: Int, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = 18.dp).clip(RoundedCornerShape(9.dp)).background(LocalAccent.current).padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) { Text(if (count > 99) "99+" else "$count", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = Color(0xFF0B0B10), maxLines = 1) }
}

/** Remembers an interaction source (shorthand for rows that need one). */
@Composable
internal fun rememberSource() = remember { MutableInteractionSource() }
