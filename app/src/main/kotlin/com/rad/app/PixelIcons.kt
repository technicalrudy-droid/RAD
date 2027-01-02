package com.rad.app

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.rad.core.PixelGlyphs
import kotlin.math.floor

/**
 * Crisp 90-degree square-pixel glyphs rendered strictly via Canvas `drawRect`
 * on snapped integer cell coordinates (zero anti-alias blur, zero dot-matrix circles).
 *
 * Shared bitmap definitions live in pure-Kotlin [PixelGlyphs] inside `:core-protocol`.
 */
@Composable
fun PixelGlyph(
    grid: List<String>,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val rows = grid.size
        if (rows == 0) return@Canvas
        val cols = grid[0].length
        if (cols == 0) return@Canvas

        val rawCell = minOf(size.width / cols, size.height / rows)
        val cell = floor(rawCell).coerceAtLeast(1f)
        val totalW = cell * cols
        val totalH = cell * rows
        val startX = floor((size.width - totalW) / 2f)
        val startY = floor((size.height - totalH) / 2f)
        val pxSize = Size(cell, cell)

        for (r in 0 until rows) {
            val line = grid[r]
            val y = startY + r * cell
            for (c in 0 until minOf(cols, line.length)) {
                if (line[c] == '#') {
                    drawRect(
                        color = color,
                        topLeft = Offset(startX + c * cell, y),
                        size = pxSize,
                    )
                }
            }
        }
    }
}

/**
 * 5-column stepped square-pixel waveform meter for TX LIVE state.
 * Pass explicit bar heights (1..7) for previews or live animated values.
 */
@Composable
fun PixelWaveformBars(
    heights: IntArray,
    color: Color,
    dimColor: Color,
    modifier: Modifier = Modifier,
    maxLevels: Int = 7,
) {
    Canvas(modifier = modifier) {
        val cols = heights.size
        if (cols == 0) return@Canvas
        val gridCols = cols * 2 - 1 // 1-pixel gap between bars
        val rawCell = minOf(size.width / gridCols, size.height / maxLevels)
        val cell = floor(rawCell).coerceAtLeast(1f)
        val totalW = cell * gridCols
        val totalH = cell * maxLevels
        val startX = floor((size.width - totalW) / 2f)
        val startY = floor((size.height - totalH) / 2f)
        val pxSize = Size(cell, cell)

        for (i in 0 until cols) {
            val active = heights[i].coerceIn(1, maxLevels)
            val x = startX + (i * 2) * cell
            for (level in 0 until maxLevels) {
                val y = startY + (maxLevels - 1 - level) * cell
                drawRect(
                    color = if (level < active) color else dimColor,
                    topLeft = Offset(x, y),
                    size = pxSize,
                )
            }
        }
    }
}
