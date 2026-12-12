package com.mistygomoku.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.max
import kotlin.math.min
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.TextRecognition
import java.util.concurrent.TimeUnit

/** Reads the player's color from the 白棋/黑棋 label at the lower-right of the game screen. */
internal class PlayerColorRecognizer : AutoCloseable {
    private val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    var lastDiagnostic: String = "尚未运行 OCR"
        private set

    fun recognize(bitmap: Bitmap): Int? {
        val iconColor = recognizeColorIcon(bitmap)
        if (iconColor != null) {
            lastDiagnostic = "右下棋子圆标=${colorName(iconColor)}"
            return iconColor
        }

        val left = (bitmap.width * LABEL_LEFT).toInt().coerceIn(0, bitmap.width - 1)
        val top = (bitmap.height * LABEL_TOP).toInt().coerceIn(0, bitmap.height - 1)
        val width = (bitmap.width * LABEL_WIDTH).toInt().coerceAtMost(bitmap.width - left)
        val height = (bitmap.height * LABEL_HEIGHT).toInt().coerceAtMost(bitmap.height - top)
        if (width <= 0 || height <= 0) {
            lastDiagnostic = "OCR区域尺寸无效：${width}x$height"
            return null
        }

        val crop = Bitmap.createBitmap(bitmap, left, top, width, height)
        val enlarged = Bitmap.createBitmap(width * UPSCALE, height * UPSCALE, Bitmap.Config.ARGB_8888)
        return try {
            Canvas(enlarged).drawBitmap(
                crop,
                null,
                android.graphics.Rect(0, 0, enlarged.width, enlarged.height),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG),
            )
            val recognizedText = Tasks.await(
                recognizer.process(InputImage.fromBitmap(enlarged, 0)),
                OCR_TIMEOUT_MS,
                TimeUnit.MILLISECONDS,
            ).text
            val normalizedText = recognizedText.replace(" ", "").replace("\n", "")
            val color = when {
                normalizedText.contains("黑棋") -> 1
                WHITE_LABEL_VARIANTS.any(normalizedText::contains) -> 2
                else -> null
            }
            val matchedLabel = when (color) {
                1 -> "黑棋"
                2 -> WHITE_LABEL_VARIANTS.first(normalizedText::contains)
                else -> "无匹配标签"
            }
            lastDiagnostic = "OCR区域=(${left},${top},${width}x$height)，文字='${normalizedText.take(80)}'，匹配='$matchedLabel'，棋色=${color?.let { if (it == 1) "黑棋" else "白棋" } ?: "未识别"}"
            color
        } catch (error: Exception) {
            lastDiagnostic = "OCR异常=${error.javaClass.simpleName}: ${error.message}"
            null
        } finally {
            crop.recycle()
            enlarged.recycle()
        }
    }

    private fun recognizeColorIcon(bitmap: Bitmap): Int? {
        val left = (bitmap.width * ICON_SEARCH_LEFT).toInt()
        val right = (bitmap.width * ICON_SEARCH_RIGHT).toInt()
        val top = (bitmap.height * ICON_SEARCH_TOP).toInt()
        val bottom = (bitmap.height * ICON_SEARCH_BOTTOM).toInt()
        val radii = listOf(
            (bitmap.width * 0.022f).toInt(),
            (bitmap.width * 0.027f).toInt(),
            (bitmap.width * 0.032f).toInt(),
            (bitmap.width * 0.037f).toInt(),
        ).distinct().filter { it >= 12 }

        var best: IconCandidate? = null
        for (radius in radii) {
            val step = max(8, radius / 3)
            var centerY = top + radius
            while (centerY <= bottom - radius) {
                var centerX = left + radius
                while (centerX <= right - radius) {
                    val sample = sampleIcon(bitmap, centerX, centerY, radius)
                    val candidate = when {
                        sample.whiteFraction >= WHITE_FRACTION &&
                            sample.innerLuma >= WHITE_LUMA &&
                            sample.innerLuma - sample.ringLuma >= MIN_ICON_CONTRAST &&
                            sample.innerSaturation <= MAX_ICON_SATURATION -> {
                            IconCandidate(2, sample.whiteFraction * 100f + sample.innerLuma - sample.ringLuma, centerX, centerY, radius)
                        }
                        sample.blackFraction >= BLACK_FRACTION &&
                            sample.innerLuma <= BLACK_LUMA &&
                            sample.ringLuma - sample.innerLuma >= MIN_ICON_CONTRAST &&
                            sample.innerSaturation <= MAX_ICON_SATURATION -> {
                            IconCandidate(1, sample.blackFraction * 100f + sample.ringLuma - sample.innerLuma, centerX, centerY, radius)
                        }
                        else -> null
                    }
                    if (candidate != null && (best == null || candidate.score > best!!.score)) {
                        best = candidate
                    }
                    centerX += step
                }
                centerY += step
            }
        }

        if (best != null) {
            lastDiagnostic = "右下圆标扫描=" + colorName(best!!.color) +
                "，中心=(" + best!!.centerX + "," + best!!.centerY + ")，半径=" + best!!.radius
            return best!!.color
        }
        return null
    }

    private fun sampleIcon(bitmap: Bitmap, centerX: Int, centerY: Int, radius: Int): IconSample {
        val innerLuma = ArrayList<Int>(INNER_SAMPLE_COUNT * 2)
        val innerSaturation = ArrayList<Int>(INNER_SAMPLE_COUNT * 2)
        val ringLuma = ArrayList<Int>(RING_SAMPLE_COUNT)
        for (index in 0 until INNER_SAMPLE_COUNT) {
            val angle = 2f * Math.PI.toFloat() * index / INNER_SAMPLE_COUNT
            samplePixel(
                bitmap,
                centerX + (kotlin.math.cos(angle) * radius * 0.58f).toInt(),
                centerY + (kotlin.math.sin(angle) * radius * 0.58f).toInt(),
                innerLuma,
                innerSaturation,
            )
            samplePixel(
                bitmap,
                centerX + (kotlin.math.cos(angle) * radius * 0.25f).toInt(),
                centerY + (kotlin.math.sin(angle) * radius * 0.25f).toInt(),
                innerLuma,
                innerSaturation,
            )
        }
        for (index in 0 until RING_SAMPLE_COUNT) {
            val angle = 2f * Math.PI.toFloat() * index / RING_SAMPLE_COUNT
            ringLuma += pixelLuma(
                bitmap,
                centerX + (kotlin.math.cos(angle) * radius * 0.92f).toInt(),
                centerY + (kotlin.math.sin(angle) * radius * 0.92f).toInt(),
            )
        }
        val whiteFraction = innerLuma.indices.count {
            innerLuma[it] >= WHITE_LUMA && innerSaturation[it] <= MAX_ICON_SATURATION
        } / innerLuma.size.toFloat()
        val blackFraction = innerLuma.indices.count {
            innerLuma[it] <= BLACK_LUMA && innerSaturation[it] <= MAX_ICON_SATURATION
        } / innerLuma.size.toFloat()
        return IconSample(
            whiteFraction = whiteFraction,
            blackFraction = blackFraction,
            innerLuma = innerLuma.average().toFloat(),
            ringLuma = ringLuma.average().toFloat(),
            innerSaturation = innerSaturation.average().toFloat(),
        )
    }

    private fun samplePixel(
        bitmap: Bitmap,
        x: Int,
        y: Int,
        luma: MutableList<Int>,
        saturation: MutableList<Int>,
    ) {
        if (x !in 0 until bitmap.width || y !in 0 until bitmap.height) return
        val pixel = bitmap.getPixel(x, y)
        val red = (pixel shr 16) and 0xFF
        val green = (pixel shr 8) and 0xFF
        val blue = pixel and 0xFF
        luma += (red * 299 + green * 587 + blue * 114) / 1000
        saturation += max(red, max(green, blue)) - min(red, min(green, blue))
    }

    private fun pixelLuma(bitmap: Bitmap, x: Int, y: Int): Int {
        if (x !in 0 until bitmap.width || y !in 0 until bitmap.height) return 0
        val pixel = bitmap.getPixel(x, y)
        val red = (pixel shr 16) and 0xFF
        val green = (pixel shr 8) and 0xFF
        val blue = pixel and 0xFF
        return (red * 299 + green * 587 + blue * 114) / 1000
    }

    private data class IconSample(
        val whiteFraction: Float,
        val blackFraction: Float,
        val innerLuma: Float,
        val ringLuma: Float,
        val innerSaturation: Float,
    )

    private data class IconCandidate(
        val color: Int,
        val score: Float,
        val centerX: Int,
        val centerY: Int,
        val radius: Int,
    )

    private fun colorName(color: Int): String = if (color == 1) "黑棋" else "白棋"

    override fun close() = recognizer.close()

    private companion object {
        const val LABEL_LEFT = 0.82f
        const val LABEL_TOP = 0.745f
        const val LABEL_WIDTH = 0.175f
        const val LABEL_HEIGHT = 0.075f
        const val UPSCALE = 3
        const val OCR_TIMEOUT_MS = 2_500L
        const val ICON_SEARCH_LEFT = 0.76f
        const val ICON_SEARCH_RIGHT = 0.99f
        const val ICON_SEARCH_TOP = 0.75f
        const val ICON_SEARCH_BOTTOM = 0.98f
        const val INNER_SAMPLE_COUNT = 24
        const val RING_SAMPLE_COUNT = 16
        const val WHITE_LUMA = 170
        const val BLACK_LUMA = 110
        const val WHITE_FRACTION = 0.62f
        const val BLACK_FRACTION = 0.62f
        const val MIN_ICON_CONTRAST = 12f
        const val MAX_ICON_SATURATION = 55f
        val WHITE_LABEL_VARIANTS = listOf("白棋", "日棋", "曰棋", "目棋", "D棋", "口棋")
    }
}
