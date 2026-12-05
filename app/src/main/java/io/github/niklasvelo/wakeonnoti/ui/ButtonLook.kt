package io.github.niklasvelo.wakeonnoti.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonElevation
import androidx.compose.material3.ChipColors
import androidx.compose.material3.ChipElevation
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButtonColors
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.SelectableChipElevation
import androidx.compose.material3.SingleChoiceSegmentedButtonRowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import androidx.compose.material3.AssistChip as LibraryAssistChip
import androidx.compose.material3.Button as LibraryButton
import androidx.compose.material3.FilterChip as LibraryFilterChip
import androidx.compose.material3.InputChip as LibraryInputChip
import androidx.compose.material3.OutlinedButton as LibraryOutlinedButton
import androidx.compose.material3.SegmentedButton as LibrarySegmentedButton
import androidx.compose.material3.TextButton as LibraryTextButton

/*
 * The app's buttons, chips and segmented buttons, with the look they had before the update of the build tools (AutoAI task
 * #1414). material3 1.5.0 draws an outlined button's text grey (onSurfaceVariant, not primary) and its outline pale
 * (outlineVariant), gives unselected filter, assist and input chips that pale outline too, paints a segmented button's
 * unselected parts transparent (they were `surface`, which shows on the webhook's card), and draws a button that is off in
 * other greys. What is here is material3 1.3.1's, said by the roles of the colour scheme, so that it goes with the wallpaper's
 * colours and the dark theme as it did. AutoAI-App keeps the old look the same way (Niklas there, inbox #2188; carried over to
 * this app by AutoAI, not decided for it by Niklas): this commit can be dropped alone to take 1.5.0's look.
 *
 * They have material3's names on purpose. In this package a plain `OutlinedButton(` is the one below, with nothing to import;
 * another package imports `io.github.niklasvelo.wakeonnoti.ui.Button`. `ButtonLookSourceTest` fails where the library's own is
 * named anywhere else, as an IDE's import would bring the new look back unseen.
 */

/** The values of material3 1.3.1 that 1.5.0 changed. */
internal object ButtonLook {
    /** A filled button changed only while it is off. A call with colours of its own gets the library's grey then. */
    @Composable
    fun filledColors(): ButtonColors {
        val onSurface = MaterialTheme.colorScheme.onSurface
        return ButtonDefaults.buttonColors(
            disabledContainerColor = onSurface.copy(alpha = DISABLED_CONTAINER),
            disabledContentColor = onSurface.copy(alpha = DISABLED_CONTENT),
        )
    }

    @Composable
    fun outlinedColors(): ButtonColors = ButtonDefaults.outlinedButtonColors(
        contentColor = MaterialTheme.colorScheme.primary,
        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_CONTENT),
    )

    @Composable
    fun outlinedBorder(enabled: Boolean): BorderStroke {
        val outline = MaterialTheme.colorScheme.outline
        return BorderStroke(1.dp, if (enabled) outline else outline.copy(alpha = DISABLED_OUTLINE))
    }

    /** A text button changed only while it is off ("Add" of a typed number, "Send test" of a webhook). */
    @Composable
    fun textColors(): ButtonColors = ButtonDefaults.textButtonColors(
        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_CONTENT),
    )

    /** An unselected chip's outline. A selected one has none, and one that is off keeps the library's, which did not change. */
    @Composable
    fun filterChipBorder(enabled: Boolean, selected: Boolean): BorderStroke =
        FilterChipDefaults.filterChipBorder(enabled, selected, borderColor = MaterialTheme.colorScheme.outline)

    @Composable
    fun assistChipBorder(enabled: Boolean): BorderStroke =
        AssistChipDefaults.assistChipBorder(enabled, borderColor = MaterialTheme.colorScheme.outline)

    @Composable
    fun inputChipBorder(enabled: Boolean, selected: Boolean): BorderStroke =
        InputChipDefaults.inputChipBorder(enabled, selected, borderColor = MaterialTheme.colorScheme.outline)

    /** Unselected parts painted `surface`, as before. None of the app's segmented buttons is ever off. */
    @Composable
    fun segmentedColors(): SegmentedButtonColors {
        val surface = MaterialTheme.colorScheme.surface
        return SegmentedButtonDefaults.colors(inactiveContainerColor = surface, disabledInactiveContainerColor = surface)
    }

    private const val DISABLED_CONTAINER = 0.12f
    private const val DISABLED_CONTENT = 0.38f
    private const val DISABLED_OUTLINE = 0.12f
}

@Composable
internal fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonLook.filledColors(),
    elevation: ButtonElevation? = ButtonDefaults.buttonElevation(),
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) = LibraryButton(
    onClick = onClick, modifier = modifier, enabled = enabled, shape = shape, colors = colors, elevation = elevation,
    border = border, contentPadding = contentPadding, interactionSource = interactionSource, content = content,
)

@Composable
internal fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.outlinedShape,
    colors: ButtonColors = ButtonLook.outlinedColors(),
    elevation: ButtonElevation? = null,
    border: BorderStroke? = ButtonLook.outlinedBorder(enabled),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) = LibraryOutlinedButton(
    onClick = onClick, modifier = modifier, enabled = enabled, shape = shape, colors = colors, elevation = elevation,
    border = border, contentPadding = contentPadding, interactionSource = interactionSource, content = content,
)

@Composable
internal fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.textShape,
    colors: ButtonColors = ButtonLook.textColors(),
    elevation: ButtonElevation? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) = LibraryTextButton(
    onClick = onClick, modifier = modifier, enabled = enabled, shape = shape, colors = colors, elevation = elevation,
    border = border, contentPadding = contentPadding, interactionSource = interactionSource, content = content,
)

@Composable
internal fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    shape: Shape = FilterChipDefaults.shape,
    colors: SelectableChipColors = FilterChipDefaults.filterChipColors(),
    elevation: SelectableChipElevation? = FilterChipDefaults.filterChipElevation(),
    border: BorderStroke? = ButtonLook.filterChipBorder(enabled, selected),
    interactionSource: MutableInteractionSource? = null,
) = LibraryFilterChip(
    selected = selected, onClick = onClick, label = label, modifier = modifier, enabled = enabled, leadingIcon = leadingIcon,
    trailingIcon = trailingIcon, shape = shape, colors = colors, elevation = elevation, border = border,
    interactionSource = interactionSource,
)

@Composable
internal fun AssistChip(
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    shape: Shape = AssistChipDefaults.shape,
    colors: ChipColors = AssistChipDefaults.assistChipColors(),
    elevation: ChipElevation? = AssistChipDefaults.assistChipElevation(),
    border: BorderStroke? = ButtonLook.assistChipBorder(enabled),
    interactionSource: MutableInteractionSource? = null,
) = LibraryAssistChip(
    onClick = onClick, label = label, modifier = modifier, enabled = enabled, leadingIcon = leadingIcon,
    trailingIcon = trailingIcon, shape = shape, colors = colors, elevation = elevation, border = border,
    interactionSource = interactionSource,
)

@Composable
internal fun InputChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    avatar: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    shape: Shape = InputChipDefaults.shape,
    colors: SelectableChipColors = InputChipDefaults.inputChipColors(),
    elevation: SelectableChipElevation? = InputChipDefaults.inputChipElevation(),
    border: BorderStroke? = ButtonLook.inputChipBorder(enabled, selected),
    interactionSource: MutableInteractionSource? = null,
) = LibraryInputChip(
    selected = selected, onClick = onClick, label = label, modifier = modifier, enabled = enabled, leadingIcon = leadingIcon,
    avatar = avatar, trailingIcon = trailingIcon, shape = shape, colors = colors, elevation = elevation, border = border,
    interactionSource = interactionSource,
)

@Composable
internal fun SingleChoiceSegmentedButtonRowScope.SegmentedButton(
    selected: Boolean,
    onClick: () -> Unit,
    shape: Shape,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: SegmentedButtonColors = ButtonLook.segmentedColors(),
    contentPadding: PaddingValues = SegmentedButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    icon: @Composable () -> Unit = { SegmentedButtonDefaults.Icon(selected) },
    label: @Composable () -> Unit,
) = LibrarySegmentedButton(
    selected = selected, onClick = onClick, shape = shape, modifier = modifier, enabled = enabled, colors = colors,
    contentPadding = contentPadding, interactionSource = interactionSource, icon = icon, label = label,
)
