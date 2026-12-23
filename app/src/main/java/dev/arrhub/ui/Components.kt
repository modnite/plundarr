package dev.arrhub.ui

import dev.arrhub.tv.tvFocusRing
import dev.arrhub.tv.tvOwnRing
import dev.arrhub.tv.tvTextInput
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.selection.toggleable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.auth.ArrService

/**
 * Movies/Shows switch: a white pill slides under the open one. [overImage] makes the track
 * translucent so it sits on a backdrop.
 */
@Composable
fun ServiceSwitcher(available: List<ArrService>, selected: ArrService, onSelect: (ArrService) -> Unit, modifier: Modifier = Modifier, overImage: Boolean = false) {
    val segW = 88.dp
    val cs = MaterialTheme.colorScheme
    val index = available.indexOf(selected).coerceAtLeast(0)
    val offset by animateDpAsState(segW * index, spring(dampingRatio = 0.8f, stiffness = 500f), label = "switch")
    Box(
        modifier
            .height(44.dp).width(segW * available.size + 8.dp)
            .clip(CircleShape).background(if (overImage) cs.background.copy(alpha = 0.55f) else cs.surfaceContainerHigh)
            .padding(4.dp),
    ) {
        Box(Modifier.offset(x = offset).width(segW).fillMaxHeight().clip(CircleShape).background(cs.onSurface))
        Row(Modifier.fillMaxHeight()) {
            available.forEach { s ->
                val on = s == selected
                val fgAnim by animateColorAsState(if (on) cs.surface else cs.onSurface, label = "fg")
                Box(
                    Modifier.width(segW).fillMaxHeight().clip(CircleShape)
                        .clickable(remember { MutableInteractionSource() }, indication = tvFocusOrNull()) { onSelect(s) },
                    contentAlignment = Alignment.Center,
                ) {
                    ButtonLabel(if (s == ArrService.RADARR) "Movies" else "Shows", color = fgAnim, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/** Round icon button used in headers: no fill (minimalist redesign). */
@Composable
fun HeaderIconButton(icon: ImageVector, description: String, onClick: () -> Unit) = PlainIconButton(icon, description, onClick)

/** App header: replaces the stock top app bar. */
@Composable
fun AppHeader(modifier: Modifier = Modifier, leading: @Composable () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { leading() }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
    }
}

/** Header with a plain back arrow and a bold title, for secondary screens. */
@Composable
fun BackHeader(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) =
    ScreenHeader(title, onBack) { actions() }

/** Pill-shaped search field with a leading search icon and a clear button. */
@Composable
fun PillSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onSearch: (() -> Unit)? = null,
    /** Shown at the end while the field is empty, e.g. a mic button. */
    trailing: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    // On a TV the remote's focus must be visible; phones keep the plain look.
    val focused by interaction.collectIsFocusedAsState()
    val focusRing = dev.arrhub.tv.LocalIsTv.current && focused
    BasicTextField(
        interactionSource = interaction,
        value = value, onValueChange = onValueChange, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
        cursorBrush = SolidColor(cs.primary),
        keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(imeAction = if (onSearch != null) ImeAction.Search else ImeAction.Done)),
        keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }),
        modifier = modifier.fillMaxWidth().height(52.dp).tvTextInput(interaction),
        decorationBox = { inner ->
            Row(
                Modifier.fillMaxWidth().fillMaxHeight().clip(CircleShape).background(cs.surfaceContainer)
                    .then(if (focusRing) Modifier.border(3.dp, cs.onSurface, CircleShape) else Modifier)
                    .padding(start = 18.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(dev.arrhub.ui.Glyph.Search, null, Modifier.size(22.dp), tint = cs.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, maxLines = 1)
                    inner()
                }
                if (value.isNotEmpty()) {
                    IconButton(onClick = { onValueChange("") }) { Icon(dev.arrhub.ui.Glyph.Close, "Clear", tint = cs.onSurfaceVariant) }
                } else if (trailing != null) trailing()
                else Spacer(Modifier.width(12.dp))
            }
        },
    )
}

/** The TV focus outline for custom tabs that otherwise draw no indication; null (no change) on phones. */
@Composable
private fun tvFocusOrNull(): androidx.compose.foundation.Indication? =
    if (dev.arrhub.tv.LocalIsTv.current) androidx.compose.foundation.LocalIndication.current else null

data class NavItem(val label: String, val icon: @Composable (selected: Boolean) -> Unit)

/** Floating pill navigation bar. The selected tab widens to show its label, so labels never squeeze or wrap. */
/**
 * Keeps forms and lists at a readable width on wide windows (tablets, Samsung DeX, desktop mode):
 * full width up to [max], centred beyond it. Phones are unaffected.
 */
fun Modifier.readableWidth(max: androidx.compose.ui.unit.Dp = 840.dp): Modifier =
    this.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = max)

@Composable
fun FloatingNavBar(items: List<NavItem>, selected: Int, onSelect: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 10.dp, top = 4.dp)) {
        Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp), color = cs.surfaceContainerHigh.copy(alpha = 0.96f),
            tonalElevation = 0.dp, shadowElevation = 10.dp, modifier = Modifier.readableWidth(560.dp).height(64.dp),
        ) {
            Row(Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 4.dp)) {
                items.forEachIndexed { i, item ->
                    val on = i == selected
                    // Selected tab: an accent pill with an accent icon, like the TV's side menu.
                    val tint by animateColorAsState(if (on) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.75f), label = "navtint")
                    androidx.compose.foundation.layout.Column(
                        Modifier.weight(1f).fillMaxHeight().clip(androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
                            .then(if (on) Modifier.background(cs.primaryContainer) else Modifier)
                            .clickable(remember { MutableInteractionSource() }, indication = tvFocusOrNull()) { onSelect(i) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                    ) {
                        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides tint) {
                            item.icon(on)
                            ButtonLabel(item.label, color = tint, style = MaterialTheme.typography.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Material Switch with a clear focus ring on TV. On TV the switch itself is not focusable: a wrapper
 * takes focus and toggles it, and draws a pill-shaped ring that follows the switch (the app-wide ring
 * would otherwise draw a circle around it).
 *
 * Drawn like the mockup: on is an accent track with a dark knob; off is a grey track with a light knob.
 */
@Composable
fun SwitchMark(checked: Boolean) = SwitchTrack(checked, enabled = true)

@Composable
private fun SwitchTrack(checked: Boolean, enabled: Boolean, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val accent = LocalAccent.current
    // The TV draws everything at three quarters of the phone's size.
    val k = if (dev.arrhub.tv.LocalIsTv.current) 0.75f else 1f
    val x by animateDpAsState((if (checked) 21.dp else 3.dp) * k, label = "knob")
    val fade = if (enabled) 1f else 0.4f
    val pill = androidx.compose.foundation.shape.RoundedCornerShape(13.dp)
    val off = if (cs.background.luminance() > 0.5f) Color(0xFF8A8D99) else Color(0xFF5A5C68)
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(Modifier.size(44.dp * k, 26.dp * k).background((if (checked) accent else off).copy(alpha = fade), pill)) {
            Box(
                Modifier.offset(x = x, y = 3.dp * k).size(20.dp * k)
                    .background(if (checked) Color(0xFF0B0B10) else Color(0xFFF4F4F6).copy(alpha = fade), CircleShape),
            )
        }
    }
}

@Composable
fun AppSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (!dev.arrhub.tv.LocalIsTv.current || onCheckedChange == null) {
        SwitchTrack(
            checked, enabled,
            modifier.let { if (dev.arrhub.tv.LocalIsTv.current) it else it.minimumInteractiveComponentSize() }.let { m ->
                if (onCheckedChange == null) m else m.toggleable(
                    value = checked, enabled = enabled, role = androidx.compose.ui.semantics.Role.Switch,
                    interactionSource = null, indication = null, onValueChange = onCheckedChange,
                )
            },
        )
        return
    }
    val src = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    val pill = androidx.compose.foundation.shape.RoundedCornerShape(50)
    val ring = if (focused) androidx.compose.material3.MaterialTheme.colorScheme.onSurface else androidx.compose.ui.graphics.Color.Transparent
    androidx.compose.foundation.layout.Box(
        modifier
            .padding(end = 6.dp)
            // Draws its own pill ring, so the page ring stays off it.
            .tvOwnRing()
            .border(3.dp, ring, pill)
            .clip(pill)
            .toggleable(
                value = checked, enabled = enabled, role = androidx.compose.ui.semantics.Role.Switch,
                interactionSource = src, indication = null, onValueChange = onCheckedChange,
            )
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        SwitchTrack(checked, enabled, Modifier.focusProperties { canFocus = false })
    }
}

/**
 * True in Samsung DeX or Android's desktop windowing. DeX is read from Samsung's own configuration
 * field (semDesktopModeEnabled); elsewhere a free-form window counts.
 */
fun isDesktopMode(context: android.content.Context): Boolean {
    val config = context.resources.configuration
    val dex = runCatching {
        val c = config.javaClass
        c.getField("semDesktopModeEnabled").getInt(config) == c.getField("SEM_DESKTOP_MODE_ENABLED").getInt(c)
    }.getOrDefault(false)
    if (dex) return true
    val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<android.app.Activity>().firstOrNull()
    return android.os.Build.VERSION.SDK_INT >= 24 && activity?.isInMultiWindowMode == true &&
        context.packageManager.hasSystemFeature("android.software.freeform_window_management")
}

/**
 * On a TV, lets the remote land on a row that has no action of its own (calendar entries, an About
 * block), so the D-pad can scroll a list all the way down and the usual focus ring shows where it is.
 * Does nothing on phones and tablets.
 */
fun Modifier.tvFocusable(): Modifier = composed {
    if (!dev.arrhub.tv.LocalIsTv.current) return@composed this
    val src = remember { MutableInteractionSource() }
    this.indication(src, androidx.compose.foundation.LocalIndication.current).focusable(interactionSource = src)
}

/**
 * The redesign's text field (mockup XSetup): the label above in 14 semibold muted, then a 52dp box with
 * the soft fill, a hairline and 14dp corners (accent hairline while typing, red on error), then any help
 * or error text under it. Same slots as Material's OutlinedTextField so screens swap one for the other.
 */
@Composable
fun AppField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
) {
    val cs = MaterialTheme.colorScheme
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
    val edge = when {
        isError -> cs.error
        focused && !readOnly -> LocalAccent.current
        else -> cs.outlineVariant
    }
    val text = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, color = if (enabled) cs.onSurface else cs.onSurfaceVariant)
    androidx.compose.foundation.layout.Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (label != null) androidx.compose.material3.ProvideTextStyle(
            MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, color = if (isError) cs.error else cs.onSurfaceVariant),
        ) { label() }
        BasicTextField(
            value = value, onValueChange = onValueChange, enabled = enabled, readOnly = readOnly,
            singleLine = singleLine, textStyle = text, cursorBrush = SolidColor(LocalAccent.current),
            visualTransformation = visualTransformation, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
            interactionSource = source,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                Row(
                    Modifier.fillMaxWidth().height(52.dp).clip(shape).background(cs.surfaceContainer)
                        .border(if (focused && !readOnly) 1.5.dp else 1.dp, edge, shape)
                        .padding(start = 16.dp, end = if (trailingIcon != null) 4.dp else 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty() && placeholder != null) androidx.compose.material3.ProvideTextStyle(text.copy(color = cs.onSurfaceVariant.copy(alpha = 0.7f))) { placeholder() }
                        inner()
                    }
                    if (trailingIcon != null) androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.material3.LocalContentColor provides cs.onSurfaceVariant,
                    ) { trailingIcon() }
                }
            },
        )
        if (supportingText != null) androidx.compose.material3.ProvideTextStyle(
            MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, color = if (isError) cs.error else cs.onSurfaceVariant),
        ) { supportingText() }
    }
}

/**
 * A setting picked from a short list (mockup ZAdd): the name on the left, the current choice in grey on
 * the right, a hairline under it. Tapping opens a plain menu of the choices; one choice shows no menu.
 */
@Composable
fun <T> ChoiceRow(label: String, value: String, options: List<T>, optionLabel: (T) -> String, onPick: (T) -> Unit, divider: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.foundation.layout.Column {
        Box {
            Row(
                Modifier.fillMaxWidth().height(56.dp).let { if (options.size > 1) it.softTap(Modifier.clickable { open = true }) else it },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(label, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), maxLines = 1, modifier = Modifier.weight(1f))
                Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp), color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
            }
            androidx.compose.material3.DropdownMenu(
                expanded = open, onDismissRequest = { open = false },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp), containerColor = cs.surfaceContainer,
                tonalElevation = 0.dp, shadowElevation = 0.dp, border = androidx.compose.foundation.BorderStroke(1.dp, cs.outlineVariant),
            ) {
                options.forEach { o ->
                    val on = optionLabel(o) == value
                    DropdownMenuItem(
                        text = { Text(optionLabel(o), fontWeight = if (on) androidx.compose.ui.text.font.FontWeight.SemiBold else null) },
                        trailingIcon = if (on) ({ Icon(Glyph.Check, null, Modifier.size(20.dp), tint = LocalAccent.current) }) else null,
                        onClick = { open = false; onPick(o) },
                    )
                }
            }
        }
        if (divider) androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
    }
}

/** A name with a switch at the end, 56dp high, optionally with a hairline under it. */
@Composable
fun SwitchLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit, divider: Boolean = false) {
    androidx.compose.foundation.layout.Column {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), modifier = Modifier.weight(1f))
            AppSwitch(checked = checked, onCheckedChange = onChange)
        }
        if (divider) androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/**
 * A full-screen page drawn in its own window (for pages opened from a row, such as Updates or Copy between
 * devices). Edge to edge like the app itself: no dim, no black bands under the status or navigation bar.
 */
@Composable
fun FullPage(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val window = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        androidx.compose.runtime.SideEffect {
            window?.let {
                it.setDimAmount(0f)
                it.addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
                it.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(it, false)
                @Suppress("DEPRECATION") it.statusBarColor = android.graphics.Color.TRANSPARENT
                @Suppress("DEPRECATION") it.navigationBarColor = android.graphics.Color.TRANSPARENT
                if (android.os.Build.VERSION.SDK_INT >= 28) it.attributes = it.attributes.apply {
                    layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        val cs = MaterialTheme.colorScheme
        // The dialog's layout can stop above the navigation bar; paint the background on past it.
        androidx.compose.material3.Surface(
            Modifier.fillMaxSize().drawBehind { drawRect(cs.background, size = size.copy(height = size.height + 200.dp.toPx())) },
            color = cs.background, contentColor = cs.onBackground,
        ) {
            // Its own ring count: the row behind that opened this page still counts as focused in the page below.
            if (!dev.arrhub.tv.LocalIsTv.current) content()
            else {
                val rings = remember { dev.arrhub.tv.TvRingCount() }
                val colour = cs.onSurface
                androidx.compose.runtime.CompositionLocalProvider(
                    dev.arrhub.tv.LocalTvRingCount provides rings,
                    androidx.compose.foundation.LocalIndication provides remember(colour) { dev.arrhub.tv.TvFocusIndication(colour, rings) },
                ) { Box(Modifier.fillMaxSize().tvFocusRing()) { content() } }
            }
        }
    }
}
