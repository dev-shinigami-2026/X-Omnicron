package xo.desktop

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import xo.core.AccentChoice
import kotlin.math.roundToInt

/**
 * The X Omnicron palette. Graphite surfaces in three steps (canvas, surface, raised) give depth
 * without shadows or gradients; one accent marks what you can do; status colours (ok, warn, bad,
 * info) only ever mean status. Both themes are designed separately, not inverted.
 */
@Immutable
data class Palette(
    val dark: Boolean,
    val canvas: Color, val surface: Color, val raised: Color, val field: Color,
    val border: Color, val outline: Color,
    val ink: Color, val subtle: Color, val faint: Color,
    val accent: Color, val onAccent: Color, val accentText: Color,
    val ok: Color, val warn: Color, val bad: Color, val info: Color,
) {
    val accentSoft get() = accent.copy(alpha = if (dark) 0.22f else 0.12f)

    companion object {
        fun dark(a: AccentChoice) = Palette(
            dark = true,
            canvas = Color(0xFF0D0E11), surface = Color(0xFF15171B), raised = Color(0xFF1D2025), field = Color(0xFF23262C),
            border = Color(0xFF262A31), outline = Color(0xFF3B404A),
            ink = Color(0xFFF1F3F6), subtle = Color(0xFFA6ACB7), faint = Color(0xFF6B717C),
            accent = Color(a.fill), onAccent = Color.White, accentText = Color(a.onDark),
            ok = Color(0xFF3DD68C), warn = Color(0xFFF5B83D), bad = Color(0xFFFF6B6B), info = Color(0xFF6CB4FF),
        )

        fun light(a: AccentChoice) = Palette(
            dark = false,
            canvas = Color(0xFFF3F4F6), surface = Color(0xFFFFFFFF), raised = Color(0xFFF7F8FA), field = Color(0xFFEDEFF2),
            border = Color(0xFFE2E5EA), outline = Color(0xFFC4C9D1),
            ink = Color(0xFF101215), subtle = Color(0xFF575E6A), faint = Color(0xFF9AA0AA),
            accent = Color(a.fill), onAccent = Color.White, accentText = Color(a.onLight),
            ok = Color(0xFF0B7F52), warn = Color(0xFF8F5A00), bad = Color(0xFFCC2E2E), info = Color(0xFF1C64C8),
        )
    }
}

/** Design tokens. Colours follow the chosen theme and accent (they are read as Compose state). */
object Xo {
    var palette by mutableStateOf(Palette.dark(AccentChoice.ION))
    /** True when the system asks for less motion: transitions become instant. */
    var reducedMotion by mutableStateOf(false)

    val Canvas get() = palette.canvas
    val Surface get() = palette.surface
    val Raised get() = palette.raised
    /** Inputs, switch tracks, chips. */
    val Elevated get() = palette.field
    val Ink get() = palette.ink
    val Subtle get() = palette.subtle
    val Faint get() = palette.faint
    /** The accent, as a fill (white text on it). */
    val Action get() = palette.accent
    val OnAction get() = palette.onAccent
    /** The accent, for text and icons on surfaces. */
    val ActionText get() = palette.accentText
    val ActionSoft get() = palette.accentSoft
    val Border get() = palette.border
    val Outline get() = palette.outline
    val Ok get() = palette.ok
    val Warn get() = palette.warn
    val Bad get() = palette.bad
    val Info get() = palette.info

    val Pill = RoundedCornerShape(percent = 50)
    val Card = RoundedCornerShape(18.dp)
    val Field = RoundedCornerShape(12.dp)
    val Tile = RoundedCornerShape(12.dp)

    /** Buttons, inputs and chips share one height, comfortable to click and to touch. */
    val ControlHeight = 44.dp
    val IconSize = 20.dp

    // Type scale (medium by default; the whole interface scales with Settings, Appearance).
    val Display = TextStyle(fontSize = 27.sp, fontWeight = FontWeight(650), lineHeight = 34.sp, letterSpacing = (-0.015).em)
    val Heading = TextStyle(fontSize = 20.sp, fontWeight = FontWeight(620), lineHeight = 26.sp, letterSpacing = (-0.005).em)
    val Title = TextStyle(fontSize = 17.sp, fontWeight = FontWeight(600), lineHeight = 23.sp)
    val Body = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp)
    val Emphasis = TextStyle(fontSize = 15.sp, fontWeight = FontWeight(540), lineHeight = 22.sp, letterSpacing = 0.004.em)
    val Label = TextStyle(fontSize = 14.sp, fontWeight = FontWeight(600), lineHeight = 20.sp, letterSpacing = 0.01.em)
    val Caption = TextStyle(fontSize = 14.sp, fontWeight = FontWeight(440), lineHeight = 20.sp, letterSpacing = 0.005.em)
    val Small = TextStyle(fontSize = 13.sp, fontWeight = FontWeight(480), lineHeight = 18.sp, letterSpacing = 0.01.em)
    val ButtonText = TextStyle(fontSize = 15.sp, fontWeight = FontWeight(600), lineHeight = 20.sp, letterSpacing = 0.005.em)
    val Mono = TextStyle(fontSize = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, lineHeight = 20.sp)

    /** Quick, calm transitions; none when reduced motion is on. */
    fun <T> motion(ms: Int = 180): androidx.compose.animation.core.FiniteAnimationSpec<T> = if (reducedMotion) snap() else tween(ms)
}

// Short names the screens use.
internal val Accent get() = Xo.ActionText
internal val Ok get() = Xo.Ok
internal val Warn get() = Xo.Warn
internal val Bad get() = Xo.Bad
internal val Muted get() = Xo.Subtle

private fun scheme(p: Palette) = if (p.dark) {
    darkColorScheme(
        primary = p.accent, onPrimary = p.onAccent, secondary = p.accentText, onSecondary = p.canvas,
        background = p.canvas, onBackground = p.ink, surface = p.surface, onSurface = p.ink,
        surfaceVariant = p.field, onSurfaceVariant = p.subtle,
        surfaceContainerLowest = p.surface, surfaceContainerLow = p.surface, surfaceContainer = p.raised,
        surfaceContainerHigh = p.raised, surfaceContainerHighest = p.field,
        inverseSurface = p.ink, inverseOnSurface = p.canvas, outline = p.outline, outlineVariant = p.border, error = p.bad,
    )
} else {
    lightColorScheme(
        primary = p.accent, onPrimary = p.onAccent, secondary = p.accentText, onSecondary = p.surface,
        background = p.canvas, onBackground = p.ink, surface = p.surface, onSurface = p.ink,
        surfaceVariant = p.field, onSurfaceVariant = p.subtle,
        surfaceContainerLowest = p.surface, surfaceContainerLow = p.surface, surfaceContainer = p.surface,
        surfaceContainerHigh = p.surface, surfaceContainerHighest = p.field,
        inverseSurface = p.ink, inverseOnSurface = p.surface, outline = p.outline, outlineVariant = p.border, error = p.bad,
    )
}

private val XoTypography = Typography(
    displaySmall = Xo.Display,
    headlineSmall = Xo.Heading,
    titleLarge = Xo.Heading,
    titleMedium = Xo.Title,
    bodyLarge = Xo.Body,
    bodyMedium = Xo.Body,
    bodySmall = Xo.Caption,
    labelLarge = Xo.ButtonText,
    labelMedium = Xo.Label,
    labelSmall = Xo.Small,
)

private val XoShapes = Shapes(
    extraSmall = Xo.Field,
    small = Xo.Field,
    medium = Xo.Card,
    large = Xo.Card,
    extraLarge = RoundedCornerShape(22.dp),
)

/**
 * The theme, with the whole interface scaled by [scale]: every dp and sp (text, icons, buttons,
 * cards, spacing, dialogs) grows or shrinks together, so proportions stay the same at any size.
 */
@Composable
fun XoTheme(scale: Float = 1f, dark: Boolean = true, accent: AccentChoice = AccentChoice.ION, reducedMotion: Boolean = false, content: @Composable () -> Unit) {
    val target = if (dark) Palette.dark(accent) else Palette.light(accent)
    Xo.reducedMotion = reducedMotion
    // A short cross-fade of the main surfaces when the theme changes (instant with reduced motion).
    val canvas by animateColorAsState(target.canvas, Xo.motion(260))
    val surface by animateColorAsState(target.surface, Xo.motion(260))
    val ink by animateColorAsState(target.ink, Xo.motion(260))
    val p = target.copy(canvas = canvas, surface = surface, ink = ink)
    Xo.palette = p
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density * scale, d.fontScale), LocalContentColor provides p.ink) {
        MaterialTheme(colorScheme = scheme(p), typography = XoTypography, shapes = XoShapes, content = content)
    }
}

/** On: accent track, white thumb. Off: neutral track with an outlined thumb. Clear in both themes. */
@Composable
fun XoSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = Xo.Action,
    checkedBorderColor = Xo.Action,
    uncheckedThumbColor = Xo.Subtle,
    uncheckedTrackColor = Xo.Elevated,
    uncheckedBorderColor = Xo.Outline,
    disabledCheckedTrackColor = Xo.Action.copy(alpha = 0.4f),
    disabledUncheckedTrackColor = Xo.Elevated.copy(alpha = 0.5f),
)

@Composable
fun xoSliderColors() = SliderDefaults.colors(
    thumbColor = Xo.Action, activeTrackColor = Xo.Action, inactiveTrackColor = Xo.Elevated,
    activeTickColor = Xo.OnAction.copy(alpha = 0.6f), inactiveTickColor = Xo.Faint,
)

/** Destructive action (Remove, Stop, Clear). */
@Composable
fun dangerButtonColors() = ButtonDefaults.buttonColors(containerColor = Xo.Bad, contentColor = Color.White)

/** A visible ring around whatever has keyboard focus. */
@Composable
fun Modifier.focusRing(source: MutableInteractionSource, shape: androidx.compose.ui.graphics.Shape = Xo.Pill): Modifier {
    val focused by source.collectIsFocusedAsState()
    return if (focused) this.border(2.dp, Xo.ActionText, shape) else this
}

// ------------------------------------------------------------------------------- buttons
// These replace Material's buttons app-wide: same names, consistent pills, optional icon and loading state.

private val ButtonPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
private val TextButtonPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)

@Composable
private fun ButtonContent(icon: ImageVector?, loading: Boolean, content: @Composable RowScope.() -> Unit): @Composable RowScope.() -> Unit = {
    if (loading) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
        Spacer(Modifier.width(10.dp))
    } else if (icon != null) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(Xo.IconSize))
        Spacer(Modifier.width(8.dp))
    }
    content()
}

/** Primary: the one main action of a place. Accent fill, white text. */
@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.buttonColors(
        containerColor = Xo.Action, contentColor = Xo.OnAction,
        disabledContainerColor = Xo.Elevated, disabledContentColor = Xo.Faint,
    ),
    icon: ImageVector? = null,
    loading: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    androidx.compose.material3.Button(
        onClick, modifier.heightIn(min = Xo.ControlHeight).focusRing(source), enabled && !loading, shape = Xo.Pill, colors = colors,
        contentPadding = ButtonPadding, interactionSource = source, content = ButtonContent(icon, loading, content),
    )
}

/** Secondary: neutral tonal pill with a hairline border. */
@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    loading: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    androidx.compose.material3.OutlinedButton(
        onClick, modifier.heightIn(min = Xo.ControlHeight).focusRing(source), enabled && !loading, shape = Xo.Pill,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (hovered && enabled) Xo.Elevated else Xo.Raised,
            contentColor = Xo.Ink, disabledContentColor = Xo.Faint, disabledContainerColor = Color.Transparent,
        ),
        border = BorderStroke(1.dp, if (enabled) Xo.Outline else Xo.Border),
        contentPadding = ButtonPadding, interactionSource = source, content = ButtonContent(icon, loading, content),
    )
}

/** Tertiary: text only, for less important actions. */
@Composable
fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    color: Color = Xo.Ink,
    content: @Composable RowScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    androidx.compose.material3.TextButton(
        onClick, modifier.heightIn(min = Xo.ControlHeight).focusRing(source), enabled, shape = Xo.Pill,
        colors = ButtonDefaults.textButtonColors(contentColor = color, disabledContentColor = Xo.Faint),
        contentPadding = TextButtonPadding, interactionSource = source, content = ButtonContent(icon, false, content),
    )
}

/** A round icon-only button. [label] is read by screen readers (and shown as a tooltip on desktop). */
@Composable
fun XoIconButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Xo.Ink, enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    Box(
        modifier.size(Xo.ControlHeight).clip(Xo.Pill).focusRing(source)
            .background(if (hovered && enabled) Xo.Elevated else Color.Transparent)
            .clickable(source, indication = androidx.compose.material3.ripple(), enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = if (enabled) tint else Xo.Faint, modifier = Modifier.size(Xo.IconSize))
    }
}

// ------------------------------------------------------------------------------- surfaces

/** A surface card with the system radius, a hairline border and padding. */
@Composable
fun XoCard(modifier: Modifier = Modifier, padding: Dp = 22.dp, gap: Dp = 12.dp, highlight: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(Xo.Card).background(Xo.Surface)
            .border(1.dp, highlight ?: Xo.Border, Xo.Card).padding(padding),
        verticalArrangement = Arrangement.spacedBy(gap),
        content = content,
    )
}

/** Small tinted label, e.g. "Pairing request" or "Verified". Its colour carries the meaning; the text says it too. */
@Composable
fun Badge(text: String, color: Color = Xo.ActionText, @Suppress("UNUSED_PARAMETER") textColor: Color = color, icon: ImageVector? = null) {
    Row(
        Modifier.clip(Xo.Pill).background(color.copy(alpha = if (Xo.palette.dark) 0.16f else 0.11f)).padding(horizontal = 10.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = color, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, style = Xo.Label.copy(fontSize = 13.sp), color = color, maxLines = 1)
    }
}

/** A device's icon on a tile, with its connection state as a dot in the corner. */
@Composable
fun DeviceIcon(icon: ImageVector, status: Color?, modifier: Modifier = Modifier, size: Dp = 48.dp) {
    Box(modifier.size(size)) {
        Box(Modifier.size(size).clip(Xo.Tile).background(Xo.Elevated), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = Xo.Ink, modifier = Modifier.size(size * 0.5f))
        }
        if (status != null) {
            Box(
                Modifier.align(Alignment.BottomEnd).offset(3.dp, 3.dp).size(15.dp).clip(Xo.Pill).background(Xo.Surface).padding(3.dp)
                    .clip(Xo.Pill).background(status),
            )
        }
    }
}

/** The X Omnicron mark: an accent tile with an X crossing an orbit. */
@Composable
fun BrandMark(size: Dp = 34.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(Xo.Action), contentAlignment = Alignment.Center) {
        Icon(XoIcons.Mark, contentDescription = "X Omnicron", tint = Color.White, modifier = Modifier.size(size * 0.66f))
    }
}

/** A coloured dot and a label: connection and service state. The words carry the meaning, not only the colour. */
@Composable
fun StatusDot(color: Color, text: String, style: TextStyle = Xo.Caption, textColor: Color = Xo.Ink) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).clip(Xo.Pill).background(color))
        Spacer(Modifier.width(9.dp))
        Text(text, style = style, color = textColor)
    }
}

/** Text input: neutral fill, accent ring while focused. */
@Composable
fun XoField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    label: String? = null,
    password: Boolean = false,
    leading: ImageVector? = null,
    isError: Boolean = false,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    var visible by remember { mutableStateOf(false) }
    TextField(
        value, onChange, singleLine = true,
        modifier = modifier.heightIn(min = 52.dp)
            .border(if (focused || isError) 1.5.dp else 1.dp, if (isError) Xo.Bad else if (focused) Xo.ActionText else Xo.Border, Xo.Field),
        shape = Xo.Field,
        textStyle = Xo.Body,
        isError = isError,
        interactionSource = source,
        placeholder = placeholder?.let { { Text(it, color = Xo.Faint, style = Xo.Body) } },
        label = label?.let { { Text(it) } },
        leadingIcon = leading?.let { { Icon(it, null, tint = Xo.Subtle, modifier = Modifier.size(Xo.IconSize)) } },
        trailingIcon = if (password) {
            { XoIconButton(if (visible) XoIcons.EyeOff else XoIcons.Eye, if (visible) "Hide password" else "Show password", { visible = !visible }, tint = Xo.Subtle) }
        } else null,
        visualTransformation = if (password && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        colors = xoFieldColors(),
    )
}

/** Neutral fill, no underline: for any TextField that needs more options than [XoField]. */
@Composable
fun xoFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = Xo.Elevated,
    unfocusedContainerColor = Xo.Elevated,
    disabledContainerColor = Xo.Elevated,
    errorContainerColor = Xo.Elevated,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    disabledIndicatorColor = Color.Transparent,
    errorIndicatorColor = Color.Transparent,
    cursorColor = Xo.ActionText,
    focusedLabelColor = Xo.Subtle,
    unfocusedLabelColor = Xo.Subtle,
    focusedTextColor = Xo.Ink,
    unfocusedTextColor = Xo.Ink,
)

/** Segmented control with a sliding indicator (sub-pages). Items share the widest label's width. */
@Composable
fun PillTabs(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    icons: List<ImageVector?> = emptyList(),
    /** Narrow windows: icons only (the label stays as the accessible name), so every tab fits. */
    iconsOnly: Boolean = false,
) {
    val position by animateFloatAsState(selected.toFloat(), Xo.motion(220))
    val compact = iconsOnly && icons.size == labels.size && icons.all { it != null }
    Layout(
        modifier = modifier.clip(Xo.Pill).background(Xo.Elevated).padding(3.dp),
        content = {
            Box(Modifier.clip(Xo.Pill).background(Xo.Surface).border(1.dp, Xo.Border, Xo.Pill))
            labels.forEachIndexed { i, label ->
                val color = if (i == selected) Xo.Ink else Xo.Subtle
                Row(
                    Modifier.clip(Xo.Pill)
                        .selectable(i == selected, role = Role.Tab) { onSelect(i) }
                        .semantics { contentDescription = label }
                        .padding(horizontal = if (compact) 12.dp else 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    if (compact) {
                        Icon(icons[i]!!, contentDescription = null, tint = color, modifier = Modifier.size(Xo.IconSize))
                    } else {
                        icons.getOrNull(i)?.let { Icon(it, null, tint = color, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
                        Text(label, style = Xo.ButtonText, color = color, maxLines = 1)
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val h = (Xo.ControlHeight - 6.dp).roundToPx()
        val items = measurables.drop(1)
        val w = maxOf((if (compact) 56.dp else 96.dp).roundToPx(), items.maxOf { it.maxIntrinsicWidth(h) })
            .coerceAtMost(if (constraints.hasBoundedWidth) constraints.maxWidth / items.size.coerceAtLeast(1) else Int.MAX_VALUE)
        val indicator = measurables[0].measure(Constraints.fixed(w, h))
        val placed = items.map { it.measure(Constraints.fixed(w, h)) }
        layout(w * placed.size, h) {
            indicator.place((w * position).roundToInt(), 0)
            placed.forEachIndexed { i, p -> p.place(w * i, 0) }
        }
    }
}

/** A wrapping row of choices; the chosen one is accent-tinted with a check. Unsupported options are not shown at all. */
@Composable
fun <T> ChoiceChips(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier, swatch: ((T) -> Color?)? = null) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            val on = o == selected
            val source = remember { MutableInteractionSource() }
            Row(
                Modifier.heightIn(min = 40.dp).clip(Xo.Pill).focusRing(source)
                    .background(if (on) Xo.ActionSoft else Xo.Elevated)
                    .border(1.dp, if (on) Xo.ActionText else Color.Transparent, Xo.Pill)
                    .selectable(on, interactionSource = source, indication = androidx.compose.material3.ripple(), role = Role.RadioButton) { onSelect(o) }
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                swatch?.invoke(o)?.let { c ->
                    Box(Modifier.size(14.dp).clip(Xo.Pill).background(c))
                    Spacer(Modifier.width(8.dp))
                }
                if (on) {
                    Icon(XoIcons.Check, null, tint = Xo.ActionText, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Text(label(o), style = Xo.Label, color = if (on) Xo.ActionText else Xo.Ink, maxLines = 1)
            }
        }
    }
}

/** A setting with a description and a switch on the right; the whole row toggles it. */
@Composable
fun SettingSwitch(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit, detailColor: Color = Xo.Subtle, enabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(Xo.Field)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Xo.Emphasis, color = if (enabled) Xo.Ink else Xo.Faint)
            if (detail != null) Text(detail, style = Xo.Caption, color = detailColor)
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked, onCheckedChange = null, enabled = enabled, colors = XoSwitchColors())
    }
}

/** A quiet label above a group. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = Xo.Label, color = Xo.Subtle, modifier = modifier)
}

/** A title with a count beside it, above a group of cards. */
@Composable
fun GroupTitle(title: String, count: Int?, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = Xo.Heading, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (count != null) {
            Spacer(Modifier.width(10.dp))
            Text("$count", style = Xo.Heading, color = Xo.Faint)
        }
    }
}

/** A label and a value on one line (details screens). Long values wrap. */
@Composable
fun InfoRow(label: String, value: String?, mono: Boolean = false, valueColor: Color = Xo.Ink) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(label, style = Xo.Caption, color = Xo.Subtle, modifier = Modifier.widthIn(min = 150.dp, max = 190.dp).width(170.dp))
        Spacer(Modifier.width(12.dp))
        Text(value ?: "Not shared", style = if (mono) Xo.Mono else Xo.Body, color = if (value == null) Xo.Faint else valueColor, modifier = Modifier.weight(1f))
    }
}

/**
 * Explains an empty place: what is missing, why it matters and what to do. [action] is the next step.
 */
@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(
        modifier.fillMaxWidth().clip(Xo.Card).border(1.dp, Xo.Border, Xo.Card).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(52.dp).clip(Xo.Tile).background(Xo.Elevated), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Xo.Subtle, modifier = Modifier.size(26.dp))
        }
        Text(title, style = Xo.Title, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(text, style = Xo.Caption, color = Xo.Subtle, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.widthIn(max = 460.dp))
        if (action != null) {
            Spacer(Modifier.width(1.dp))
            action()
        }
    }
}

/** A strip that tells the user something important, with an optional action. */
@Composable
fun Notice(text: String, color: Color = Xo.Info, icon: ImageVector = XoIcons.Info, title: String? = null, action: (@Composable () -> Unit)? = null) {
    FlowRow(
        Modifier.fillMaxWidth().clip(Xo.Field).background(color.copy(alpha = if (Xo.palette.dark) 0.12f else 0.08f))
            .border(1.dp, color.copy(alpha = 0.35f), Xo.Field).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).widthIn(min = 220.dp), verticalAlignment = Alignment.Top) {
            Icon(icon, null, tint = color, modifier = Modifier.padding(top = 1.dp).size(Xo.IconSize))
            Spacer(Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (title != null) Text(title, style = Xo.Emphasis)
                Text(text, style = Xo.Caption, color = if (title != null) Xo.Subtle else Xo.Ink)
            }
        }
        if (action != null) action()
    }
}

// ------------------------------------------------------------------------------- icons
// One family, drawn here: 1.8 px strokes on a 24 px grid, round ends and joins.

object XoIcons {
    val Laptop by lazy { icon { rect(4f, 5f, 20f, 15f, 1.5f); moveTo(2f, 19f); horizontalLineTo(22f) } }
    val Phone by lazy { icon { rect(7f, 2.5f, 17f, 21.5f, 2.5f); moveTo(11f, 18f); horizontalLineTo(13f) } }
    val Monitor by lazy { icon { rect(3f, 4f, 21f, 15f, 2f); moveTo(12f, 15f); verticalLineTo(19f); moveTo(8f, 20f); horizontalLineTo(16f) } }
    val Extend by lazy { icon { rect(2f, 6f, 13f, 14f, 1.5f); rect(15f, 6f, 22f, 18f, 1.5f); moveTo(7.5f, 14f); verticalLineTo(18f); moveTo(5f, 18f); horizontalLineTo(10f) } }
    val Send by lazy { icon { moveTo(12f, 16f); verticalLineTo(4f); moveTo(7f, 9f); lineTo(12f, 4f); lineTo(17f, 9f); moveTo(4f, 20f); horizontalLineTo(20f) } }
    val Folder by lazy {
        icon {
            moveTo(3f, 7f); arcToRelative(1.5f, 1.5f, 0f, false, true, 1.5f, -1.5f); horizontalLineTo(9f); lineTo(11f, 7.5f); horizontalLineTo(19.5f)
            arcToRelative(1.5f, 1.5f, 0f, false, true, 1.5f, 1.5f); verticalLineTo(17.5f); arcToRelative(1.5f, 1.5f, 0f, false, true, -1.5f, 1.5f)
            horizontalLineTo(4.5f); arcToRelative(1.5f, 1.5f, 0f, false, true, -1.5f, -1.5f); close()
        }
    }
    val Mouse by lazy { icon { rect(7f, 3f, 17f, 21f, 5f); moveTo(12f, 7f); verticalLineTo(10f) } }
    val Clipboard by lazy { icon { rect(5.5f, 4.5f, 18.5f, 21f, 2f); rect(9f, 2.5f, 15f, 6.5f, 1f) } }
    val Transfers by lazy { icon { moveTo(8f, 20f); verticalLineTo(4f); moveTo(4f, 8f); lineTo(8f, 4f); lineTo(12f, 8f); moveTo(16f, 4f); verticalLineTo(20f); moveTo(12f, 16f); lineTo(16f, 20f); lineTo(20f, 16f) } }
    val History by lazy { icon { circle(12f, 12f, 9f); moveTo(12f, 7f); verticalLineTo(12f); lineTo(15.5f, 14f) } }
    val Settings by lazy {
        icon {
            moveTo(4f, 7f); horizontalLineTo(7f); moveTo(11f, 7f); horizontalLineTo(20f); circle(9f, 7f, 2f)
            moveTo(4f, 17f); horizontalLineTo(13f); moveTo(17f, 17f); horizontalLineTo(20f); circle(15f, 17f, 2f)
        }
    }
    val Close by lazy { icon { moveTo(6f, 6f); lineTo(18f, 18f); moveTo(18f, 6f); lineTo(6f, 18f) } }
    val Back by lazy { icon { moveTo(15f, 5f); lineTo(8f, 12f); lineTo(15f, 19f) } }
    val Next by lazy { icon { moveTo(9f, 5f); lineTo(16f, 12f); lineTo(9f, 19f) } }
    val Check by lazy { icon { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f) } }
    val Plus by lazy { icon { moveTo(12f, 5f); verticalLineTo(19f); moveTo(5f, 12f); horizontalLineTo(19f) } }
    val Signal by lazy { icon { moveTo(6f, 19f); verticalLineTo(15f); moveTo(12f, 19f); verticalLineTo(10f); moveTo(18f, 19f); verticalLineTo(5f) } }
    val Refresh by lazy {
        icon { moveTo(20f, 12f); arcToRelative(8f, 8f, 0f, true, true, -2.34f, -5.66f); moveTo(20f, 4f); verticalLineTo(8.5f); horizontalLineTo(15.5f) }
    }
    val Trash by lazy { icon { moveTo(4f, 7f); horizontalLineTo(20f); moveTo(9f, 7f); verticalLineTo(4f); horizontalLineTo(15f); verticalLineTo(7f); moveTo(6f, 7f); lineTo(7f, 20f); horizontalLineTo(17f); lineTo(18f, 7f) } }
    val Edit by lazy { icon { moveTo(4f, 20f); horizontalLineTo(8f); lineTo(19f, 9f); lineTo(15f, 5f); lineTo(4f, 16f); close() } }
    val Unlink by lazy { icon { moveTo(9f, 15f); lineTo(15f, 9f); moveTo(7f, 11f); lineTo(5f, 13f); arcToRelative(4f, 4f, 0f, false, false, 6f, 6f); lineTo(13f, 17f); moveTo(11f, 7f); lineTo(13f, 5f); arcToRelative(4f, 4f, 0f, false, true, 6f, 6f); lineTo(17f, 13f) } }
    val Download by lazy { icon { moveTo(12f, 4f); verticalLineTo(16f); moveTo(7f, 11f); lineTo(12f, 16f); lineTo(17f, 11f); moveTo(4f, 20f); horizontalLineTo(20f) } }
    val Keyboard by lazy { icon { rect(2.5f, 6f, 21.5f, 18f, 2f); moveTo(6f, 10f); horizontalLineTo(6.01f); moveTo(10f, 10f); horizontalLineTo(10.01f); moveTo(14f, 10f); horizontalLineTo(14.01f); moveTo(18f, 10f); horizontalLineTo(18.01f); moveTo(7f, 14.5f); horizontalLineTo(17f) } }
    val Gauge by lazy { icon { moveTo(4f, 17f); arcToRelative(8f, 8f, 0f, true, true, 16f, 0f); moveTo(12f, 17f); lineTo(16f, 11f) } }
    val Home by lazy { icon { moveTo(4f, 10.5f); lineTo(12f, 4f); lineTo(20f, 10.5f); moveTo(6f, 9f); verticalLineTo(20f); horizontalLineTo(18f); verticalLineTo(9f); moveTo(10f, 20f); verticalLineTo(14f); horizontalLineTo(14f); verticalLineTo(20f) } }
    val Shield by lazy { icon { moveTo(12f, 3f); lineTo(19.5f, 6f); verticalLineTo(11.5f); curveTo(19.5f, 16f, 16.3f, 19.6f, 12f, 21f); curveTo(7.7f, 19.6f, 4.5f, 16f, 4.5f, 11.5f); verticalLineTo(6f); close() } }
    val ShieldCheck by lazy { icon { moveTo(12f, 3f); lineTo(19.5f, 6f); verticalLineTo(11.5f); curveTo(19.5f, 16f, 16.3f, 19.6f, 12f, 21f); curveTo(7.7f, 19.6f, 4.5f, 16f, 4.5f, 11.5f); verticalLineTo(6f); close(); moveTo(8.5f, 12f); lineTo(11f, 14.5f); lineTo(15.5f, 9.5f) } }
    val ShieldAlert by lazy { icon { moveTo(12f, 3f); lineTo(19.5f, 6f); verticalLineTo(11.5f); curveTo(19.5f, 16f, 16.3f, 19.6f, 12f, 21f); curveTo(7.7f, 19.6f, 4.5f, 16f, 4.5f, 11.5f); verticalLineTo(6f); close(); moveTo(12f, 8f); verticalLineTo(12.5f); moveTo(12f, 16f); verticalLineTo(16.01f) } }
    val Lock by lazy { icon { rect(5f, 10.5f, 19f, 20.5f, 2f); moveTo(8f, 10.5f); verticalLineTo(7.5f); arcToRelative(4f, 4f, 0f, false, true, 8f, 0f); verticalLineTo(10.5f) } }
    val Key by lazy { icon { circle(8f, 15f, 4f); moveTo(11f, 12f); lineTo(20f, 3f); moveTo(16f, 7f); lineTo(19f, 10f); moveTo(14f, 9f); lineTo(16f, 11f) } }
    val Eye by lazy { icon { moveTo(2.5f, 12f); curveTo(5f, 7f, 8.5f, 5f, 12f, 5f); curveTo(15.5f, 5f, 19f, 7f, 21.5f, 12f); curveTo(19f, 17f, 15.5f, 19f, 12f, 19f); curveTo(8.5f, 19f, 5f, 17f, 2.5f, 12f); close(); circle(12f, 12f, 3f) } }
    val EyeOff by lazy { icon { moveTo(4f, 4f); lineTo(20f, 20f); moveTo(9.9f, 5.3f); curveTo(10.6f, 5.1f, 11.3f, 5f, 12f, 5f); curveTo(15.5f, 5f, 19f, 7f, 21.5f, 12f); curveTo(20.8f, 13.4f, 20f, 14.6f, 19.1f, 15.6f); moveTo(6.6f, 6.6f); curveTo(4.9f, 7.8f, 3.6f, 9.6f, 2.5f, 12f); curveTo(5f, 17f, 8.5f, 19f, 12f, 19f); curveTo(13.6f, 19f, 15.1f, 18.6f, 16.5f, 17.8f) } }
    val Search by lazy { icon { circle(11f, 11f, 6.5f); moveTo(16f, 16f); lineTo(20.5f, 20.5f) } }
    val Calendar by lazy { icon { rect(3.5f, 5f, 20.5f, 20.5f, 2f); moveTo(3.5f, 10f); horizontalLineTo(20.5f); moveTo(8f, 3f); verticalLineTo(7f); moveTo(16f, 3f); verticalLineTo(7f) } }
    val List by lazy { icon { moveTo(9f, 6f); horizontalLineTo(20f); moveTo(9f, 12f); horizontalLineTo(20f); moveTo(9f, 18f); horizontalLineTo(20f); moveTo(4.5f, 6f); horizontalLineTo(4.51f); moveTo(4.5f, 12f); horizontalLineTo(4.51f); moveTo(4.5f, 18f); horizontalLineTo(4.51f) } }
    val Usb by lazy { icon { moveTo(12f, 3f); verticalLineTo(18f); moveTo(9.5f, 5.5f); lineTo(12f, 3f); lineTo(14.5f, 5.5f); moveTo(12f, 14f); lineTo(7f, 11f); verticalLineTo(8.5f); moveTo(12f, 12f); lineTo(17f, 9.5f); verticalLineTo(7f); circle(12f, 19.5f, 1.5f) } }
    val Wifi by lazy { icon { moveTo(2.5f, 9f); curveTo(8f, 4f, 16f, 4f, 21.5f, 9f); moveTo(5.5f, 12.5f); curveTo(9.3f, 9.2f, 14.7f, 9.2f, 18.5f, 12.5f); moveTo(8.7f, 15.8f); curveTo(10.6f, 14.3f, 13.4f, 14.3f, 15.3f, 15.8f); moveTo(12f, 19f); verticalLineTo(19.01f) } }
    val Pause by lazy { icon { moveTo(9f, 6f); verticalLineTo(18f); moveTo(15f, 6f); verticalLineTo(18f) } }
    val Play by lazy { icon { moveTo(8f, 5f); lineTo(19f, 12f); lineTo(8f, 19f); close() } }
    val Alert by lazy { icon { moveTo(12f, 3.5f); lineTo(21.5f, 20f); horizontalLineTo(2.5f); close(); moveTo(12f, 10f); verticalLineTo(14f); moveTo(12f, 17f); verticalLineTo(17.01f) } }
    val Info by lazy { icon { circle(12f, 12f, 9f); moveTo(12f, 11f); verticalLineTo(16.5f); moveTo(12f, 7.5f); verticalLineTo(7.51f) } }
    val Export by lazy { icon { moveTo(12f, 15f); verticalLineTo(3f); moveTo(8f, 7f); lineTo(12f, 3f); lineTo(16f, 7f); moveTo(5f, 11f); verticalLineTo(19f); arcToRelative(1.5f, 1.5f, 0f, false, false, 1.5f, 1.5f); horizontalLineTo(17.5f); arcToRelative(1.5f, 1.5f, 0f, false, false, 1.5f, -1.5f); verticalLineTo(11f) } }
    val Chip by lazy { icon { rect(6f, 6f, 18f, 18f, 2f); rect(9.5f, 9.5f, 14.5f, 14.5f, 0.5f); moveTo(9f, 3f); verticalLineTo(6f); moveTo(15f, 3f); verticalLineTo(6f); moveTo(9f, 18f); verticalLineTo(21f); moveTo(15f, 18f); verticalLineTo(21f); moveTo(3f, 9f); horizontalLineTo(6f); moveTo(3f, 15f); horizontalLineTo(6f); moveTo(18f, 9f); horizontalLineTo(21f); moveTo(18f, 15f); horizontalLineTo(21f) } }
    val Power by lazy { icon { moveTo(12f, 3f); verticalLineTo(11f); moveTo(7f, 6f); arcToRelative(8f, 8f, 0f, true, false, 10f, 0f) } }
    val Palette by lazy { icon { circle(12f, 12f, 9f); circle(8.5f, 10f, 1f); circle(12f, 7.5f, 1f); circle(15.5f, 10f, 1f); moveTo(12f, 21f); curveTo(13.5f, 21f, 14f, 19.5f, 13.3f, 18.4f); curveTo(12.5f, 17f, 13.6f, 15.5f, 15.2f, 15.5f); horizontalLineTo(17f) } }
    val Globe by lazy { icon { circle(12f, 12f, 9f); moveTo(3f, 12f); horizontalLineTo(21f); moveTo(12f, 3f); curveTo(14.5f, 5.5f, 15.5f, 8.7f, 15.5f, 12f); curveTo(15.5f, 15.3f, 14.5f, 18.5f, 12f, 21f); curveTo(9.5f, 18.5f, 8.5f, 15.3f, 8.5f, 12f); curveTo(8.5f, 8.7f, 9.5f, 5.5f, 12f, 3f) } }
    val Box by lazy { icon { moveTo(12f, 3f); lineTo(20f, 7.5f); verticalLineTo(16.5f); lineTo(12f, 21f); lineTo(4f, 16.5f); verticalLineTo(7.5f); close(); moveTo(4f, 7.5f); lineTo(12f, 12f); lineTo(20f, 7.5f); moveTo(12f, 12f); verticalLineTo(21f) } }
    val Message by lazy { icon { moveTo(7f, 17f); horizontalLineTo(6.5f); arcToRelative(3f, 3f, 0f, false, true, -3f, -3f); verticalLineTo(7.5f); arcToRelative(3f, 3f, 0f, false, true, 3f, -3f); horizontalLineTo(17.5f); arcToRelative(3f, 3f, 0f, false, true, 3f, 3f); verticalLineTo(14f); arcToRelative(3f, 3f, 0f, false, true, -3f, 3f); horizontalLineTo(12f); lineTo(7f, 20.5f); close() } }
    val Bell by lazy { icon { moveTo(6f, 16.5f); verticalLineTo(11f); curveTo(6f, 7.6f, 8.7f, 5f, 12f, 5f); curveTo(15.3f, 5f, 18f, 7.6f, 18f, 11f); verticalLineTo(16.5f); moveTo(4.5f, 16.5f); horizontalLineTo(19.5f); moveTo(10f, 19.5f); horizontalLineTo(14f); moveTo(12f, 3f); verticalLineTo(5f) } }
    val Copy by lazy { icon { rect(8.5f, 8.5f, 20f, 20f, 2f); moveTo(15.5f, 8.5f); verticalLineTo(6f); arcToRelative(2f, 2f, 0f, false, false, -2f, -2f); horizontalLineTo(6f); arcToRelative(2f, 2f, 0f, false, false, -2f, 2f); verticalLineTo(13.5f); arcToRelative(2f, 2f, 0f, false, false, 2f, 2f); horizontalLineTo(8.5f) } }
    /** The brand mark: an X crossing an orbit. */
    val Mark by lazy { icon(2.2f) { moveTo(6f, 6f); lineTo(18f, 18f); moveTo(18f, 6f); lineTo(6f, 18f); moveTo(3.2f, 14.6f); curveTo(1.6f, 11f, 6f, 6.6f, 12.8f, 4.2f); moveTo(20.8f, 9.4f); curveTo(22.4f, 13f, 18f, 17.4f, 11.2f, 19.8f) } }

    private fun icon(stroke: Float, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .path(stroke = SolidColor(Color.Black), strokeLineWidth = stroke, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = block)
            .build()

    private fun icon(block: PathBuilder.() -> Unit): ImageVector = icon(1.8f, block)

    private fun PathBuilder.rect(l: Float, t: Float, r: Float, b: Float, rad: Float) {
        moveTo(l + rad, t); horizontalLineTo(r - rad); arcToRelative(rad, rad, 0f, false, true, rad, rad)
        verticalLineTo(b - rad); arcToRelative(rad, rad, 0f, false, true, -rad, rad)
        horizontalLineTo(l + rad); arcToRelative(rad, rad, 0f, false, true, -rad, -rad)
        verticalLineTo(t + rad); arcToRelative(rad, rad, 0f, false, true, rad, -rad); close()
    }

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy); arcToRelative(r, r, 0f, true, true, 2 * r, 0f); arcToRelative(r, r, 0f, true, true, -2 * r, 0f)
    }
}

/** The status colours as dots that also differ in shape context: always paired with words. */
@Composable
fun Dot(color: Color, size: Dp = 9.dp) {
    Box(Modifier.size(size).clip(Xo.Pill).background(color))
}

internal val LocalNarrow = staticCompositionLocalOf { false }
