package dev.arrhub.ui

import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * App-wide progress bar. Material 3's default draws a "stop indicator" dot at the far end of
 * the track and a gap between the filled part and the track, which reads as a stray sliver of
 * progress at the end. This one is a plain continuous bar: filled from the left, track after it.
 */
@Composable
fun ProgressBar(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = ProgressIndicatorDefaults.linearColor,
    trackColor: Color = ProgressIndicatorDefaults.linearTrackColor,
) = LinearProgressIndicator(
    progress = { progress().coerceIn(0f, 1f) },
    modifier = modifier,
    color = color,
    trackColor = trackColor,
    gapSize = 0.dp,
    drawStopIndicator = {},
)

/** Indeterminate version, also without the gap between the moving bar and the track. */
@Composable
fun ProgressBar(
    modifier: Modifier = Modifier,
    color: Color = ProgressIndicatorDefaults.linearColor,
    trackColor: Color = ProgressIndicatorDefaults.linearTrackColor,
) = LinearProgressIndicator(modifier = modifier, color = color, trackColor = trackColor, gapSize = 0.dp)
