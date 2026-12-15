package com.voxen.app.service.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voxen.app.core.model.ProcessingMode
import com.voxen.app.engine.OrbPhase
import com.voxen.app.engine.PipelineUiState
import com.voxen.app.engine.RecoveryBanner
import com.voxen.app.ui.theme.VoxenIcons
import com.voxen.app.ui.theme.VoxenMark
import com.voxen.app.ui.theme.VoxenPalette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Voxen 精细化五态悬浮球（完全重做）：
 * 1. 弹出激活态：44dp 纯墨黑圆球 + 原创 3×3 声阵 V 标识
 * 2. 静置缩回态：2.5 秒无操作后平滑缩回至 34dp 小巧半透明圆球（精准对标截图 Typeless 尺寸），阅读零遮挡
 * 3. 录音输入态：46dp 稳重墨黑圆球，彻底取消抖动竖条，改为球缘「极淡柔和径向渐变呼吸光晕」
 * 4. 识别/整理态：绝不拉成长条！保持等大 46dp 正圆，呈现精密「流光彗星圆环」动态转圈 + 暗纹 Logo
 * 5. 填入成功轻闪：650ms 简洁对勾回弹
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FloatingOrbContent(
    state: PipelineUiState,
    shrunk: Boolean,
    dockedRight: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onCancelRecording: () -> Unit,
) {
    val isRecording = state.phase == OrbPhase.RECORDING
    val isProcessing = state.phase == OrbPhase.TRANSCRIBING || state.phase == OrbPhase.THINKING

    // 弹出 44dp → 缩回 34dp（对标 Typeless 缩回球）→ 录音与整理恒定 46dp（绝不变成长条）
    val orbDiameter by animateDpAsState(
        targetValue = when {
            isRecording || isProcessing -> 46.dp
            state.phase == OrbPhase.IDLE && shrunk -> 34.dp
            else -> 44.dp
        },
        animationSpec = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow),
        label = "orbDiameter",
    )

    val markSize by animateDpAsState(
        targetValue = when {
            state.phase == OrbPhase.IDLE && shrunk -> 16.dp
            isProcessing -> 18.dp
            else -> 21.dp
        },
        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
        label = "markSize",
    )

    val orbFillColor by animateColorAsState(
        targetValue = if (state.phase == OrbPhase.IDLE && shrunk) {
            Color(0xFF606066)
        } else {
            VoxenPalette.OrbInk
        },
        animationSpec = tween(280),
        label = "orbFillColor",
    )

    val orbAlpha by animateFloatAsState(
        targetValue = if (state.phase == OrbPhase.IDLE && shrunk) 0.76f else 1f,
        animationSpec = tween(280),
        label = "orbAlpha",
    )

    // 缩回态优雅轻贴屏边（对标 Typeless 缩回球距边 ~11dp），弹出/录音/整理自动回中留足光晕边距
    val edgeTuckDp by animateDpAsState(
        targetValue = if (state.phase == OrbPhase.IDLE && shrunk) {
            if (dockedRight) 6.dp else (-6).dp
        } else {
            0.dp
        },
        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
        label = "edgeTuck",
    )

    val alignment = if (dockedRight) Alignment.CenterEnd else Alignment.CenterStart

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = alignment,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (dockedRight) {
                RecordingCancelChip(visible = isRecording, onClick = onCancelRecording)
            }

            // 固定 68dp 正方形光晕宿主，保证 34dp ↔ 44dp ↔ 46dp 缩放围绕圆心原地进行，零垂直跳动
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .graphicsLayer { translationX = edgeTuckDp.toPx() },
                contentAlignment = Alignment.Center,
            ) {
                // 录音态：极淡、丝滑、无抖动的径向渐变呼吸光晕
                if (isRecording) {
                    SubtleAmbientGlowRing(
                        smoothAudioGlow = state.smoothAudioGlow,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 悬浮球主体（所有状态均为精致正圆）
                Box(
                    modifier = Modifier
                        .size(orbDiameter)
                        .alpha(orbAlpha)
                        .shadow(
                            elevation = if (shrunk && state.phase == OrbPhase.IDLE) 2.dp else 7.dp,
                            shape = CircleShape,
                            ambientColor = Color.Black.copy(alpha = 0.32f),
                            spotColor = Color.Black.copy(alpha = 0.32f),
                        )
                        .clip(CircleShape)
                        .background(orbFillColor)
                        .border(
                            width = 0.75.dp,
                            color = Color.White.copy(alpha = if (shrunk && state.phase == OrbPhase.IDLE) 0.08f else 0.13f),
                            shape = CircleShape,
                        )
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onTap,
                            onLongClick = {
                                if (state.phase == OrbPhase.IDLE || state.phase == OrbPhase.INSERTED_FLASH) {
                                    onLongPress()
                                }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    when (state.phase) {
                        OrbPhase.IDLE -> {
                            VoxenMark(
                                modifier = Modifier.size(markSize),
                                color = VoxenPalette.OrbWhite.copy(alpha = 0.94f),
                            )
                        }

                        OrbPhase.RECORDING -> {
                            // 录音态：球内丝滑 5 柱声波条实时响应人声，球外配合极淡渐变光晕，状态一目了然
                            SmoothVoiceWaveformBars(
                                level = state.smoothAudioGlow,
                                modifier = Modifier.size(width = 25.dp, height = 20.dp),
                            )
                        }

                        OrbPhase.INSERTED_FLASH -> {
                            VoxenIcons.Check(
                                color = VoxenPalette.OrbWhite,
                                modifier = Modifier.size(19.dp),
                                strokeRatio = 0.13f,
                            )
                        }

                        OrbPhase.TRANSCRIBING, OrbPhase.THINKING -> {
                            // 底层暗纹点阵 + 上层高级流光彗星圆环动态转圈（大小恒定 46dp）
                            VoxenMark(
                                modifier = Modifier.size(markSize),
                                color = VoxenPalette.OrbWhite.copy(alpha = 0.20f),
                            )
                            OrbitalCometSpinner(
                                isThinkingStage = state.phase == OrbPhase.THINKING,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }

            if (!dockedRight) {
                RecordingCancelChip(visible = isRecording, onClick = onCancelRecording)
            }
        }
    }
}

/**
 * 极淡高级流彩渐变呼吸光晕（录音输入态）：
 * 借鉴网易叭哥说与商业级声波光环美学，用低饱和清透天青 → 雾靛蓝 → 柔薰衣草紫 → 浅珊瑚粉流光缓慢旋转，
 * 叠合径向羽化与随音量微幅舒张，白底暗底均柔和克制、清晰可辨、毫无廉价感。
 */
@Composable
private fun SubtleAmbientGlowRing(
    smoothAudioGlow: Float,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "ambientHalo")
    val breath by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "haloBreath",
    )
    val hueAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "haloOrbit",
    )
    val dampedAudio by animateFloatAsState(
        targetValue = smoothAudioGlow.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 220, easing = LinearEasing),
        label = "dampedAudio",
    )

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val center = Offset(cx, cy)
        val orbRadius = 23.dp.toPx()
        val maxOuter = size.minDimension * 0.5f
        val expand = (2.8f * breath + 4.8f * dampedAudio).dp.toPx()

        // 多层极淡同心彩色流光羽化圈（外圈极淡雾化 → 内圈微透亮环），自然模拟径向渐变散光
        val outerAlpha = 0.09f + 0.05f * breath + 0.08f * dampedAudio
        val midAlpha = 0.16f + 0.06f * breath + 0.10f * dampedAudio
        val rimAlpha = 0.42f + 0.12f * breath + 0.18f * dampedAudio

        fun pastelSweep(alpha: Float) = Brush.sweepGradient(
            colors = listOf(
                Color(0xFF4CC9FF).copy(alpha = alpha), // 清透天青
                Color(0xFF7B88FF).copy(alpha = alpha), // 柔雾靛蓝
                Color(0xFFC87DFF).copy(alpha = alpha), // 轻薰衣草紫
                Color(0xFFFF8BC6).copy(alpha = alpha), // 淡珊瑚粉
                Color(0xFF4CC9FF).copy(alpha = alpha),
            ),
            center = center,
        )

        rotate(degrees = hueAngle, pivot = center) {
            // 1. 最外层极淡雾化流彩散晕（严控半径留足 3.8dp 描边余量，避免正方形画布边缘裁切）
            val r3 = (orbRadius + 6.2.dp.toPx() + expand).coerceAtMost(maxOuter - 3.8.dp.toPx())
            drawCircle(
                brush = pastelSweep(outerAlpha),
                radius = r3,
                center = center,
                style = Stroke(width = 6.8.dp.toPx()),
            )
            // 2. 中层柔光过渡彩环
            val r2 = (orbRadius + 3.0.dp.toPx() + expand * 0.55f).coerceAtMost(maxOuter - 2.6.dp.toPx())
            drawCircle(
                brush = pastelSweep(midAlpha),
                radius = r2,
                center = center,
                style = Stroke(width = 4.6.dp.toPx()),
            )
            // 3. 紧贴墨黑球缘的细腻流光亮边
            drawCircle(
                brush = pastelSweep(rimAlpha),
                radius = orbRadius + 0.9.dp.toPx(),
                center = center,
                style = Stroke(width = 1.6.dp.toPx()),
            )
        }
    }
}

/**
 * 丝滑 5 柱声波律动条（录音态球内视觉）：
 * 轻点即刻从 Logo 切入柔和律动条，说话时随真实音量流畅舒张，平滑阻尼绝不刺眼抖动。
 */
@Composable
private fun SmoothVoiceWaveformBars(
    level: Float,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "voiceBars")
    val wavePhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wavePhase",
    )
    val smoothLevel by animateFloatAsState(
        targetValue = level.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 110, easing = LinearEasing),
        label = "barLevel",
    )

    Canvas(modifier = modifier) {
        val barCount = 5
        val barWidth = 2.7.dp.toPx()
        val gap = (size.width - barCount * barWidth) / (barCount - 1)
        val minBarH = 4.2.dp.toPx()
        val maxBarH = size.height
        val weights = floatArrayOf(0.52f, 0.82f, 1.00f, 0.82f, 0.52f)
        val phaseOffsets = floatArrayOf(0.0f, 0.85f, 1.70f, 2.55f, 3.40f)
        val corner = CornerRadius(barWidth / 2f, barWidth / 2f)

        for (i in 0 until barCount) {
            val ripple = (sin(wavePhase + phaseOffsets[i]) + 1f) * 0.5f // 0..1 丝滑正弦波
            // 待说话时有轻柔呼吸起伏（确认已开麦），开口时由真实音量大幅度流畅撑开
            val idlePart = (0.14f + 0.16f * ripple) * weights[i]
            val voicePart = smoothLevel * (0.62f + 0.38f * ripple) * weights[i]
            val fraction = (idlePart + voicePart).coerceIn(0.18f, 1f)
            val barH = (minBarH + (maxBarH - minBarH) * fraction).coerceAtMost(maxBarH)
            val left = i * (barWidth + gap)
            val top = (size.height - barH) / 2f

            drawRoundRect(
                color = VoxenPalette.OrbWhite.copy(alpha = 0.96f),
                topLeft = Offset(left, top),
                size = Size(barWidth, barH),
                cornerRadius = corner,
            )
        }
    }
}

/**
 * 高定精密动态转圈（识别/整理态，固定 46dp 正圆内部渲染）：
 * - 极细微暗轨道环 + SweepGradient 渐隐流光彗星弧 + 前端柔亮圆点微芒
 * - 双频非匀速丝滑旋转 + 呼吸式弧长舒张，质感媲美商业级手表/桌面工具
 */
@Composable
private fun OrbitalCometSpinner(
    isThinkingStage: Boolean,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "orbitalSpinner")
    val baseAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isThinkingStage) 1050 else 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "spinAngle",
    )
    val sweepBreath by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = CubicBezierEasing(0.45f, 0f, 0.55f, 1f)),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "sweepBreath",
    )

    Canvas(modifier = modifier) {
        val inset = 4.6.dp.toPx()
        val strokeW = 2.15.dp.toPx()
        val arcDiameter = size.minDimension - inset * 2f
        val topLeft = Offset((size.width - arcDiameter) / 2f, (size.height - arcDiameter) / 2f)
        val arcSize = Size(arcDiameter, arcDiameter)
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = arcDiameter / 2f

        // 1. 极淡内圈精密导轨
        drawCircle(
            color = Color.White.copy(alpha = 0.09f),
            radius = radius,
            center = center,
            style = Stroke(width = strokeW * 0.85f),
        )

        // 2. 流光彗星渐隐弧（尾端完全透明，首端纯白饱满）
        val sweepDegrees = 88f + 112f * sweepBreath
        val headAngle = (baseAngle + 40f * sin(sweepBreath * PI.toFloat())) % 360f
        val startAngle = headAngle - sweepDegrees

        rotate(degrees = startAngle, pivot = center) {
            val sweepFraction = (sweepDegrees / 360f).coerceIn(0.15f, 0.85f)
            val cometBrush = Brush.sweepGradient(
                colorStops = arrayOf(
                    0.00f to Color.Transparent,
                    (sweepFraction * 0.35f) to Color.White.copy(alpha = 0.22f),
                    (sweepFraction * 0.82f) to Color.White.copy(alpha = 0.78f),
                    sweepFraction to Color.White.copy(alpha = 0.98f),
                    (sweepFraction + 0.01f).coerceAtMost(1f) to Color.Transparent,
                    1.00f to Color.Transparent,
                ),
                center = center,
            )
            drawArc(
                brush = cometBrush,
                startAngle = 0f,
                sweepAngle = sweepDegrees,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeW, cap = StrokeCap.Round),
            )
        }

        // 3. 彗星头部微芒柔光点
        val headRad = Math.toRadians(headAngle.toDouble())
        val headCenter = Offset(
            x = center.x + (radius * cos(headRad)).toFloat(),
            y = center.y + (radius * sin(headRad)).toFloat(),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White.copy(alpha = 0.55f), Color.Transparent),
                center = headCenter,
                radius = 5.dp.toPx(),
            ),
            radius = 5.dp.toPx(),
            center = headCenter,
        )
        drawCircle(
            color = Color.White,
            radius = strokeW * 0.58f,
            center = headCenter,
        )
    }
}

@Composable
private fun RecordingCancelChip(
    visible: Boolean,
    onClick: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(150)) + scaleIn(spring(dampingRatio = 0.82f), initialScale = 0.76f),
        exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.76f),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .shadow(4.dp, CircleShape)
                .clip(CircleShape)
                .background(VoxenPalette.OrbSurface.copy(alpha = 0.90f))
                .border(0.75.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            VoxenIcons.Close(
                color = VoxenPalette.OrbWhite.copy(alpha = 0.85f),
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

/**
 * 悬浮球上方恢复/复制/重试深色浮层卡片。
 */
@Composable
fun FloatingRecoveryBannerCard(
    banner: RecoveryBanner,
    onCopy: (String) -> Unit,
    onRetry: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val isError = when (banner) {
        is RecoveryBanner.RetryAvailable -> true
        is RecoveryBanner.Notice -> banner.isError
        is RecoveryBanner.CopyAvailable -> false
    }
    val message = when (banner) {
        is RecoveryBanner.CopyAvailable -> banner.message
        is RecoveryBanner.RetryAvailable -> banner.message
        is RecoveryBanner.Notice -> banner.message
    }

    Row(
        modifier = Modifier
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .widthIn(min = 210.dp, max = 328.dp)
            .shadow(10.dp, RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(VoxenPalette.OrbSurface)
            .border(0.75.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(18.dp))
            .then(if (banner is RecoveryBanner.Notice) Modifier.clickable(onClick = onDismiss) else Modifier)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isError) {
            VoxenIcons.AlertCircle(
                color = VoxenPalette.OrbErrorRed,
                modifier = Modifier.size(18.dp),
            )
        } else {
            VoxenIcons.InfoCircle(
                color = VoxenPalette.OrbInfoBlue,
                modifier = Modifier.size(18.dp),
            )
        }

        Spacer(Modifier.width(10.dp))

        Text(
            text = message,
            color = VoxenPalette.OrbWhite,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        when (banner) {
            is RecoveryBanner.CopyAvailable -> {
                Spacer(Modifier.width(10.dp))
                BannerActionPill(text = "复制", onClick = { onCopy(banner.textToCopy) })
            }
            is RecoveryBanner.RetryAvailable -> {
                Spacer(Modifier.width(10.dp))
                BannerActionPill(text = "重试", onClick = { onRetry(banner.recordId) })
            }
            is RecoveryBanner.Notice -> Unit
        }

        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            VoxenIcons.Close(
                color = VoxenPalette.OrbSecondaryText,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun BannerActionPill(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(VoxenPalette.OrbButton)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = VoxenPalette.OrbWhite,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * 长按悬浮球唤出的极简模式快切浮层。
 */
@Composable
fun FloatingModeQuickMenu(
    modes: List<ProcessingMode>,
    activeModeId: String,
    hasLastTranscript: Boolean,
    onSelectMode: (ProcessingMode) -> Unit,
    onCopyLast: () -> Unit,
) {
    Column(
        modifier = Modifier
            .padding(4.dp)
            .width(172.dp)
            .shadow(12.dp, RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(VoxenPalette.OrbSurface)
            .border(0.75.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(18.dp))
            .padding(vertical = 6.dp, horizontal = 6.dp),
    ) {
        Text(
            text = "处理模式",
            color = VoxenPalette.OrbSecondaryText,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
        modes.forEach { mode ->
            val selected = mode.id == activeModeId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) Color.White.copy(alpha = 0.11f) else Color.Transparent)
                    .clickable { onSelectMode(mode) }
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = mode.name,
                    color = if (selected) VoxenPalette.OrbWhite else VoxenPalette.OrbWhite.copy(alpha = 0.78f),
                    fontSize = 13.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (selected) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(VoxenPalette.OrbWhite),
                    )
                }
            }
        }
        if (hasLastTranscript) {
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 5.dp, horizontal = 6.dp),
                thickness = 0.5.dp,
                color = Color.White.copy(alpha = 0.10f),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onCopyLast)
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VoxenIcons.Copy(
                    color = VoxenPalette.OrbSecondaryText,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "复制上一段",
                    color = VoxenPalette.OrbWhite.copy(alpha = 0.85f),
                    fontSize = 13.sp,
                )
            }
        }
    }
}
