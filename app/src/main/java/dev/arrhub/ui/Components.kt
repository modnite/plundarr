package dev.arrhub.ui

import dev.arrhub.tv.tvFocusRing
import dev.arrhub.tv.tvOwnRing
import dev.arrhub.tv.tvTextInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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

/** Round icon button used in headers of older pages. */
@Composable
fun HeaderIconButton(icon: ImageVector, description: String, onClick: () -> Unit) = PlainIconButton(icon, description, onClick)

/** Header with a worded Back button and the title under it, for secondary screens. */
@Composable
fun BackHeader(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) =
    ScreenHeader(title, onBack) { actions() }

/** Search field with a leading search icon and a clear button. */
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
    // On a TV the field turns white under the remote like everything else; phones keep the plain look.
    val focused by interaction.collectIsFocusedAsState()
    val tv = dev.arrhub.tv.LocalIsTv.current
    BasicTextField(
        interactionSource = interaction,
        value = value, onValueChange = onValueChange, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
        cursorBrush = SolidColor(cs.primary),
        keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(imeAction = if (onSearch != null) ImeAction.Search else ImeAction.Done)),
        keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }),
        modifier = modifier.fillMaxWidth().height(if (tv) 40.dp else 52.dp).tvTextInput(interaction),
        decorationBox = { inner ->
            Row(
                Modifier.fillMaxSize().then(if (tv) Modifier.tvOwnRing().tvFlat({ focused }) else Modifier)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(if (tv) 10.dp else 12.dp)).background(if (tv) cs.surfaceVariant else cs.surfaceContainer)
                    .padding(start = 16.dp, end = 6.dp),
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

/**
 * Keeps forms and lists at a readable width on wide windows (tablets, Samsung DeX, desktop mode):
 * full width up to [max], centred beyond it. Phones are unaffected.
 */
fun Modifier.readableWidth(max: androidx.compose.ui.unit.Dp = 840.dp): Modifier =
    this.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = max)

/**
 * A switch. On a TV a wrapper takes focus, toggles it and is highlighted like everything else.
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
    val x by animateDpAsState((if (checked) 22.dp else 4.dp) * k, label = "knob")
    val fade = if (enabled) 1f else 0.4f
    val light = cs.background.luminance() > 0.5f
    val on = if (light && accent == Color.White) cs.primary else accent
    val off = if (light) Color(0x33000000) else Color(0x2EFFFFFF)
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(Modifier.size(46.dp * k, 28.dp * k).background(if (checked) on.copy(alpha = fade) else off, androidx.compose.foundation.shape.RoundedCornerShape(14.dp))) {
            Box(Modifier.offset(x = x, y = 4.dp * k).size(20.dp * k).background(if (checked) onColorFor(on) else if (light) Color.White else Color(0xFFC8C8CC).copy(alpha = fade), CircleShape))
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
            modifier.let { if (onCheckedChange == null || dev.arrhub.tv.LocalIsTv.current) it else it.minimumInteractiveComponentSize() }.let { m ->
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
    val pill = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)
    androidx.compose.foundation.layout.Box(
        modifier
            .padding(end = 6.dp)
            // Highlights itself, so the page doesn't do it again.
            .tvOwnRing()
            .tvFlat({ focused })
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
 * A text field: its name above it, then a box of glass that gets lighter while typing, then any help or error under it.
 * Same slots as Material's OutlinedTextField so screens swap one for the other.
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
    val text = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 22.sp, color = if (enabled) cs.onSurface else cs.onSurfaceVariant)
    androidx.compose.foundation.layout.Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label != null) androidx.compose.material3.ProvideTextStyle(
            MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp, color = cs.soft),
        ) { label() }
        BasicTextField(
            value = value, onValueChange = onValueChange, enabled = enabled, readOnly = readOnly,
            singleLine = singleLine, textStyle = text, cursorBrush = SolidColor(LocalAccent.current),
            visualTransformation = visualTransformation, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
            interactionSource = source,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                Row(
                    Modifier.fillMaxWidth().height(50.dp).glass(shape).then(if (focused && !readOnly) Modifier.background(cs.onSurface.copy(alpha = 0.12f)) else Modifier)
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
            MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp, color = if (isError) cs.error else cs.onSurfaceVariant),
        ) { supportingText() }
    }
}

/** A setting picked from a short list: its name, the current choice in grey, and a sheet with the choices. One choice opens nothing. */
@Composable
fun <T> ChoiceRow(label: String, value: String, options: List<T>, optionLabel: (T) -> String, onPick: (T) -> Unit, divider: Boolean = true) {
    var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    SlimRow(label, if (options.size > 1) ({ open = true }) else null, value = value, divider = divider, chevron = options.size > 1)
    if (open) PickSheet(label, options.map(optionLabel), options.indexOfFirst { optionLabel(it) == value }, { open = false }) { onPick(options[it]) }
}

/** A name with a switch at the end. */
@Composable
fun SwitchLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit, divider: Boolean = false) = SlimSwitchRow(label, checked, onChange, divider = divider)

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
            if (!dev.arrhub.tv.LocalIsTv.current) androidx.compose.runtime.CompositionLocalProvider(LocalNavSpace provides 0.dp) { content() }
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

/** One field of a form: its name above it, [help] under it, and for a [secret] the word that shows or hides it. */
@Composable
fun Field(
    label: String?, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String? = null, help: String? = null, bad: Boolean = false,
    secret: Boolean = false, type: androidx.compose.ui.text.input.KeyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
    last: Boolean = false, below: Dp = 14.dp, enabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    var shown by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val plain = type != androidx.compose.ui.text.input.KeyboardType.Text
    androidx.compose.foundation.layout.Column(modifier.padding(bottom = below)) {
        AppField(
            value = value, onValueChange = onChange, label = label?.let { { Text(it) } }, placeholder = placeholder?.let { { Text(it) } }, isError = bad, enabled = enabled,
            visualTransformation = if (secret && !shown) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = dev.arrhub.tv.tvKeyboard(
                KeyboardOptions(
                    keyboardType = if (secret) androidx.compose.ui.text.input.KeyboardType.Password else type,
                    imeAction = if (last) androidx.compose.ui.text.input.ImeAction.Done else androidx.compose.ui.text.input.ImeAction.Next,
                    autoCorrectEnabled = if (secret || plain) false else null,
                ),
            ),
            trailingIcon = if (secret) ({ WordButton(if (shown) "Hide" else "Show") { shown = !shown } }) else null,
            modifier = Modifier.fillMaxWidth().tvTextInput(source), interactionSource = source,
        )
        if (help != null) Prose(help, Modifier.padding(top = 6.dp), 14.sp, if (bad) cs.error else cs.onSurfaceVariant)
    }
}

/** Port and "Secure (HTTPS)" side by side, the same on every server's page. */
@Composable
fun PortAndHttps(port: String, onPort: (String) -> Unit, https: Boolean, onHttps: (Boolean) -> Unit, bad: Boolean = false) = Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
    Field("Port", port, onPort, Modifier.width(120.dp), bad = bad, type = androidx.compose.ui.text.input.KeyboardType.Number)
    androidx.compose.foundation.layout.Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SlimText("Secure (HTTPS)", 15.sp, FontWeight.Medium, MaterialTheme.colorScheme.soft, fit = true)
        Box(Modifier.height(50.dp).semantics { contentDescription = "Secure (HTTPS)" }, contentAlignment = Alignment.CenterStart) { AppSwitch(https, onHttps) }
    }
}

/** A line with a tick: "Connected to Radarr 5.14". */
@Composable
fun TickLine(text: String, modifier: Modifier = Modifier, bad: Boolean = false) = Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    val ink = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Icon(if (bad) Glyph.Warning else Glyph.Check, null, Modifier.size(22.dp), tint = ink)
    SlimText(text, 16.5.sp, FontWeight.Medium, ink, Modifier.fitWidth(0.75f, orWrap = true), maxLines = 3)
}
