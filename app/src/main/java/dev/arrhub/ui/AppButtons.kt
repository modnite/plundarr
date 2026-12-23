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
 * The app's buttons (minimalist redesign, 2026-12). Every screen imports these instead of Material's:
 * one filled accent button per screen ([Button]); everything else is an outline button with a hairline
 * border and full-strength text ([OutlinedButton]; [FilledTonalButton] draws the same). Chrome is flat:
 * no shadows. Phones use rounded rectangles (14 dp corners); TVs keep pills so the white focus ring
 * follows the button's round ends (see ButtonLabel / tvRingShape).
 */

/** The button corner: 14 dp rectangles on phones, pills on TV. */
@Composable
@ReadOnlyComposable
fun appButtonShape(): Shape = if (dev.arrhub.tv.LocalIsTv.current) RoundedCornerShape(50) else RoundedCornerShape(14.dp)

/** Phone buttons are a comfortable 44 dp tall at least (full width in a sheet's action slot); TV keeps Material's size. */
@Composable
@ReadOnlyComposable
private fun Modifier.appButtonSize(): Modifier = when {
    dev.arrhub.tv.LocalIsTv.current -> this
    LocalDialogSlot.current == DialogSlot.CONFIRM -> this.fillMaxWidth().defaultMinSize(minHeight = 52.dp)
    LocalDialogSlot.current == DialogSlot.DISMISS -> this.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
    else -> this.defaultMinSize(minHeight = 44.dp)
}

/** The hairline around outline buttons and chips (the mockups' "line"). */
@Composable
@ReadOnlyComposable
fun appHairline(): BorderStroke = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)

/** Filled accent button: the one primary action of a screen. */
@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = appButtonShape(),
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    elevation: ButtonElevation? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) = androidx.compose.material3.Button(
    onClick = onClick, modifier = modifier.appButtonSize(), enabled = enabled, shape = shape, colors = colors,
    elevation = elevation, border = border, contentPadding = contentPadding, interactionSource = interactionSource, content = content,
)

/** Outline button: hairline border, no fill, full-strength label. */
@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = appButtonShape(),
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
    elevation: ButtonElevation? = null,
    border: BorderStroke? = appHairline(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) = androidx.compose.material3.OutlinedButton(
    onClick = onClick, modifier = modifier.appButtonSize(), enabled = enabled, shape = shape, colors = colors,
    elevation = elevation, border = border, contentPadding = contentPadding, interactionSource = interactionSource, content = content,
)

/** Secondary actions: drawn as an outline button (the redesign has one filled button per screen). */
@Composable
fun FilledTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = appButtonShape(),
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
    elevation: ButtonElevation? = null,
    border: BorderStroke? = appHairline(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) = OutlinedButton(onClick, modifier, enabled, shape, colors, elevation, border, contentPadding, interactionSource, content)

/**
 * Text button. In a sheet's action slot it becomes the full-width filled action (confirm) or the
 * outline Cancel (dismiss), so every sheet ends the same way; elsewhere it is Material's text button.
 */
@Composable
fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = appButtonShape(),
    colors: ButtonColors = ButtonDefaults.textButtonColors(),
    elevation: ButtonElevation? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    interactionSource: MutableInteractionSource? = null,
    /** Deletes or removes something: the filled action turns red. Its text is a [DangerLabel]. */
    danger: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) = when (LocalDialogSlot.current) {
    DialogSlot.CONFIRM -> Button(onClick, modifier, enabled, shape, if (danger) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(), null, null, ButtonDefaults.ContentPadding, interactionSource, content)
    DialogSlot.DISMISS -> OutlinedButton(onClick, modifier, enabled, shape, interactionSource = interactionSource, content = content)
    DialogSlot.NONE -> androidx.compose.material3.TextButton(
        onClick = onClick, modifier = modifier, enabled = enabled, shape = shape, colors = colors,
        elevation = elevation, border = border, contentPadding = contentPadding, interactionSource = interactionSource, content = content,
    )
}

/** The words of a [TextButton] that deletes or removes: red on its own, the button's own text colour once the button is filled. */
@Composable
fun DangerLabel(text: String) =
    if (LocalDialogSlot.current == DialogSlot.CONFIRM) ButtonLabel(text) else ButtonLabel(text, color = MaterialTheme.colorScheme.error)
