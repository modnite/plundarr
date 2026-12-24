package dev.arrhub.ui

import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.arrhub.tv.tvFocusRing

/**
 * The app's dialogs (minimalist redesign, 2026-12). Same parameters as Material's AlertDialog, so screens
 * import this one instead. On phones it is a sheet from the bottom: page-coloured, rounded top corners,
 * a hairline on top, a 24 sp title, grey body text and the buttons underneath. Back and a tap outside
 * ask [onDismissRequest] as before (the screen decides, e.g. not while something is saving). On TV it
 * stays Material's centred dialog, which the remote already handles well.
 */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    shape: Shape = AlertDialogDefaults.shape,
    containerColor: Color = AlertDialogDefaults.containerColor,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    tonalElevation: Dp = 0.dp,
    properties: DialogProperties = DialogProperties(),
    /** On a TV the remote starts on the confirm button once this is true. Leave it false where confirming removes something. */
    startOnConfirm: Boolean = false,
) {
    if (dev.arrhub.tv.LocalIsTv.current) {
        // The page behind keeps its focused item (and its ring count) while the dialog is open, which would
        // hide every ring in here. The dialog counts its own rings.
        val rings = remember { dev.arrhub.tv.TvRingCount() }
        val confirm = remember { androidx.compose.ui.focus.FocusRequester() }
        androidx.compose.runtime.LaunchedEffect(startOnConfirm) { if (startOnConfirm) { kotlinx.coroutines.delay(80); runCatching { confirm.requestFocus() } } }
        val ringColour = MaterialTheme.colorScheme.onSurface
        CompositionLocalProvider(
            dev.arrhub.tv.LocalTvRingCount provides rings,
            androidx.compose.foundation.LocalIndication provides remember(ringColour) { dev.arrhub.tv.TvFocusIndication(ringColour, rings) },
        ) {
        androidx.compose.material3.AlertDialog(
            // A dialog is its own window, outside the page's tvFocusRing, so it rings its own buttons.
            onDismissRequest = onDismissRequest,
            confirmButton = { androidx.compose.foundation.layout.Box(Modifier.focusRequester(confirm).focusGroup()) { confirmButton() } },
            // The colours of the side panels.
            modifier = modifier.then(Modifier.tvFocusRing()),
            dismissButton = dismissButton, icon = icon, title = title, text = text, shape = RoundedCornerShape(16.dp),
            containerColor = if (containerColor == AlertDialogDefaults.containerColor) MaterialTheme.colorScheme.surfaceContainer else containerColor, iconContentColor = iconContentColor, titleContentColor = titleContentColor,
            textContentColor = textContentColor, tonalElevation = tonalElevation, properties = properties,
        )
        }
        return
    }
    val cs = MaterialTheme.colorScheme
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.9f).dp
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnBackPress = properties.dismissOnBackPress,
            dismissOnClickOutside = properties.dismissOnClickOutside,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val window = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        androidx.compose.runtime.SideEffect {
            window?.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            if (android.os.Build.VERSION.SDK_INT >= 30) window?.attributes = window?.attributes?.apply { fitInsetsTypes = 0 }
        }
        Box(
            Modifier.fillMaxSize()
                .clickable(remember { MutableInteractionSource() }, indication = null) {
                    if (properties.dismissOnClickOutside) onDismissRequest()
                },
            contentAlignment = Alignment.BottomCenter,
        ) {
            val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
            Column(
                modifier
                    .widthIn(max = 640.dp).fillMaxWidth()
                    .heightIn(max = maxHeight)
                    // The dialog can stop above the navigation bar; carry the sheet's colour on past it.
                    .drawBehind { drawRect(cs.background, Offset(0f, size.height - 1f), size.copy(height = 200.dp.toPx())) }
                    .clip(sheetShape)
                    .background(cs.background)
                    .drawBehind { drawLine(cs.outlineVariant, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
                    // Taps on the sheet itself don't fall through to the outside.
                    .clickable(remember { MutableInteractionSource() }, indication = null) {}
                    .navigationBarsPadding().imePadding()
                    .padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 20.dp),
            ) {
                if (icon != null) {
                    CompositionLocalProvider(LocalContentColor provides iconContentColor) {
                        Box(Modifier.padding(bottom = 12.dp)) { icon() }
                    }
                }
                if (title != null) {
                    CompositionLocalProvider(LocalContentColor provides cs.onSurface) {
                        ProvideTextStyle(MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.24).sp)) {
                            Box(Modifier.padding(bottom = 8.dp)) { title() }
                        }
                    }
                }
                if (text != null) {
                    CompositionLocalProvider(LocalContentColor provides cs.subText) {
                        ProvideTextStyle(MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp)) {
                            Box(Modifier.weight(1f, fill = false).padding(top = 4.dp)) { text() }
                        }
                    }
                }
                // Buttons stacked full width: the action filled, then Cancel as an outline button.
                Column(Modifier.fillMaxWidth().padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CompositionLocalProvider(LocalDialogSlot provides DialogSlot.CONFIRM) { confirmButton() }
                    if (dismissButton != null) CompositionLocalProvider(LocalDialogSlot provides DialogSlot.DISMISS) { dismissButton() }
                }
            }
        }
    }
}

/** Where a button sits: in a sheet's action slot it draws full width (filled action, outline Cancel). */
enum class DialogSlot { NONE, CONFIRM, DISMISS }

val LocalDialogSlot = androidx.compose.runtime.compositionLocalOf { DialogSlot.NONE }
