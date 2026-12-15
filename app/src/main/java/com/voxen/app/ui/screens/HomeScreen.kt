package com.voxen.app.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voxen.app.VoxenApp
import com.voxen.app.core.model.AppSettings
import com.voxen.app.core.model.AsrProtocol
import com.voxen.app.core.model.DictationRecord
import com.voxen.app.core.model.RecordStatus
import com.voxen.app.core.storage.SettingsRepository
import com.voxen.app.engine.LocalModelState
import com.voxen.app.engine.OnDeviceSenseVoiceEngine
import com.voxen.app.service.FloatingAssistantService
import com.voxen.app.ui.components.VoxenCard
import com.voxen.app.ui.components.VoxenPrimaryPillButton
import com.voxen.app.ui.components.VoxenSecondaryPillButton
import com.voxen.app.ui.components.VoxenSectionTitle
import com.voxen.app.ui.components.VoxenSegmentedBar
import com.voxen.app.ui.components.VoxenStatusTag
import com.voxen.app.ui.hyperos.HyperOsPermissionHelper
import com.voxen.app.ui.hyperos.PermissionHealth
import com.voxen.app.ui.theme.VoxenPalette
import com.voxen.app.ui.theme.VoxenWordmark
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun HomeScreen(
    settings: AppSettings,
    health: PermissionHealth,
    serviceRunning: Boolean,
    todayChars: Int,
    recentRecords: List<DictationRecord>,
    settingsRepository: SettingsRepository,
    localSenseVoiceEngine: OnDeviceSenseVoiceEngine,
    onRefreshPermissions: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onOpenOnboarding: () -> Unit,
) {
    val context = LocalContext.current
    val palette = VoxenPalette.current
    val scope = rememberCoroutineScope()
    val tierStates by localSenseVoiceEngine.tierStates.collectAsStateWithLifecycle()
    val effectiveLocalTier = remember(tierStates, settings.asr.localModelTier) {
        localSenseVoiceEngine.resolveEffectiveTier(settings.asr.localModelTier)
    }

    var testBoxText by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        onDispose { VoxenApp.setInAppTestBoxFocused(false) }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onRefreshPermissions() }

    val activeMode = settings.activeMode()
    val coreModes = settings.modes.take(3)
    val selectedCoreIdx = coreModes.indexOfFirst { it.id == activeMode.id }.coerceAtLeast(0)

    // 计算最近 10 条成功记录的平均停说上屏耗时
    val avgWaitMs = remember(recentRecords) {
        val sample = recentRecords
            .filter { it.status == RecordStatus.SUCCESS }
            .take(10)
            .map { if (it.totalWaitMs > 0) it.totalWaitMs else (it.asrLatencyMs + it.llmLatencyMs) }
            .filter { it > 0L }
        if (sample.isEmpty()) 0L else sample.average().toLong()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = 18.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 顶部品牌栏
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VoxenWordmark()
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(palette.surfaceSubtle)
                    .clickable(onClick = onOpenOnboarding)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "小米适配向导",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.inkPrimary,
                )
            }
        }

        // 主控制台卡片
        VoxenCard(contentPadding = PaddingValues(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VoxenStatusTag(
                    text = if (serviceRunning) "悬浮助手运行中" else "悬浮助手未启动",
                    dotColor = if (serviceRunning) palette.successGreen else palette.inkMuted,
                )
                val statText = if (avgWaitMs > 0L) {
                    "均速 ${"%.2f".format(Locale.US, avgWaitMs / 1000.0)}s · 今日 $todayChars 字"
                } else {
                    "今日 $todayChars 字"
                }
                Text(
                    text = statText,
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.inkSecondary,
                )
            }

            Spacer(Modifier.height(16.dp))

            Text(
                text = if (serviceRunning) "轻点悬浮球，开口即落字" else "开启全局悬浮语音球",
                style = MaterialTheme.typography.headlineMedium,
                color = palette.inkPrimary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (serviceRunning) {
                    "点击任意输入框自动弹出，静置后优雅缩回 34dp 小球；单击柔光录音，再点即等大流光转圈并填入光标。"
                } else {
                    "独立于原键盘运行，支持本机离线 SenseVoice 毫秒识别与豆包/百炼真流式。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkSecondary,
            )

            Spacer(Modifier.height(18.dp))

            if (serviceRunning) {
                VoxenSecondaryPillButton(
                    text = "暂停悬浮球",
                    onClick = { FloatingAssistantService.stop(context) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                VoxenPrimaryPillButton(
                    text = "启动悬浮助手",
                    onClick = {
                        if (!health.overlayGranted) {
                            HyperOsPermissionHelper.openOverlaySettings(context)
                        } else if (!health.microphoneGranted) {
                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            FloatingAssistantService.start(context)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(14.dp))

            // 当前引擎摘要
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.canvas)
                    .clickable(onClick = onNavigateToSettings)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val asrLine = when (settings.asr.protocol) {
                        AsrProtocol.LOCAL_SENSEVOICE_ONNX -> when (effectiveLocalTier) {
                            com.voxen.app.core.model.LocalModelTier.X_ASR_STREAMING_480MS ->
                                "识别 · 本机 X-ASR 真流式（已就绪）"
                            com.voxen.app.core.model.LocalModelTier.SENSEVOICE_INT8 ->
                                "识别 · 本机 SenseVoice（已就绪 · 可升级 X-ASR）"
                            null -> "识别 · 本机离线模型（待下载）"
                        }
                        else -> "识别 · ${settings.asr.model.ifBlank { "未配置" }}（${settings.asr.protocol.badge}）"
                    }
                    Text(
                        text = asrLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkPrimary,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (settings.llm.enabled && settings.llm.isConfigured) {
                            "处理 · ${settings.llm.effectiveModelFor(activeMode.id)}" +
                                if (settings.llm.shortUtteranceFastBypassChars > 0) "（≤${settings.llm.shortUtteranceFastBypassChars}字直出）" else ""
                        } else {
                            "处理 · 极速直出（0ms 大模型等待）"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
                Text(
                    text = "配置",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.inkSecondary,
                )
            }
        }

        // 就绪体检卡
        val localMissing = settings.asr.protocol == AsrProtocol.LOCAL_SENSEVOICE_ONNX && effectiveLocalTier == null
        val missingChecklist = buildList {
            if (!health.microphoneGranted) add(CheckItem("麦克风权限未授予", "授权") { micLauncher.launch(Manifest.permission.RECORD_AUDIO) })
            if (!health.overlayGranted) add(CheckItem("悬浮窗权限未开启", "去开启") { HyperOsPermissionHelper.openOverlaySettings(context) })
            if (!health.accessibilityEnabled) add(CheckItem("无障碍服务未连接（无法自动感知输入框）", "去开启") { HyperOsPermissionHelper.openAccessibilitySettings(context) })
            if (localMissing) add(CheckItem("本机离线语音模型尚未下载", "去下载") { onNavigateToSettings() })
            if (!localMissing && !settings.asr.isConfigured) add(CheckItem("尚未配置语音识别 API", "去配置") { onNavigateToSettings() })
        }

        if (missingChecklist.isNotEmpty()) {
            VoxenCard {
                Text("待完成检查（${missingChecklist.size} 项）", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    missingChecklist.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(palette.dangerRed),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = item.action,
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.inkPrimary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(palette.surfaceSubtle)
                                    .clickable(onClick = item.onClick)
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }
        }

        // 默认处理模式快选
        VoxenSectionTitle(
            title = "文字处理模式",
            subtitle = "平时也可长按悬浮球随时切换",
        )
        VoxenCard(contentPadding = PaddingValues(16.dp)) {
            VoxenSegmentedBar(
                items = coreModes.map { it.name },
                selectedIndex = selectedCoreIdx,
                onSelect = { idx ->
                    val chosen = coreModes.getOrNull(idx) ?: return@VoxenSegmentedBar
                    scope.launch { settingsRepository.selectMode(chosen.id) }
                },
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = activeMode.description,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
        }

        // 原地试说体验框
        VoxenSectionTitle(
            title = "原地试说测速",
            subtitle = "点此唤出悬浮球试说一句，说完即可在「记录」页查看 6 阶段耗时",
        )
        VoxenCard(contentPadding = PaddingValues(16.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 104.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.canvas)
                    .border(0.5.dp, palette.hairline, RoundedCornerShape(14.dp))
                    .padding(14.dp),
            ) {
                if (testBoxText.isEmpty()) {
                    Text(
                        text = "点此唤起键盘，再点右侧黑色悬浮球说一段话试试…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkMuted,
                    )
                }
                BasicTextField(
                    value = testBoxText,
                    onValueChange = { testBoxText = it },
                    textStyle = TextStyle(
                        color = palette.inkPrimary,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                    ),
                    cursorBrush = SolidColor(palette.inkPrimary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 76.dp)
                        .onFocusChanged { focusState ->
                            VoxenApp.setInAppTestBoxFocused(focusState.isFocused)
                        },
                )
            }
            if (testBoxText.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Text(
                        text = "清空测试内容",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.inkSecondary,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { testBoxText = "" }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

private data class CheckItem(
    val label: String,
    val action: String,
    val onClick: () -> Unit,
)
