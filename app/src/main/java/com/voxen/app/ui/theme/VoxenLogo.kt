package com.voxen.app.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 原创 Voxen 3×3 声阵 V 标识（Acoustic V-Matrix）：
 * 汲取等距点阵的秩序美学，5 颗满亮圆点构筑向心汇聚的 V 声阵，中心微亮声核（44%）与 3 颗暗点（20%）形成精密纵深感。
 * 在 34dp 小悬浮球、46dp 激活球及大尺寸品牌头图上均锐利平衡。
 */
@Composable
fun VoxenMark(
    modifier: Modifier = Modifier,
    color: Color = Color.White,
) {
    Canvas(modifier = modifier) {
        val side = size.minDimension
        val radius = side * 0.122f
        val step = side * 0.345f
        val cx = size.width / 2f
        val cy = size.height / 2f

        // 3×3 透明度矩阵：Row 0 [● ○ ●] / Row 1 [● ◐ ●] / Row 2 [○ ● ○]
        val alphas = arrayOf(
            floatArrayOf(1.00f, 0.22f, 1.00f),
            floatArrayOf(1.00f, 0.44f, 1.00f),
            floatArrayOf(0.22f, 1.00f, 0.22f),
        )
        for (row in 0..2) {
            for (col in 0..2) {
                val x = cx + (col - 1) * step
                val y = cy + (row - 1) * step
                drawCircle(
                    color = color.copy(alpha = color.alpha * alphas[row][col]),
                    radius = radius,
                    center = Offset(x, y),
                )
            }
        }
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
                .clip(RoundedCornerShape(badgeSize * 0.28f))
                .background(palette.accentFill),
            contentAlignment = Alignment.Center,
        ) {
            VoxenMark(
                modifier = Modifier.size(badgeSize * 0.62f),
                color = palette.onAccentFill,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = "Voxen",
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.5).sp,
            color = palette.inkPrimary,
        )
    }
}
