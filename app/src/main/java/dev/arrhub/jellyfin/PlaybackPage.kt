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
/** What each quality is good for, on a TV. */
private val TV_QUALITY = listOf("Best picture", "Good for 4K", "Good for 4K on slower Wi-Fi", "Good for 1080p", "A little softer", "For a slow connection", "For a very slow connection")
private val SKIPS = (5..30 step 5).toList()

private enum class Pick { QUALITY, AUDIO, SUBTITLES, BACK, FORWARD }

/** "Original quality", for the end of the row in Settings. */
fun playbackSummary(config: JellyfinConfig?): String? = when {
    config?.isReady != true -> null
    !config.playbackEnabled -> "Off"
    else -> (QUALITIES.firstOrNull { it.first == config.maxBitrate }?.second ?: "Original") + if (config.maxBitrate == null) " quality" else ""
}

/** Settings > Playback: everything about watching in Plundarr. Changes save straight away. */
@Composable
fun PlaybackPage(config: JellyfinConfig?, onBack: (() -> Unit)?, onSignIn: () -> Unit) = SettingsFrame("Playback", onBack) {
    val tv = LocalIsTv.current
    if (config == null || !config.isReady) {
        if (tv) androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            dev.arrhub.ui.Prose("Plundarr plays through Jellyfin. Sign in to watch your library here and choose quality, subtitles and skipping.", size = 17.5.sp)
            MainButton("Sign in to Jellyfin", onSignIn, Modifier.padding(top = 22.dp))
        }
        if (tv) return@SettingsFrame
        Text(
            "Plundarr plays through Jellyfin. Sign in to watch your library here and choose quality, subtitles and skipping.",
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp), color = MaterialTheme.colorScheme.subText,
            modifier = Modifier.padding(vertical = 16.dp),
        )
        MainButton("Set up Jellyfin", onSignIn, Modifier.fillMaxWidth())
        return@SettingsFrame
    }
    val scope = rememberCoroutineScope()
    val save: (JellyfinConfig) -> Unit = { scope.launch { AppGraph.jellyfinStore.save(it) } }
    var pick by remember { mutableStateOf<Pick?>(null) }

    val done = { pick = null }
    run {
        val on = config.playbackEnabled
        @Composable fun flip(title: String, checked: Boolean, sub: String? = null, enabled: Boolean = on, set: (Boolean) -> JellyfinConfig) =
            SlimSwitchRow(title, checked, { save(set(it)) }, sub = sub.takeIf { !tv }, height = if (tv) 53.dp else if (sub != null) 58.dp else 49.dp, size = 16.5.sp, enabled = enabled, value = if (tv) sub else null)
        @Composable fun choose(title: String, value: String, what: Pick) = SlimRow(title, { pick = what }, value = value, chevron = true, height = if (tv) 53.dp else 49.dp, size = 16.5.sp, enabled = on)
        flip(if (tv) "Play on this TV" else "Play in Plundarr", on, enabled = true) { config.copy(playbackEnabled = it) }
        choose("Streaming quality", QUALITIES.firstOrNull { it.first == config.maxBitrate }?.second ?: "Original", Pick.QUALITY)
        choose("Audio language", if (config.audioLanguage.isBlank()) "As in the file" else SubtitleLanguages.byCode(config.audioLanguage).name, Pick.AUDIO)
        val language = SubtitleLanguages.byCode(config.subtitleLanguage).name
        choose("Subtitles", if (!tv) language else if (config.autoSubtitles) "$language, on by themselves" else "Off", Pick.SUBTITLES)
        if (!tv) flip("Turn subtitles on by themselves", config.autoSubtitles) { config.copy(autoSubtitles = it) }
        flip("Download missing subtitles", config.downloadSubtitles && config.autoSubtitles, enabled = on && config.autoSubtitles) { config.copy(downloadSubtitles = it) }
        flip("Auto skip intros and credits", config.autoSkip, "Shows only") { config.copy(autoSkip = it) }
        if (!tv) flip("Keep playing in the background", config.backgroundPlay) { config.copy(backgroundPlay = it) }
        if (!tv) flip("Swipe to seek", config.swipeSeek, "Left and right") { config.copy(swipeSeek = it) }
        if (!tv) flip("Swipe for brightness and volume", config.swipeBrightnessVolume, "Up and down") { config.copy(swipeBrightnessVolume = it) }
        @Composable fun step(title: String, now: Int, set: (Int) -> JellyfinConfig) = SlimRow(title, null, height = 52.dp, size = 16.5.sp, enabled = on, trailing = {
            dev.arrhub.ui.Stepper("$now s", { save(set((now - 5).coerceAtLeast(5))) }, { save(set((now + 5).coerceAtMost(30))) }, on && now > 5, on && now < 30, title)
        })
        if (tv) {
            choose("Skip back", "${config.skipBackSec} seconds", Pick.BACK)
            choose("Skip forward", "${config.skipForwardSec} seconds", Pick.FORWARD)
        }
        if (!tv) step("Skip back", config.skipBackSec) { config.copy(skipBackSec = it) }
        if (!tv) step("Skip forward", config.skipForwardSec) { config.copy(skipForwardSec = it) }
        when (pick) {
            Pick.QUALITY -> PickSheet("Streaming quality", QUALITIES.map { it.second }, QUALITIES.indexOfFirst { it.first == config.maxBitrate }, done, if (tv) TV_QUALITY else QUALITIES.map { it.third }) { save(config.copy(maxBitrate = QUALITIES[it].first)) }
            Pick.AUDIO -> PickSheet(
                "Audio language", listOf("As in the file") + SubtitleLanguages.all.map { it.name },
                if (config.audioLanguage.isBlank()) 0 else 1 + SubtitleLanguages.all.indexOf(SubtitleLanguages.byCode(config.audioLanguage)), done,
            ) { save(config.copy(audioLanguage = if (it == 0) "" else SubtitleLanguages.all[it - 1].code)) }
            Pick.SUBTITLES -> if (tv) PickSheet(
                "Subtitles", listOf("Off") + SubtitleLanguages.all.map { it.name },
                if (!config.autoSubtitles) 0 else 1 + SubtitleLanguages.all.indexOf(SubtitleLanguages.byCode(config.subtitleLanguage)), done,
                listOf("Turn them on yourself in the player"),
            ) { save(if (it == 0) config.copy(autoSubtitles = false) else config.copy(autoSubtitles = true, subtitleLanguage = SubtitleLanguages.all[it - 1].code)) }
            else PickSheet("Subtitles", SubtitleLanguages.all.map { it.name }, SubtitleLanguages.all.indexOf(SubtitleLanguages.byCode(config.subtitleLanguage)), done) { save(config.copy(subtitleLanguage = SubtitleLanguages.all[it].code)) }
            Pick.BACK -> PickSheet("Skip back", SKIPS.map { "$it seconds" }, SKIPS.indexOf(config.skipBackSec), done) { save(config.copy(skipBackSec = SKIPS[it])) }
            Pick.FORWARD -> PickSheet("Skip forward", SKIPS.map { "$it seconds" }, SKIPS.indexOf(config.skipForwardSec), done) { save(config.copy(skipForwardSec = SKIPS[it])) }
            null -> Unit
        }
    }
}
