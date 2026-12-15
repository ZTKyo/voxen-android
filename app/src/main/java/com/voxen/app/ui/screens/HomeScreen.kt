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
import com.voxen.app.VoxenApp
import com.voxen.app.core.model.AppSettings
import com.voxen.app.core.model.DictationRecord
import com.voxen.app.core.storage.SettingsRepository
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

@Composable
fun HomeScreen(
    settings: AppSettings,
    health: PermissionHealth,
    serviceRunning: Boolean,
    todayChars: Int,
    recentRecords: List<DictationRecord>,
    settingsRepository: SettingsRepository,
    onRefreshPermissions: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onOpenOnboarding: () -> Unit,
) {
    val context = LocalContext.current
    val palette = VoxenPalette.current
    val scope = rememberCoroutineScope()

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
                Text(
                    text = "今日 $todayChars 字",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.inkSecondary,
                )
            }

            Spacer(Modifier.height(16.dp))

            Text(
                text = if (serviceRunning) "随时随地，点球即说" else "开启全局悬浮语音球",
                style = MaterialTheme.typography.headlineMedium,
                color = palette.inkPrimary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (serviceRunning) {
                    "点击任意应用输入框时悬浮球将自动浮现；单击开始录音，再点一次结束并自动填入光标。"
                } else {
                    "独立于系统键盘运行，长按悬浮球可秒切忠实转写、轻度纠错与需求整理。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkSecondary,
            )

            Spacer(Modifier.height(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (serviceRunning) {
                    VoxenSecondaryPillButton(
                        text = "暂停悬浮球",
                        onClick = { FloatingAssistantService.stop(context) },
                        modifier = Modifier.weight(1f),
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
                        modifier = Modifier.weight(1f),
                    )
                }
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
                    Text(
                        text = "识别 · ${settings.asr.model.ifBlank { "未配置" }}（${settings.asr.protocol.badge}）",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkPrimary,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (settings.llm.enabled && settings.llm.isConfigured) {
                            "处理 · ${settings.llm.model}"
                        } else {
                            "处理 · 未启用大模型（直接输出识别原文）"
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

        // 就绪体检卡（有缺失项时清晰提示并支持一键直达）
        val missingChecklist = buildList {
            if (!health.microphoneGranted) add(CheckItem("麦克风权限未授予", "授权") { micLauncher.launch(Manifest.permission.RECORD_AUDIO) })
            if (!health.overlayGranted) add(CheckItem("悬浮窗权限未开启", "去开启") { HyperOsPermissionHelper.openOverlaySettings(context) })
            if (!health.accessibilityEnabled) add(CheckItem("无障碍服务未连接（无法自动感知输入框）", "去开启") { HyperOsPermissionHelper.openAccessibilitySettings(context) })
            if (!settings.asr.isConfigured) add(CheckItem("尚未填写语音识别 API Key", "去配置") { onNavigateToSettings() })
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
            subtitle = "平时也可长按悬浮球随时切换模式",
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

        // 原地试说测试框：无需切换 App 即可当场唤出悬浮球跑通闭环
        VoxenSectionTitle(
            title = "原地试说体验",
            subtitle = "点击下方输入框，观察悬浮球自动浮现并测试语音填入",
        )
        VoxenCard(contentPadding = PaddingValues(16.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 108.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.canvas)
                    .border(0.75.dp, palette.hairline, RoundedCornerShape(14.dp))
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
                        .heightIn(min = 80.dp)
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

        // 极简交互口诀速览
        if (recentRecords.isEmpty()) {
            VoxenCard(contentPadding = PaddingValues(16.dp)) {
                Text("悬浮球交互速览", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "• 单击悬浮球：开始录音 / 再次单击结束并自动填入\n" +
                        "• 长按悬浮球：秒切「忠实转写 / 轻度纠错 / 需求整理」或复制上一段\n" +
                        "• 拖动悬浮球：自由调整位置并自动吸附到左右边缘\n" +
                        "• 录音时点旁侧 ×：直接取消并丢弃本次录音",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
            }
        }
    }
}

private data class CheckItem(
    val label: String,
    val action: String,
    val onClick: () -> Unit,
)
