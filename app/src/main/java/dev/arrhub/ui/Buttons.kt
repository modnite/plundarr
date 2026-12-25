package dev.arrhub.ui

import dev.arrhub.tv.tvRingShape
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * App-wide button rules: a label is always one line, never wraps, never ellipsizes, and never runs past its button.
 * Labels are kept short (one to three words) so they fit at their natural width, and
 * button rows that might run out of room use ButtonRow so buttons move to the next line
 * instead of squeezing their text.
 */
@Composable
fun ButtonLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = LocalTextStyle.current,
    textAlign: TextAlign? = null,
) = Text(
    // On TV, marks the button around it as a pill so the focus ring follows its round ends.
    text, modifier = modifier.fitWidth(0.5f).tvRingShape(null), color = color, style = style, textAlign = textAlign,
    maxLines = 1, softWrap = false, overflow = TextOverflow.Visible,
)

/** Balanced padding: room around the label without making buttons oversized. */
val ButtonPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
val TextButtonPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
