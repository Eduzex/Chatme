package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Cream Honey glassmorphism backdrop: soft cream-yellow gradient with warm
 * translucent blobs. Alpha surfaces over this read as frosted glass without
 * expensive real-time blur (safe on low-end phones).
 */
@Composable
fun GlassBackground(
    modifier: Modifier = Modifier,
    wallpaper: String = "cream",
    content: @Composable () -> Unit
) {
    val gradient = when (wallpaper) {
        "mint" -> listOf(Color(0xFFF2FBF7), Color(0xFFD9F2E6), Color(0xFFF2FBF7))
        "peach" -> listOf(Color(0xFFFFF6F0), Color(0xFFFFE3D3), Color(0xFFFFF6F0))
        "pattern" -> listOf(Color(0xFFFFF9EC), Color(0xFFFFEFC4), Color(0xFFFFF9EC))
        else -> listOf(Color(0xFFFFF9EC), Color(0xFFFFF1CF), Color(0xFFFFF9EC))
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = gradient
                )
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFF2B705).copy(alpha = 0.28f), Color.Transparent),
                    center = Offset(size.width * 0.92f, size.height * 0.06f),
                    radius = size.width * 0.75f
                ),
                radius = size.width * 0.75f,
                center = Offset(size.width * 0.92f, size.height * 0.06f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF0E7C66).copy(alpha = 0.14f), Color.Transparent),
                    center = Offset(size.width * 0.02f, size.height * 0.88f),
                    radius = size.width * 0.7f
                ),
                radius = size.width * 0.7f,
                center = Offset(size.width * 0.02f, size.height * 0.88f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFFFD66B).copy(alpha = 0.22f), Color.Transparent),
                    center = Offset(size.width * 0.15f, size.height * 0.38f),
                    radius = size.width * 0.55f
                ),
                radius = size.width * 0.55f,
                center = Offset(size.width * 0.15f, size.height * 0.38f)
            )
        }
        if (wallpaper == "pattern") {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val step = 56.dp.toPx()
                var y = step / 2
                while (y < size.height) {
                    var x = step / 2
                    while (x < size.width) {
                        drawCircle(Color(0xFFF2B705).copy(alpha = 0.12f), 4.dp.toPx(), Offset(x, y))
                        x += step
                    }
                    y += step
                }
            }
        }
        content()
    }
}

/** Frosted white used for glass cards/bars. */
val GlassWhite = Color.White.copy(alpha = 0.72f)
val GlassBorder = Color.White.copy(alpha = 0.85f)
