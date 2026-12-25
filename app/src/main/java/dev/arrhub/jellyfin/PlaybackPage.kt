package dev.arrhub.jellyfin

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.AppGraph
import dev.arrhub.tv.LocalIsTv
import dev.arrhub.ui.AppSheet
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.MainButton
import dev.arrhub.ui.PickSheet
import dev.arrhub.ui.SegmentedSwitch
import dev.arrhub.ui.SettingsFrame
import dev.arrhub.ui.SlimHeading
import dev.arrhub.ui.SlimRow
import dev.arrhub.ui.SlimSwitchRow
import dev.arrhub.ui.subText
import kotlinx.coroutines.launch

/** Bitrate, name, and what the name alone doesn't say. */
private val QUALITIES = listOf<Triple<Int?, String, String?>>(
    Triple(null, "Original", "Direct play when possible"),
    Triple(40_000_000, "40 Mbps", null), Triple(20_000_000, "20 Mbps", null), Triple(10_000_000, "10 Mbps", null),
    Triple(6_000_000, "6 Mbps", null), Triple(3_000_000, "3 Mbps", null), Triple(1_500_000, "1.5 Mbps", "For mobile data"),
)
private val SKIPS = (5..30 step 5).toList()

private enum class Pick { QUALITY, AUDIO, SUBTITLES, SKIPS, GESTURES }

/** "Original quality", for the end of the row in Settings. */
fun playbackSummary(config: JellyfinConfig?): String? = when {
    config?.isReady != true -> null
    !config.playbackEnabled -> "Off"
    else -> (QUALITIES.firstOrNull { it.first == config.maxBitrate }?.second ?: "Original") + if (config.maxBitrate == null) " quality" else ""
}

/** Settings > Playback: everything about watching in Plundarr. Changes save straight away. */
@Composable
fun PlaybackPage(config: JellyfinConfig?, onBack: (() -> Unit)?, onSignIn: () -> Unit) = SettingsFrame("Playback", onBack) {
    if (config == null || !config.isReady) {
        Text(
            "Plundarr plays through Jellyfin. Sign in to watch your library here and choose quality, subtitles and skipping.",
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp), color = MaterialTheme.colorScheme.subText,
            modifier = Modifier.padding(vertical = 16.dp),
        )
        MainButton("Set up Jellyfin", onSignIn, Modifier.fillMaxWidth())
        return@SettingsFrame
    }
    val tv = LocalIsTv.current
    val scope = rememberCoroutineScope()
    val save: (JellyfinConfig) -> Unit = { scope.launch { AppGraph.jellyfinStore.save(it) } }
    var pick by remember { mutableStateOf<Pick?>(null) }

    val done = { pick = null }
    if (!tv) {
        val on = config.playbackEnabled
        @Composable fun flip(title: String, checked: Boolean, sub: String? = null, enabled: Boolean = on, set: (Boolean) -> JellyfinConfig) =
            SlimSwitchRow(title, checked, { save(set(it)) }, sub = sub, height = if (sub != null) 58.dp else 49.dp, size = 16.5.sp, enabled = enabled)
        @Composable fun choose(title: String, value: String, what: Pick) = SlimRow(title, { pick = what }, value = value, chevron = true, height = 49.dp, size = 16.5.sp, enabled = on)
        flip("Play in Plundarr", on, enabled = true) { config.copy(playbackEnabled = it) }
        choose("Streaming quality", QUALITIES.firstOrNull { it.first == config.maxBitrate }?.second ?: "Original", Pick.QUALITY)
        choose("Audio language", if (config.audioLanguage.isBlank()) "As in the file" else SubtitleLanguages.byCode(config.audioLanguage).name, Pick.AUDIO)
        choose("Subtitles", SubtitleLanguages.byCode(config.subtitleLanguage).name, Pick.SUBTITLES)
        flip("Turn subtitles on by themselves", config.autoSubtitles) { config.copy(autoSubtitles = it) }
        flip("Download missing subtitles", config.downloadSubtitles && config.autoSubtitles, enabled = on && config.autoSubtitles) { config.copy(downloadSubtitles = it) }
        flip("Auto skip intros and credits", config.autoSkip, "Shows only") { config.copy(autoSkip = it) }
        flip("Keep playing in the background", config.backgroundPlay) { config.copy(backgroundPlay = it) }
        flip("Swipe to seek", config.swipeSeek, "Left and right") { config.copy(swipeSeek = it) }
        flip("Swipe for brightness and volume", config.swipeBrightnessVolume, "Up and down") { config.copy(swipeBrightnessVolume = it) }
        @Composable fun step(title: String, now: Int, set: (Int) -> JellyfinConfig) = SlimRow(title, null, height = 52.dp, size = 16.5.sp, enabled = on, trailing = {
            dev.arrhub.ui.Stepper("$now s", { save(set((now - 5).coerceAtLeast(5))) }, { save(set((now + 5).coerceAtMost(30))) }, on && now > 5, on && now < 30, title)
        })
        step("Skip back", config.skipBackSec) { config.copy(skipBackSec = it) }
        step("Skip forward", config.skipForwardSec) { config.copy(skipForwardSec = it) }
        when (pick) {
            Pick.QUALITY -> PickSheet("Streaming quality", QUALITIES.map { it.second }, QUALITIES.indexOfFirst { it.first == config.maxBitrate }, done, QUALITIES.map { it.third }) { save(config.copy(maxBitrate = QUALITIES[it].first)) }
            Pick.AUDIO -> PickSheet(
                "Audio language", listOf("As in the file") + SubtitleLanguages.all.map { it.name },
                if (config.audioLanguage.isBlank()) 0 else 1 + SubtitleLanguages.all.indexOf(SubtitleLanguages.byCode(config.audioLanguage)), done,
            ) { save(config.copy(audioLanguage = if (it == 0) "" else SubtitleLanguages.all[it - 1].code)) }
            Pick.SUBTITLES -> PickSheet("Subtitles", SubtitleLanguages.all.map { it.name }, SubtitleLanguages.all.indexOf(SubtitleLanguages.byCode(config.subtitleLanguage)), done) { save(config.copy(subtitleLanguage = SubtitleLanguages.all[it].code)) }
            else -> Unit
        }
        return@SettingsFrame
    }

    SlimSwitchRow("Play in Plundarr", config.playbackEnabled, { save(config.copy(playbackEnabled = it)) }, glyph = Glyph.Jellyfin, divider = config.playbackEnabled)
    if (!config.playbackEnabled) return@SettingsFrame
    SlimRow("Streaming quality", { pick = Pick.QUALITY }, glyph = Glyph.Settings, value = QUALITIES.firstOrNull { it.first == config.maxBitrate }?.second ?: "Original", chevron = true)
    SlimRow("Audio language", { pick = Pick.AUDIO }, glyph = Glyph.Volume, value = if (config.audioLanguage.isBlank()) "File's default" else SubtitleLanguages.byCode(config.audioLanguage).name, chevron = true)
    SlimRow(
        "Subtitles", { pick = Pick.SUBTITLES }, glyph = Glyph.Subs, chevron = true,
        sub = if (config.autoSubtitles && !tv) "On automatically" else null,
        value = if (config.autoSubtitles) SubtitleLanguages.byCode(config.subtitleLanguage).name else "Off",
    )
    if (config.autoSubtitles) {
        val providers by produceState<List<String>?>(null, config.token, config.downloadSubtitles) {
            value = if (config.downloadSubtitles) runCatching { JellyfinClient(config).subtitleProviders() }.getOrNull() else null
        }
        // Only say something when the server names its downloader; an empty or hidden list proves nothing.
        SlimSwitchRow(
            "Download missing subtitles", config.downloadSubtitles, { save(config.copy(downloadSubtitles = it)) }, glyph = Glyph.Download,
            sub = providers?.takeIf { it.isNotEmpty() }?.let { "Through ${it.joinToString(", ")}" },
        )
    }
    SlimSwitchRow("Auto skip", config.autoSkip, { save(config.copy(autoSkip = it)) }, glyph = Glyph.SkipAhead, sub = if (tv) null else "Shows only")
    if (!tv) SlimSwitchRow("Background play", config.backgroundPlay, { save(config.copy(backgroundPlay = it)) }, glyph = Glyph.Headphones)
    SlimRow("Skip buttons", { pick = Pick.SKIPS }, glyph = Glyph.Timing, value = "−${config.skipBackSec} s, +${config.skipForwardSec} s", chevron = true, divider = !tv)
    // The TV player has no touch screen.
    if (!tv) SlimRow(
        "Swipe gestures", { pick = Pick.GESTURES }, glyph = Glyph.Gesture, chevron = true, divider = false,
        value = listOf(config.swipeSeek, config.swipeBrightnessVolume).count { it }.let { if (it == 0) "Off" else "$it on" },
    )

    when (pick) {
        Pick.QUALITY -> PickSheet("Streaming quality", QUALITIES.map { it.second }, QUALITIES.indexOfFirst { it.first == config.maxBitrate }, done, QUALITIES.map { it.third }) { save(config.copy(maxBitrate = QUALITIES[it].first)) }
        Pick.AUDIO -> PickSheet(
            "Audio language", listOf("The file's default") + SubtitleLanguages.all.map { it.name },
            if (config.audioLanguage.isBlank()) 0 else 1 + SubtitleLanguages.all.indexOf(SubtitleLanguages.byCode(config.audioLanguage)), done,
        ) { save(config.copy(audioLanguage = if (it == 0) "" else SubtitleLanguages.all[it - 1].code)) }
        Pick.SUBTITLES -> PickSheet(
            "Subtitles", listOf("Off") + SubtitleLanguages.all.map { it.name },
            if (!config.autoSubtitles) 0 else 1 + SubtitleLanguages.all.indexOf(SubtitleLanguages.byCode(config.subtitleLanguage)), done,
            listOf("Turn them on yourself in the player"),
        ) { save(if (it == 0) config.copy(autoSubtitles = false) else config.copy(autoSubtitles = true, subtitleLanguage = SubtitleLanguages.all[it - 1].code)) }
        Pick.SKIPS -> AppSheet(done, "Skip buttons") {
            SlimHeading("Back, seconds", top = 8.dp)
            SegmentedSwitch(SKIPS.map { "$it" }, SKIPS.indexOf(config.skipBackSec), { save(config.copy(skipBackSec = SKIPS[it])) }, fontSize = 14.sp)
            SlimHeading("Forward, seconds")
            SegmentedSwitch(SKIPS.map { "$it" }, SKIPS.indexOf(config.skipForwardSec), { save(config.copy(skipForwardSec = SKIPS[it])) }, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
        }
        Pick.GESTURES -> AppSheet(done, "Swipe gestures") {
            SlimSwitchRow("Swipe to seek", config.swipeSeek, { save(config.copy(swipeSeek = it)) }, sub = "Left and right", height = 60.dp)
            SlimSwitchRow("Swipe for brightness and volume", config.swipeBrightnessVolume, { save(config.copy(swipeBrightnessVolume = it)) }, sub = "Up and down", height = 60.dp, divider = false)
        }
        null -> Unit
    }
}
