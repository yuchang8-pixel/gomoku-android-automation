package com.mistygomoku.auto

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A screen snapshot where 0 is empty, 1 is black, and 2 is white. */
internal data class BoardSnapshot(
    val cells: IntArray,
    val bottomTurn: Boolean,
    val topTurn: Boolean,
    val playerStone: Int?,
    val blackCount: Int,
    val whiteCount: Int,
    val gridHorizontalRatio: Float,
    val gridVerticalRatio: Float,
    val topHighlight: Int,
    val bottomHighlight: Int,
    val boardTopFraction: Float,
    val boardBottomFraction: Float,
) {
    val key: String = buildString(cells.size) {
        cells.forEach { append(('0'.code + it).toChar()) }
    }

    fun isFiveInARow(): Boolean {
        for (y in 0 until BoardRecognizer.SIZE) {
            for (x in 0 until BoardRecognizer.SIZE) {
                val color = cells[y * BoardRecognizer.SIZE + x]
                if (color != 0 && hasFiveFrom(x, y, color)) {
                    return true
                }
            }
        }
        return false
    }

    private fun hasFiveFrom(x: Int, y: Int, color: Int): Boolean {
        val directions = arrayOf(1 to 0, 0 to 1, 1 to 1, 1 to -1)
        return directions.any { (dx, dy) ->
            var count = 1
            for (sign in intArrayOf(-1, 1)) {
                var step = 1
                while (true) {
                    val nextX = x + dx * step * sign
                    val nextY = y + dy * step * sign
                    if (nextX !in 0 until BoardRecognizer.SIZE ||
                        nextY !in 0 until BoardRecognizer.SIZE ||
                        cells[nextY * BoardRecognizer.SIZE + nextX] != color
                    ) {
                        break
                    }
                    count++
                    step++
                }
            }
            count >= 5
        }
    }
}

internal object BoardRecognizer {
    const val SIZE = 15
    var lastDiagnostic: String = "尚未识别截图"
        private set

    private const val LEFT_FRACTION = 0.03935f
    private const val RIGHT_FRACTION = 0.9580f
    private const val TOP_FRACTION = 0.2725f
    private const val BOTTOM_FRACTION = 0.7012f

    fun recognize(bitmap: Bitmap, playerStone: Int?): BoardSnapshot? {
        if (bitmap.width < 600 || bitmap.height < 1200) {
            lastDiagnostic = "识别失败：截图尺寸=${bitmap.width}x${bitmap.height}"
            return null
        }

        val left = bitmap.width * LEFT_FRACTION
        val right = bitmap.width * RIGHT_FRACTION
        val baseTop = bitmap.height * TOP_FRACTION
        val baseBottom = bitmap.height * BOTTOM_FRACTION
        val stepX = (right - left) / (SIZE - 1)
        val stepY = (baseBottom - baseTop) / (SIZE - 1)
        val calibration = locateGrid(bitmap, left, baseTop, baseBottom, stepX, stepY)
        if (calibration == null) {
            val grid = gridStats(bitmap, left, baseTop, stepX, stepY)
            lastDiagnostic = "识别失败：网格横命中=${(grid.horizontalRatio * 100).toInt()}%，纵命中=${(grid.verticalRatio * 100).toInt()}%"
            return null
        }
        val top = calibration.top
        val bottom = calibration.bottom
        val grid = calibration.stats

        val cells = IntArray(SIZE * SIZE)
        val radius = min(stepX, stepY) * 0.24f
        var blackCount = 0
        var whiteCount = 0
        for (y in 0 until SIZE) {
            for (x in 0 until SIZE) {
                val cell = classifyStone(bitmap, left + x * stepX, top + y * stepY, radius)
                cells[y * SIZE + x] = cell
                if (cell == 1) blackCount++
                if (cell == 2) whiteCount++
            }
        }

        val topHighlight = countActiveBorder(
            bitmap,
            bitmap.width * 0.028f,
            bitmap.width * 0.20f,
            bitmap.height * 0.04f,
            bitmap.height * 0.22f,
        )
        val bottomHighlight = countActiveBorder(
            bitmap,
            bitmap.width * 0.84f,
            bitmap.width * 0.972f,
            bitmap.height * 0.84f,
            bitmap.height * 0.93f,
        )

        lastDiagnostic = "网格横命中=${(grid.horizontalRatio * 100).toInt()}%，纵命中=${(grid.verticalRatio * 100).toInt()}%，黑=$blackCount，白=$whiteCount，高亮下=$bottomHighlight/上=$topHighlight"

        return BoardSnapshot(
            cells = cells,
            bottomTurn = bottomHighlight >= ACTIVE_BORDER_THRESHOLD &&
                bottomHighlight > topHighlight * 1.35f,
            topTurn = topHighlight >= ACTIVE_BORDER_THRESHOLD &&
                topHighlight > bottomHighlight * 1.35f,
            playerStone = playerStone,
            blackCount = blackCount,
            whiteCount = whiteCount,
            gridHorizontalRatio = grid.horizontalRatio,
            gridVerticalRatio = grid.verticalRatio,
            topHighlight = topHighlight,
            bottomHighlight = bottomHighlight,
            boardTopFraction = top / bitmap.height,
            boardBottomFraction = bottom / bitmap.height,
        )
    }

    private data class GridCalibration(val top: Float, val bottom: Float, val stats: GridStats)

    private fun locateGrid(
        bitmap: Bitmap,
        left: Float,
        baseTop: Float,
        baseBottom: Float,
        stepX: Float,
        stepY: Float,
    ): GridCalibration? {
        val baseStats = gridStats(bitmap, left, baseTop, stepX, stepY)
        if (baseStats.accepted) return GridCalibration(baseTop, baseBottom, baseStats)

        var best: GridCalibration? = null
        var bestScore = 0f
        var bestOffset = Int.MAX_VALUE
        for (offset in -140..140 step 4) {
            val top = baseTop + offset
            val bottom = baseBottom + offset
            if (top < 0f || bottom >= bitmap.height) continue
            val stats = gridStats(bitmap, left, top, stepX, stepY)
            val score = min(stats.horizontalRatio, stats.verticalRatio)
            if (score > bestScore ||
                (abs(score - bestScore) < 0.001f && abs(offset) < abs(bestOffset))
            ) {
                bestScore = score
                bestOffset = offset
                best = GridCalibration(top, bottom, stats)
            }
        }
        return best?.takeIf { it.stats.accepted }
    }

    private data class GridStats(
        val horizontalRatio: Float,
        val verticalRatio: Float,
    ) {
        val accepted: Boolean
            get() = horizontalRatio >= 0.46f && verticalRatio >= 0.46f
    }

    private fun gridStats(bitmap: Bitmap, left: Float, top: Float, stepX: Float, stepY: Float): GridStats {
        var horizontalHits = 0
        var horizontalSamples = 0
        for (row in 0 until SIZE) {
            val y = top + row * stepY
            for (column in 0 until SIZE - 1) {
                val x = left + (column + 0.5f) * stepX
                horizontalSamples++
                if (hasBrownPixel(bitmap, x, y)) horizontalHits++
            }
        }

        var verticalHits = 0
        var verticalSamples = 0
        for (column in 0 until SIZE) {
            val x = left + column * stepX
            for (row in 0 until SIZE - 1) {
                val y = top + (row + 0.5f) * stepY
                verticalSamples++
                if (hasBrownPixel(bitmap, x, y)) verticalHits++
            }
        }

        val horizontalRatio = horizontalHits.toFloat() / horizontalSamples
        val verticalRatio = verticalHits.toFloat() / verticalSamples
        return GridStats(horizontalRatio, verticalRatio)
    }

    private fun hasBrownPixel(bitmap: Bitmap, centerX: Float, centerY: Float): Boolean {
        val x = centerX.toInt()
        val y = centerY.toInt()
        for (offsetY in -1..1) {
            for (offsetX in -1..1) {
                val sampleX = x + offsetX
                val sampleY = y + offsetY
                if (sampleX !in 0 until bitmap.width || sampleY !in 0 until bitmap.height) {
                    continue
                }
                val pixel = bitmap.getPixel(sampleX, sampleY)
                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF
                if (red in 45..185 && red - green >= 10 && green - blue >= 6) {
                    return true
                }
            }
        }
        return false
    }

    private fun classifyStone(bitmap: Bitmap, centerX: Float, centerY: Float, radius: Float): Int {
        val centerXi = centerX.toInt()
        val centerYi = centerY.toInt()
        val radiusSquared = radius * radius
        var sampleCount = 0
        var blackPixels = 0
        var whitePixels = 0
        for (offsetY in -radius.toInt()..radius.toInt()) {
            for (offsetX in -radius.toInt()..radius.toInt()) {
                if (offsetX * offsetX + offsetY * offsetY > radiusSquared) continue
                val x = centerXi + offsetX
                val y = centerYi + offsetY
                if (x !in 0 until bitmap.width || y !in 0 until bitmap.height) continue

                sampleCount++
                val pixel = bitmap.getPixel(x, y)
                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF
                val maximum = max(red, max(green, blue))
                val minimum = min(red, min(green, blue))
                if (maximum < 112 && maximum - minimum < 48) {
                    blackPixels++
                } else if (minimum > 175 && maximum - minimum < 64) {
                    whitePixels++
                }
            }
        }

        if (sampleCount == 0) return 0
        val requiredPixels = sampleCount * 0.22f
        return when {
            blackPixels > requiredPixels && blackPixels > whitePixels * 1.6f -> 1
            whitePixels > requiredPixels && whitePixels > blackPixels * 1.6f -> 2
            else -> 0
        }
    }

    private fun countActiveBorder(
        bitmap: Bitmap,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
    ): Int {
        val leftPx = left.toInt().coerceIn(0, bitmap.width - 1)
        val rightPx = right.toInt().coerceIn(leftPx + 1, bitmap.width)
        val topPx = top.toInt().coerceIn(0, bitmap.height - 1)
        val bottomPx = bottom.toInt().coerceIn(topPx + 1, bitmap.height)
        val borderWidth = ((rightPx - leftPx) * 0.07f).toInt().coerceAtLeast(3)
        val borderHeight = ((bottomPx - topPx) * 0.07f).toInt().coerceAtLeast(3)
        var count = 0

        for (y in topPx until bottomPx) {
            for (x in leftPx until rightPx) {
                val nearBorder = x - leftPx < borderWidth || rightPx - x <= borderWidth ||
                    y - topPx < borderHeight || bottomPx - y <= borderHeight
                if (!nearBorder) continue
                val pixel = bitmap.getPixel(x, y)
                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF
                val greenHighlight = green > 150 && green > red * 1.55f && green > blue * 1.25f
                val yellowHighlight = red > 180 && green > 145 && blue < 125 &&
                    red > blue * 1.7f && green > blue * 1.25f
                if (greenHighlight || yellowHighlight) {
                    count++
                }
            }
        }
        return count
    }

    private const val ACTIVE_BORDER_THRESHOLD = 400
}
