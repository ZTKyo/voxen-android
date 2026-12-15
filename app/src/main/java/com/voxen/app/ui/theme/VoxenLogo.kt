package com.voxen.app.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 原创 Voxen 几何声波 V 标识：
 * 两条建筑感圆角斜翼围合中心垂直聚音脉冲，在 18dp 悬浮球与大尺寸启动页均锐利克制。
 */
@Composable
fun VoxenMark(
    modifier: Modifier = Modifier,
    color: Color = Color.White,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.145f

        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.16f, h * 0.24f)
            lineTo(w * 0.50f, h * 0.84f)
            lineTo(w * 0.84f, h * 0.24f)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(
                width = stroke,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )

        val pillW = w * 0.145f
        val pillH = h * 0.30f
        drawRoundRect(
            color = color,
            topLeft = Offset((w - pillW) / 2f, h * 0.16f),
            size = Size(pillW, pillH),
            cornerRadius = CornerRadius(pillW / 2f, pillW / 2f),
        )
    }
}

@Composable
fun VoxenWordmark(
    modifier: Modifier = Modifier,
    badgeSize: Dp = 28.dp,
) {
    val palette = VoxenPalette.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(badgeSize)
                .clip(CircleShape)
                .background(palette.accentFill),
            contentAlignment = Alignment.Center,
        ) {
            VoxenMark(
                modifier = Modifier.size(badgeSize * 0.56f),
                color = palette.onAccentFill,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = "Voxen",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
            color = palette.inkPrimary,
        )
    }
}
