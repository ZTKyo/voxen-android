package com.voxen.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voxen.app.core.model.AppSettings
import com.voxen.app.core.model.DictationRecord
import com.voxen.app.core.model.RecordStatus
import com.voxen.app.core.storage.HistoryRepository
import com.voxen.app.engine.LlmPostProcessor
import com.voxen.app.service.FloatingAssistantService
import com.voxen.app.ui.components.VoxenCard
import com.voxen.app.ui.components.VoxenSecondaryPillButton
import com.voxen.app.ui.theme.VoxenPalette
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(
    records: List<DictationRecord>,
    settings: AppSettings,
    historyRepository: HistoryRepository,
    llmPostProcessor: LlmPostProcessor,
) {
    val context = LocalContext.current
    val palette = VoxenPalette.current
    val scope = rememberCoroutineScope()
    var expandedId by remember { mutableStateOf<Long?>(null) }
    var busyReprocessId by remember { mutableStateOf<Long?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
            .padding(top = 18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("转录记录", style = MaterialTheme.typography.headlineMedium, color = palette.inkPrimary)
                Text(
                    text = if (records.isEmpty()) "录音与 6 阶段耗时仅保存在本机" else "共 ${records.size} 条本地记录 · 点击可查看分段耗时",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
            }
            if (records.isNotEmpty()) {
                Text(
                    text = "清空",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.inkSecondary,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(palette.surfaceSubtle)
                        .clickable {
                            scope.launch {
                                historyRepository.clearAll()
                                Toast.makeText(context, "已清空本地历史与缓存音频", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        if (records.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("还没有语音输入记录", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "使用悬浮球说一段话后，这里会展示转写文本、6 阶段耗时与重试入口。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 104.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(records, key = { it.id }) { item ->
                    val expanded = expandedId == item.id
                    HistoryItemCard(
                        record = item,
                        expanded = expanded,
                        reprocessing = busyReprocessId == item.id,
                        modes = settings.modes,
                        onToggleExpand = { expandedId = if (expanded) null else item.id },
                        onCopy = { text ->
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Voxen", text))
                            Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
                        },
                        onRetryAudio = {
                            FloatingAssistantService.retryRecord(context, item.id)
                            Toast.makeText(context, "正在用保留的本地录音重试…", Toast.LENGTH_SHORT).show()
                        },
                        onReprocessMode = { modeId ->
                            val mode = settings.modes.firstOrNull { it.id == modeId } ?: return@HistoryItemCard
                            busyReprocessId = item.id
                            scope.launch {
                                val res = runCatching {
                                    val started = System.currentTimeMillis()
                                    val out = llmPostProcessor.process(
                                        rawTranscript = item.rawText.ifBlank { item.finalText },
                                        mode = mode,
                                        config = settings.llm,
                                        vocabulary = settings.vocabulary,
                                        replacements = settings.replacements,
                                        sourceAppLabel = item.sourceAppLabel,
                                        asrConfig = settings.asr,
                                        forceRunLlm = !mode.bypassLlm,
                                    )
                                    val elapsed = System.currentTimeMillis() - started
                                    historyRepository.updateRecord(
                                        item.copy(
                                            modeId = mode.id,
                                            modeName = mode.name,
                                            finalText = out,
                                            llmLatencyMs = if (mode.bypassLlm) 0L else elapsed,
                                            status = RecordStatus.SUCCESS,
                                            errorMessage = "",
                                        )
                                    )
                                }
                                busyReprocessId = null
                                res.onSuccess {
                                    Toast.makeText(context, "已按「${mode.name}」重新整理", Toast.LENGTH_SHORT).show()
                                }.onFailure { err ->
                                    Toast.makeText(context, "重新整理失败：${err.message}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        onDelete = {
                            scope.launch { historyRepository.deleteById(item.id) }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryItemCard(
    record: DictationRecord,
    expanded: Boolean,
    reprocessing: Boolean,
    modes: List<com.voxen.app.core.model.ProcessingMode>,
    onToggleExpand: () -> Unit,
    onCopy: (String) -> Unit,
    onRetryAudio: () -> Unit,
    onReprocessMode: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val palette = VoxenPalette.current
    val timeText = remember(record.createdAtMs) {
        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(record.createdAtMs))
    }

    VoxenCard(
        modifier = Modifier
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = 0.84f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
            .clickable(onClick = onToggleExpand),
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = record.modeName,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (record.status == RecordStatus.FAILED) palette.dangerRed else palette.inkPrimary,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(palette.surfaceSubtle)
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                )
                if (record.asrEngineLabel.isNotBlank()) {
                    Text(
                        text = record.asrEngineLabel,
                        fontSize = 11.sp,
                        color = palette.inkSecondary,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(palette.canvas)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
                if (record.sourceAppLabel.isNotBlank()) {
                    Text(
                        text = record.sourceAppLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkMuted,
                    )
                }
            }
            Text(text = timeText, style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
        }

        Spacer(Modifier.height(10.dp))

        if (record.status == RecordStatus.FAILED) {
            Text(
                text = record.errorMessage.ifBlank { "本次转写未完成" },
                style = MaterialTheme.typography.bodyMedium,
                color = palette.dangerRed,
            )
            if (record.canRetry) {
                Spacer(Modifier.height(10.dp))
                VoxenSecondaryPillButton(
                    text = "重试转写（本地录音已保留）",
                    onClick = onRetryAudio,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Text(
                text = record.displayText,
                style = MaterialTheme.typography.bodyLarge,
                color = palette.inkPrimary,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // 紧凑总耗时条
        if (record.status == RecordStatus.SUCCESS && (record.totalWaitMs > 0 || record.asrLatencyMs > 0)) {
            Spacer(Modifier.height(8.dp))
            val total = if (record.totalWaitMs > 0) record.totalWaitMs else (record.asrLatencyMs + record.llmLatencyMs)
            val totalColor = when {
                total <= 650L -> palette.successGreen
                total >= 2000L -> palette.dangerRed
                else -> palette.inkSecondary
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "停说上屏 ${total}ms",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = totalColor,
                )
                val summary = buildList {
                    if (record.durationMs > 0) add("语音 %.1fs".format(Locale.US, record.durationMs / 1000.0))
                    if (record.asrLatencyMs > 0) add("识别 ${record.asrLatencyMs}ms")
                    if (record.llmLatencyMs > 0) add("整理 ${record.llmLatencyMs}ms") else add("免整理")
                }.joinToString(" · ")
                Text(
                    text = summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkMuted,
                )
            }
        }

        if (expanded) {
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
            Spacer(Modifier.height(10.dp))

            // 6 阶段精细耗时剖析
            if (record.status == RecordStatus.SUCCESS && record.totalWaitMs > 0) {
                Text("全链路分段耗时诊断", style = MaterialTheme.typography.labelSmall, color = palette.inkSecondary)
                Spacer(Modifier.height(4.dp))
                val detailParts = buildList {
                    add("停麦 ${record.stopCaptureMs}ms")
                    if (record.encodeMs > 0) add("AAC压缩 ${record.encodeMs}ms")
                    add("识别 ${record.asrLatencyMs}ms")
                    add("AI整理 ${record.llmLatencyMs}ms")
                    add("上屏 ${record.insertLatencyMs}ms")
                    add("总等待 ${record.totalWaitMs}ms")
                }.joinToString(" · ")
                Text(
                    text = detailParts,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.canvas)
                        .padding(10.dp),
                )
                Spacer(Modifier.height(10.dp))
            }

            if (record.rawText.isNotBlank() && record.rawText != record.finalText) {
                Text("语音识别原文", style = MaterialTheme.typography.labelSmall, color = palette.inkSecondary)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = record.rawText,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.canvas)
                        .padding(10.dp),
                )
                Spacer(Modifier.height(10.dp))
            }

            if (record.displayText.isNotBlank()) {
                Text("切换模式重新整理", style = MaterialTheme.typography.labelSmall, color = palette.inkSecondary)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    modes.take(3).forEach { mode ->
                        Text(
                            text = if (reprocessing) "处理中…" else mode.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.inkPrimary,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(palette.surfaceSubtle)
                                .clickable(enabled = !reprocessing) { onReprocessMode(mode.id) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (record.displayText.isNotBlank()) {
                    VoxenSecondaryPillButton(
                        text = "复制结果",
                        onClick = { onCopy(record.displayText) },
                    )
                } else {
                    Spacer(Modifier.width(1.dp))
                }
                VoxenSecondaryPillButton(
                    text = "删除",
                    textColor = palette.dangerRed,
                    onClick = onDelete,
                )
            }
        }
    }
}
