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
import androidx.compose.foundation.shape.RoundedCornerShape
import dev.arrhub.tv.tvPicture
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
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.saveable.rememberSaveable
import dev.arrhub.auth.ArrService
import dev.arrhub.auth.CredentialStore
import dev.arrhub.auth.LogoutDialog
import dev.arrhub.auth.ServerConfig
import dev.arrhub.jellyfin.JellyfinConfig

/** The pages of Settings. Phones push them over the list; a TV shows them beside it. */
enum class SettingsPage { SERVERS, RADARR, SONARR, PROWLARR, PROWLARR_SERVER, JELLYFIN, PLAYBACK, NOTIFICATIONS, APPEARANCE, COPY, SAVE_BACKUP, UPDATES, ABOUT }

/** Settings on phones: the list with the theme and accent under it, and the pages it opens. */
@Composable
fun SettingsScreen(store: CredentialStore, configs: Map<ArrService, ServerConfig>, jellyfin: JellyfinConfig?, onBack: () -> Unit, onLoggedOut: () -> Unit) {
    var stack by rememberSaveable { mutableStateOf(listOf<SettingsPage>()) }
    val updates = dev.arrhub.update.rememberUpdates()
    val scroll = rememberScrollState()
    var confirmLogout by remember { mutableStateOf(false) }
    val open = { p: SettingsPage -> stack = stack + p }
    val back = { stack = stack.dropLast(1) }
    androidx.activity.compose.BackHandler(enabled = stack.isNotEmpty()) { back() }
    stack.lastOrNull()?.let { page ->
        androidx.compose.runtime.key(page) { SettingsPageView(page, store, jellyfin, updates, open, back) }
        return
    }
    val all by store.allConfigs.collectAsState(initial = configs)
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Settings", null)
        SettingsBody(scroll) {
            val signedOut = rememberSignedOut(jellyfin)
            SlimRow(
                "Servers", { open(SettingsPage.SERVERS) }, glyph = Glyph.Servers, glyphColor = LocalAccent.current, chevron = true,
                // A 401 never deletes the saved sign-in; it only shows here until the user signs in again.
                sub = if (signedOut) "Jellyfin signed you out" else serverNames(all, jellyfin).joinToString(", ").ifEmpty { "Add Radarr or Sonarr" },
                subColor = if (signedOut) MaterialTheme.colorScheme.error else Color.Unspecified,
            )
            SlimRow("Playback", { open(SettingsPage.PLAYBACK) }, glyph = Glyph.Jellyfin, glyphColor = SettingsGlyph.jellyfin(), sub = "Quality, subtitles, skipping", chevron = true)
            SlimRow("Notifications", { open(SettingsPage.NOTIFICATIONS) }, glyph = Glyph.Bell, sub = notificationSummary(jellyfin?.isReady == true), chevron = true)
            SlimRow("Copy and back up", { open(SettingsPage.COPY) }, glyph = Glyph.Devices, sub = "Move this setup or save it", chevron = true)
            SlimRow(
                "Updates", { open(SettingsPage.UPDATES) }, glyph = Glyph.Update, sub = updates.summary, chevron = true, divider = false,
                glyphColor = if (updates.available) LocalAccent.current else Color.Unspecified, subColor = if (updates.available) LocalAccent.current else Color.Unspecified,
            )
            AppearanceSection()
            androidx.compose.foundation.layout.Spacer(Modifier.height(22.dp))
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            SlimRow("About", { open(SettingsPage.ABOUT) }, height = 52.dp, chevron = true)
            SlimRow("Log out", { confirmLogout = true }, height = 52.dp, divider = false, trailing = { Icon(Glyph.LogOut, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) })
        }
    }
    if (confirmLogout) LogoutDialog(store = store, onDismiss = { confirmLogout = false }, onLoggedOut = { confirmLogout = false; onLoggedOut() })
}

/** One page of Settings. [back] is null for a page beside the TV's list, which needs no title or arrow. */
@Composable
fun SettingsPageView(
    page: SettingsPage, store: CredentialStore, jellyfin: JellyfinConfig?, updates: dev.arrhub.update.Updates,
    open: (SettingsPage) -> Unit, back: (() -> Unit)?,
) {
    val leave = back ?: {}
    when (page) {
        SettingsPage.SERVERS -> ServersPage(store, jellyfin, open, back)
        SettingsPage.RADARR -> dev.arrhub.auth.ServerPage(store, ArrService.RADARR, onDone = leave, onBack = leave)
        SettingsPage.SONARR -> dev.arrhub.auth.ServerPage(store, ArrService.SONARR, onDone = leave, onBack = leave)
        SettingsPage.PROWLARR_SERVER -> dev.arrhub.auth.ServerPage(store, ArrService.PROWLARR, onDone = leave, onBack = leave)
        SettingsPage.PROWLARR -> {
            val prowlarr by store.prowlarr.collectAsState(initial = null)
            prowlarr?.let { ProwlarrScreen(it, onBack = leave, onServer = { open(SettingsPage.PROWLARR_SERVER) }) }
        }
        SettingsPage.JELLYFIN -> dev.arrhub.jellyfin.JellyfinSetupScreen(
            dev.arrhub.AppGraph.jellyfinStore, onDone = leave, onBack = leave, onPlayback = { open(SettingsPage.PLAYBACK) },
        )
        SettingsPage.PLAYBACK -> dev.arrhub.jellyfin.PlaybackPage(jellyfin, back, onSignIn = { open(SettingsPage.JELLYFIN) })
        SettingsPage.NOTIFICATIONS -> NotificationSettingsScreen(jellyfinReady = jellyfin?.isReady == true, onBack = back)
        SettingsPage.APPEARANCE -> SettingsFrame("Appearance", back) { AppearanceSection(); AboutText(Modifier.padding(top = 24.dp)) }
        SettingsPage.COPY -> dev.arrhub.auth.CopyBackupPage(store, back, onSaveBackup = { open(SettingsPage.SAVE_BACKUP) })
        SettingsPage.SAVE_BACKUP -> dev.arrhub.auth.BackupScreen(store, onBack = leave)
        SettingsPage.UPDATES -> dev.arrhub.update.UpdatesPage(updates, back)
        SettingsPage.ABOUT -> SettingsFrame("About", back) { AboutText(Modifier.padding(top = 12.dp)) }
    }
}

/** A settings page: the title with its back arrow (not beside the TV's list), then the scrolling body. */
@Composable
fun SettingsFrame(title: String, onBack: (() -> Unit)?, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {}, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize()) {
        if (onBack != null) ScreenHeader(title, onBack, actions)
        SettingsBody(content = content)
    }

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.SettingsBody(
    scroll: androidx.compose.foundation.ScrollState = rememberScrollState(),
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val tv = dev.arrhub.tv.LocalIsTv.current
    Column(
        Modifier.weight(1f).fillMaxWidth().readableWidth().verticalScroll(scroll).navigationBarsPadding()
            .padding(start = if (tv) 4.dp else 20.dp, end = if (tv) 4.dp else 20.dp, top = if (tv) 4.dp else 8.dp, bottom = 24.dp),
        content = content,
    )
}

/** The servers that are set up, in the order the Servers page lists them. */
fun serverNames(all: Map<ArrService, ServerConfig>, jellyfin: JellyfinConfig?): List<String> =
    listOfNotNull("Radarr".takeIf { ArrService.RADARR in all }, "Sonarr".takeIf { ArrService.SONARR in all }, "Jellyfin".takeIf { jellyfin?.isReady == true }, "Prowlarr".takeIf { ArrService.PROWLARR in all })

@Composable
internal fun rememberSignedOut(jellyfin: JellyfinConfig?): Boolean {
    val rejected by dev.arrhub.jellyfin.JellyfinAuthState.rejectedToken.collectAsState()
    return dev.arrhub.jellyfin.JellyfinAuthState.needsSignIn(jellyfin, rejected)
}

/** Settings > Servers: one row for each, with how it is doing. */
@Composable
private fun ServersPage(store: CredentialStore, jellyfin: JellyfinConfig?, open: (SettingsPage) -> Unit, back: (() -> Unit)?) = SettingsFrame("Servers", back) {
    val all by store.allConfigs.collectAsState(initial = emptyMap())
    val red = MaterialTheme.colorScheme.error
    @Composable fun library(service: ArrService, page: SettingsPage, kind: String, glyph: androidx.compose.ui.graphics.vector.ImageVector) {
        val config = all[service]
        // null while it is being asked.
        val ok by androidx.compose.runtime.produceState<Boolean?>(null, config) { value = null; value = config?.let { dev.arrhub.auth.ArrStatusClient().check(it).isSuccess } }
        SlimRow(
            service.displayName, { open(page) }, glyph = glyph, glyphColor = LocalAccent.current, chevron = true,
            sub = when { config == null -> "$kind · Not set up"; ok == null -> kind; ok == true -> "$kind · Connected"; else -> "$kind · Can't reach it" },
            subColor = if (config != null && ok == false) red else Color.Unspecified,
        )
    }
    library(ArrService.RADARR, SettingsPage.RADARR, "Movies", Glyph.Film)
    library(ArrService.SONARR, SettingsPage.SONARR, "Shows", Glyph.Tv)
    val signedOut = rememberSignedOut(jellyfin)
    SlimRow(
        "Jellyfin", { open(SettingsPage.JELLYFIN) }, glyph = Glyph.Jellyfin, glyphColor = SettingsGlyph.jellyfin(), chevron = true,
        sub = "Playback and remote · " + when {
            jellyfin == null -> "Not set up"
            !jellyfin.isReady -> "Sign in to turn on"
            signedOut -> "Signed out"
            else -> "Signed in"
        },
        subColor = if (signedOut) red else Color.Unspecified,
    )
    val prowlarr = all[ArrService.PROWLARR]
    SlimRow(
        "Prowlarr", { open(if (prowlarr == null) SettingsPage.PROWLARR_SERVER else SettingsPage.PROWLARR) },
        glyph = Glyph.Indexers, glyphColor = SettingsGlyph.prowlarr(), chevron = true, divider = false,
        sub = if (prowlarr == null) "Optional · Manage your indexers" else prowlarrSummary(prowlarr),
    )
}

/** Glyph colours for the Jellyfin and Prowlarr rows, darker on the light theme so they keep contrast. */
internal object SettingsGlyph {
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

/** Theme mode pills and accent colour swatches. Changes apply instantly. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSection() {
    val a by ThemePrefs.appearance.collectAsState()
    val cs = MaterialTheme.colorScheme
    Column {
        SlimHeading("Appearance")
        // One segmented switch so all four modes always fit on a single line.
        SegmentedSwitch(ThemeMode.entries.map { it.label }, ThemeMode.entries.indexOf(a.mode), { ThemePrefs.set(a.copy(mode = ThemeMode.entries[it])) }, fontSize = androidx.compose.ui.unit.TextUnit(14f, androidx.compose.ui.unit.TextUnitType.Sp))
        SlimHeading("Accent colour", bottom = 3.dp)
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
                // On a TV the tile behind the swatch turns white under the remote; the colour itself stays as it is.
                Box(Modifier.weight(1f).height(44.dp), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(10.dp))
                            .clickable { if (custom) picking = true else ThemePrefs.set(a.copy(accent = ac)) }
                            .semantics { contentDescription = ac.label; selected = on },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(40.dp).border(2.dp, if (on) cs.onSurface else Color.Transparent, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(30.dp).tvPicture(15.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
                                // Once a colour of your own is in use, the rainbow rim holds it in the middle.
                                if (custom && a.accent == Accent.CUSTOM) Box(Modifier.size(20.dp).clip(CircleShape).background(a.seed))
                                else if (custom && a.accent == Accent.DYNAMIC) Box(Modifier.size(20.dp).clip(CircleShape).background(LocalAccent.current))
                                else if (on) Icon(Glyph.Check, null, Modifier.size(18.dp), tint = onColorFor(ac.seed))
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
 * move the handle by [step] (on a white block while focused).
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
                // Under the remote: a flat white block behind the bar.
                if (focused) drawRoundRect(ring, topLeft = androidx.compose.ui.geometry.Offset(-6.dp.toPx(), 0f), size = androidx.compose.ui.geometry.Size(size.width + 12.dp.toPx(), h), cornerRadius = androidx.compose.ui.geometry.CornerRadius(10.dp.toPx()))
                drawRoundRect(brush, topLeft = androidx.compose.ui.geometry.Offset(0f, top), size = androidx.compose.ui.geometry.Size(size.width, barH), cornerRadius = androidx.compose.ui.geometry.CornerRadius(barH / 2))
                                val r = 17.dp.toPx()
                val x = (value.coerceIn(0f, 1f) * (size.width - 2 * r)) + r
                drawCircle(Color.White, r, androidx.compose.ui.geometry.Offset(x, h / 2))
                drawCircle(thumb, r - 4.dp.toPx(), androidx.compose.ui.geometry.Offset(x, h / 2))
            },
    )
}

@Composable
private fun AboutText(modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val version = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    }
    // Focusable on TV so the remote can scroll down to it (nothing else below it takes focus).
    Column(modifier.fillMaxWidth().tvFocusable().padding(if (dev.arrhub.tv.LocalIsTv.current) 14.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Plundarr is a client for your own self-hosted Radarr, Sonarr and Jellyfin. " +
                "It has no servers or media of its own, and talks only to the servers you add.",
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (version.isNotBlank()) SlimText("Version $version", 14.sp, androidx.compose.ui.text.font.FontWeight.SemiBold, MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
