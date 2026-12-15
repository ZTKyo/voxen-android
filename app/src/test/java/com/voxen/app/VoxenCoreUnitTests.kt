package com.voxen.app

import com.voxen.app.audio.SpeechActivityDetector
import com.voxen.app.audio.WavCodec
import com.voxen.app.core.model.AsrConfig
import com.voxen.app.core.model.AsrProtocol
import com.voxen.app.core.model.BuiltInModes
import com.voxen.app.core.model.ReplacementRule
import com.voxen.app.engine.BatchAsrFilter
import com.voxen.app.engine.OutputGuard
import com.voxen.app.engine.RealtimeProtocolCodec
import com.voxen.app.service.TextSplice
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoxenCoreUnitTests {

    @Test
    fun textSplice_chineseAndEnglishSpacing() {
        // 中文接中文不插多余空格
        assertEquals("今天天气很好", TextSplice.fitSpacing("你好，", "今天天气很好"))
        assertEquals("很好", TextSplice.fitSpacing("今天", "很好"))
        // 英文单词接英文单词自动补一个空格
        assertEquals(" world", TextSplice.fitSpacing("hello", "world"))
        // 标点前不插空格
        assertEquals("。", TextSplice.fitSpacing("hello", "。"))
        // 选区替换拼接
        val spliced = TextSplice.spliceAtSelection("用Codex开发", 1, 6, "Antigravity")
        assertEquals("用Antigravity开发", spliced?.text)
        assertEquals(12, spliced?.caret)
    }

    @Test
    fun outputGuard_stripsThinkBlocksAndGuardsRunawayReplies() {
        val raw = "明天北京天气怎么样"
        val withThink = "<think>用户在问天气</think>\n明天北京天气怎么样？"
        val cleaned = OutputGuard.sanitize(
            modelOutput = withThink,
            rawTranscript = raw,
            modeId = BuiltInModes.LIGHT_EDIT_ID,
            replacements = emptyList(),
        )
        assertEquals("明天北京天气怎么样？", cleaned)

        // 若轻度纠错模式下模型越权长篇回答问题，护栏自动退回原文
        val runaway = "明天北京晴转多云，气温在 12 到 24 摄氏度之间，空气质量良好，非常适合户外活动，建议您穿着轻便舒适的外套并注意早晚温差变化。"
        val guarded = OutputGuard.sanitize(
            modelOutput = runaway,
            rawTranscript = raw,
            modeId = BuiltInModes.LIGHT_EDIT_ID,
            replacements = emptyList(),
        )
        assertEquals(raw, guarded)

        // 需求整理模式允许把口述扩充为结构化指令
        val organized = "目标：查询北京明日天气\n要求：简明输出温度与穿衣建议"
        val organizedOut = OutputGuard.sanitize(
            modelOutput = organized,
            rawTranscript = raw,
            modeId = BuiltInModes.PROMPT_ORGANIZER_ID,
            replacements = emptyList(),
        )
        assertEquals(organized, organizedOut)
    }

    @Test
    fun outputGuard_appliesDeterministicReplacements() {
        val rules = listOf(
            ReplacementRule("反重力", "Antigravity"),
            ReplacementRule("codex", "Codex"),
        )
        val out = OutputGuard.sanitize(
            modelOutput = "用反重力搭配 codex 做开发",
            rawTranscript = "用反重力搭配 codex 做开发",
            modeId = BuiltInModes.LIGHT_EDIT_ID,
            replacements = rules,
        )
        assertEquals("用Antigravity搭配 Codex 做开发", out)
    }

    @Test
    fun realtimeProtocol_dashscopeAndOpenAiPayloadsAndEvents() {
        val dashCfg = AsrConfig(
            protocol = AsrProtocol.DASHSCOPE_REALTIME_WS,
            baseUrl = "wss://dashscope.aliyuncs.com/api-ws/v1/realtime",
            model = "qwen3-asr-flash-realtime",
            language = "zh",
        )
        assertEquals(
            "wss://dashscope.aliyuncs.com/api-ws/v1/realtime?model=qwen3-asr-flash-realtime",
            RealtimeProtocolCodec.buildWebSocketUrl(dashCfg),
        )
        val dashUpdate = JSONObject(RealtimeProtocolCodec.buildSessionUpdatePayload(dashCfg, listOf("Antigravity", "HyperOS")))
        assertEquals("session.update", dashUpdate.getString("type"))
        assertEquals(16000, dashUpdate.getJSONObject("session").getInt("sample_rate"))
        assertEquals(
            "Antigravity, HyperOS",
            dashUpdate.getJSONObject("session")
                .getJSONObject("input_audio_transcription")
                .getJSONObject("corpus")
                .getString("text"),
        )

        val oaiCfg = AsrConfig(
            protocol = AsrProtocol.OPENAI_REALTIME_WS,
            baseUrl = "https://api.openai.com/v1/realtime",
            model = "gpt-4o-mini-transcribe",
            language = "zh",
        )
        assertEquals(
            "wss://api.openai.com/v1/realtime?intent=transcription",
            RealtimeProtocolCodec.buildWebSocketUrl(oaiCfg),
        )

        val completedEv = RealtimeProtocolCodec.parseServerEvent(
            """{"type":"conversation.item.input_audio_transcription.completed","transcript":"你好 Voxen"}"""
        )
        assertEquals(RealtimeProtocolCodec.ServerEvent.Completed("你好 Voxen"), completedEv)
    }

    @Test
    fun batchAsrFilter_blocksSilenceHallucinationsAndVocabEcho() {
        val hallucinated = """{"text":"谢谢观看","segments":[{"no_speech_prob":0.78}]}"""
        assertEquals("", BatchAsrFilter.parseAndFilter(hallucinated).text)

        val normal = """{"text":"明天上午十点开会","segments":[{"no_speech_prob":0.04}]}"""
        assertEquals("明天上午十点开会", BatchAsrFilter.parseAndFilter(normal).text)

        assertTrue(BatchAsrFilter.isVocabularyEcho("Antigravity, Codex", "Antigravity, Codex, HyperOS"))
        assertFalse(BatchAsrFilter.isVocabularyEcho("用 Antigravity 写代码", "Antigravity, Codex"))
    }

    @Test
    fun wavCodec_headerAndResample16kTo24k() {
        val header = WavCodec.buildHeader(pcmDataLength = 3200L)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))

        // 100 samples @ 16kHz -> 150 samples @ 24kHz
        val pcm16k = ByteArray(200)
        val buf = ByteBuffer.wrap(pcm16k).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 100) buf.putShort((i * 100).toShort())
        val pcm24k = WavCodec.resample16kTo24k(pcm16k)
        assertEquals(300, pcm24k.size)
    }

    @Test
    fun speechActivityDetector_distinguishesSilenceFromVoice() {
        val silence = List(20) { 0.002f }
        assertFalse(SpeechActivityDetector.containsSpeech(silence))

        val speech = listOf(0.002f, 0.002f, 0.003f, 0.045f, 0.082f, 0.064f, 0.051f, 0.003f)
        assertTrue(SpeechActivityDetector.containsSpeech(speech))
    }
}
