package com.shigarui.sorted.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object Pal {
    val Rust get() = ThemeStore[Slot.ACCENT_START]
    val Blue get() = ThemeStore[Slot.ACCENT_END]
    val Espresso get() = ThemeStore[Slot.BG_START]
    val Navy get() = ThemeStore[Slot.BG_END]
    val Teal get() = ThemeStore[Slot.TILE_START]
    val Oxblood get() = ThemeStore[Slot.TILE_END]
    val Graphite get() = ThemeStore[Slot.CARD_START].copy(alpha = 1f)
    val Umber get() = ThemeStore[Slot.CARD_END].copy(alpha = 1f)
    val Text get() = ThemeStore[Slot.TEXT]
    val Silver get() = ThemeStore[Slot.TEXT2]
    val Dim get() = ThemeStore[Slot.TEXT2].copy(alpha = 0.65f)
    val BlueLight get() = ThemeStore[Slot.INTERACTIVE]
    val RustLight get() = ThemeStore[Slot.HIGHLIGHT]
    val Sheet get() = ThemeStore[Slot.SHEET]
    val NavBar get() = ThemeStore[Slot.NAV_BAR]
    val NavIndicator get() = ThemeStore[Slot.NAV_INDICATOR]

    val Mint = Color(0xFF7EC4B4)
    val Coral = Color(0xFFFF8A80)
    val Gold = Color(0xFFE5B567)

    val accent get() = Brush.horizontalGradient(listOf(Rust, Blue))
    val background get() = Brush.linearGradient(listOf(Espresso, Navy, Navy))
    val card get() = Brush.linearGradient(listOf(ThemeStore[Slot.CARD_START], ThemeStore[Slot.CARD_END]))
    val tealRust get() = Brush.linearGradient(listOf(Teal, Oxblood))
}

val LocalFrosted = compositionLocalOf { true }

private fun mix(a: Color, b: Color, t: Float) = lerp(a, b, t)

@Composable
private fun scheme() = Pal.Sheet.let { sheet ->
    darkColorScheme(
        primary = Pal.BlueLight,
        onPrimary = Color.White,
        primaryContainer = Pal.Blue,
        onPrimaryContainer = Color.White,
        secondary = Pal.RustLight,
        onSecondary = Color.White,
        secondaryContainer = Pal.Rust,
        onSecondaryContainer = Color.White,
        tertiary = Color(0xFF6FA8B8),
        background = Pal.Navy,
        onBackground = Pal.Text,
        surface = sheet,
        onSurface = Pal.Text,
        surfaceVariant = Pal.Graphite,
        onSurfaceVariant = Pal.Silver,
        surfaceContainer = mix(sheet, Color.White, 0.03f),
        surfaceContainerHigh = mix(sheet, Color.White, 0.06f),
        surfaceContainerHighest = mix(sheet, Color.White, 0.09f),
        surfaceContainerLow = mix(sheet, Color.Black, 0.1f),
        outline = Pal.Silver.copy(alpha = 0.45f),
        outlineVariant = Pal.Silver.copy(alpha = 0.22f),
        error = Pal.Coral,
    )
}

@Composable
fun SortedTheme(frosted: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = scheme(),
        typography = Typography(
            titleLarge = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Pal.Text),
            titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Pal.Text),
            titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Pal.Text),
            bodyMedium = TextStyle(fontSize = 14.sp, color = Pal.Text),
            bodySmall = TextStyle(fontSize = 12.sp, color = Pal.Silver),
            labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Pal.Silver),
            labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Pal.Silver),
        ),
    ) {
        CompositionLocalProvider(
            LocalFrosted provides frosted,
            LocalContentColor provides Pal.Text,
            content = content,
        )
    }
}

val MonoStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp)

@Composable
fun GradientBackground(content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(Pal.background), content = content)
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    padding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val borderColor = if (selected) Pal.RustLight.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.09f)
    val borderWidth = if (selected) 1.5.dp else 1.dp
    var m = modifier.fillMaxWidth().clip(shape).background(Pal.card).border(borderWidth, borderColor, shape)
    if (onClick != null) m = m.clickable(onClick = onClick)
    Column(m.padding(padding), content = content)
}

@Composable
fun AccentButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .clip(shape)
            .background(if (enabled) Pal.accent else Brush.horizontalGradient(listOf(Pal.Graphite, Pal.Graphite)))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (enabled) Color.White else Pal.Dim, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text,
            color = if (enabled) Color.White else Pal.Dim,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun FrostButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val frosted = LocalFrosted.current
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(36.dp),
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, Color.White.copy(alpha = if (frosted) 0.22f else 0.08f)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (frosted) Color.White.copy(alpha = 0.10f) else Pal.Graphite,
            contentColor = Pal.Text,
        ),
        contentPadding = PaddingValues(horizontal = 12.dp),
    ) {
        if (icon != null) {
            Icon(icon, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, fontSize = 12.5.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun PillTag(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.20f))
            .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 2.5.dp)
    ) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun GradientProgress(fraction: Float, modifier: Modifier = Modifier, indeterminate: Boolean = false) {
    Box(modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.10f))) {
        if (indeterminate) {
            androidx.compose.material3.LinearProgressIndicator(
                Modifier.fillMaxWidth().height(6.dp),
                color = Pal.BlueLight,
                trackColor = Color.Transparent,
            )
        } else {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(6.dp).background(Pal.accent))
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = modifier.padding(bottom = 8.dp))
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, action: (@Composable () -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(32.dp)).background(Pal.tealRust), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Pal.Text, modifier = Modifier.size(30.dp))
        }
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(4.dp))
            action()
        }
    }
}
