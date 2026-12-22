package com.shigarui.sorted.ui

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.shigarui.sorted.games.ReleaseSources
import com.shigarui.sorted.games.WatchImport
import com.shigarui.sorted.storage.AppUpdates

/**
 * Layered app icon for the App Updates list:
 * 1. If the app is installed, show its real icon from PackageManager
 * 2. Otherwise, show a styled initial in a gradient circle
 */
@Composable
internal fun AppIcon(
    id: String,
    pkg: String?,
    size: Dp = 40.dp,
) {
    val ctx = LocalContext.current
    val icon = remember(pkg) { pkg?.let { loadInstalledIcon(ctx, it) } }

    if (icon != null) {
        val bmp = remember(icon) { icon.toBitmap(width = 128, height = 128).asImageBitmap() }
        Image(
            bmp, contentDescription = null,
            modifier = Modifier.size(size).clip(RoundedCornerShape(size * 0.22f)),
        )
    } else {
        InitialIcon(id, size)
    }
}

@Composable
private fun InitialIcon(id: String, size: Dp) {
    val source = WatchImport.source(id)
    val (initial, gradientColors) = remember(source) { initialAndColors(source) }
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.22f))
            .background(Brush.linearGradient(gradientColors, start = Offset.Zero, end = Offset(100f, 100f))),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            initial, color = Color.White, fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.42f).sp, textAlign = TextAlign.Center,
        )
    }
}

private fun initialAndColors(source: String): Pair<String, List<Color>> = when (source) {
    ReleaseSources.DOLPHIN -> "D" to listOf(Color(0xFF00BCD4), Color(0xFF0288D1))
    ReleaseSources.RETRO -> "RA" to listOf(Color(0xFF212121), Color(0xFF424242))
    ReleaseSources.PSP -> "PP" to listOf(Color(0xFF7E57C2), Color(0xFF512DA8))
    else -> {
        val name = source.substringAfterLast('/')
        val ch = name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        ch to listOf(Pal.Rust, Pal.Blue)
    }
}

private fun loadInstalledIcon(ctx: Context, pkg: String): Drawable? = try {
    ctx.packageManager.getApplicationIcon(pkg)
} catch (_: PackageManager.NameNotFoundException) { null }
