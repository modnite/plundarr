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
 * Phone chrome of the minimalist redesign (2026-12): the Movies / Shows title switch, the bottom bar
 * (Search or add, Activity, Settings), plain headers, segmented switches and settings rows. Flat colours,
 * hairlines instead of shadows.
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
    size: TextUnit = 32.sp,
    gap: Dp = 18.dp,
) {
    val cs = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.headlineLarge.copy(fontSize = size, lineHeight = size * 1.15f, fontWeight = FontWeight.Bold, letterSpacing = (-0.02f * size.value).sp)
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

/** Round outline button (hairline border, no fill), e.g. Activity and Settings in the bottom bar. */
@Composable
fun RoundOutlineButton(description: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 56.dp, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier.size(size).clip(CircleShape).border(1.dp, cs.outlineVariant, CircleShape)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { CompositionLocalProvider(LocalContentColor provides cs.onSurface) { content() } }
}

/** The library's header: the title switch on the left, small actions (Jellyfin remote, Downloads) on the right. */
@Composable
fun LibraryHeader(title: @Composable () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 12.dp, top = 12.dp).heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { title() }
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

/** Header of a pushed screen: a plain back arrow and a 24 sp title. */
@Composable
fun ScreenHeader(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 12.dp, end = 12.dp, top = 12.dp).heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        PlainIconButton(dev.arrhub.ui.Glyph.Back, "Back", onBack)
        Text(
            title, style = MaterialTheme.typography.headlineSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

/** Two to four options in one soft track; the chosen one is drawn inverted (light on dark, dark on light). */
@Composable
fun SegmentedSwitch(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, fontSize: TextUnit = 15.sp) {
    val cs = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(cs.surfaceContainer).padding(4.dp)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(10.dp))
                    .then(if (on) Modifier.background(cs.onSurface) else Modifier)
                    .clickable(role = Role.Tab) { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) {
                ButtonLabel(
                    label, color = if (on) cs.surface else cs.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = fontSize, fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold),
                )
            }
        }
    }
}

/** The search field of the bottom bar: accent border, soft fill, search icon, and the mic for voice search. */
@Composable
fun BarSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Search or add",
    onSearch: (() -> Unit)? = null,
    onMic: (() -> Unit)? = null,
    /** Library: the field only opens Search and add (no keyboard here). */
    onOpen: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
) {
    val cs = MaterialTheme.colorScheme
    val accent = LocalAccent.current
    val ink = cs.primary
    val shape = RoundedCornerShape(28.dp)
    val frame = Modifier.height(56.dp).clip(shape).background(cs.surfaceContainer).border(2.dp, accent, shape)
    val row: @Composable (@Composable () -> Unit) -> Unit = { text ->
        Row(Modifier.fillMaxWidth().fillMaxHeight().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(dev.arrhub.ui.Glyph.Search, null, Modifier.size(22.dp), tint = ink)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) { text() }
            if (value.isNotEmpty() && onOpen == null) PlainIconButton(dev.arrhub.ui.Glyph.Close, "Clear", { onValueChange("") }, tint = cs.onSurfaceVariant)
            else if (onMic != null) PlainIconButton(dev.arrhub.ui.Glyph.Mic, "Voice search", onMic, tint = ink)
            else Spacer(Modifier.width(12.dp))
        }
    }
    val textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, color = cs.onSurface)
    if (onOpen != null) {
        Box(modifier.then(frame).clickable(role = Role.Button, onClickLabel = "Search and add", onClick = onOpen)) {
            row { FittingPlaceholder(placeholder, textStyle) }
        }
        return
    }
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

/**
 * The phone's one bar: the search field, then the round Activity button with the queue badge, then Settings.
 * A hairline above it; it sits on the page colour.
 */
@Composable
fun PhoneBottomBar(
    field: @Composable (Modifier) -> Unit,
    activityIcon: @Composable () -> Unit,
    onActivity: () -> Unit,
    onSettings: () -> Unit,
    activityDescription: String = "Queue and calendar",
    /** Drawn over the Activity button's top-right edge (the queue counts). */
    activityBadge: @Composable () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(cs.background)
            .drawBehind { drawLine(cs.outlineVariant, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        field(Modifier.weight(1f))
        Box {
            RoundOutlineButton(activityDescription, onActivity) { activityIcon() }
            Box(Modifier.align(Alignment.TopEnd).offset(x = 2.dp, y = (-2).dp)) { activityBadge() }
        }
        RoundOutlineButton("Settings", onSettings) { Icon(dev.arrhub.ui.Glyph.Settings, null, Modifier.size(24.dp)) }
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

/**
 * The Settings list row from the mockup: a 40dp soft tile holding the glyph, the title with a one-line
 * muted description under it, and a chevron. 64dp high, a hairline under it unless it is the last.
 */
@Composable
fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    description: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    glyphColor: Color = Color.Unspecified,
    descriptionColor: Color = Color.Unspecified,
    divider: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).softTap(Modifier.clickable(onClick = onClick)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(cs.surfaceContainer),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, Modifier.size(22.dp), tint = if (glyphColor == Color.Unspecified) cs.onSurface else glyphColor) }
            Column(Modifier.weight(1f).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (description != null) Text(
                    description, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp),
                    color = if (descriptionColor == Color.Unspecified) cs.onSurfaceVariant else descriptionColor,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (trailing != null) trailing()
            else Icon(Glyph.ChevronRight, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
        }
        if (divider) HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
    }
}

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
