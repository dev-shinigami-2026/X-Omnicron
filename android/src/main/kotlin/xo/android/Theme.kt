package xo.android

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * X Omnicron design tokens (dark functional surfaces, one sparing accent, pills everywhere).
 * Status colours are the one addition: connection state and warnings must stay readable at a glance.
 */
object Xo {
    val Canvas = Color(0xFF141414)      // page background
    val Surface = Color(0xFF000000)     // cards and panels
    val Elevated = Color(0xFF404040)    // inputs, toggle tracks
    val Ink = Color(0xFFFFFFFF)         // text, primary buttons
    val Subtle = Color(0xFFADADAD)      // secondary text (passes 4.5:1 on both dark surfaces)
    val Faint = Color(0xFF707070)       // decoration and disabled only, never for text you must read
    val Action = Color(0xFF0066FF)      // the single accent: badges, live indicators
    val Border = Color(0xFF404040)
    val Ok = Color(0xFF3DD68C)
    val Warn = Color(0xFFFFB224)
    val Bad = Color(0xFFFF5C5C)

    val Pill = RoundedCornerShape(percent = 50)
    val Card = RoundedCornerShape(24.dp)
    val Field = RoundedCornerShape(16.dp)

    // Type scale: hierarchy from weight and size in one family.
    val Display = TextStyle(fontSize = 40.sp, fontWeight = FontWeight(652), lineHeight = 40.sp, letterSpacing = (-0.01).em)
    val Heading = TextStyle(fontSize = 24.sp, fontWeight = FontWeight(600), lineHeight = 30.sp)
    val Title = TextStyle(fontSize = 17.sp, fontWeight = FontWeight(600), lineHeight = 22.sp)
    val Body = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp)
    val Emphasis = TextStyle(fontSize = 15.sp, fontWeight = FontWeight(456), lineHeight = 22.sp, letterSpacing = 0.009.em)
    val Label = TextStyle(fontSize = 13.sp, fontWeight = FontWeight(600), lineHeight = 18.sp, letterSpacing = 0.014.em)
    val Caption = TextStyle(fontSize = 13.sp, fontWeight = FontWeight(456), lineHeight = 18.sp, letterSpacing = 0.014.em)
}

// Names the screens already use, mapped onto the tokens.
internal val Accent = Xo.Action
internal val Ok = Xo.Ok
internal val Warn = Xo.Warn
internal val Bad = Xo.Bad
internal val Muted = Xo.Subtle

private val XoColors = darkColorScheme(
    primary = Xo.Ink,
    onPrimary = Xo.Canvas,
    secondary = Xo.Action,
    onSecondary = Xo.Ink,
    background = Xo.Canvas,
    onBackground = Xo.Ink,
    surface = Xo.Surface,
    onSurface = Xo.Ink,
    surfaceVariant = Xo.Elevated,
    onSurfaceVariant = Xo.Subtle,
    surfaceContainerLowest = Xo.Surface,
    surfaceContainerLow = Xo.Surface,
    surfaceContainer = Xo.Surface,
    surfaceContainerHigh = Xo.Surface,
    surfaceContainerHighest = Xo.Surface,
    inverseSurface = Xo.Ink,
    inverseOnSurface = Xo.Canvas,
    outline = Xo.Border,
    outlineVariant = Xo.Border,
    error = Xo.Bad,
)

private val XoTypography = Typography(
    displaySmall = Xo.Display,
    headlineSmall = Xo.Heading,
    titleLarge = Xo.Heading,
    titleMedium = Xo.Title,
    bodyLarge = Xo.Body,
    bodyMedium = Xo.Body.copy(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = Xo.Caption,
    labelLarge = Xo.Emphasis.copy(fontWeight = FontWeight(600)), // buttons
    labelMedium = Xo.Label,
    labelSmall = Xo.Label.copy(fontSize = 11.sp),
)

private val XoShapes = Shapes(
    extraSmall = Xo.Field,
    small = Xo.Field,
    medium = Xo.Card,
    large = Xo.Card,
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun XoTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = XoColors, typography = XoTypography, shapes = XoShapes, content = content)

/** On: white track. Off: grey track. Clear on black cards without a border. */
@Composable
fun XoSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Xo.Canvas,
    checkedTrackColor = Xo.Ink,
    checkedBorderColor = Xo.Ink,
    uncheckedThumbColor = Xo.Subtle,
    uncheckedTrackColor = Xo.Elevated,
    uncheckedBorderColor = Xo.Elevated,
)

/** Destructive pill (Remove, Stop, Clear). */
@Composable
fun dangerButtonColors() = ButtonDefaults.buttonColors(containerColor = Xo.Bad, contentColor = Xo.Ink)

/** A black card with the system radius and padding. */
@Composable
fun XoCard(modifier: Modifier = Modifier, padding: Dp = 24.dp, gap: Dp = 12.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(Xo.Card).background(Xo.Surface).padding(padding),
        verticalArrangement = Arrangement.spacedBy(gap),
        content = content,
    )
}

/** Small pill label, e.g. "Pairing request" or "Live". */
@Composable
fun Badge(text: String, color: Color = Xo.Action, textColor: Color = Xo.Ink) {
    Text(
        text, style = Xo.Label.copy(fontSize = 12.sp), color = textColor,
        modifier = Modifier.clip(Xo.Pill).background(color).padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

/** Pill input: grey fill, 16 px radius, no underline. */
@Composable
fun XoField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    label: String? = null,
) {
    TextField(
        value, onChange, singleLine = true, modifier = modifier,
        shape = Xo.Field,
        textStyle = Xo.Body,
        placeholder = placeholder?.let { { Text(it, color = Xo.Subtle) } },
        label = label?.let { { Text(it) } },
        colors = xoFieldColors(),
    )
}

/** Grey fill, no underline: for any TextField that needs more options than [XoField]. */
@Composable
fun xoFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = Xo.Elevated,
    unfocusedContainerColor = Xo.Elevated,
    disabledContainerColor = Xo.Elevated,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    disabledIndicatorColor = Color.Transparent,
    cursorColor = Xo.Ink,
    focusedLabelColor = Xo.Subtle,
    unfocusedLabelColor = Xo.Subtle,
)

/** Segmented pill control with a sliding white indicator (tabs). */
@Composable
fun PillTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    var itemWidth by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current
    val offset by animateDpAsState(itemWidth * selected)
    Box(modifier.clip(Xo.Pill).background(Xo.Elevated).padding(4.dp)) {
        if (itemWidth > 0.dp) {
            Box(Modifier.offset(x = offset).width(itemWidth).height(36.dp).clip(Xo.Pill).background(Xo.Ink))
        }
        Row {
            labels.forEachIndexed { i, label ->
                Box(
                    Modifier.height(36.dp).width(132.dp).clip(Xo.Pill).clickable { onSelect(i) }
                        .onSizeChanged { with(density) { itemWidth = it.width.toDp() } },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, style = Xo.Label.copy(fontSize = 14.sp), color = if (i == selected) Xo.Canvas else Xo.Ink)
                }
            }
        }
    }
}

/** Uppercase-free section label used above groups. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = Xo.Label, color = Xo.Subtle, modifier = modifier)
}
