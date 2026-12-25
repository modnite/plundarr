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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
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
 * The phone's frame: the Movies / Shows title switch, the bottom bar (Library, Search, Activity, Settings),
 * plain headers, tabs and settings rows. Flat colours, hairlines instead of shadows.
 */

/**
 * Movies and Shows as the page title: the open one at full strength, the other dimmed. Tapping the dimmed
 * word switches. With only one server set up, just its word.
 */
@Composable
fun TitleSwitch(
    available: List<ArrService>,
    selected: ArrService,
    onSelect: (ArrService) -> Unit,
    modifier: Modifier = Modifier,
    size: TextUnit = 27.sp,
    gap: Dp = 18.dp,
) {
    val cs = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.headlineLarge.copy(fontSize = size, lineHeight = size * 1.15f, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.02f * size.value).sp)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
        val words = if (available.size > 1) available else listOf(selected)
        words.forEach { s ->
            val on = s == selected
            Text(
                s.label(), style = style, maxLines = 1, softWrap = false,
                color = if (on) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = if (on) Modifier else Modifier
                    .softTap(Modifier.clickable(role = Role.Tab, onClickLabel = "Switch to ${s.label()}") { onSelect(s) }),
            )
        }
    }
}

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

/** The library's header: Movies and Shows as the title, and a row of buttons under it (what is shown, Select). */
@Composable
fun LibraryHeader(title: @Composable () -> Unit, tools: (@Composable RowScope.() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 36.dp), contentAlignment = Alignment.CenterStart) { title() }
        if (tools != null) Row(
            Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp), content = tools,
        )
    }
}

/** Header of a screen: its title, with a back arrow in front unless the bottom bar leads here. */
@Composable
fun ScreenHeader(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = if (onBack == null) 20.dp else 12.dp, end = 12.dp, top = 12.dp).heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (onBack != null) PlainIconButton(dev.arrhub.ui.Glyph.Back, "Back", onBack)
        Text(
            title, style = if (onBack == null) MaterialTheme.typography.headlineSmall.copy(fontSize = 27.sp, lineHeight = 32.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.54).sp) else MaterialTheme.typography.headlineSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).fitWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

/** Two to four options side by side; the chosen one is white, or a lighter grey on a TV, where white means the remote. */
@Composable
fun SegmentedSwitch(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, fontSize: TextUnit = 15.sp) {
    val cs = MaterialTheme.colorScheme
    val tv = dev.arrhub.tv.LocalIsTv.current
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(cs.surfaceContainer).padding(4.dp)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(9.dp))
                    .then(if (on) Modifier.background(if (tv) cs.surfaceContainerHighest else cs.onSurface) else Modifier)
                    .clickable(role = Role.Tab) { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) {
                ButtonLabel(
                    label, Modifier.padding(horizontal = 6.dp), color = if (!on) cs.onSurfaceVariant else if (tv) cs.onSurface else cs.surface,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = fontSize, fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold),
                )
            }
        }
    }
}

/** Words to switch between, the open one underlined: the seasons of a show, the parts of Activity. Scrolls sideways when they don't fit. */
@Composable
fun TextTabs(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val state = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (selected - 1).coerceAtLeast(0))
    val tab: @Composable (Int) -> Unit = { i ->
            val on = i == selected
            Box(
                Modifier.height(44.dp).softTap(Modifier.clickable(role = Role.Tab) { onSelect(i) }, outset = 8.dp)
                    .drawBehind {
                        if (on) drawRoundRect(
                            cs.onSurface, Offset(0f, size.height - 6.dp.toPx()), androidx.compose.ui.geometry.Size(size.width, 3.dp.toPx()),
                            androidx.compose.ui.geometry.CornerRadius(1.5.dp.toPx()),
                        )
                    }
                    .semantics { this.selected = on },
                contentAlignment = Alignment.Center,
            ) { SlimText(options[i], 15.sp, if (on) FontWeight.Bold else FontWeight.SemiBold, if (on) cs.onSurface else cs.onSurfaceVariant, fit = true) }
    }
    // Three words always fit, a little smaller if need be; only a longer list scrolls.
    if (options.size <= 3) Row(modifier.fitWidth(0.5f), horizontalArrangement = Arrangement.spacedBy(22.dp)) { options.indices.forEach { tab(it) } }
    else androidx.compose.foundation.lazy.LazyRow(modifier, state, horizontalArrangement = Arrangement.spacedBy(22.dp)) { items(options.size) { tab(it) } }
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
) {
    val cs = MaterialTheme.colorScheme
    val ink = cs.onSurface
    val frame = Modifier.height(52.dp).clip(RoundedCornerShape(12.dp)).background(cs.surfaceVariant)
    val row: @Composable (@Composable () -> Unit) -> Unit = { text ->
        Row(Modifier.fillMaxWidth().fillMaxHeight().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(dev.arrhub.ui.Glyph.Search, null, Modifier.size(22.dp), tint = ink)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) { text() }
            if (value.isNotEmpty()) PlainIconButton(dev.arrhub.ui.Glyph.Close, "Clear", { onValueChange("") }, tint = cs.onSurfaceVariant)
            else if (onMic != null) PlainIconButton(dev.arrhub.ui.Glyph.Mic, "Voice search", onMic, tint = ink)
            else Spacer(Modifier.width(12.dp))
        }
    }
    val textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, color = cs.onSurface)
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

/** The phone's bottom bar: Library, Search, Activity and Settings, each with its name. A hairline above it. */
@Composable
fun PhoneBottomBar(items: List<BarItem>, selected: Int) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(cs.background)
            .drawBehind { drawLine(cs.outlineVariant, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .navigationBarsPadding().padding(horizontal = 8.dp),
    ) {
        items.forEachIndexed { i, item ->
            val on = i == selected
            val ink = if (on) cs.onSurface else cs.onSurfaceVariant
            Column(
                Modifier.weight(1f).height(64.dp).softTap(Modifier.clickable(role = Role.Tab, onClick = item.onClick), outset = (-6).dp)
                    .semantics(mergeDescendants = true) { contentDescription = item.description; this.selected = on },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
            ) {
                Box {
                    Icon(item.icon, null, Modifier.size(22.dp), tint = ink)
                    Box(Modifier.align(Alignment.TopEnd).offset(x = 12.dp, y = (-8).dp)) { item.badge() }
                }
                SlimText(item.label, 12.sp, if (on) FontWeight.Bold else FontWeight.SemiBold, ink, Modifier.padding(horizontal = 2.dp), fit = true)
            }
        }
    }
}

/** The Activity button's icon: a list with a clock. */
val ActivityIcon: ImageVector get() = dev.arrhub.ui.Glyph.Activity

/** Small grey section title, e.g. "Downloading", "This week", "Appearance". */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier = modifier, maxLines = 1, overflow = TextOverflow.Ellipsis,
    style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/**
 * A settings row: label on the left, an optional value on the right in grey, an optional line of help
 * underneath, and a hairline below.
 */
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
) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .let { if (onClick != null) it.softTap(Modifier.clickable(onClick = onClick), outset = (-8).dp) else it.tvFocusable() }
                .heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(24.dp), tint = if (titleColor == Color.Unspecified) cs.onSurface else titleColor)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp), color = titleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (supporting != null) Text(
                    supporting, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = if (supportingColor == Color.Unspecified) cs.onSurfaceVariant else supportingColor,
                )
            }
            if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = cs.onSurfaceVariant, maxLines = 1, softWrap = false)
            trailing?.invoke()
        }
        // The hairline starts under the label when there is a glyph, like a plain list.
        if (divider) HorizontalDivider(Modifier.padding(start = if (icon != null) 60.dp else 20.dp, end = 20.dp), thickness = 1.dp, color = cs.outlineVariant)
    }
}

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
