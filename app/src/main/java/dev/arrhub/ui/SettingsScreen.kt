package dev.arrhub.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import dev.arrhub.tv.tvOwnRing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import dev.arrhub.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import dev.arrhub.auth.ArrService
import dev.arrhub.auth.CredentialStore
import dev.arrhub.auth.LogoutDialog
import dev.arrhub.auth.ServerConfig
import dev.arrhub.jellyfin.JellyfinConfig

@Composable
fun SettingsScreen(
    store: CredentialStore,
    configs: Map<ArrService, ServerConfig>,
    onBack: () -> Unit,
    onEditServers: () -> Unit,
    onBackup: () -> Unit,
    onNotifications: () -> Unit = {},
    /** Opens Prowlarr's indexer management, once Prowlarr is set up. */
    onProwlarr: () -> Unit = {},
    onLoggedOut: () -> Unit,
    jellyfin: JellyfinConfig? = null,
    onJellyfin: () -> Unit = {},
    /** Opens "Copy from another device" (this device shows a QR code). */
    onCopyHere: () -> Unit = {},
    /** False when Settings is a tab of its own (phone): a plain title, no back arrow. */
    showBack: Boolean = true,
    /** TV: only the list, no title (the top row has it), with an Appearance row that calls [onAppearance]. */
    tvList: Boolean = false,
    onAppearance: () -> Unit = {},
) {
    var confirmLogout by remember { mutableStateOf(false) }
    val all by store.allConfigs.collectAsState(initial = configs)
    Column(Modifier.fillMaxSize()) {
        if (tvList) Unit
        else if (showBack) ScreenHeader("Settings", onBack)
        else AppHeader(leading = { Text("Settings", style = MaterialTheme.typography.headlineSmall) })
        Column(Modifier.weight(1f).readableWidth().verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
            // The mockup's rows: a glyph tile, the name with what it is set to under it, a chevron.
            if (tvList) {
                val look by ThemePrefs.appearance.collectAsState()
                SettingsNavRow(Glyph.Appearance, "Appearance", look.mode.label, onAppearance)
            }
            val libs = ArrService.entries.filter { it.isLibrary && all[it] != null }
            SettingsNavRow(
                Glyph.Servers, "Edit servers",
                when (libs.size) {
                    0 -> "Add Radarr or Sonarr"
                    else -> libs.joinToString(" and ") { it.displayName } + " connected"
                },
                onEditServers, glyphColor = LocalAccent.current,
            )
            // A 401 never deletes the saved sign-in; it only shows here until the user signs in again.
            val rejectedToken by dev.arrhub.jellyfin.JellyfinAuthState.rejectedToken.collectAsState()
            val jellyfinSignedOut = dev.arrhub.jellyfin.JellyfinAuthState.needsSignIn(jellyfin, rejectedToken)
            SettingsNavRow(
                Glyph.Jellyfin, "Jellyfin",
                "Playback and remote · " + when {
                    jellyfin == null -> "Not set up"
                    !jellyfin.isReady -> "Sign in to turn on"
                    jellyfinSignedOut -> "Signed out by Jellyfin"
                    else -> "Signed in"
                },
                onJellyfin, glyphColor = SettingsGlyph.jellyfin(),
                descriptionColor = if (jellyfinSignedOut) MaterialTheme.colorScheme.error else Color.Unspecified,
                trailing = if (jellyfinSignedOut) ({
                    TextButton(onClick = onJellyfin, contentPadding = dev.arrhub.ui.TextButtonPadding) { dev.arrhub.ui.ButtonLabel("Sign in") }
                }) else null,
            )
            ArrService.entries.filter { !it.isLibrary }.forEach { s ->
                val c = all[s]
                SettingsNavRow(
                    Glyph.Indexers, s.displayName,
                    if (c == null) "Optional · Manage your indexers" else prowlarrSummary(c),
                    if (c == null) onEditServers else onProwlarr, glyphColor = SettingsGlyph.prowlarr(),
                )
            }
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val notifyOn = remember {
                val p = dev.arrhub.notify.NotifyPrefs(ctx)
                val kinds = dev.arrhub.notify.NotifyKind.entries
                if (!p.masterEnabled) "Off" else "${kinds.count { p.isOn(it) }} of ${kinds.size} on"
            }
            SettingsNavRow(Glyph.Bell, "Notifications", notifyOn, onNotifications)
            dev.arrhub.auth.CopyBetweenDevicesRow(onCopyHere = onCopyHere)
            SettingsNavRow(Glyph.Backup, "Back up", "Save or restore servers and settings", onBackup)
            dev.arrhub.update.UpdateRow()
            SettingsNavRow(
                Glyph.LogOut, "Log out", "Removes your servers from this " + if (dev.arrhub.tv.LocalIsTv.current) "TV" else "phone",
                { confirmLogout = true }, divider = false,
            )
            if (!tvList) { AppearanceSection(); AboutSection() }
        }
    }
    if (confirmLogout) {
        LogoutDialog(store = store, onDismiss = { confirmLogout = false }, onLoggedOut = { confirmLogout = false; onLoggedOut() })
    }
}

/** Glyph colours for the Jellyfin and Prowlarr rows, darker on the light theme so they keep contrast. */
private object SettingsGlyph {
    @Composable fun light() = MaterialTheme.colorScheme.background.luminance() > 0.5f
    @Composable fun jellyfin() = if (light()) Color(0xFF8A3DB0) else Color(0xFFC08BE6)
    @Composable fun prowlarr() = if (light()) Color(0xFFC2521A) else Color(0xFFFF8A4C)
}

/** "14 indexers · 1 failing", read once when Settings opens. */
@Composable
private fun prowlarrSummary(config: ServerConfig): String {
    val text by androidx.compose.runtime.produceState("Indexers", config) {
        value = runCatching {
            val list = dev.arrhub.api.ProwlarrClient(config).indexers()
            val failing = list.count { it.disabledTill != null }
            "${list.size} indexer${if (list.size == 1) "" else "s"}" + if (failing > 0) " · $failing failing" else ""
        }.getOrDefault("Indexers: add, edit, remove, test and sync")
    }
    return text
}

/** TV settings: the Appearance and About part, shown beside the list. */
@Composable
fun SettingsAppearance() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { AppearanceSection(); AboutSection() }
}

/** Theme mode pills and accent colour swatches. Changes apply instantly. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSection() {
    val a by ThemePrefs.appearance.collectAsState()
    val cs = MaterialTheme.colorScheme
    Column(Modifier.padding(horizontal = 20.dp)) {
        SectionLabel("Appearance", Modifier.padding(top = 16.dp, bottom = 10.dp))
        // One segmented switch so all four modes always fit on a single line.
        SegmentedSwitch(ThemeMode.entries.map { it.label }, ThemeMode.entries.indexOf(a.mode), { ThemePrefs.set(a.copy(mode = ThemeMode.entries[it])) }, fontSize = androidx.compose.ui.unit.TextUnit(14f, androidx.compose.ui.unit.TextUnitType.Sp))
        SectionLabel("Accent colour", Modifier.padding(top = 16.dp, bottom = 4.dp))
        // Seven fixed colours, then "Your choice" (any colour, and the wallpaper option on Android 12+).
        val accents = Accent.entries.filter { it != Accent.DYNAMIC }
        var picking by remember { mutableStateOf(false) }
        // 30dp swatches in equal columns; the chosen one gets a 2dp ring 3dp out.
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth()) {
            accents.forEach { ac ->
                val custom = ac == Accent.CUSTOM
                val on = a.accent == ac || (custom && a.accent == Accent.DYNAMIC)
                val fill = if (custom) androidx.compose.ui.graphics.Brush.sweepGradient(RAINBOW)
                else androidx.compose.ui.graphics.SolidColor(ac.seed)
                // The clickable part is a 48dp circle, so the TV focus ring is round like the swatch.
                Box(Modifier.weight(1f).height(48.dp), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(48.dp).clip(CircleShape)
                            .clickable { if (custom) picking = true else ThemePrefs.set(a.copy(accent = ac)) }
                            .semantics { contentDescription = ac.label; selected = on },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(40.dp).border(2.dp, if (on) cs.onSurface else Color.Transparent, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
                                // Once a colour of your own is in use, the rainbow rim holds it in the middle.
                                if (custom && a.accent == Accent.CUSTOM) Box(Modifier.size(20.dp).clip(CircleShape).background(a.seed))
                                else if (custom && a.accent == Accent.DYNAMIC) Box(Modifier.size(20.dp).clip(CircleShape).background(LocalAccent.current))
                            }
                        }
                    }
                }
            }
        }
        if (picking) YourChoiceSheet(a, onDismiss = { picking = false })
    }
}

private val RAINBOW = listOf(
    Color(0xFFFF4D4D), Color(0xFFFFC230), Color(0xFF7BE05A), Color(0xFF2ED1C4), Color(0xFF35A4F4),
    Color(0xFF9B5CF6), Color(0xFFF2557A), Color(0xFFFF4D4D),
)

/**
 * "Your choice": a sheet with a hue bar and a shade bar (pale .. full .. deep) and a live preview. The colour
 * is applied on "Use this colour", so dragging doesn't redraw the whole app. On Android 12+ phones a switch
 * swaps the bars for the wallpaper's colour (what the old rainbow swatch did on its own).
 */
@Composable
private fun YourChoiceSheet(a: Appearance, onDismiss: () -> Unit) {
    val tv = dev.arrhub.tv.LocalIsTv.current
    val canWallpaper = !tv && android.os.Build.VERSION.SDK_INT >= 31
    var hue by remember { mutableStateOf(a.customHue) }
    var shade by remember { mutableStateOf(a.customShade) }
    var wallpaper by remember { mutableStateOf(canWallpaper && a.accent == Accent.DYNAMIC) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val wallColour = remember(ctx) {
        if (android.os.Build.VERSION.SDK_INT >= 31) androidx.compose.material3.dynamicDarkColorScheme(ctx).primary else Accent.GOLD.seed
    }
    val picked = if (wallpaper) wallColour else customAccent(hue, shade)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Your choice") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp).clip(CircleShape).background(picked))
                    androidx.compose.foundation.layout.Spacer(Modifier.size(14.dp))
                    Column {
                        Text(if (wallpaper) "Wallpaper colour" else "Any colour you like", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                        Text(hex(picked), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (!wallpaper) {
                    SectionLabel("Colour", Modifier.padding(top = 20.dp, bottom = 8.dp))
                    ColourBar(
                        brush = androidx.compose.ui.graphics.Brush.horizontalGradient((0..12).map { customAccent(it * 30f, 0.5f) }),
                        value = hue / 360f, thumb = customAccent(hue, 0.5f), step = 1f / 72f, label = "Colour",
                        onChange = { hue = (it * 360f).coerceIn(0f, 359.9f) },
                    )
                    SectionLabel("Shade", Modifier.padding(top = 18.dp, bottom = 8.dp))
                    ColourBar(
                        brush = androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(customAccent(hue, 0f), customAccent(hue, 0.5f), customAccent(hue, 1f))),
                        value = shade, thumb = picked, step = 0.05f, label = "Shade",
                        onChange = { shade = it.coerceIn(0f, 1f) },
                    )
                }
                if (canWallpaper) {
                    androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
                    SwitchLine("Match my wallpaper", wallpaper, { wallpaper = it })
                }
            }
        },
        confirmButton = {
            // The button wears the colour being picked, as a second preview.
            Button(
                onClick = {
                    ThemePrefs.set(a.copy(accent = if (wallpaper) Accent.DYNAMIC else Accent.CUSTOM, customHue = hue, customShade = shade))
                    onDismiss()
                },
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = picked, contentColor = onColorFor(picked)),
            ) { Text("Use this colour") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun hex(c: Color): String = "#%06X".format(c.toArgb() and 0xFFFFFF)

/**
 * A pill-shaped colour bar with a round handle. Drag or tap to pick; on TV it takes focus and Left/Right
 * move the handle by [step] (with a white ring while focused).
 */
@Composable
private fun ColourBar(
    brush: androidx.compose.ui.graphics.Brush,
    value: Float,
    thumb: Color,
    step: Float,
    label: String,
    onChange: (Float) -> Unit,
) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val ring = MaterialTheme.colorScheme.onSurface
    val latest = androidx.compose.runtime.rememberUpdatedState(onChange)
    val current = androidx.compose.runtime.rememberUpdatedState(value)
    Box(
        Modifier.fillMaxWidth().height(40.dp)
            .then(Modifier.tvOwnRing())
            .semantics { contentDescription = label }
            .onPreviewKeyEvent { e ->
                if (e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    androidx.compose.ui.input.key.Key.DirectionLeft -> { latest.value((current.value - step).coerceIn(0f, 1f)); true }
                    androidx.compose.ui.input.key.Key.DirectionRight -> { latest.value((current.value + step).coerceIn(0f, 1f)); true }
                    else -> false
                }
            }
            .focusable(interactionSource = source)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    latest.value((down.position.x / size.width).coerceIn(0f, 1f))
                    drag(down.id) { ch -> ch.consume(); latest.value((ch.position.x / size.width).coerceIn(0f, 1f)) }
                }
            }
            .drawBehind {
                val h = size.height
                val barH = 28.dp.toPx()
                val top = (h - barH) / 2
                drawRoundRect(brush, topLeft = androidx.compose.ui.geometry.Offset(0f, top), size = androidx.compose.ui.geometry.Size(size.width, barH), cornerRadius = androidx.compose.ui.geometry.CornerRadius(barH / 2))
                if (focused) drawRoundRect(
                    ring, topLeft = androidx.compose.ui.geometry.Offset(-4.dp.toPx(), top - 4.dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(size.width + 8.dp.toPx(), barH + 8.dp.toPx()),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(barH / 2 + 4.dp.toPx()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()),
                )
                val r = 17.dp.toPx()
                val x = (value.coerceIn(0f, 1f) * (size.width - 2 * r)) + r
                drawCircle(Color.White, r, androidx.compose.ui.geometry.Offset(x, h / 2))
                drawCircle(thumb, r - 4.dp.toPx(), androidx.compose.ui.geometry.Offset(x, h / 2))
            },
    )
}

@Composable
private fun AboutSection() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val version = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    }
    // Focusable on TV so the remote can scroll down to it (nothing else below it takes focus).
    Column(Modifier.fillMaxWidth().tvFocusable().padding(horizontal = 20.dp, vertical = 8.dp)) {
        SectionLabel("About", Modifier.padding(top = 16.dp))
        androidx.compose.foundation.layout.Spacer(Modifier.height(6.dp))
        Text(
            "Plundarr is a client for your own self-hosted Radarr, Sonarr and Jellyfin. " +
                "It has no servers or media of its own, and talks only to the servers you add.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (version.isNotBlank()) {
            androidx.compose.foundation.layout.Spacer(Modifier.height(6.dp))
            Text("Version $version", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
    }
}
