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
import com.voxen.app.core.model.AsrProtocol
import com.voxen.app.core.model.BuiltInModes
import com.voxen.app.core.model.ProcessingMode
import com.voxen.app.core.model.ProviderPresets
import com.voxen.app.core.model.ReplacementRule
import com.voxen.app.core.model.ThemeMode
import com.voxen.app.core.storage.SettingsRepository
import com.voxen.app.engine.ConnectionCheckResult
import com.voxen.app.engine.ConnectionTester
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

@Composable
fun SettingsScreen(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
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
                0 -> ApiEnginesTab(settings, settingsRepository)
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
) {
    val palette = VoxenPalette.current
    val scope = rememberCoroutineScope()

    var asrTesting by remember { mutableStateOf(false) }
    var asrResult by remember { mutableStateOf<ConnectionCheckResult?>(null) }
    var llmTesting by remember { mutableStateOf(false) }
    var llmResult by remember { mutableStateOf<ConnectionCheckResult?>(null) }

    // ASR 独立配置卡
    VoxenSectionTitle(
        title = "语音识别引擎（ASR）",
        subtitle = "与大模型完全解耦，支持真流式 WebSocket 与通用 OpenAI 兼容接口",
    )
    VoxenCard {
        Text("快速套用服务商预设", style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary)
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ProviderPresets.asrPresets.forEach { preset ->
                val isCurrent = settings.asr.baseUrl.trim() == preset.baseUrl && settings.asr.model.trim() == preset.model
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
        Text("传输协议", style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary)
        Spacer(Modifier.height(6.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AsrProtocol.entries.forEach { proto ->
                val selected = settings.asr.protocol == proto
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) palette.surfaceSubtle else palette.canvas)
                        .border(
                            width = if (selected) 1.dp else 0.5.dp,
                            color = if (selected) palette.inkPrimary else palette.hairline,
                            shape = RoundedCornerShape(12.dp),
                        )
                        .clickable {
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
        VoxenTextField(
            label = "Base URL",
            value = settings.asr.baseUrl,
            onValueChange = { v -> scope.launch { settingsRepository.update { it.copy(asr = it.asr.copy(baseUrl = v)) } } },
            placeholder = "https://api.siliconflow.cn/v1",
        )
        Spacer(Modifier.height(12.dp))
        VoxenTextField(
            label = "API Key（硬件级 AES-256 加密保存）",
            value = settings.asr.apiKey,
            onValueChange = { v -> scope.launch { settingsRepository.updateAsrApiKey(v) } },
            placeholder = "sk-...",
            secret = true,
        )
        Spacer(Modifier.height(12.dp))
        VoxenTextField(
            label = "识别模型名称",
            value = settings.asr.model,
            onValueChange = { v -> scope.launch { settingsRepository.update { it.copy(asr = it.asr.copy(model = v)) } } },
            placeholder = "FunAudioLLM/SenseVoiceSmall",
        )
        Spacer(Modifier.height(12.dp))
        VoxenTextField(
            label = "主要语言代码（留空为自动检测）",
            value = settings.asr.language,
            onValueChange = { v -> scope.launch { settingsRepository.update { it.copy(asr = it.asr.copy(language = v)) } } },
            placeholder = "zh / en / 留空自动识别",
        )

        Spacer(Modifier.height(14.dp))
        VoxenSecondaryPillButton(
            text = "测试语音识别连通性",
            loading = asrTesting,
            onClick = {
                asrTesting = true
                scope.launch {
                    asrResult = ConnectionTester.testAsr(settingsRepository.snapshot().asr)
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

    // LLM 独立配置卡
    VoxenSectionTitle(
        title = "AI 文本处理引擎（LLM）",
        subtitle = "负责轻度纠错与需求整理；DeepSeek 效果极佳且几乎零成本",
    )
    VoxenCard {
        VoxenSwitchRow(
            title = "启用 AI 文本后处理",
            subtitle = "关闭后将直接填入语音识别原始结果",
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
            Spacer(Modifier.height(12.dp))
            VoxenTextField(
                label = "大模型 API Key",
                value = settings.llm.apiKey,
                onValueChange = { v -> scope.launch { settingsRepository.updateLlmApiKey(v) } },
                placeholder = "sk-...",
                secret = true,
            )
            Spacer(Modifier.height(12.dp))
            VoxenTextField(
                label = "模型名称",
                value = settings.llm.model,
                onValueChange = { v -> scope.launch { settingsRepository.update { it.copy(llm = it.llm.copy(model = v)) } } },
                placeholder = "deepseek-chat",
            )
            Spacer(Modifier.height(8.dp))
            VoxenSwitchRow(
                title = "自动关闭深度思考（降低延迟）",
                subtitle = "对 Qwen3 / GPT-OSS 等模型禁用隐藏推理链，并过滤 <think> 输出",
                checked = settings.llm.disableThinking,
                onCheckedChange = { c ->
                    scope.launch { settingsRepository.update { it.copy(llm = it.llm.copy(disableThinking = c)) } }
                },
            )
            VoxenSwitchRow(
                title = "大模型超时时自动回退原文",
                subtitle = "开启则直接填入语音原文；关闭则保留本地录音并弹出重试按钮",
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
        Text("搭配小贴士", style = MaterialTheme.typography.labelLarge, color = palette.inkPrimary)
        Spacer(Modifier.height(4.dp))
        Text(
            text = "DeepSeek 仅支持纯文本大模型（极适合轻度纠错与需求整理），不提供语音识别接口。零成本国内直连推荐：语音识别选「硅基流动 · SenseVoiceSmall（免费）」，AI 处理选「DeepSeek」或同账号免费的「硅基流动 Qwen2.5-7B」。追求极速流式推荐「阿里百炼 Qwen3-ASR 真流式」。",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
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
        subtitle = "点击任意模式可自定义系统提示词；长按悬浮球可快速切换",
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
                        subtitle = "零额外延迟（仍会执行本地错词替换表）",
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
                            minLines = 5,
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
                                    scope.launch {
                                        settingsRepository.update { cur ->
                                            cur.copy(modes = cur.modes.map { if (it.id == mode.id) it.copy(systemPrompt = def, bypassLlm = false) else it })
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

    // 专业术语词典
    VoxenSectionTitle(
        title = "专业术语词典",
        subtitle = "录入人名、产品名与中英文专有名词（如 Antigravity、Codex、HyperOS），同时提升识别与纠错准确度",
    )
    VoxenCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VoxenTextField(
                label = "添加术语（支持逗号分隔批量添加）",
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

    // 确定性错词替换表
    VoxenSectionTitle(
        title = "确定性错词替换",
        subtitle = "语音总把某个词识别错？在这里设定固定替换规则，每次输出自动纠偏",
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
            subtitle = "点击输入框自动浮现，收起键盘或无输入需求时自动隐藏",
            checked = settings.showOnlyWhenInputFocused,
            onCheckedChange = { v -> scope.launch { settingsRepository.update { it.copy(showOnlyWhenInputFocused = v) } } },
        )
        VoxenSwitchRow(
            title = "细腻震动反馈",
            subtitle = "开始录音、结束、填入成功与长按切模式时轻震提示",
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
            subtitle = "Android 13+ 默认使用无障碍光标直填；开启后彻底禁用任何剪贴板降级",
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
            title = "保存本地转录历史",
            subtitle = "仅存本机 SQLite 数据库；关闭后仍保留失败录音以支持当次重试",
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
