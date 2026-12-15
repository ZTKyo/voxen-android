package com.voxen.app

import com.voxen.app.audio.SpeechActivityDetector
import com.voxen.app.audio.WavCodec
import com.voxen.app.core.model.AsrConfig
import com.voxen.app.core.model.AsrProtocol
import com.voxen.app.core.model.BuiltInModes
import com.voxen.app.core.model.LlmConfig
import com.voxen.app.core.model.ReplacementRule
import com.voxen.app.engine.BatchAsrFilter
import com.voxen.app.engine.DoubaoBinaryCodec
import com.voxen.app.engine.LlmPostProcessor
import com.voxen.app.engine.OnDeviceSenseVoiceEngine
import com.voxen.app.engine.OpenAiBatchAsrEngine
import com.voxen.app.engine.OutputGuard
import com.voxen.app.engine.RealtimeProtocolCodec
import com.voxen.app.engine.TranscriptRefiner
import com.voxen.app.service.StreamingTextDiff
import com.voxen.app.service.TextSplice
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream

class VoxenCoreUnitTests {

    @Test
    fun textSplice_chineseAndEnglishSpacing() {
        assertEquals("今天天气很好", TextSplice.fitSpacing("你好，", "今天天气很好"))
        assertEquals("很好", TextSplice.fitSpacing("今天", "很好"))
        assertEquals(" world", TextSplice.fitSpacing("hello", "world"))
        assertEquals("。", TextSplice.fitSpacing("hello", "。"))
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

        val runaway = "明天北京晴转多云，气温在 12 到 24 摄氏度之间，空气质量良好，非常适合户外活动，建议您穿着轻便舒适的外套并注意早晚温差变化。"
        val guarded = OutputGuard.sanitize(
            modelOutput = runaway,
            rawTranscript = raw,
            modeId = BuiltInModes.LIGHT_EDIT_ID,
            replacements = emptyList(),
        )
        assertEquals(raw, guarded)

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
    fun doubaoBinaryCodec_encodesHeadersAndParsesGzippedServerFrame() {
        val initPkt = DoubaoBinaryCodec.buildFullClientRequestPacket(listOf("Voxen"), enableSmoothDdc = true)
        assertEquals(0x11.toByte(), initPkt[0])
        assertEquals(0x10.toByte(), initPkt[1]) // FULL_CLIENT_REQUEST | NO_SEQ
        assertEquals(0x11.toByte(), initPkt[2]) // JSON | GZIP

        val finalAudioPkt = DoubaoBinaryCodec.buildAudioChunkPacket(ByteArray(320), isLast = true)
        assertEquals(0x22.toByte(), finalAudioPkt[1]) // AUDIO_ONLY | NEG_NO_SEQ

        // 模拟服务端返回一条带 sequence 且 isFinal=true 的 gzip JSON 帧
        val jsonPayload = """{"result":{"text":"今天效率非常高"}}""".toByteArray(Charsets.UTF_8)
        val gz = ByteArrayOutputStream().also { bos -> GZIPOutputStream(bos).use { it.write(jsonPayload) } }.toByteArray()
        val serverFrame = ByteBuffer.allocate(4 + 4 + 4 + gz.size)
            .order(ByteOrder.BIG_ENDIAN)
            .put(DoubaoBinaryCodec.buildHeader(DoubaoBinaryCodec.MSG_SERVER_FULL_RESPONSE, 0x3, DoubaoBinaryCodec.SERIALIZE_JSON, DoubaoBinaryCodec.COMPRESS_GZIP))
            .putInt(-1) // 末包负序
            .putInt(gz.size)
            .put(gz)
            .array()

        val parsed = DoubaoBinaryCodec.parseServerFrame(serverFrame)
        assertEquals(DoubaoBinaryCodec.ParsedServerFrame.Result("今天效率非常高", isFinal = true), parsed)
    }

    @Test
    fun batchAsr_usesMinimalMultipartForSiliconFlowToEliminate400DoubleUpload() {
        val sf = AsrConfig(
            protocol = AsrProtocol.OPENAI_COMPAT_HTTP,
            baseUrl = "https://api.siliconflow.cn/v1",
            model = "FunAudioLLM/SenseVoiceSmall",
        )
        assertTrue(OpenAiBatchAsrEngine.shouldUseMinimalMultipart(sf))

        val groq = AsrConfig(
            protocol = AsrProtocol.OPENAI_COMPAT_HTTP,
            baseUrl = "https://api.groq.com/openai/v1",
            model = "whisper-large-v3-turbo",
        )
        assertFalse(OpenAiBatchAsrEngine.shouldUseMinimalMultipart(groq))
    }

    @Test
    fun llmFastPath_shortUtteranceAndDoubaoSmoothBypassAndThinkingFlagGuard() {
        val processor = LlmPostProcessor()
        val lightMode = BuiltInModes.defaults().first { it.id == BuiltInModes.LIGHT_EDIT_ID }
        val orgMode = BuiltInModes.defaults().first { it.id == BuiltInModes.PROMPT_ORGANIZER_ID }
        val llm = LlmConfig(
            enabled = true,
            baseUrl = "https://api.deepseek.com/v1",
            model = "deepseek-chat",
            apiKey = "sk-test",
            shortUtteranceFastBypassChars = 8,
            bypassLlmForSmoothAsr = true,
        )

        // 1. 干净短句（≤8字且无口头禅）在轻度纠错下直接跳过 LLM 秒速上屏
        assertTrue(processor.shouldBypassLlm("好的我马上过去", lightMode, AsrConfig(), llm))
        // 2. 含口头禅/改口的短句仍交给 LLM 纠错
        assertFalse(processor.shouldBypassLlm("嗯不对改成明天", lightMode, AsrConfig(), llm))
        // 3. 需求整理模式绝不跳过 LLM
        assertFalse(processor.shouldBypassLlm("帮我写个脚本", orgMode, AsrConfig(), llm))
        // 4. 豆包流式开启顺滑时，轻度纠错长句也直接免等二次大模型
        val doubaoAsr = AsrConfig(protocol = AsrProtocol.DOUBAO_STREAMING_WS, enableDoubaoSmoothDdc = true)
        assertTrue(processor.shouldBypassLlm("这是一段比较长的测试语句用来验证豆包原生顺滑跳过二次大模型", lightMode, doubaoAsr, llm))

        // 5. 普通非思考模型不附加 enable_thinking，避免 400 二次往返
        val p1 = JSONObject()
        LlmPostProcessor.attachThinkingDisableIfNeeded(p1, "Qwen/Qwen2.5-7B-Instruct", "https://api.siliconflow.cn/v1")
        assertFalse(p1.has("enable_thinking"))

        val p2 = JSONObject()
        LlmPostProcessor.attachThinkingDisableIfNeeded(p2, "Qwen/Qwen3-32B", "https://api.siliconflow.cn/v1")
        assertTrue(p2.has("enable_thinking"))
    }

    @Test
    fun onDeviceSenseVoice_cleansControlTagsAndConvertsPcm() {
        assertEquals("你好世界", OnDeviceSenseVoiceEngine.cleanSenseVoiceTags("<|zh|><|NEUTRAL|><|Speech|><|withitn|>你好世界"))
        assertEquals("auto", OnDeviceSenseVoiceEngine.normalizeSenseVoiceLanguage(""))
        assertEquals("zh", OnDeviceSenseVoiceEngine.normalizeSenseVoiceLanguage("zh-CN"))

        val pcm = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(16384).putShort(-16384).array()
        val floats = OnDeviceSenseVoiceEngine.pcm16ToFloats(pcm, 0, pcm.size)
        assertEquals(2, floats.size)
        assertEquals(0.5f, floats[0], 0.001f)
        assertEquals(-0.5f, floats[1], 0.001f)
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

    @Test
    fun streamingTextDiff_handlesAppendCorrectionZeroOpAndCancelErase() {
        // 1. 增量追加：只追加尾部，0 删除
        val op1 = StreamingTextDiff.compute("今天天气", "今天天气真不错")
        assertEquals(0, op1.deleteCount)
        assertEquals("", op1.expectedTail)
        assertEquals("真不错", op1.appendText)

        // 2. 语音改口/润色替换：仅删除变化尾部并写入新尾段
        val op2 = StreamingTextDiff.compute("今天天气真不错", "今天天气特别好。")
        assertEquals(3, op2.deleteCount)
        assertEquals("真不错", op2.expectedTail)
        assertEquals("特别好。", op2.appendText)

        // 3. 最终成稿与流式草稿一致：0ms 无操作零闪烁
        val op3 = StreamingTextDiff.compute("明天上午十点开会。", "明天上午十点开会。")
        assertTrue(op3.isNoOp)

        // 4. 取消录音：完整擦除本次草稿
        val op4 = StreamingTextDiff.compute("说到一半取消", "")
        assertEquals(6, op4.deleteCount)
        assertEquals("说到一半取消", op4.expectedTail)
        assertEquals("", op4.appendText)
    }

    @Test
    fun transcriptRefiner_fixesCaseNumbersHomophonesAndProtectsFacts() {
        val fakePinyin = object : TranscriptRefiner.PinyinSource {
            private val map = mapOf(
                '硅' to "gui", '归' to "gui", '基' to "ji", '迹' to "ji", '机' to "ji",
                '流' to "liu", '动' to "dong", '消' to "xiao", '硝' to "xiao", '泡' to "pao",
                '炮' to "pao", '耗' to "hao", '剂' to "ji",
            )
            override fun syllable(c: Char): String? = map[c]
        }
        val prev = TranscriptRefiner.pinyinSource
        TranscriptRefiner.pinyinSource = fakePinyin
        try {
            val vocab = listOf("SenseVoice", "DeepSeek V4 Flash", "硅基流动", "消泡剂")

            // 1. 英文大小写还原 + 术语吸附 + 带单位汉字数字规整
            assertEquals(
                "SenseVoice 模型大小是365.8兆。",
                TranscriptRefiner.refine("SENSEVOI 模型大小是三百六十五点八兆。", vocab),
            )
            // 2. X-ASR 输出小写 + 版本号口语词 + 标点多余空格清理
            assertEquals(
                "请用 DeepSeek V4 Flash，帮我润色。",
                TranscriptRefiner.refine("请用 deepseek v four flash， 帮我润色。", vocab),
            )
            // 3. 常见缩写保留全大写 + 拆写字母合并（J S O N -> JSON）
            assertEquals(
                "这个 API 返回 JSON 格式的数据大概420毫秒。",
                TranscriptRefiner.refine("这个 API 返回 J S O N 格式的数据大概四百二十毫秒。", emptyList()),
            )
            // 4. 拼音同音/近音术语吸附（硅迹流动/归机流动 → 硅基流动，消耗剂/硝炮剂 → 消泡剂）
            assertEquals("把硅基流动换成消泡剂", TranscriptRefiner.refine("把硅迹流动换成消耗剂", vocab))
            assertEquals("把硅基流动换成消泡剂", TranscriptRefiner.refine("把归机流动换成硝炮剂", vocab))
            // 5. 数字先后顺序 + 否定事实护栏：阻止大模型把“23毫秒，不是32毫秒”改反
            val rawFact = "延迟是23毫秒，不是32毫秒。"
            val flipped = "延迟是32毫秒，不是23毫秒。"
            assertTrue(TranscriptRefiner.violatesFacts(rawFact, flipped))
            assertEquals(
                rawFact,
                OutputGuard.sanitize(flipped, rawFact, BuiltInModes.LIGHT_EDIT_ID, emptyList()),
            )
            // 6. 数值被大模型篡改（365.8 → 3650.8）时自动回退原文
            assertTrue(TranscriptRefiner.violatesFacts("大小是365.8兆", "大小是3650.8兆"))

            // 7. 彻底杜绝「目标应用：ChatGPT / Chrome」元信息泄露
            val userPrompt = LlmPostProcessor().buildUserPrompt("测试一下")
            assertFalse(userPrompt.contains("目标应用"))
            assertEquals(
                "测试一下",
                OutputGuard.sanitize("目标应用：ChatGPT\n测试一下", "测试一下", BuiltInModes.LIGHT_EDIT_ID, emptyList()),
            )
            assertEquals(
                "测试一下",
                OutputGuard.sanitize("目标应用：Chrome", "测试一下", BuiltInModes.LIGHT_EDIT_ID, emptyList()),
            )
        } finally {
            TranscriptRefiner.pinyinSource = prev
        }
    }
}
