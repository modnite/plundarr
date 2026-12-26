package dev.arrhub.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonElevation
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/*
 * The app's buttons. Every screen imports these instead of Material's: flat rectangles that look like
 * something you press. [Button] is the screen's main action and takes the accent; everything else is plain grey
 * ([OutlinedButton]; [FilledTonalButton] draws the same). No outlines, no shadows, no pills. On a TV all of them
 * are grey, because white there means "the remote is on this".
 */

@Composable
private fun mainColors(): ButtonColors = if (dev.arrhub.tv.LocalIsTv.current) greyColors() else ButtonDefaults.buttonColors()

@Composable
private fun greyColors(content: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface): ButtonColors = MaterialTheme.colorScheme.let { cs ->
    ButtonDefaults.buttonColors(cs.surfaceVariant, content, cs.surfaceVariant.copy(alpha = 0.4f), content.copy(alpha = 0.4f))
}

/** The button corner: rounded rectangles, never pills. */
@Composable
@ReadOnlyComposable
fun appButtonShape(): Shape = if (dev.arrhub.tv.LocalIsTv.current) RoundedCornerShape(dev.arrhub.tv.TvCorner) else RoundedCornerShape(16.dp)

/** Phone buttons are a comfortable 44 dp tall at least (full width in a sheet's action slot); TV keeps Material's size. */
@Composable
@ReadOnlyComposable
private fun Modifier.appButtonSize(): Modifier = when {
    dev.arrhub.tv.LocalIsTv.current -> this
    LocalDialogSlot.current == DialogSlot.CONFIRM -> this.defaultMinSize(minHeight = 54.dp)
    LocalDialogSlot.current == DialogSlot.DISMISS -> this.defaultMinSize(minHeight = 54.dp)
    else -> this.defaultMinSize(minHeight = 44.dp)
}

/** The hairline around outline buttons and chips (the mockups' "line"). */
@Composable
@ReadOnlyComposable
fun appHairline(): BorderStroke = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)

/** The main action of a screen, in the accent. */
@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = appButtonShape(),
    colors: ButtonColors = mainColors(),
    elevation: ButtonElevation? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) = androidx.compose.material3.Button(
    onClick = onClick, modifier = modifier.appButtonSize(), enabled = enabled, shape = shape, colors = colors,
    elevation = elevation, border = border, contentPadding = contentPadding, interactionSource = interactionSource, content = content,
)

/** Every other button: grey fill, full-strength label. */
@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = appButtonShape(),
    colors: ButtonColors = greyColors(),
    elevation: ButtonElevation? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) = androidx.compose.material3.OutlinedButton(
    onClick = onClick, modifier = modifier.appButtonSize(), enabled = enabled, shape = shape, colors = colors,
    elevation = elevation, border = border, contentPadding = contentPadding, interactionSource = interactionSource, content = content,
)

/** The same as [OutlinedButton]. */
@Composable
fun FilledTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = appButtonShape(),
    colors: ButtonColors = greyColors(),
    elevation: ButtonElevation? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) = OutlinedButton(onClick, modifier, enabled, shape, colors, elevation, border, contentPadding, interactionSource, content)

/**
 * Text button. In a sheet's action slot it becomes one of its two buttons: white for the answer that is safe or asked
 * for, glass for the other. For something that deletes, the white one is the one that keeps it. Elsewhere it is a small glass button.
 */
@Composable
fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = androidx.compose.foundation.shape.RoundedCornerShape(ButtonCorner),
    colors: ButtonColors = greyColors(),
    elevation: ButtonElevation? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    interactionSource: MutableInteractionSource? = null,
    /** Deletes or removes something: it is never the white button. Its text is a [DangerLabel]. */
    danger: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) = when (LocalDialogSlot.current) {
    DialogSlot.CONFIRM -> if (!dev.arrhub.tv.LocalIsTv.current) SheetSlotButton(onClick, modifier, enabled, white = !danger, content) else Button(onClick, modifier, enabled, appButtonShape(), if (!danger) mainColors() else if (dev.arrhub.tv.LocalIsTv.current) greyColors(MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError), null, null, ButtonDefaults.ContentPadding, interactionSource, content)
    DialogSlot.SAFE -> SheetSlotButton(onClick, modifier, enabled, white = true, content)
    DialogSlot.DISMISS -> if (!dev.arrhub.tv.LocalIsTv.current) SheetSlotButton(onClick, modifier, enabled, white = false, content) else OutlinedButton(onClick, modifier, enabled, appButtonShape(), interactionSource = interactionSource, content = content)
    DialogSlot.NONE -> androidx.compose.material3.TextButton(
        onClick = onClick, modifier = modifier.defaultMinSize(minHeight = 40.dp), enabled = enabled, shape = shape, colors = colors,
        elevation = elevation, border = border, contentPadding = contentPadding, interactionSource = interactionSource, content = content,
    )
}

@Composable
private fun SheetSlotButton(onClick: () -> Unit, modifier: Modifier, enabled: Boolean, white: Boolean, content: @Composable RowScope.() -> Unit) = androidx.compose.material3.Button(
    onClick, modifier.defaultMinSize(minHeight = 54.dp), enabled, RoundedCornerShape(16.dp), contentPadding = PaddingValues(horizontal = 10.dp), content = content,
    colors = if (white) ButtonDefaults.buttonColors() else MaterialTheme.colorScheme.let { cs -> ButtonDefaults.buttonColors(cs.glass, cs.onSurface, cs.glass, cs.onSurface.copy(alpha = 0.4f)) },
)

/** The words of a [TextButton] that deletes or removes: red on its own, the button's own text colour once the button is filled. */
@Composable
fun DangerLabel(text: String) =
    if (LocalDialogSlot.current == DialogSlot.CONFIRM || !dev.arrhub.tv.LocalIsTv.current) ButtonLabel(text) else ButtonLabel(text, color = MaterialTheme.colorScheme.error)
