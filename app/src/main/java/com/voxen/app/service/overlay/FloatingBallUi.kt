package com.voxen.app.service.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voxen.app.core.model.BuiltInModes
import com.voxen.app.core.model.ProcessingMode
import com.voxen.app.engine.OrbPhase
import com.voxen.app.engine.PipelineUiState
import com.voxen.app.engine.RecoveryBanner
import com.voxen.app.ui.theme.VoxenIcons
import com.voxen.app.ui.theme.VoxenMark
import com.voxen.app.ui.theme.VoxenPalette

/**
 * Voxen 五态极简悬浮球 UI：
 * 1. Ready：50dp 纯墨黑圆球 + 原创 Voxen 白色标识
 * 2. Dimmed：静置 3 秒后柔和半透明石墨灰，阅读零打扰
 * 3. Recording：54dp 墨黑圆球 + 实时音频呼吸光晕环 + 5 根 60fps 跃动白色声波柱 + 内侧安静的 × 取消钮
 * 4. Transcribing / Thinking：弹簧变形为 136dp × 48dp 深色胶囊 + 左至右平滑亮灰扫光 + 中文状态文案
 * 5. InsertedFlash：750ms 简洁对勾轻闪回弹
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FloatingOrbContent(
    state: PipelineUiState,
    dimmed: Boolean,
    dockedRight: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onCancelRecording: () -> Unit,
) {
    val isProcessing = state.phase == OrbPhase.TRANSCRIBING || state.phase == OrbPhase.THINKING
    val isRecording = state.phase == OrbPhase.RECORDING

    val targetWidth by animateDpAsState(
        targetValue = when {
            isProcessing -> 136.dp
            isRecording -> 54.dp
            else -> 50.dp
        },
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "orbWidth",
    )
    val targetHeight by animateDpAsState(
        targetValue = when {
            isProcessing -> 46.dp
            isRecording -> 54.dp
            else -> 50.dp
        },
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "orbHeight",
    )
    val orbColor by animateColorAsState(
        targetValue = if (state.phase == OrbPhase.IDLE && dimmed) {
            VoxenPalette.OrbDimmed
        } else {
            VoxenPalette.OrbInk
        },
        animationSpec = tween(260),
        label = "orbColor",
    )
    val orbAlpha by animateFloatAsState(
        targetValue = if (state.phase == OrbPhase.IDLE && dimmed) 0.72f else 1f,
        animationSpec = tween(260),
        label = "orbAlpha",
    )

    val alignment = if (dockedRight) Alignment.CenterEnd else Alignment.CenterStart

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(4.dp),
        contentAlignment = alignment,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (dockedRight) {
                RecordingCancelChip(visible = isRecording, onClick = onCancelRecording)
            }

            Box(
                contentAlignment = Alignment.Center,
            ) {
                // 录音态外围实时呼吸光晕环
                if (isRecording) {
                    val haloSize by animateDpAsState(
                        targetValue = (58f + state.audioLevel * 18f).dp,
                        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMedium),
                        label = "haloSize",
                    )
                    Box(
                        modifier = Modifier
                            .size(haloSize)
                            .clip(CircleShape)
                            .background(VoxenPalette.OrbInk.copy(alpha = 0.13f + state.audioLevel * 0.08f)),
                    )
                }

                // 悬浮球 / 思考胶囊主体
                Box(
                    modifier = Modifier
                        .size(width = targetWidth, height = targetHeight)
                        .alpha(orbAlpha)
                        .shadow(
                            elevation = if (dimmed && state.phase == OrbPhase.IDLE) 2.dp else 8.dp,
                            shape = RoundedCornerShape(999.dp),
                            ambientColor = Color.Black.copy(alpha = 0.35f),
                            spotColor = Color.Black.copy(alpha = 0.35f),
                        )
                        .clip(RoundedCornerShape(999.dp))
                        .background(orbColor)
                        .border(
                            width = 0.75.dp,
                            color = Color.White.copy(alpha = if (dimmed) 0.08f else 0.12f),
                            shape = RoundedCornerShape(999.dp),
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
                                modifier = Modifier.size(23.dp),
                                color = VoxenPalette.OrbWhite,
                            )
                        }

                        OrbPhase.INSERTED_FLASH -> {
                            VoxenIcons.Check(
                                color = VoxenPalette.OrbWhite,
                                modifier = Modifier.size(22.dp),
                                strokeRatio = 0.13f,
                            )
                        }

                        OrbPhase.RECORDING -> {
                            LiveFiveBarWaveform(
                                bars = state.liveWaveform,
                                modifier = Modifier.size(width = 28.dp, height = 22.dp),
                            )
                        }

                        OrbPhase.TRANSCRIBING, OrbPhase.THINKING -> {
                            val label = when {
                                state.phase == OrbPhase.TRANSCRIBING -> "识别中"
                                state.activeModeId == BuiltInModes.PROMPT_ORGANIZER_ID -> "整理需求"
                                else -> "整理中"
                            }
                            ThinkingProgressPillContent(label = label)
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

@Composable
private fun RecordingCancelChip(
    visible: Boolean,
    onClick: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(150)) + scaleIn(spring(dampingRatio = 0.8f), initialScale = 0.75f),
        exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.75f),
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .shadow(4.dp, CircleShape)
                .clip(CircleShape)
                .background(VoxenPalette.OrbSurface.copy(alpha = 0.92f))
                .border(0.75.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            VoxenIcons.Close(
                color = VoxenPalette.OrbWhite.copy(alpha = 0.85f),
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun LiveFiveBarWaveform(
    bars: List<Float>,
    modifier: Modifier = Modifier,
) {
    val animated = List(5) { idx ->
        val raw = bars.getOrElse(idx) { 0.2f }
        animateFloatAsState(
            targetValue = raw.coerceIn(0.18f, 1f),
            animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
            label = "waveBar$idx",
        ).value
    }

    Canvas(modifier = modifier) {
        val barCount = 5
        val barW = size.width * 0.135f
        val gap = (size.width - barW * barCount) / (barCount - 1)
        val minH = barW * 1.1f
        animated.forEachIndexed { idx, level ->
            val h = (minH + (size.height - minH) * level).coerceIn(minH, size.height)
            val x = idx * (barW + gap)
            val y = (size.height - h) / 2f
            drawRoundRect(
                color = VoxenPalette.OrbWhite,
                topLeft = Offset(x, y),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

/**
 * 思考/识别中胶囊内容：从左向右平滑推进的亮灰扫光进度层（呼应参考截图 4 的质感）。
 */
@Composable
private fun ThinkingProgressPillContent(label: String) {
    val transition = rememberInfiniteTransition(label = "thinkingSweep")
    val progress by transition.animateFloat(
        initialValue = 0.18f,
        targetValue = 0.96f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1450, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sweepFraction",
    )

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val fillWidth = size.width * progress
            drawRect(
                color = VoxenPalette.OrbSweep.copy(alpha = 0.62f),
                topLeft = Offset.Zero,
                size = Size(fillWidth, size.height),
            )
        }
        Text(
            text = label,
            color = VoxenPalette.OrbWhite.copy(alpha = 0.88f),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.4.sp,
        )
    }
}

/**
 * 悬浮球上方恢复/复制/重试深色浮层卡片（参考截图 5 的信息层次与精致比例）。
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
                .size(26.dp)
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
 * 长按悬浮球唤出的极简模式快切浮层（忠实转写 / 轻度纠错 / 需求整理 + 复制上一段）。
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
