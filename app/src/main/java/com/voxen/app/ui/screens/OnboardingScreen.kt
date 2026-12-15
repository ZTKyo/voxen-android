package com.voxen.app.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voxen.app.core.model.AppSettings
import com.voxen.app.core.model.ProviderPresets
import com.voxen.app.core.storage.SettingsRepository
import com.voxen.app.ui.components.VoxenCard
import com.voxen.app.ui.components.VoxenPrimaryPillButton
import com.voxen.app.ui.components.VoxenSecondaryPillButton
import com.voxen.app.ui.components.VoxenTextField
import com.voxen.app.ui.hyperos.HyperOsPermissionHelper
import com.voxen.app.ui.hyperos.PermissionHealth
import com.voxen.app.ui.theme.VoxenIcons
import com.voxen.app.ui.theme.VoxenMark
import com.voxen.app.ui.theme.VoxenPalette
import kotlinx.coroutines.launch

/**
 * 4 步极简商业级初次使用引导（完整简体中文 + Android 16 受限设置解锁 + 小米 14 / HyperOS 3 保活体检）。
 */
@Composable
fun OnboardingScreen(
    settings: AppSettings,
    health: PermissionHealth,
    settingsRepository: SettingsRepository,
    onRefreshPermissions: () -> Unit,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val palette = VoxenPalette.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableIntStateOf(0) }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onRefreshPermissions() }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onRefreshPermissions() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        // 顶部极简步骤进度条
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            repeat(4) { idx ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(if (idx <= step) palette.inkPrimary else palette.hairline),
                )
            }
        }

        Spacer(Modifier.height(22.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            when (step) {
                0 -> OnboardingWelcomeStep()
                1 -> OnboardingCorePermissionsStep(
                    health = health,
                    onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onRequestNotif = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onOpenOverlay = { HyperOsPermissionHelper.openOverlaySettings(context) },
                    onOpenAppDetails = { HyperOsPermissionHelper.openAppDetailsForRestrictedSettings(context) },
                    onOpenA11y = { HyperOsPermissionHelper.openAccessibilitySettings(context) },
                )
                2 -> OnboardingHyperOsStep(
                    health = health,
                    onOpenOtherPerms = { HyperOsPermissionHelper.openXiaomiOtherPermissions(context) },
                    onOpenAutostart = { HyperOsPermissionHelper.openXiaomiAutostart(context) },
                    onOpenBattery = { HyperOsPermissionHelper.openBatteryUnrestricted(context) },
                )
                3 -> OnboardingQuickApiStep(
                    settings = settings,
                    onSaveKeys = { asrPresetId, asrKey, llmPresetId, llmKey ->
                        scope.launch {
                            val asrPreset = ProviderPresets.asrPresets.first { it.id == asrPresetId }
                            val llmPreset = ProviderPresets.llmPresets.first { it.id == llmPresetId }
                            settingsRepository.update { cur ->
                                cur.copy(
                                    asr = cur.asr.copy(
                                        protocol = asrPreset.protocol,
                                        providerLabel = asrPreset.title,
                                        baseUrl = asrPreset.baseUrl,
                                        model = asrPreset.model,
                                        language = asrPreset.language,
                                        apiKey = asrKey.ifBlank { cur.asr.apiKey },
                                    ),
                                    llm = cur.llm.copy(
                                        enabled = true,
                                        providerLabel = llmPreset.title,
                                        baseUrl = llmPreset.baseUrl,
                                        model = llmPreset.model,
                                        apiKey = llmKey.ifBlank { cur.llm.apiKey },
                                    ),
                                    onboardingCompleted = true,
                                )
                            }
                            onFinish()
                        }
                    },
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        if (step < 3) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (step > 0) {
                    VoxenSecondaryPillButton(
                        text = "上一步",
                        onClick = { step-- },
                        modifier = Modifier.weight(0.4f),
                    )
                }
                VoxenPrimaryPillButton(
                    text = if (step == 0) "开始配置" else "继续",
                    onClick = { step++ },
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VoxenSecondaryPillButton(
                    text = "上一步",
                    onClick = { step-- },
                    modifier = Modifier.weight(0.42f),
                )
                VoxenSecondaryPillButton(
                    text = "稍后再填，先进入首页",
                    onClick = {
                        scope.launch {
                            settingsRepository.update { it.copy(onboardingCompleted = true) }
                            onFinish()
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun OnboardingWelcomeStep() {
    val palette = VoxenPalette.current
    Spacer(Modifier.height(16.dp))
    Box(
        modifier = Modifier
            .size(64.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(palette.accentFill),
        contentAlignment = Alignment.Center,
    ) {
        VoxenMark(modifier = Modifier.size(34.dp), color = palette.onAccentFill)
    }
    Spacer(Modifier.height(22.dp))
    Text(
        text = "说出口，即落字",
        style = MaterialTheme.typography.displaySmall,
        color = palette.inkPrimary,
    )
    Spacer(Modifier.height(10.dp))
    Text(
        text = "Voxen 是一款独立于输入法的全局悬浮 AI 语音助手。保留你最顺手的键盘，只在需要说话时安静浮现。",
        style = MaterialTheme.typography.bodyLarge,
        color = palette.inkSecondary,
    )
    Spacer(Modifier.height(28.dp))

    VoxenCard {
        FeatureLine("零键盘切换", "点击任意输入框自动浮现悬浮球，离开输入框自动隐藏。")
        Spacer(Modifier.height(14.dp))
        FeatureLine("单击开说，再点填入", "支持真流式语音识别与三种 AI 模式（忠实 / 轻度纠错 / 需求整理），自动填入光标位置。")
        Spacer(Modifier.height(14.dp))
        FeatureLine("隐私与密钥自持", "无中转服务器、无埋点，API 密钥经系统硬件 Keystore 加密存储，密码框自动回避。")
    }
}

@Composable
private fun FeatureLine(title: String, desc: String) {
    val palette = VoxenPalette.current
    Column {
        Text(title, style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
        Spacer(Modifier.height(3.dp))
        Text(desc, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
    }
}

@Composable
private fun OnboardingCorePermissionsStep(
    health: PermissionHealth,
    onRequestMic: () -> Unit,
    onRequestNotif: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onOpenA11y: () -> Unit,
) {
    val palette = VoxenPalette.current
    Text("授予核心权限", style = MaterialTheme.typography.headlineMedium, color = palette.inkPrimary)
    Spacer(Modifier.height(8.dp))
    Text(
        "按顺序开启以下权限后，悬浮球即可在任意应用中精准浮现与填字。",
        style = MaterialTheme.typography.bodyMedium,
        color = palette.inkSecondary,
    )
    Spacer(Modifier.height(18.dp))

    VoxenCard {
        PermissionStepRow(
            title = "1. 麦克风录音权限",
            subtitle = "仅在你点击悬浮球开始说话时采集语音",
            granted = health.microphoneGranted,
            actionText = "授权",
            onAction = onRequestMic,
        )
        Spacer(Modifier.height(12.dp))
        PermissionStepRow(
            title = "2. 通知权限",
            subtitle = "用于前台保活状态栏提示（待机静音不打扰）",
            granted = health.notificationsGranted,
            actionText = "授权",
            onAction = onRequestNotif,
        )
        Spacer(Modifier.height(12.dp))
        PermissionStepRow(
            title = "3. 显示在其他应用上层",
            subtitle = "允许 Voxen 在输入框上方绘制悬浮球",
            granted = health.overlayGranted,
            actionText = "去开启",
            onAction = onOpenOverlay,
        )
        Spacer(Modifier.height(12.dp))
        PermissionStepRow(
            title = "4. 无障碍服务（最小权限）",
            subtitle = "用于检测输入框焦点并零剪贴板向光标填字",
            granted = health.accessibilityEnabled,
            actionText = "去开启",
            onAction = onOpenA11y,
        )
    }

    Spacer(Modifier.height(14.dp))

    // Android 13-16 / HyperOS 侧载“受限设置”专属指引
    VoxenCard {
        Text(
            text = "遇到「受限设置，无法开启无障碍」？",
            style = MaterialTheme.typography.titleMedium,
            color = palette.inkPrimary,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Android 16 / HyperOS 3 会保护手动安装的 APK，按以下 3 步 10 秒解锁：\n" +
                "① 先在无障碍页点击一次 Voxen（触发系统登记）\n" +
                "② 点击下方按钮打开「应用详情」→ 点右上角 ⋮（或页面底部）→ 选择「允许受限设置」并验证指纹\n" +
                "③ 返回无障碍设置，即可顺利打开 Voxen 开关。",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
        Spacer(Modifier.height(12.dp))
        VoxenSecondaryPillButton(
            text = "直达应用详情页解锁受限设置",
            onClick = onOpenAppDetails,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun OnboardingHyperOsStep(
    health: PermissionHealth,
    onOpenOtherPerms: () -> Unit,
    onOpenAutostart: () -> Unit,
    onOpenBattery: () -> Unit,
) {
    val palette = VoxenPalette.current
    Text("小米 14 / HyperOS 稳态适配", style = MaterialTheme.typography.headlineMedium, color = palette.inkPrimary)
    Spacer(Modifier.height(8.dp))
    Text(
        "HyperOS 后台省电策略较严格。花 20 秒完成以下设置，可避免切换应用或锁屏后悬浮球掉线。",
        style = MaterialTheme.typography.bodyMedium,
        color = palette.inkSecondary,
    )
    Spacer(Modifier.height(18.dp))

    VoxenCard {
        PermissionStepRow(
            title = "允许「后台弹出界面」",
            subtitle = "小米系统独有权限，确保悬浮窗与通知快捷动作稳定弹出",
            granted = false,
            showDot = false,
            actionText = "去设置",
            onAction = onOpenOtherPerms,
        )
        Spacer(Modifier.height(12.dp))
        PermissionStepRow(
            title = "开启「自启动」",
            subtitle = "允许手机重启或系统清理后自动恢复 Voxen 服务",
            granted = false,
            showDot = false,
            actionText = "去设置",
            onAction = onOpenAutostart,
        )
        Spacer(Modifier.height(12.dp))
        PermissionStepRow(
            title = "省电策略设为「无限制」",
            subtitle = "防止 HyperOS 后台冻结无障碍连接与 WebSocket 会话",
            granted = health.batteryUnrestricted,
            actionText = if (health.batteryUnrestricted) "已设无限制" else "去设置",
            onAction = onOpenBattery,
        )
    }

    Spacer(Modifier.height(14.dp))
    VoxenCard {
        Text("建议：在多任务视图给 Voxen 加锁", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
        Spacer(Modifier.height(6.dp))
        Text(
            "上滑进入最近任务列表 → 长按 Voxen 卡片 → 点击锁形图标（🔒），可避免一键清理内存时误杀悬浮助手。",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
    }
}

@Composable
private fun OnboardingQuickApiStep(
    settings: AppSettings,
    onSaveKeys: (asrPresetId: String, asrKey: String, llmPresetId: String, llmKey: String) -> Unit,
) {
    val palette = VoxenPalette.current
    var selectedAsrId by remember { mutableStateOf("local_sensevoice_int8") }
    var selectedLlmId by remember { mutableStateOf("deepseek_chat") }
    var asrKey by remember { mutableStateOf(settings.asr.apiKey) }
    var llmKey by remember { mutableStateOf(settings.llm.apiKey) }

    Text("快速配置语音与 AI 引擎", style = MaterialTheme.typography.headlineMedium, color = palette.inkPrimary)
    Spacer(Modifier.height(8.dp))
    Text(
        "推荐小米 14 优先启用「本机离线 SenseVoice」（永久免费、停说约 150ms 出字），或选用豆包/百炼真流式搭配 DeepSeek。",
        style = MaterialTheme.typography.bodyMedium,
        color = palette.inkSecondary,
    )
    Spacer(Modifier.height(16.dp))

    VoxenCard {
        Text("① 语音识别（ASR）", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ProviderPresets.asrPresets.take(4).forEach { preset ->
                val chosen = preset.id == selectedAsrId
                PresetOptionRow(
                    title = preset.title,
                    tag = preset.tag,
                    note = preset.note,
                    selected = chosen,
                    onClick = { selectedAsrId = preset.id },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        if (selectedAsrId == "local_sensevoice_int8") {
            Text(
                text = "离线识别无需 API Key；进入首页后前往「配置 → 模型接口」点一次下载即可永久免费离线极速使用。",
                style = MaterialTheme.typography.bodySmall,
                color = palette.successGreen,
            )
        } else {
            VoxenTextField(
                label = "语音识别 API Key",
                value = asrKey,
                onValueChange = { asrKey = it },
                placeholder = "sk-...（豆包可在配置页补充 App ID）",
                secret = true,
            )
        }
    }

    Spacer(Modifier.height(14.dp))

    VoxenCard {
        Text("② AI 文本处理（LLM，可选）", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ProviderPresets.llmPresets.take(3).forEach { preset ->
                val chosen = preset.id == selectedLlmId
                PresetOptionRow(
                    title = preset.title,
                    tag = preset.tag,
                    note = preset.note,
                    selected = chosen,
                    onClick = { selectedLlmId = preset.id },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        VoxenTextField(
            label = "大模型 API Key（若选硅基流动免费模型可填同一个 Key）",
            value = llmKey,
            onValueChange = { llmKey = it },
            placeholder = "sk-...",
            secret = true,
        )
        Spacer(Modifier.height(16.dp))
        VoxenPrimaryPillButton(
            text = "保存配置并开始使用",
            onClick = { onSaveKeys(selectedAsrId, asrKey, selectedLlmId, llmKey) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PresetOptionRow(
    title: String,
    tag: String,
    note: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = VoxenPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) palette.surfaceSubtle else palette.canvas)
            .border(
                width = if (selected) 1.2.dp else 0.75.dp,
                color = if (selected) palette.inkPrimary else palette.hairline,
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onClick)
            .padding(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.inkPrimary,
            )
            Text(
                text = tag,
                fontSize = 11.sp,
                color = palette.inkSecondary,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(palette.surface)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(text = note, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
    }
}

@Composable
private fun PermissionStepRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionText: String,
    onAction: () -> Unit,
    showDot: Boolean = true,
) {
    val palette = VoxenPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showDot) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (granted) palette.successGreen else palette.surfaceSubtle),
                contentAlignment = Alignment.Center,
            ) {
                if (granted) {
                    VoxenIcons.Check(color = palette.onAccentFill, modifier = Modifier.size(13.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.inkPrimary,
            )
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
        }
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(if (granted) palette.surfaceSubtle else palette.accentFill)
                .clickable(onClick = onAction)
                .padding(horizontal = 14.dp, vertical = 7.dp),
        ) {
            Text(
                text = if (granted) "已就绪" else actionText,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = if (granted) palette.inkSecondary else palette.onAccentFill,
            )
        }
    }
}
