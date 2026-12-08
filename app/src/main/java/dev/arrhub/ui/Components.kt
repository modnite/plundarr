package dev.arrhub.ui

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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.arrhub.auth.ArrService

/** Pill-shaped Radarr/Sonarr switcher with a sliding highlight in the service's own colour. */
@Composable
fun ServiceSwitcher(available: List<ArrService>, selected: ArrService, onSelect: (ArrService) -> Unit, modifier: Modifier = Modifier) {
    // Wide enough for icon + label with even room on both sides; the header keeps it unsqueezed.
    val segW = 112.dp
    val index = available.indexOf(selected).coerceAtLeast(0)
    val offset by animateDpAsState(segW * index, spring(dampingRatio = 0.8f, stiffness = 500f), label = "switch")
    val pill by animateColorAsState(selected.accent(), label = "pill")
    Box(
        modifier
            .height(44.dp).width(segW * available.size + 8.dp)
            .clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(4.dp),
    ) {
        Box(Modifier.offset(x = offset).width(segW).fillMaxHeight().clip(CircleShape).background(pill))
        Row(Modifier.fillMaxHeight()) {
            available.forEach { s ->
                val on = s == selected
                val fg = if (on) (if (s.accent().luminance() > 0.45f) Color(0xFF17130A) else Color.White) else MaterialTheme.colorScheme.onSurfaceVariant
                val fgAnim by animateColorAsState(fg, label = "fg")
                Row(
                    Modifier.width(segW).fillMaxHeight().clip(CircleShape)
                        .clickable(remember { MutableInteractionSource() }, indication = tvFocusOrNull()) { onSelect(s) },
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (s == ArrService.RADARR) Icons.Filled.Movie else Icons.Filled.Tv, null, Modifier.size(18.dp), tint = if (on) fgAnim else s.accent())
                    Spacer(Modifier.width(6.dp))
                    ButtonLabel(s.displayName, color = fgAnim, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/** Round tonal icon button used in headers. */
@Composable
fun HeaderIconButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(44.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, description, Modifier.size(22.dp)) }
    }
}

/** App header: replaces the stock top app bar. */
@Composable
fun AppHeader(modifier: Modifier = Modifier, leading: @Composable () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { leading() }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
    }
}

/** Header with a round back button and a bold title, for secondary screens. */
@Composable
fun BackHeader(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    AppHeader(
        leading = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HeaderIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", onBack)
                Spacer(Modifier.width(14.dp))
                Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        actions = actions,
    )
}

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
                Modifier.fillMaxWidth().fillMaxHeight().clip(CircleShape).background(cs.surfaceContainerHigh)
                    .then(if (focusRing) Modifier.border(3.dp, cs.primary, CircleShape) else Modifier)
                    .padding(start = 18.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Search, null, Modifier.size(22.dp), tint = cs.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, maxLines = 1)
                    inner()
                }
                if (value.isNotEmpty()) {
                    IconButton(onClick = { onValueChange("") }) { Icon(Icons.Filled.Close, "Clear", tint = cs.onSurfaceVariant) }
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
        Surface(shape = CircleShape, color = cs.surfaceContainer, tonalElevation = 0.dp, shadowElevation = 8.dp, modifier = Modifier.readableWidth(560.dp).height(64.dp)) {
            Row(Modifier.fillMaxSize().padding(6.dp)) {
                items.forEachIndexed { i, item ->
                    val on = i == selected
                    val weight by androidx.compose.animation.core.animateFloatAsState(if (on) 2.2f else 1f, spring(dampingRatio = 0.85f, stiffness = 500f), label = "navw")
                    val bg by animateColorAsState(if (on) cs.primaryContainer else Color.Transparent, label = "navbg")
                    val tint by animateColorAsState(if (on) cs.onPrimaryContainer else cs.onSurfaceVariant, label = "navtint")
                    Row(
                        Modifier.weight(weight).fillMaxHeight().clip(CircleShape).background(bg)
                            .clickable(remember { MutableInteractionSource() }, indication = tvFocusOrNull()) { onSelect(i) },
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides tint) {
                            item.icon(on)
                            androidx.compose.animation.AnimatedVisibility(on) {
                                Row {
                                    Spacer(Modifier.width(8.dp))
                                    ButtonLabel(item.label, color = tint, style = MaterialTheme.typography.labelLarge)
                                }
                            }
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
 */
@androidx.compose.runtime.Composable
fun AppSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (!dev.arrhub.tv.LocalIsTv.current || onCheckedChange == null) {
        androidx.compose.material3.Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
        return
    }
    val src = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    val pill = androidx.compose.foundation.shape.RoundedCornerShape(50)
    val ring = if (focused) androidx.compose.material3.MaterialTheme.colorScheme.onSurface else androidx.compose.ui.graphics.Color.Transparent
    androidx.compose.foundation.layout.Box(
        modifier
            .padding(end = 6.dp)
            .border(3.dp, ring, pill)
            .clip(pill)
            .toggleable(
                value = checked, enabled = enabled, role = androidx.compose.ui.semantics.Role.Switch,
                interactionSource = src, indication = null, onValueChange = onCheckedChange,
            )
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        androidx.compose.material3.Switch(
            checked = checked, onCheckedChange = null, enabled = enabled,
            modifier = Modifier.focusProperties { canFocus = false },
        )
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
