package com.voxen.app.service.overlay

import androidx.compose.animation.AnimatedContent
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
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.graphics.lerp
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
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * Voxen 精细化五态悬浮球（完全重做）：
 * 1. 弹出激活态：44dp 纯墨黑圆球 + 原创 3×3 声阵 V 标识
 * 2. 静置缩回态：2.5 秒无操作后平滑缩回至 34dp 小巧半透明圆球（精准对标截图 Typeless 尺寸），阅读零遮挡
 * 3. 录音输入态：46dp 稳重墨黑圆球 + 球内丝滑 5 柱人声波形 + 球外「暖橘点阵扩散虚化圆形渐变光晕」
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

    // 缩回态优雅轻贴屏边（78dp 宿主下 34dp 小球距边 ~12dp，精准对标 Typeless）；弹出/录音/整理原地不动，留足点阵光晕对称扩散边距
    val edgeTuckDp by animateDpAsState(
        targetValue = if (state.phase == OrbPhase.IDLE && shrunk) {
            if (dockedRight) 10.dp else (-10).dp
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

            // 固定 78dp 正方形光晕宿主，保证 34dp ↔ 44dp ↔ 46dp 缩放围绕圆心原地进行，且点阵扩散光晕四周零裁切
            val orbInteraction = remember { MutableInteractionSource() }
            val orbPressed by orbInteraction.collectIsPressedAsState()
            val pressScale by animateFloatAsState(
                targetValue = if (orbPressed) 0.91f else 1f,
                animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMedium),
                label = "orbPressScale",
            )

            Box(
                modifier = Modifier
                    .size(78.dp)
                    .graphicsLayer {
                        translationX = edgeTuckDp.toPx()
                        scaleX = pressScale
                        scaleY = pressScale
                    },
                contentAlignment = Alignment.Center,
            ) {
                // 录音态：暖橘点阵扩散虚化圆形渐变光晕（丝滑淡入舒展与优雅收拢，绝不生硬闪现）
                androidx.compose.animation.AnimatedVisibility(
                    visible = isRecording,
                    enter = fadeIn(tween(240)) + scaleIn(spring(dampingRatio = 0.80f), initialScale = 0.78f),
                    exit = fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.82f),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    SubtleAmbientGlowRing(
                        smoothAudioGlow = state.smoothAudioGlow,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 悬浮球主体（所有状态均为精致正圆，内部五态采用丝滑交叉缩放淡入过渡）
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
                            interactionSource = orbInteraction,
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
                    val visualMode = when (state.phase) {
                        OrbPhase.IDLE -> 0
                        OrbPhase.RECORDING -> 1
                        OrbPhase.TRANSCRIBING, OrbPhase.THINKING -> 2
                        OrbPhase.INSERTED_FLASH -> 3
                    }
                    AnimatedContent(
                        targetState = visualMode,
                        transitionSpec = {
                            val enterSpec = if (targetState == 3) {
                                fadeIn(tween(140)) + scaleIn(
                                    spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                                    initialScale = 0.65f,
                                )
                            } else {
                                fadeIn(tween(170)) + scaleIn(tween(170), initialScale = 0.82f)
                            }
                            enterSpec togetherWith (fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.82f))
                        },
                        contentAlignment = Alignment.Center,
                        label = "orbPhaseContent",
                    ) { mode ->
                        when (mode) {
                            0 -> {
                                VoxenMark(
                                    modifier = Modifier.size(markSize),
                                    color = VoxenPalette.OrbWhite.copy(alpha = 0.94f),
                                )
                            }

                            1 -> {
                                // 录音态：球内丝滑 5 柱声波条实时响应人声，球外配合暖橘点阵扩散虚化光晕
                                SmoothVoiceWaveformBars(
                                    level = state.smoothAudioGlow,
                                    modifier = Modifier.size(width = 25.dp, height = 20.dp),
                                )
                            }

                            3 -> {
                                VoxenIcons.Check(
                                    color = VoxenPalette.OrbWhite,
                                    modifier = Modifier.size(19.dp),
                                    strokeRatio = 0.13f,
                                )
                            }

                            else -> {
                                // 底层暗纹点阵 + 上层高级流光彗星圆环动态转圈（大小恒定 46dp）
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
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
                }
            }

            if (!dockedRight) {
                RecordingCancelChip(visible = isRecording, onClick = onCancelRecording)
            }
        }
    }
}

/**
 * 暖橘点阵扩散虚化圆形渐变光晕（录音输入态）：
 * - 整体外轮廓保持纯净圆形，彻底摒弃多色彩虹，采用温润高级的暖橘琥珀色系（#FF7614 → #FFB468）；
 * - 底层以柔焦径向渐变为虚化底晕，中层叠加正交矩阵半调圆点（呼应 Voxen 3×3 声阵品牌基因），
 *   由内向外点径渐缩、透明度自然淡出，且每颗微点自带柔焦微晕并随人声与环形扩散波纹轻柔律动。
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
            animation = tween(durationMillis = 2400, easing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "haloBreath",
    )
    val diffusionPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "haloDiffusion",
    )
    val dampedAudio by animateFloatAsState(
        targetValue = smoothAudioGlow.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 140, easing = LinearEasing),
        label = "dampedAudio",
    )

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val center = Offset(cx, cy)
        val orbRadius = 23.dp.toPx()
        val maxOuter = size.minDimension * 0.5f
        val expand = (2.2f * breath + 3.6f * dampedAudio).dp.toPx()
        val activeOuter = (orbRadius + 10.2.dp.toPx() + expand).coerceAtMost(maxOuter - 0.6.dp.toPx())

        // 1. 圆形柔焦虚化暖橘径向渐变底晕（由球缘温润亮橘平滑虚化至透明边缘，无生硬边界）
        val glowRadius = (activeOuter + 1.2.dp.toPx()).coerceAtMost(maxOuter)
        val orbFrac = (orbRadius / glowRadius).coerceIn(0.45f, 0.85f)
        val span = (1f - orbFrac).coerceAtLeast(0.10f)
        val baseAlpha = 0.24f + 0.08f * breath + 0.14f * dampedAudio

        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.00f to Color(0xFFFF7A18).copy(alpha = baseAlpha),
                    orbFrac to Color(0xFFFF7D1C).copy(alpha = baseAlpha * 0.96f),
                    (orbFrac + span * 0.28f) to Color(0xFFFF8F35).copy(alpha = baseAlpha * 0.62f),
                    (orbFrac + span * 0.60f) to Color(0xFFFFAA5C).copy(alpha = baseAlpha * 0.24f),
                    (orbFrac + span * 0.86f) to Color(0xFFFFC285).copy(alpha = baseAlpha * 0.06f),
                    1.00f to Color.Transparent,
                ),
                center = center,
                radius = glowRadius,
            ),
            radius = glowRadius,
            center = center,
        )

        // 2. 圆形包络裁剪的正交暖橘矩阵点阵（由内向外点径渐缩 + 柔焦双层微晕 + 环形扩散波纹）
        val step = 3.5.dp.toPx()
        val gridHalf = ceil(activeOuter / step).toInt()
        val radialSpan = (activeOuter - orbRadius).coerceAtLeast(1f)
        val minDotDist = orbRadius + 0.6.dp.toPx()
        val maxDotRadius = 1.16.dp.toPx()
        val minDotRadius = 0.32.dp.toPx()
        val innerColor = Color(0xFFFF7614)
        val outerColor = Color(0xFFFFB468)

        for (ix in -gridHalf..gridHalf) {
            val dx = ix * step
            for (iy in -gridHalf..gridHalf) {
                val dy = iy * step
                val dist = hypot(dx, dy)
                if (dist <= minDotDist || dist >= activeOuter) continue

                val t = ((dist - orbRadius) / radialSpan).coerceIn(0f, 1f)
                val radialFade = (1f - t).pow(1.45f)
                val wave = 0.5f + 0.5f * cos(((t * 1.35f - diffusionPhase) * 2f * PI).toFloat())
                val dotRadius = (maxDotRadius * (1f - 0.54f * t) * (0.86f + 0.24f * wave + 0.20f * dampedAudio))
                    .coerceAtLeast(minDotRadius)
                val dotAlpha = (radialFade * (0.36f + 0.36f * wave + 0.24f * dampedAudio)).coerceIn(0f, 0.82f)
                if (dotAlpha < 0.025f) continue

                val dotColor = lerp(innerColor, outerColor, t)
                val pos = Offset(cx + dx, cy + dy)

                // 外圈虚化微芒，赋予每个矩阵点柔焦散景感
                drawCircle(
                    color = dotColor.copy(alpha = dotAlpha * 0.28f),
                    radius = dotRadius * 1.95f,
                    center = pos,
                )
                // 核心矩阵圆点
                drawCircle(
                    color = dotColor.copy(alpha = dotAlpha),
                    radius = dotRadius,
                    center = pos,
                )
            }
        }

        // 3. 紧贴墨黑球缘的一圈细腻暖橘微光描边，干净衔接球体与外扩点阵
        val rimAlpha = 0.38f + 0.14f * breath + 0.18f * dampedAudio
        drawCircle(
            color = Color(0xFFFF8A2B).copy(alpha = rimAlpha),
            radius = orbRadius + 0.65.dp.toPx(),
            center = center,
            style = Stroke(width = 1.25.dp.toPx()),
        )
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
