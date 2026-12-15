package com.voxen.app.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke

/**
 * 极简自绘线性矢量图标集，无需引入体积庞大的 material-icons-extended，
 * 笔触与圆角风格全站高度统一。
 */
object VoxenIcons {

    @Composable
    fun Check(color: Color, modifier: Modifier = Modifier, strokeRatio: Float = 0.12f) {
        Canvas(modifier) {
            val path = Path().apply {
                moveTo(size.width * 0.20f, size.height * 0.52f)
                lineTo(size.width * 0.42f, size.height * 0.74f)
                lineTo(size.width * 0.80f, size.height * 0.28f)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(size.minDimension * strokeRatio, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }

    @Composable
    fun Close(color: Color, modifier: Modifier = Modifier, strokeRatio: Float = 0.11f) {
        Canvas(modifier) {
            val pad = size.minDimension * 0.25f
            val sw = size.minDimension * strokeRatio
            drawLine(color, Offset(pad, pad), Offset(size.width - pad, size.height - pad), sw, StrokeCap.Round)
            drawLine(color, Offset(size.width - pad, pad), Offset(pad, size.height - pad), sw, StrokeCap.Round)
        }
    }

    @Composable
    fun InfoCircle(color: Color, modifier: Modifier = Modifier) {
        Canvas(modifier) {
            val sw = size.minDimension * 0.09f
            drawCircle(color, radius = size.minDimension * 0.44f, style = Stroke(sw))
            drawCircle(color, radius = size.minDimension * 0.055f, center = Offset(size.width * 0.5f, size.height * 0.31f))
            drawLine(
                color = color,
                start = Offset(size.width * 0.5f, size.height * 0.46f),
                end = Offset(size.width * 0.5f, size.height * 0.70f),
                strokeWidth = sw,
                cap = StrokeCap.Round,
            )
        }
    }

    @Composable
    fun AlertCircle(color: Color, modifier: Modifier = Modifier) {
        Canvas(modifier) {
            val sw = size.minDimension * 0.09f
            drawCircle(color, radius = size.minDimension * 0.44f, style = Stroke(sw))
            drawLine(
                color = color,
                start = Offset(size.width * 0.5f, size.height * 0.28f),
                end = Offset(size.width * 0.5f, size.height * 0.55f),
                strokeWidth = sw,
                cap = StrokeCap.Round,
            )
            drawCircle(color, radius = size.minDimension * 0.055f, center = Offset(size.width * 0.5f, size.height * 0.70f))
        }
    }

    @Composable
    fun ChevronRight(color: Color, modifier: Modifier = Modifier) {
        Canvas(modifier) {
            val path = Path().apply {
                moveTo(size.width * 0.36f, size.height * 0.22f)
                lineTo(size.width * 0.66f, size.height * 0.50f)
                lineTo(size.width * 0.36f, size.height * 0.78f)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(size.minDimension * 0.10f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }

    @Composable
    fun Copy(color: Color, modifier: Modifier = Modifier) {
        Canvas(modifier) {
            val sw = size.minDimension * 0.085f
            val r = CornerRadius(size.minDimension * 0.12f)
            drawRoundRect(
                color = color,
                topLeft = Offset(size.width * 0.34f, size.height * 0.34f),
                size = Size(size.width * 0.48f, size.height * 0.48f),
                cornerRadius = r,
                style = Stroke(sw),
            )
            val back = Path().apply {
                moveTo(size.width * 0.24f, size.height * 0.64f)
                lineTo(size.width * 0.20f, size.height * 0.64f)
                quadraticTo(size.width * 0.16f, size.height * 0.64f, size.width * 0.16f, size.height * 0.56f)
                lineTo(size.width * 0.16f, size.height * 0.24f)
                quadraticTo(size.width * 0.16f, size.height * 0.16f, size.width * 0.24f, size.height * 0.16f)
                lineTo(size.width * 0.56f, size.height * 0.16f)
                quadraticTo(size.width * 0.64f, size.height * 0.16f, size.width * 0.64f, size.height * 0.22f)
            }
            drawPath(back, color, style = Stroke(sw, cap = StrokeCap.Round))
        }
    }

    @Composable
    fun MicWave(color: Color, modifier: Modifier = Modifier) {
        Canvas(modifier) {
            val bars = floatArrayOf(0.32f, 0.62f, 0.90f, 0.56f, 0.32f)
            val w = size.width
            val h = size.height
            val barW = w * 0.10f
            val gap = (w - barW * bars.size) / (bars.size + 1)
            bars.forEachIndexed { idx, ratio ->
                val bh = h * ratio
                val x = gap + idx * (barW + gap)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x, (h - bh) / 2f),
                    size = Size(barW, bh),
                    cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                )
            }
        }
    }

    @Composable
    fun HistoryClock(color: Color, modifier: Modifier = Modifier) {
        Canvas(modifier) {
            val sw = size.minDimension * 0.09f
            drawCircle(color, radius = size.minDimension * 0.40f, style = Stroke(sw))
            drawLine(color, Offset(size.width * 0.50f, size.height * 0.28f), Offset(size.width * 0.50f, size.height * 0.52f), sw, StrokeCap.Round)
            drawLine(color, Offset(size.width * 0.50f, size.height * 0.52f), Offset(size.width * 0.66f, size.height * 0.62f), sw, StrokeCap.Round)
        }
    }

    @Composable
    fun Sliders(color: Color, modifier: Modifier = Modifier) {
        Canvas(modifier) {
            val sw = size.minDimension * 0.085f
            val ys = floatArrayOf(0.28f, 0.50f, 0.72f)
            val dots = floatArrayOf(0.36f, 0.68f, 0.44f)
            ys.forEachIndexed { i, yRatio ->
                val y = size.height * yRatio
                drawLine(color, Offset(size.width * 0.16f, y), Offset(size.width * 0.84f, y), sw, StrokeCap.Round)
                drawCircle(color, radius = size.minDimension * 0.09f, center = Offset(size.width * dots[i], y))
            }
        }
    }
}
