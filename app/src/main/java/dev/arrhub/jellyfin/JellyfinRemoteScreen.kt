package dev.arrhub.jellyfin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import dev.arrhub.ui.ArtGround
import dev.arrhub.ui.BackButton
import dev.arrhub.ui.BigTitle
import dev.arrhub.ui.GlassArt
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.LocalAccent
import dev.arrhub.ui.LocalGlassArt
import dev.arrhub.ui.MainButton
import dev.arrhub.ui.MessagePage
import dev.arrhub.ui.PickSheet
import dev.arrhub.ui.Prose
import dev.arrhub.ui.ScreenHeader
import dev.arrhub.ui.SlimRow
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.glassSource
import dev.arrhub.ui.onColorFor
import dev.arrhub.ui.rememberSoftArt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val POLL_MS = 2_000L

/** Lists the devices with Plundarr or Jellyfin open and controls the chosen one. Polls the server while open. */
@Composable
fun JellyfinRemoteScreen(config: JellyfinConfig, onBack: () -> Unit) {
    val client = remember(config) { JellyfinClient(config) }
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var sessions by remember { mutableStateOf<List<JfSession>?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    // Only on opening: going back to the list has to stay there.
    var jumped by rememberSaveable { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(client, refreshTick) {
        // Only poll while the screen is visible, so it doesn't drain the battery in the background.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) {
            try {
                val list = client.sessions()
                sessions = list
                loadError = null
                // Jump straight to the device when exactly one that can be controlled is playing.
                if (selectedId == null && !jumped) list.filter { it.controllable && it.nowPlaying != null }.singleOrNull()?.let { selectedId = it.id }
                jumped = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadError = e.message ?: "Couldn't reach Jellyfin."
            }
            delay(POLL_MS)
        } }
    }

    /** Sends a command, says what went wrong, and refreshes right away so the screen catches up. */
    fun send(block: suspend JellyfinClient.() -> Unit) {
        scope.launch {
            try {
                client.block()
                delay(350)
                refreshTick++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                dev.arrhub.ui.say(ctx, e.message ?: "That didn't work.")
            }
        }
    }

    BackHandler(selectedId != null) { selectedId = null }
    val list = sessions
    val selected = list?.firstOrNull { it.id == selectedId }
    val cs = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = cs.background, contentColor = cs.onBackground) {
        if (selected != null) DeviceRemote(selected, client, loadError, ::send) { selectedId = null }
        else Column(Modifier.fillMaxSize()) {
            val gone = selectedId != null && list != null
            ScreenHeader("TV remote", if (gone) ({ selectedId = null }) else onBack, if (gone) "Devices" else "Activity")
            when {
                list == null && loadError != null -> MessagePage("Can’t reach Jellyfin", loadError!!, parrot = dev.arrhub.R.drawable.parrot_offline) { MainButton("Try again", { refreshTick++ }, icon = Glyph.Restart) }
                list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                gone -> MessagePage("That device isn’t connected any more", "Open Plundarr or Jellyfin on it, then choose it again.", glyph = Glyph.Tv) { MainButton("See the devices", { selectedId = null }) }
                list.isEmpty() && loadError == null -> MessagePage("Nothing is playing", parrot = dev.arrhub.R.drawable.parrot_remote)
                else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp)) {
                    loadError?.let { Prose(it, Modifier.padding(bottom = 8.dp), 15.sp, cs.error) }
                    list.forEach { s ->
                        SlimRow(
                            s.deviceName, if (s.controllable) ({ selectedId = s.id }) else null, glyph = if (s.onTv) Glyph.Tv else Glyph.Servers,
                            sub = if (!s.controllable) "This app can’t be controlled from here" else s.nowPlaying?.let { (if (s.isPaused) "Paused: " else "Playing ") + it.title } ?: "Nothing playing",
                            height = 76.dp, chevron = s.controllable, enabled = s.controllable,
                        )
                    }
                    Prose((if (list.isEmpty()) "Nothing to control right now. " else "Not in the list? ") + "Open Plundarr or Jellyfin on that device first.", Modifier.padding(top = 12.dp), 15.5.sp)
                }
            }
        }
    }
}

@Composable
private fun DeviceRemote(s: JfSession, client: JellyfinClient, staleError: String?, send: (suspend JellyfinClient.() -> Unit) -> Unit, onDevices: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val np = s.nowPlaying
    var wideFailed by remember(np?.id) { mutableStateOf(false) }
    val picture = np?.let { if (wideFailed) client.imageUrl(it.id) else client.backdropUrl(it.id) }
    val art = remember { GlassArt() }
    art.image = rememberSoftArt(picture)
    val canMove = s.supports("MoveUp") || s.supports("Select")
    var moving by rememberSaveable(s.id) { mutableStateOf(false) }
    val scroll = rememberScrollState()

    ArtGround(picture) {
        if (picture != null) Box(
            Modifier.fillMaxWidth().height(380.dp).graphicsLayer { translationY = -scroll.value.toFloat(); compositingStrategy = CompositingStrategy.Offscreen }.glassSource(art),
        ) {
            AsyncImage(picture, null, contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -1f), onError = { wideFailed = true }, modifier = Modifier.matchParentSize())
            val veil = cs.background
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to veil.copy(alpha = 0.4f), 0.25f to veil.copy(alpha = 0.2f), 0.6f to veil.copy(alpha = 0.5f), 1f to veil.copy(alpha = 0.6f))))
            Box(Modifier.matchParentSize().drawBehind { drawRect(Brush.verticalGradient(0.55f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn) })
        }
        CompositionLocalProvider(LocalGlassArt provides if (picture != null) art else null) {
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).statusBarsPadding().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                    BackButton("Devices", onDevices)
                    Spacer(Modifier.height(if (np != null) 54.dp else 24.dp))
                    SlimText(s.deviceName, 15.5.sp, FontWeight.Medium, fit = true)
                    BigTitle(np?.title ?: "Nothing playing", size = 32f)
                    np?.let(::whichOne)?.let { SlimText(it, 16.sp, FontWeight.Normal, fit = true) }
                    staleError?.let { Prose(it, Modifier.padding(top = 6.dp), 15.sp, cs.error) }
                }
                Spacer(Modifier.height(14.dp))
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    val around = canMove && (moving || np == null)
                    if (np != null && !around) Where(s, np.runTimeTicks?.takeIf { it > 0 }, send)
                    if (np != null && canMove) Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                        Choice("Playing", !around, Modifier.weight(1f)) { moving = false }
                        Choice("Move around", around, Modifier.weight(1f)) { moving = true }
                    }
                    if (around) Arrows(s, send)
                    else {
                        if (np != null) Playback(s, client, send)
                        else Prose("Start something on that device, or choose a movie or an episode here and press Another device.", Modifier.padding(bottom = 10.dp))
                        Volume(s, send)
                        if (np != null) More(s, np, send)
                    }
                }
            }
        }
    }
}

/** "Season 2, episode 5 · Pop", a movie's year, or who made the music. */
private fun whichOne(np: JfNowPlaying): String? =
    if (np.seriesName != null) listOfNotNull(if (np.season != null && np.episode != null) (if (np.season == 0) "Special ${np.episode}" else "Season ${np.season}, episode ${np.episode}") else null, np.name).joinToString(" · ")
    else np.subtitle

@Composable
private fun Where(s: JfSession, run: Long?, send: (suspend JellyfinClient.() -> Unit) -> Unit) {
    if (run == null) return
    // Ticks twice a second so the bar moves between polls.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(500) } }
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shown = dragging ?: (s.positionAt(now).toFloat() / run).coerceIn(0f, 1f)
    val ink = LocalAccent.current
    val rest = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.29f)
    PlainSlider(
        value = shown,
        onValueChange = { dragging = it },
        onValueChangeFinished = {
            val target = ((dragging ?: shown) * run).toLong()
            dragging = null
            send { playstate(s.id, "Seek", target) }
        },
        enabled = s.canSeek && s.supportsMediaControl,
        modifier = Modifier.fillMaxWidth().height(30.dp).wider(9.dp).semantics { contentDescription = "Where it is" },
        colors = SliderDefaults.colors(thumbColor = ink, activeTrackColor = ink, inactiveTrackColor = rest, disabledThumbColor = ink, disabledActiveTrackColor = ink, disabledInactiveTrackColor = rest),
        thumbSize = 18.dp, trackHeight = 6.dp,
    )
    val at = (shown * run).toLong() / TICKS_PER_MS
    Row(Modifier.fillMaxWidth()) {
        SlimText(clockMs(at), 14.5.sp, FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        SlimText(leftWords(run / TICKS_PER_MS - at), 14.5.sp, FontWeight.Medium)
    }
}

/** One of two choices side by side: white is where you are. */
@Composable
private fun Choice(label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(15.dp)
    val fill = LocalAccent.current
    Box(
        modifier.padding(horizontal = 4.dp).height(46.dp).focusRing(shape).clip(shape).then(if (on) Modifier.background(fill) else Modifier).clickable(role = Role.Tab, onClick = onClick).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) { SlimText(label, 16.sp, FontWeight.Medium, if (on) onColorFor(fill) else MaterialTheme.colorScheme.onBackground, fit = true) }
}

/** An icon over its word, or beside it with [across]; [white] is the one main button. */
@Composable
private fun Key(
    label: String, icon: ImageVector?, onClick: () -> Unit, modifier: Modifier, enabled: Boolean = true, white: Boolean = false, across: Boolean = false,
    corner: Dp = 18.dp, iconSize: Dp = 24.dp, text: TextUnit = 14.5.sp, says: String = label,
) {
    val shape = RoundedCornerShape(corner)
    val fill = LocalAccent.current
    val ink = if (white) onColorFor(fill) else MaterialTheme.colorScheme.onBackground
    val box = modifier.alpha(if (enabled) 1f else 0.4f).focusRing(shape).clip(shape).then(if (white) Modifier.background(fill) else Modifier)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = says }.padding(horizontal = 4.dp)
    val parts = @Composable {
        if (icon != null) Icon(icon, null, Modifier.size(iconSize), tint = ink)
        if (label.isNotEmpty()) SlimText(label, text, FontWeight.Medium, ink, fit = true)
    }
    if (across) Row(box, Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) { parts() }
    else Column(box, Arrangement.spacedBy(7.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { parts() }
}

@Composable
private fun Three(top: Dp, gap: Dp = 10.dp, content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().padding(top = top), Arrangement.spacedBy(gap, Alignment.CenterHorizontally), Alignment.CenterVertically, content)

@Composable
private fun Playback(s: JfSession, client: JellyfinClient, send: (suspend JellyfinClient.() -> Unit) -> Unit) {
    // As far as the Skip buttons setting says, like the player.
    val back = client.config.skipBackSec
    val ahead = client.config.skipForwardSec
    val canSkip = s.canSeek && s.supportsMediaControl
    fun jump(seconds: Int) = send { playstate(s.id, "Seek", (s.positionAt(System.currentTimeMillis()) + seconds * 1_000L * TICKS_PER_MS).coerceAtLeast(0)) }
    Three(22.dp) {
        val m = Modifier.weight(96f).height(84.dp)
        Key("Back $back", Glyph.Restart, { jump(-back) }, m, canSkip, corner = 22.dp, iconSize = 28.dp, says = "Back $back seconds")
        Key(if (s.isPaused) "Play" else "Pause", if (s.isPaused) Glyph.Play else Glyph.Pause, { send { playstate(s.id, if (s.isPaused) "Unpause" else "Pause") } }, Modifier.weight(108f).height(84.dp), white = true, corner = 22.dp, iconSize = 30.dp)
        Key("Forward $ahead", Glyph.Forward, { jump(ahead) }, m, canSkip, corner = 22.dp, iconSize = 28.dp, says = "Forward $ahead seconds")
    }
}

@Composable
private fun Volume(s: JfSession, send: (suspend JellyfinClient.() -> Unit) -> Unit) {
    val canSet = s.supports("SetVolume") && s.volume != null
    val canStep = s.supports("VolumeUp") || canSet
    if (!canStep && !s.supports("ToggleMute")) return
    fun step(by: Int) = if (canSet) send { setVolume(s.id, ((s.volume ?: 0) + by).coerceIn(0, 100)) } else send { command(s.id, if (by < 0) "VolumeDown" else "VolumeUp") }
    Three(10.dp) {
        val m = Modifier.weight(1f).height(66.dp)
        Key("Quieter", Glyph.VolumeLow, { step(-10) }, m, canStep)
        Key(if (s.isMuted) "Sound on" else "Mute", if (s.isMuted) Glyph.Volume else Glyph.Mute, { send { command(s.id, "ToggleMute") } }, m, s.supports("ToggleMute"))
        Key("Louder", Glyph.Volume, { step(10) }, m, canStep)
    }
}

@Composable
private fun More(s: JfSession, np: JfNowPlaying, send: (suspend JellyfinClient.() -> Unit) -> Unit) {
    var picking by remember { mutableStateOf<String?>(null) }
    val showSubs = np.subtitles.isNotEmpty() && s.supports("SetSubtitleStreamIndex")
    val showAudio = np.audio.size > 1 && s.supports("SetAudioStreamIndex")
    val subs = trackNames(np.subtitles); val audio = trackNames(np.audio)
    val sub = np.subtitles.indexOfFirst { it.index == s.subtitleIndex }
    val sound = np.audio.indexOfFirst { it.index == s.audioIndex }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        if (showSubs) SlimRow("Subtitles", { picking = "Subtitles" }, glyph = Glyph.Subs, value = subs.getOrNull(sub) ?: "Off", height = 56.dp, chevron = true)
        if (showAudio) SlimRow("Audio", { picking = "Audio" }, glyph = Glyph.Volume, value = audio.getOrNull(sound), height = 56.dp, chevron = true)
    }
    Three(8.dp, 6.dp) {
        val m = Modifier.weight(1f).height(50.dp)
        Key("Previous", Glyph.Previous, { send { playstate(s.id, "PreviousTrack") } }, m, across = true, corner = 15.dp, iconSize = 18.dp, text = 15.sp)
        Key("Next", Glyph.Next, { send { playstate(s.id, "NextTrack") } }, m, across = true, corner = 15.dp, iconSize = 18.dp, text = 15.sp)
        Key("Stop", null, { send { playstate(s.id, "Stop") } }, m, across = true, corner = 15.dp, text = 15.sp)
    }
    when (picking) {
        "Subtitles" -> PickSheet("Subtitles", listOf("Off") + subs, sub + 1, { picking = null }) { i -> send { setSubtitles(s.id, if (i == 0) -1 else np.subtitles[i - 1].index) } }
        "Audio" -> PickSheet("Audio", audio, sound, { picking = null }) { i -> send { setAudio(s.id, np.audio[i].index) } }
    }
}

/** Jellyfin says "English - DTS-HD MA - 5.1 - Default": "English 5.1" is enough, unless two would read the same. */
private fun trackNames(tracks: List<JfStream>): List<String> {
    val keep = Regex("\\d\\.\\d|stereo|mono|sdh|forced|commentary", RegexOption.IGNORE_CASE)
    val short = tracks.map { t ->
        val p = t.title.split(" - ").map(String::trim).filter(String::isNotEmpty)
        if (p.size < 2) t.title else (listOf(p[0]) + p.drop(1).filter { keep.matches(it) }.map { if (it.equals("stereo", true) || it.equals("mono", true)) it.lowercase() else it }).joinToString(" ")
    }
    return short.mapIndexed { i, n -> if (short.count { it == n } > 1) tracks[i].title else n }
}

@Composable
private fun Arrows(s: JfSession, send: (suspend JellyfinClient.() -> Unit) -> Unit) {
    fun go(name: String) = send { command(s.id, name) }
    val side = Modifier.size(100.dp, 86.dp)
    Spacer(Modifier.height(22.dp))
    Key("", Glyph.ChevronUp, { go("MoveUp") }, side, iconSize = 34.dp, says = "Up")
    Three(10.dp) {
        Key("", Glyph.Back, { go("MoveLeft") }, side, iconSize = 34.dp, says = "Left")
        Key("OK", null, { go("Select") }, side, white = true, corner = 24.dp, text = 24.sp)
        Key("", Glyph.ChevronRight, { go("MoveRight") }, side, iconSize = 34.dp, says = "Right")
    }
    Spacer(Modifier.height(10.dp))
    Key("", Glyph.ChevronDown, { go("MoveDown") }, side, iconSize = 34.dp, says = "Down")
    Three(18.dp, 6.dp) {
        val m = Modifier.weight(1f).height(54.dp)
        Key("Back", Glyph.Back, { go("Back") }, m, across = true, corner = 15.dp, iconSize = 20.dp, text = 16.sp)
        Key("Home", Glyph.Film, { go("GoHome") }, m, across = true, corner = 15.dp, iconSize = 20.dp, text = 16.sp)
        if (s.supports("ToggleOsdMenu")) Key("Menu", Glyph.ListView, { go("ToggleOsdMenu") }, m, across = true, corner = 15.dp, iconSize = 20.dp, text = 16.sp)
    }
    if (s.nowPlaying == null) Volume(s, send)
}
