package com.voxen.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voxen.app.core.model.AppSettings
import com.voxen.app.core.model.AsrProtocol
import com.voxen.app.core.model.BuiltInModes
import com.voxen.app.core.model.LocalModelTier
import com.voxen.app.core.model.ProcessingMode
import com.voxen.app.core.model.ProviderPresets
import com.voxen.app.core.model.ReplacementRule
import com.voxen.app.core.model.ThemeMode
import com.voxen.app.core.storage.SettingsRepository
import com.voxen.app.engine.ConnectionCheckResult
import com.voxen.app.engine.ConnectionTester
import com.voxen.app.engine.LocalModelState
import com.voxen.app.engine.OnDeviceSenseVoiceEngine
import com.voxen.app.ui.components.VoxenCard
import com.voxen.app.ui.components.VoxenPrimaryPillButton
import com.voxen.app.ui.components.VoxenSecondaryPillButton
import com.voxen.app.ui.components.VoxenSectionTitle
import com.voxen.app.ui.components.VoxenSegmentedBar
import com.voxen.app.ui.components.VoxenSwitchRow
import com.voxen.app.ui.components.VoxenTextField
import com.voxen.app.ui.hyperos.HyperOsPermissionHelper
import com.voxen.app.ui.theme.VoxenPalette
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun SettingsScreen(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    localSenseVoiceEngine: OnDeviceSenseVoiceEngine,
    onOpenOnboarding: () -> Unit,
) {
    val palette = VoxenPalette.current
    var tab by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
            .padding(top = 18.dp),
    ) {
        Text("配置中心", style = MaterialTheme.typography.headlineMedium, color = palette.inkPrimary)
        Spacer(Modifier.height(14.dp))

        VoxenSegmentedBar(
            items = listOf("模型接口", "模式词典", "交互隐私"),
            selectedIndex = tab,
            onSelect = { tab = it },
        )

        Spacer(Modifier.height(16.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (tab) {
                0 -> ApiEnginesTab(settings, settingsRepository, localSenseVoiceEngine)
                1 -> ModesAndDictionaryTab(settings, settingsRepository)
                2 -> InteractionAndPrivacyTab(settings, settingsRepository, onOpenOnboarding)
            }
        }
    }
}

@Composable
private fun ApiEnginesTab(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    localSenseVoiceEngine: OnDeviceSenseVoiceEngine,
) {
    val palette = VoxenPalette.current
    val scope = rememberCoroutineScope()
    val tierStates by localSenseVoiceEngine.tierStates.collectAsStateWithLifecycle()

    var asrTesting by remember { mutableStateOf(false) }
    var asrResult by remember { mutableStateOf<ConnectionCheckResult?>(null) }
    var llmTesting by remember { mutableStateOf(false) }
    var llmResult by remember { mutableStateOf<ConnectionCheckResult?>(null) }

    // 1. ASR 独立配置卡
    VoxenSectionTitle(
        title = "语音识别引擎（ASR）",
        subtitle = "支持本机离线毫秒级识别、云端真流式（豆包 / 百炼）及通用兼容 HTTP",
    )
    VoxenCard {
        Text("极速预设一键切换", style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary)
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ProviderPresets.asrPresets.forEach { preset ->
                val isCurrent = settings.asr.protocol == preset.protocol &&
                    (preset.protocol == AsrProtocol.LOCAL_SENSEVOICE_ONNX || settings.asr.model.trim() == preset.model)
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (isCurrent) palette.accentFill else palette.surfaceSubtle)
                        .clickable {
                            asrResult = null
                            scope.launch {
                                settingsRepository.update { cur ->
                                    cur.copy(
                                        asr = cur.asr.copy(
                                            protocol = preset.protocol,
                                            providerLabel = preset.title,
                                            baseUrl = preset.baseUrl,
                                            model = preset.model,
                                            language = preset.language,
                                        ),
                                    )
                                }
                                if (preset.protocol == AsrProtocol.LOCAL_SENSEVOICE_ONNX) {
                                    val eff = localSenseVoiceEngine.resolveEffectiveTier(settings.asr.localModelTier)
                                    if (eff != null) localSenseVoiceEngine.warmUp(eff, preset.language)
                                }
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "${preset.title.substringBefore(" ·")} · ${preset.tag.substringBefore(" ·")}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (isCurrent) palette.onAccentFill else palette.inkPrimary,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text("识别架构协议", style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary)
        Spacer(Modifier.height(6.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AsrProtocol.entries.forEach { proto ->
                val selected = settings.asr.protocol == proto
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .background(if (selected) palette.surfaceSubtle else palette.canvas)
                        .border(
                            width = if (selected) 1.dp else 0.5.dp,
                            color = if (selected) palette.inkPrimary else palette.hairline,
                            shape = RoundedCornerShape(13.dp),
                        )
                        .clickable {
                            asrResult = null
                            scope.launch {
                                settingsRepository.update { it.copy(asr = it.asr.copy(protocol = proto)) }
                            }
                        }
                        .padding(11.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(proto.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = palette.inkPrimary)
                        Text(proto.badge, style = MaterialTheme.typography.labelSmall, color = palette.inkSecondary)
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(proto.summary, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        when (settings.asr.protocol) {
            AsrProtocol.LOCAL_SENSEVOICE_ONNX -> {
                LocalSenseVoicePanel(
                    selectedTier = settings.asr.localModelTier,
                    tierStates = tierStates,
                    language = settings.asr.language,
                    onSelectTier = { tier ->
                        asrResult = null
                        scope.launch {
                            settingsRepository.update { it.copy(asr = it.asr.copy(localModelTier = tier)) }
                            if (localSenseVoiceEngine.isModelReady(tier)) {
                                localSenseVoiceEngine.warmUp(tier, settings.asr.language)
                            }
                        }
                    },
                    onLanguageChange = { lang ->
                        scope.launch {
                            settingsRepository.update { it.copy(asr = it.asr.copy(language = lang)) }
                        }
                    },
                    onDownload = { tier -> localSenseVoiceEngine.startDownloadInBackground(tier) },
                    onDelete = { tier -> scope.launch { localSenseVoiceEngine.deleteModel(tier) } },
                )
            }

            AsrProtocol.DOUBAO_STREAMING_WS -> {
                VoxenTextField(
                    label = "豆包 WebSocket 地址",
                    value = settings.asr.baseUrl,
                    onValueChange = { v -> scope.launch { settingsRepository.update { it.copy(asr = it.asr.copy(baseUrl = v)) } } },
                    placeholder = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel",
                )
                Spacer(Modifier.height(10.dp))
                VoxenTextField(
                    label = "App ID（X-Api-App-Key，加密保存）",
                    value = settings.asr.appId,
                    onValueChange = { v -> scope.launch { settingsRepository.updateAsrAppId(v) } },
                    placeholder = "火山引擎控制台语音应用 App ID",
                    secret = true,
                )
                Spacer(Modifier.height(10.dp))
                VoxenTextField(
                    label = "Access Key（X-Api-Access-Key，加密保存）",
                    value = settings.asr.apiKey,
                    onValueChange = { v -> scope.launch { settingsRepository.updateAsrApiKey(v) } },
                    placeholder = "火山引擎控制台 Access Token",
                    secret = true,
                )
                Spacer(Modifier.height(10.dp))
                VoxenTextField(
                    label = "Resource ID（Seed 2.0 可改 volc.seedasr.sauc.duration）",
                    value = settings.asr.model,
                    onValueChange = { v -> scope.launch { settingsRepository.update { it.copy(asr = it.asr.copy(model = v)) } } },
                    placeholder = "volc.bigasr.sauc.duration",
                )
                Spacer(Modifier.height(8.dp))
                VoxenSwitchRow(
                    title = "开启豆包原生口语顺滑（enable_ddc）",
                    subtitle = "流式识别直接去除口头禅与重复，搭配下方选项可 0 等待跳过二次大模型",
                    checked = settings.asr.enableDoubaoSmoothDdc,
                    onCheckedChange = { c ->
                        scope.launch { settingsRepository.update { it.copy(asr = it.asr.copy(enableDoubaoSmoothDdc = c)) } }
                    },
                )
            }

            else -> {
                VoxenTextField(
                    label = "Base URL",
                    value = settings.asr.baseUrl,
                    onValueChange = { v -> scope.launch { settingsRepository.update { it.copy(asr = it.asr.copy(baseUrl = v)) } } },
                    placeholder = "https://api.siliconflow.cn/v1",
                )
                Spacer(Modifier.height(10.dp))
                VoxenTextField(
                    label = "API Key（硬件级 AES-256 加密保存）",
                    value = settings.asr.apiKey,
                    onValueChange = { v -> scope.launch { settingsRepository.updateAsrApiKey(v) } },
                    placeholder = "sk-...",
                    secret = true,
                )
                Spacer(Modifier.height(10.dp))
                VoxenTextField(
                    label = "识别模型名称",
                    value = settings.asr.model,
                    onValueChange = { v -> scope.launch { settingsRepository.update { it.copy(asr = it.asr.copy(model = v)) } } },
                    placeholder = "FunAudioLLM/SenseVoiceSmall",
                )
                Spacer(Modifier.height(10.dp))
                VoxenTextField(
                    label = "主要语言代码（留空为自动检测）",
                    value = settings.asr.language,
                    onValueChange = { v -> scope.launch { settingsRepository.update { it.copy(asr = it.asr.copy(language = v)) } } },
                    placeholder = "zh / en / auto",
                )
                if (settings.asr.protocol == AsrProtocol.OPENAI_COMPAT_HTTP) {
                    Spacer(Modifier.height(6.dp))
                    VoxenSwitchRow(
                        title = "上传前硬件压缩为 AAC（体积直降 ~88%）",
                        subtitle = "显著降低 5G/VPN 下大语音包上传耗时，同时自动规避硅基流动 400 双传",
                        checked = settings.asr.compressBatchAudio,
                        onCheckedChange = { c ->
                            scope.launch { settingsRepository.update { it.copy(asr = it.asr.copy(compressBatchAudio = c)) } }
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        VoxenSecondaryPillButton(
            text = if (settings.asr.protocol == AsrProtocol.LOCAL_SENSEVOICE_ONNX) "检测并热加载本地模型" else "测试语音识别连通性",
            loading = asrTesting,
            onClick = {
                asrTesting = true
                scope.launch {
                    asrResult = ConnectionTester.testAsr(settingsRepository.snapshot().asr, localSenseVoiceEngine)
                    asrTesting = false
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        asrResult?.let { res ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = res.message,
                style = MaterialTheme.typography.bodySmall,
                color = if (res.ok) palette.successGreen else palette.dangerRed,
            )
        }
    }

    // 2. LLM 独立配置卡
    VoxenSectionTitle(
        title = "AI 文本处理引擎（LLM）",
        subtitle = "支持轻度纠错极速分流与短句零等待直出；需求整理适合 DeepSeek",
    )
    VoxenCard {
        VoxenSwitchRow(
            title = "启用 AI 文本后处理",
            subtitle = "关闭后全程 0ms 等待，直接填入语音识别结果",
            checked = settings.llm.enabled,
            onCheckedChange = { checked ->
                scope.launch { settingsRepository.update { it.copy(llm = it.llm.copy(enabled = checked)) } }
            },
        )

        if (settings.llm.enabled) {
            Spacer(Modifier.height(8.dp))
            Text("快速套用大模型预设", style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ProviderPresets.llmPresets.forEach { preset ->
                    val isCurrent = settings.llm.baseUrl.trim() == preset.baseUrl && settings.llm.model.trim() == preset.model
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (isCurrent) palette.accentFill else palette.surfaceSubtle)
                            .clickable {
                                llmResult = null
                                scope.launch {
                                    settingsRepository.update { cur ->
                                        cur.copy(
                                            llm = cur.llm.copy(
                                                providerLabel = preset.title,
                                                baseUrl = preset.baseUrl,
                                                model = preset.model,
                                            ),
                                        )
                                    }
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = "${preset.title.substringBefore(" ·")} · ${preset.tag.substringBefore(" ·")}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (isCurrent) palette.onAccentFill else palette.inkPrimary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            VoxenTextField(
                label = "Base URL（OpenAI 兼容）",
                value = settings.llm.baseUrl,
                onValueChange = { v -> scope.launch { settingsRepository.update { it.copy(llm = it.llm.copy(baseUrl = v)) } } },
                placeholder = "https://api.deepseek.com/v1",
            )
            Spacer(Modifier.height(10.dp))
            VoxenTextField(
                label = "大模型 API Key",
                value = settings.llm.apiKey,
                onValueChange = { v -> scope.launch { settingsRepository.updateLlmApiKey(v) } },
                placeholder = "sk-...",
                secret = true,
            )
            Spacer(Modifier.height(10.dp))
            VoxenTextField(
                label = "主模型名称（用于需求整理及默认纠错）",
                value = settings.llm.model,
                onValueChange = { v -> scope.launch { settingsRepository.update { it.copy(llm = it.llm.copy(model = v)) } } },
                placeholder = "deepseek-chat",
            )
            Spacer(Modifier.height(10.dp))
            VoxenTextField(
                label = "轻度纠错专用快模型（可选，留空同主模型）",
                value = settings.llm.lightEditFastModel,
                onValueChange = { v -> scope.launch { settingsRepository.update { it.copy(llm = it.llm.copy(lightEditFastModel = v)) } } },
                placeholder = "同服务商下更快的轻量模型，如 qwen-turbo",
            )

            Spacer(Modifier.height(12.dp))
            Text("短句极速直出（轻度纠错下无口头禅时跳过大模型）", style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary)
            Spacer(Modifier.height(6.dp))
            val thresholds = listOf(0, 6, 8, 12)
            val labels = listOf("关闭", "≤6字", "≤8字", "≤12字")
            val selThreshold = thresholds.indexOf(settings.llm.shortUtteranceFastBypassChars).coerceAtLeast(0)
            VoxenSegmentedBar(
                items = labels,
                selectedIndex = selThreshold,
                onSelect = { idx ->
                    val chosen = thresholds[idx]
                    scope.launch {
                        settingsRepository.update { it.copy(llm = it.llm.copy(shortUtteranceFastBypassChars = chosen)) }
                    }
                },
            )

            Spacer(Modifier.height(8.dp))
            VoxenSwitchRow(
                title = "豆包顺滑流式下跳过二次大模型",
                subtitle = "使用豆包流式 ASR（enable_ddc）做轻度纠错时直接秒速上屏，媲美网易叭哥说",
                checked = settings.llm.bypassLlmForSmoothAsr,
                onCheckedChange = { c ->
                    scope.launch { settingsRepository.update { it.copy(llm = it.llm.copy(bypassLlmForSmoothAsr = c)) } }
                },
            )
            VoxenSwitchRow(
                title = "自动关闭推理模型隐藏思考链",
                subtitle = "仅对 Qwen3 / GPT-OSS 等思考型模型生效，不影响普通模型",
                checked = settings.llm.disableThinking,
                onCheckedChange = { c ->
                    scope.launch { settingsRepository.update { it.copy(llm = it.llm.copy(disableThinking = c)) } }
                },
            )
            VoxenSwitchRow(
                title = "大模型超时时自动回退原文",
                subtitle = "防止晚高峰阻塞：超时立即先填入语音识别结果",
                checked = settings.llm.fallbackToRawOnFailure,
                onCheckedChange = { c ->
                    scope.launch { settingsRepository.update { it.copy(llm = it.llm.copy(fallbackToRawOnFailure = c)) } }
                },
            )

            Spacer(Modifier.height(10.dp))
            VoxenSecondaryPillButton(
                text = "测试大模型连通性",
                loading = llmTesting,
                onClick = {
                    llmTesting = true
                    scope.launch {
                        llmResult = ConnectionTester.testLlm(settingsRepository.snapshot().llm)
                        llmTesting = false
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            llmResult?.let { res ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = res.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (res.ok) palette.successGreen else palette.dangerRed,
                )
            }
        }
    }

    VoxenCard(contentPadding = PaddingValues(14.dp)) {
        Text("速度调优建议", style = MaterialTheme.typography.labelLarge, color = palette.inkPrimary)
        Spacer(Modifier.height(4.dp))
        Text(
            text = "• 最快永久 0 元组合：语音识别选「本机离线」→ 下载「X-ASR 真流式（约 128MB）」实现逐字丝滑流式上屏，中英混说、自然大小写与中文术语全面升级，且完全无视 VPN！\n" +
                "• 专业词加速：把你常用的行业术语（如 硅基流动、消泡剂、DeepSeek）填进「模式词典 → 专业术语词典」，本地微秒级拼音同音自动吸附，零延迟纠偏。",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
    }
}

@Composable
private fun LocalSenseVoicePanel(
    selectedTier: LocalModelTier,
    tierStates: Map<LocalModelTier, LocalModelState>,
    language: String,
    onSelectTier: (LocalModelTier) -> Unit,
    onLanguageChange: (String) -> Unit,
    onDownload: (LocalModelTier) -> Unit,
    onDelete: (LocalModelTier) -> Unit,
) {
    val palette = VoxenPalette.current
    val state = tierStates[selectedTier] ?: LocalModelState.NotDownloaded
    val otherReady = LocalModelTier.entries.firstOrNull { it != selectedTier && tierStates[it] is LocalModelState.Ready }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.canvas)
            .border(0.5.dp, palette.hairline, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("选择本地模型档位", style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LocalModelTier.entries.forEach { tier ->
                val chosen = tier == selectedTier
                val tState = tierStates[tier] ?: LocalModelState.NotDownloaded
                val statusLabel = when (tState) {
                    is LocalModelState.Ready -> "已就绪"
                    is LocalModelState.Downloading -> "${(tState.progress * 100f).toInt()}%"
                    else -> tier.sizeLabel
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (chosen) palette.surface else palette.surfaceSubtle.copy(alpha = 0.55f))
                        .border(
                            width = if (chosen) 1.dp else 0.5.dp,
                            color = if (chosen) palette.inkPrimary else palette.hairline,
                            shape = RoundedCornerShape(12.dp),
                        )
                        .clickable { onSelectTier(tier) }
                        .padding(11.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = tier.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.inkPrimary,
                        )
                        Text(
                            text = "${tier.badge} · $statusLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (tState is LocalModelState.Ready) palette.successGreen else palette.inkSecondary,
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(tier.summary, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                }
            }
        }

        when (state) {
            LocalModelState.NotDownloaded -> {
                if (otherReady != null) {
                    Text(
                        text = "当前已就绪「${otherReady.title}」可继续正常使用；推荐一键下载「${selectedTier.title}」获得逐字真流式与更高准确率。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
                VoxenPrimaryPillButton(
                    text = "一键下载 ${selectedTier.title.substringBefore("（")}（${selectedTier.sizeLabel}）",
                    onClick = { onDownload(selectedTier) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            is LocalModelState.Downloading -> {
                val pct = (state.progress * 100f).toInt().coerceIn(0, 100)
                Text(
                    text = "${state.currentFile} · $pct%（${"%.1f".format(Locale.US, state.downloadedMb)} / ${"%.1f".format(Locale.US, state.totalMb)} MB）",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkPrimary,
                )
                LinearProgressIndicator(
                    progress = { state.progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape),
                    color = palette.accentFill,
                    trackColor = palette.surfacePressed,
                )
            }
            is LocalModelState.Ready -> {
                Text(
                    text = "已就绪（占用 ${"%.1f".format(Locale.US, state.totalMb)} MB${if (state.warmedUp) " · 已热加载" else ""}）",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.successGreen,
                    fontWeight = FontWeight.Medium,
                )
                if (selectedTier == LocalModelTier.SENSEVOICE_INT8) {
                    val langs = listOf("auto" to "中英自动", "zh" to "中文优先", "en" to "英文")
                    val curIdx = langs.indexOfFirst { it.first == language }.coerceAtLeast(0)
                    VoxenSegmentedBar(
                        items = langs.map { it.second },
                        selectedIndex = curIdx,
                        onSelect = { idx -> onLanguageChange(langs[idx].first) },
                    )
                }
                VoxenSecondaryPillButton(
                    text = "删除此档模型释放空间",
                    textColor = palette.dangerRed,
                    onClick = { onDelete(selectedTier) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            is LocalModelState.Error -> {
                Text(text = state.message, style = MaterialTheme.typography.bodySmall, color = palette.dangerRed)
                VoxenPrimaryPillButton(
                    text = "重新下载 ${selectedTier.title.substringBefore("（")}",
                    onClick = { onDownload(selectedTier) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModesAndDictionaryTab(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
) {
    val context = LocalContext.current
    val palette = VoxenPalette.current
    val scope = rememberCoroutineScope()

    var editingModeId by remember { mutableStateOf<String?>(null) }
    var newTerm by remember { mutableStateOf("") }
    var wrongWord by remember { mutableStateOf("") }
    var rightWord by remember { mutableStateOf("") }

    VoxenSectionTitle(
        title = "处理模式与提示词",
        subtitle = "点击任意模式可编辑系统提示词或开启跳过大模型直出；长按悬浮球可快切",
    )

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        settings.modes.forEach { mode ->
            val editing = editingModeId == mode.id
            val isDefaultActive = settings.activeModeId == mode.id
            VoxenCard(contentPadding = PaddingValues(16.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { editingModeId = if (editing) null else mode.id },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(mode.name, style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
                            if (isDefaultActive) {
                                Text(
                                    text = "当前默认",
                                    fontSize = 11.sp,
                                    color = palette.onAccentFill,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(palette.accentFill)
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                            if (mode.bypassLlm) {
                                Text(
                                    text = "0ms直出",
                                    fontSize = 11.sp,
                                    color = palette.successGreen,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(palette.surfaceSubtle)
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(mode.description, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                    }
                    Text(
                        text = if (editing) "收起" else "编辑",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.inkSecondary,
                    )
                }

                if (editing) {
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
                    Spacer(Modifier.height(12.dp))

                    if (!mode.builtIn) {
                        VoxenTextField(
                            label = "模式名称",
                            value = mode.name,
                            onValueChange = { newName ->
                                scope.launch {
                                    settingsRepository.update { cur ->
                                        cur.copy(modes = cur.modes.map { if (it.id == mode.id) it.copy(name = newName, shortLabel = newName.take(2)) else it })
                                    }
                                }
                            },
                            placeholder = "例如：英文邮件润色",
                        )
                        Spacer(Modifier.height(10.dp))
                    }

                    VoxenSwitchRow(
                        title = "跳过大模型，直接输出识别原文",
                        subtitle = "零额外延迟（仍执行本地错词替换表）",
                        checked = mode.bypassLlm,
                        onCheckedChange = { skip ->
                            scope.launch {
                                settingsRepository.update { cur ->
                                    cur.copy(modes = cur.modes.map { if (it.id == mode.id) it.copy(bypassLlm = skip) else it })
                                }
                            }
                        },
                    )

                    if (!mode.bypassLlm) {
                        Spacer(Modifier.height(8.dp))
                        VoxenTextField(
                            label = "系统提示词（System Prompt）",
                            value = mode.systemPrompt,
                            onValueChange = { newPrompt ->
                                scope.launch {
                                    settingsRepository.update { cur ->
                                        cur.copy(modes = cur.modes.map { if (it.id == mode.id) it.copy(systemPrompt = newPrompt) else it })
                                    }
                                }
                            },
                            placeholder = "输入该模式的文本处理规则…",
                            singleLine = false,
                            minLines = 4,
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (!isDefaultActive) {
                            VoxenPrimaryPillButton(
                                text = "设为当前模式",
                                onClick = { scope.launch { settingsRepository.selectMode(mode.id) } },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (mode.builtIn) {
                            VoxenSecondaryPillButton(
                                text = "恢复默认提示词",
                                onClick = {
                                    val def = BuiltInModes.defaultPromptFor(mode.id) ?: return@VoxenSecondaryPillButton
                                    val defaultBypass = mode.id == BuiltInModes.FAITHFUL_ID
                                    scope.launch {
                                        settingsRepository.update { cur ->
                                            cur.copy(modes = cur.modes.map { if (it.id == mode.id) it.copy(systemPrompt = def, bypassLlm = defaultBypass) else it })
                                        }
                                        Toast.makeText(context, "已恢复默认提示词", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            VoxenSecondaryPillButton(
                                text = "删除此模式",
                                textColor = palette.dangerRed,
                                onClick = {
                                    editingModeId = null
                                    scope.launch {
                                        settingsRepository.update { cur ->
                                            val remaining = cur.modes.filterNot { it.id == mode.id }
                                            val nextActive = if (cur.activeModeId == mode.id) BuiltInModes.LIGHT_EDIT_ID else cur.activeModeId
                                            cur.copy(modes = remaining, activeModeId = nextActive)
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }

    VoxenSecondaryPillButton(
        text = "+ 新增自定义处理模式",
        onClick = {
            val newId = "custom_${System.currentTimeMillis()}"
            val custom = ProcessingMode(
                id = newId,
                name = "自定义模式",
                shortLabel = "自定",
                description = "按你的专属规则处理语音转写文本",
                systemPrompt = BuiltInModes.LIGHT_EDIT_PROMPT,
                builtIn = false,
            )
            scope.launch {
                settingsRepository.update { it.copy(modes = it.modes + custom) }
                editingModeId = newId
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )

    VoxenSectionTitle(
        title = "专业术语词典",
        subtitle = "录入高频人名与中英专有名词，同时注入语音识别与 AI 纠错上下文",
    )
    VoxenCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VoxenTextField(
                label = "添加术语（逗号分隔可批量录入）",
                value = newTerm,
                onValueChange = { newTerm = it },
                placeholder = "Antigravity, Codex, HyperOS",
                modifier = Modifier.weight(1f),
            )
            VoxenPrimaryPillButton(
                text = "添加",
                enabled = newTerm.isNotBlank(),
                onClick = {
                    val additions = newTerm.split(",", "，", "\n").map { it.trim() }.filter { it.isNotEmpty() }
                    newTerm = ""
                    scope.launch {
                        settingsRepository.update { cur ->
                            cur.copy(vocabulary = (cur.vocabulary + additions).distinct())
                        }
                    }
                },
            )
        }
        if (settings.vocabulary.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                settings.vocabulary.forEach { term ->
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(palette.surfaceSubtle)
                            .clickable {
                                scope.launch {
                                    settingsRepository.update { cur ->
                                        cur.copy(vocabulary = cur.vocabulary.filterNot { it == term })
                                    }
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(term, style = MaterialTheme.typography.bodySmall, color = palette.inkPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("×", style = MaterialTheme.typography.labelMedium, color = palette.inkMuted)
                    }
                }
            }
        }
    }

    VoxenSectionTitle(
        title = "确定性错词替换",
        subtitle = "本地零延迟精准纠偏固定错字（如 叭哥→叭哥说 / 反重力→Antigravity）",
    )
    VoxenCard {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VoxenTextField(
                label = "常见错词",
                value = wrongWord,
                onValueChange = { wrongWord = it },
                placeholder = "如：反重力",
                modifier = Modifier.weight(1f),
            )
            VoxenTextField(
                label = "替换为",
                value = rightWord,
                onValueChange = { rightWord = it },
                placeholder = "如：Antigravity",
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))
        VoxenSecondaryPillButton(
            text = "添加替换规则",
            enabled = wrongWord.isNotBlank() && rightWord.isNotBlank(),
            onClick = {
                val rule = ReplacementRule(wrongWord.trim(), rightWord.trim())
                wrongWord = ""
                rightWord = ""
                scope.launch {
                    settingsRepository.update { cur ->
                        cur.copy(replacements = cur.replacements.filterNot { it.wrong == rule.wrong } + rule)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (settings.replacements.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                settings.replacements.forEach { rule ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.canvas)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${rule.wrong}  →  ${rule.right}",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkPrimary,
                        )
                        Text(
                            text = "移除",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.dangerRed,
                            modifier = Modifier.clickable {
                                scope.launch {
                                    settingsRepository.update { cur ->
                                        cur.copy(replacements = cur.replacements.filterNot { it == rule })
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InteractionAndPrivacyTab(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    onOpenOnboarding: () -> Unit,
) {
    val context = LocalContext.current
    val palette = VoxenPalette.current
    val scope = rememberCoroutineScope()

    VoxenSectionTitle(title = "悬浮球与交互")
    VoxenCard {
        VoxenSwitchRow(
            title = "仅在输入时自动出现",
            subtitle = "点击输入框弹出 44dp，2.5 秒后轻盈缩回 34dp；收起键盘自动隐藏",
            checked = settings.showOnlyWhenInputFocused,
            onCheckedChange = { v -> scope.launch { settingsRepository.update { it.copy(showOnlyWhenInputFocused = v) } } },
        )
        VoxenSwitchRow(
            title = "边说边出字（输入框原地流式输入）",
            subtitle = "使用本机离线 X-ASR / SenseVoice、豆包流式 2.0 或百炼真流式时，说话同时直接在光标处实时上字并差量润色",
            checked = settings.liveStreamingInput,
            onCheckedChange = { v -> scope.launch { settingsRepository.update { it.copy(liveStreamingInput = v) } } },
        )
        VoxenSwitchRow(
            title = "细腻震动反馈",
            subtitle = "录音开始、结束、填入成功与长按切模式时轻震提示",
            checked = settings.hapticFeedback,
            onCheckedChange = { v -> scope.launch { settingsRepository.update { it.copy(hapticFeedback = v) } } },
        )
        VoxenSwitchRow(
            title = "录音期间保持屏幕常亮",
            subtitle = "长口述时不因息屏中断，结束录音立即恢复",
            checked = settings.keepScreenOnWhileRecording,
            onCheckedChange = { v -> scope.launch { settingsRepository.update { it.copy(keepScreenOnWhileRecording = v) } } },
        )
        Spacer(Modifier.height(10.dp))
        Text("应用外观主题", style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary)
        Spacer(Modifier.height(6.dp))
        VoxenSegmentedBar(
            items = ThemeMode.entries.map { it.label },
            selectedIndex = ThemeMode.entries.indexOf(settings.themeMode).coerceAtLeast(0),
            onSelect = { idx ->
                val mode = ThemeMode.entries.getOrNull(idx) ?: ThemeMode.SYSTEM
                scope.launch { settingsRepository.update { it.copy(themeMode = mode) } }
            },
        )
    }

    VoxenSectionTitle(title = "隐私与安全")
    VoxenCard {
        VoxenSwitchRow(
            title = "严格零剪贴板模式",
            subtitle = "Android 13+ 默认无障碍光标直填；开启后彻底禁用任何剪贴板降级",
            checked = settings.neverUseClipboard,
            onCheckedChange = { v -> scope.launch { settingsRepository.update { it.copy(neverUseClipboard = v) } } },
        )
        VoxenSwitchRow(
            title = "密码框与敏感金融应用保护",
            subtitle = "自动隐藏悬浮球并禁止在密码输入框、密码管理器与银行类应用中录音",
            checked = settings.blockSensitiveApps,
            onCheckedChange = { v -> scope.launch { settingsRepository.update { it.copy(blockSensitiveApps = v) } } },
        )
        VoxenSwitchRow(
            title = "保存本地转录历史与耗时诊断",
            subtitle = "仅存本机加密私有空间，无任何云端上传或统计",
            checked = settings.saveHistory,
            onCheckedChange = { v -> scope.launch { settingsRepository.update { it.copy(saveHistory = v) } } },
        )
    }

    VoxenSectionTitle(
        title = "小米 14 / HyperOS 3 快捷入口",
        subtitle = "随时直达系统权限页，保障后台长稳不掉线",
    )
    VoxenCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VoxenSecondaryPillButton(
                text = "重新打开初次引导与使用教程",
                onClick = onOpenOnboarding,
                modifier = Modifier.fillMaxWidth(),
            )
            VoxenSecondaryPillButton(
                text = "小米其他权限（后台弹出界面 / 悬浮窗）",
                onClick = { HyperOsPermissionHelper.openXiaomiOtherPermissions(context) },
                modifier = Modifier.fillMaxWidth(),
            )
            VoxenSecondaryPillButton(
                text = "小米自启动管理",
                onClick = { HyperOsPermissionHelper.openXiaomiAutostart(context) },
                modifier = Modifier.fillMaxWidth(),
            )
            VoxenSecondaryPillButton(
                text = "省电策略设为「无限制」",
                onClick = { HyperOsPermissionHelper.openBatteryUnrestricted(context) },
                modifier = Modifier.fillMaxWidth(),
            )
            VoxenSecondaryPillButton(
                text = "应用详情页（Android 16 允许受限设置）",
                onClick = { HyperOsPermissionHelper.openAppDetailsForRestrictedSettings(context) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
