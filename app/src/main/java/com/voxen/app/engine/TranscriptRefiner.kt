package com.voxen.app.engine

/**
 * 零延迟（微秒级）确定性转写精修层，纯函数、可 JVM 单测，位于「语音识别」与「AI 文本处理」之间：
 * 1. 英文还原：合并「J S O N」式拆写字母、全大写转自然大小写、「V FOUR」→「V4」数字词归一。
 * 2. 汉字数字确定性规整：仅在带明确单位时把「三百六十五点八兆」转为「365.8兆」，不再交给大模型“猜”，
 *    杜绝大模型把 365.8 写成 3650.8、或把 23/32 调换。
 * 3. 术语词典近音吸附：识别错词与词典词仅差拼音/1–2 字符时，直接吸附为词典标准写法（硅迹流动→硅基流动）。
 * 4. 数字/否定事实护栏：AI 润色后若数字数值/顺序或否定关系被改动，自动回退识别原文。
 */
object TranscriptRefiner {

    /** 汉字→拼音源（Android 端由 ICU Transliterator 实现；JVM 单测可注入假实现）。 */
    interface PinyinSource {
        /** 返回无声调小写拼音音节（如 "gui"），无法转换返回 null。 */
        fun syllable(c: Char): String?
    }

    @Volatile
    var pinyinSource: PinyinSource? = null

    private val LATIN_WORD = Regex("[A-Za-z]+")
    private val LATIN_TOKEN = Regex("[A-Za-z][A-Za-z0-9]*")
    private val NUMBER = Regex("""\d+(?:\.\d+)?""")
    private val SPACED_LETTERS = Regex("""(?<![A-Za-z])(?:[A-Z] ){2,}[A-Z](?![A-Za-z])""")
    // 清理 X-ASR 等模型在中文标点后附带的多余半角空格（如 "二十三毫秒， 不是三十二毫秒"）
    private val SPACE_AFTER_CJK_PUNCT = Regex("""([，。！？、；：（）【】《》“”])\s+""")
    private val SPACE_BEFORE_CJK_PUNCT = Regex("""\s+([，。！？、；：])""")
    // 版本号口语归一：如 "v four" / "V FOUR" → "V4"
    private val VERSION_NUMBER_WORD = Regex("""(?i)\b([vV])\s+(zero|one|two|three|four|five|six|seven|eight|nine|ten)\b""")

    private val ACRONYMS = setOf(
        "AI", "API", "APP", "URL", "HTTP", "HTTPS", "JSON", "XML", "HTML", "CSS", "SQL", "GPU", "CPU", "NPU",
        "RAM", "ROM", "SSD", "USB", "WIFI", "LLM", "ASR", "TTS", "OCR", "VPN", "DNS", "IP", "TCP", "UDP",
        "SDK", "APK", "PDF", "PPT", "QR", "ID", "UI", "UX", "OK", "PC", "IT", "USA", "UK", "EU", "CEO",
        "CTO", "KB", "MB", "GB", "TB", "HZ", "ADB", "IDE", "CI", "CD", "OS", "GPT", "PRO", "MAX", "LED",
        "LCD", "OLED", "HDMI", "HR", "HDR", "AR", "VR", "VAD", "ITN", "RTF", "ONNX", "INT", "FP",
    )

    private val NUMBER_WORDS = mapOf(
        "zero" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
        "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
    )

    private val NEGATION_CHARS = setOf('不', '没', '别', '无', '非', '未', '勿', '莫')
    private val CORRECTION_MARKERS = listOf("不对", "说错", "改成", "重说", "哦不", "啊不", "算了", "不是说")

    private val CN_UNITS = listOf(
        "毫秒", "微秒", "秒钟", "分钟", "小时", "个月", "兆字节", "千字节", "万元", "美元", "人民币", "千克", "公斤",
        "毫升", "厘米", "毫米", "公里", "千米", "赫兹", "百分", "兆", "吉", "秒", "天", "周", "月", "年", "块", "元",
        "升", "克", "斤", "米", "度", "倍", "次", "个", "条", "页", "行", "项", "位", "台", "部", "张", "只", "遍",
        "岁", "级", "瓦", "伏", "安", "帧", "字", "条", "毫安", "分贝", "像素", "核", "线程", "层", "步", "句", "段",
    ).distinct().sortedByDescending { it.length }

    private val CN_NUMBER_WITH_UNIT = Regex(
        "([零〇一二两三四五六七八九十百千万点]+)(" + CN_UNITS.joinToString("|") + ")",
    )
    private val CN_PERCENT = Regex("百分之([零〇一二两三四五六七八九十百千点]+)")

    fun refine(text: String, vocabulary: List<String>): String {
        if (text.isBlank()) return text
        val terms = vocabulary.map { it.trim() }.filter { it.isNotEmpty() }
        var out = SPACE_AFTER_CJK_PUNCT.replace(text, "$1")
        out = SPACE_BEFORE_CJK_PUNCT.replace(out, "$1")
        out = SPACED_LETTERS.replace(out) { it.value.replace(" ", "") }
        out = VERSION_NUMBER_WORD.replace(out) { m ->
            val digit = NUMBER_WORDS[m.groupValues[2].lowercase()] ?: return@replace m.value
            "V$digit"
        }
        out = fixEnglishCase(out, terms)
        out = normalizeChineseNumbers(out)
        return snapToVocabulary(out, terms)
    }

    // ───────────────────────── 汉字数字规整 ─────────────────────────

    private val CN_DIGIT = mapOf(
        '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
    )

    fun normalizeChineseNumbers(text: String): String {
        if (text.none { it in "零〇一二两三四五六七八九十百千万点" }) return text
        var out = CN_PERCENT.replace(text) { m ->
            parseCnNumber(m.groupValues[1])?.let { "$it%" } ?: m.value
        }
        out = CN_NUMBER_WITH_UNIT.replace(out) { m ->
            val seq = m.groupValues[1]
            val structural = seq.any { it in "十百千万点" }
            if (!structural) return@replace m.value
            val num = parseCnNumber(seq) ?: return@replace m.value
            num + m.groupValues[2]
        }
        return out
    }

    /** 解析中文数字串（支持 点 小数、十百千万），无法确定时返回 null。 */
    fun parseCnNumber(seq: String): String? {
        if (seq.isEmpty()) return null
        val dot = seq.indexOf('点')
        if (dot >= 0) {
            val intPart = seq.substring(0, dot)
            val frac = seq.substring(dot + 1)
            if (intPart.isEmpty() || frac.isEmpty()) return null
            if (frac.any { it !in CN_DIGIT }) return null
            val intValue = parseCnInteger(intPart) ?: return null
            return intValue.toString() + "." + frac.map { CN_DIGIT.getValue(it) }.joinToString("")
        }
        return parseCnInteger(seq)?.toString()
    }

    private fun parseCnInteger(s: String): Long? {
        var total = 0L
        var section = 0L
        var num = 0L
        var seenAny = false
        for (ch in s) {
            val d = CN_DIGIT[ch]
            when {
                d != null -> { num = d.toLong(); seenAny = true }
                ch == '十' -> { section += (if (num == 0L) 1 else num) * 10; num = 0; seenAny = true }
                ch == '百' -> { if (num == 0L) return null; section += num * 100; num = 0 }
                ch == '千' -> { if (num == 0L) return null; section += num * 1000; num = 0 }
                ch == '万' -> { total += (section + num) * 10000; section = 0; num = 0 }
                else -> return null
            }
        }
        if (!seenAny) return null
        return total + section + num
    }

    // ───────────────────────── 英文大小写 ─────────────────────────

    fun fixEnglishCase(text: String, terms: List<String>): String {
        if (!text.any { it in 'A'..'Z' }) return text
        val canonical = HashMap<String, String>()
        for (t in terms) {
            if (t.all { it.code < 128 && !it.isWhitespace() }) canonical.putIfAbsent(t.lowercase(), t)
        }
        val sb = StringBuilder(text.length)
        var last = 0
        for (m in LATIN_WORD.findAll(text)) {
            sb.append(text, last, m.range.first)
            val w = m.value
            val lower = w.lowercase()
            val fixed = when {
                canonical.containsKey(lower) -> canonical.getValue(lower)
                w.length < 2 || w != w.uppercase() -> w
                w in ACRONYMS -> w
                else -> {
                    val atSentenceStart = isSentenceStart(text, m.range.first)
                    if (atSentenceStart) lower.replaceFirstChar { it.uppercaseChar() } else lower
                }
            }
            sb.append(fixed)
            last = m.range.last + 1
        }
        sb.append(text, last, text.length)
        return sb.toString()
    }

    private fun isSentenceStart(text: String, index: Int): Boolean {
        var i = index - 1
        while (i >= 0 && text[i].isWhitespace()) i--
        return i < 0 || text[i] in "。！？.!?\n"
    }

    // ───────────────────────── 术语近音吸附 ─────────────────────────

    fun snapToVocabulary(text: String, terms: List<String>): String {
        if (terms.isEmpty() || text.length < 2) return text
        var current = text
        val latinTerms = terms.filter { t -> t.count { it.code < 128 && it.isLetter() } * 2 >= t.length }
        val cjkTerms = terms.filter { t -> t.length in 3..12 && t.none { it.code < 128 } }
        if (latinTerms.isNotEmpty()) current = snapLatin(current, latinTerms)
        if (cjkTerms.isNotEmpty()) current = snapCjk(current, cjkTerms)
        return current
    }

    private fun tokenKey(token: String): String {
        val lower = token.lowercase()
        return NUMBER_WORDS[lower] ?: lower
    }

    private fun normalizeLatin(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    private fun snapLatin(text: String, terms: List<String>): String {
        val tokens = LATIN_TOKEN.findAll(text).toList()
        if (tokens.isEmpty()) return text
        val termKeys = terms.map { it to normalizeLatin(it) }.filter { it.second.length >= 2 }
        val sb = StringBuilder()
        var cursor = 0
        var i = 0
        while (i < tokens.size) {
            var replaced = false
            for (span in minOf(6, tokens.size - i) downTo 1) {
                val first = tokens[i]
                val lastTok = tokens[i + span - 1]
                var contiguous = true
                for (k in i until i + span - 1) {
                    val gap = text.substring(tokens[k].range.last + 1, tokens[k + 1].range.first)
                    if (gap.any { it != ' ' && it != '-' }) { contiguous = false; break }
                }
                if (!contiguous) continue
                val key = (i until i + span).joinToString("") { tokenKey(tokens[it].value) }.filter { it.isLetterOrDigit() }
                val hit = termKeys.firstOrNull { (_, k) -> withinTolerance(key, k) } ?: continue
                sb.append(text, cursor, first.range.first)
                sb.append(hit.first)
                cursor = lastTok.range.last + 1
                i += span
                replaced = true
                break
            }
            if (!replaced) i++
        }
        sb.append(text, cursor, text.length)
        return sb.toString()
    }

    private fun withinTolerance(candidate: String, term: String): Boolean {
        val len = term.length
        val allowed = when {
            len <= 4 -> 0
            len <= 7 -> 1
            else -> 2
        }
        if (kotlin.math.abs(candidate.length - len) > allowed) return false
        if (candidate == term) return true
        if (allowed == 0) return false
        if (candidate.first() != term.first()) return false
        return levenshtein(candidate, term, allowed) <= allowed
    }

    private fun levenshtein(a: String, b: String, cap: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > cap) return cap + 1
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (cur[j] < rowMin) rowMin = cur[j]
            }
            if (rowMin > cap) return cap + 1
            prev = cur
        }
        return prev[b.length]
    }

    private fun isCjk(c: Char): Boolean = c in '\u4e00'..'\u9fff'

    /** 声母/韵母模糊归一（zh=z、ch=c、sh=s、n=l、ang=an、eng=en、ing=in），吸收常见前后鼻音/平翘舌识别混淆。 */
    internal fun normalizeSyllable(raw: String): String {
        var s = raw
        s = when {
            s.startsWith("zh") -> "z" + s.substring(2)
            s.startsWith("ch") -> "c" + s.substring(2)
            s.startsWith("sh") -> "s" + s.substring(2)
            else -> s
        }
        if (s.startsWith("n") && s.length > 1 && s[1] != 'g') s = "l" + s.substring(1)
        if (s.endsWith("ang") || s.endsWith("eng") || s.endsWith("ing")) s = s.dropLast(1)
        return s
    }

    private fun snapCjk(text: String, terms: List<String>): String {
        val chars = text.toCharArray()
        val pinyin = pinyinSource
        var changed = false
        for (term in terms) {
            val n = term.length
            if (chars.size < n) continue
            val termSyl: List<String?>? = pinyin?.let { p -> term.map { c -> p.syllable(c)?.let(::normalizeSyllable) } }
            val allowed = if (n >= 7) 2 else 1
            var i = 0
            while (i <= chars.size - n) {
                var charDiff = 0
                var mismatch = 0
                var mismatchPos = -1
                var ok = true
                for (k in 0 until n) {
                    val c = chars[i + k]
                    if (!isCjk(c)) { ok = false; break }
                    if (c != term[k]) {
                        charDiff++
                        val sameSound = termSyl != null && termSyl[k] != null &&
                            pinyin.syllable(c)?.let(::normalizeSyllable) == termSyl[k]
                        if (!sameSound) {
                            mismatch++
                            mismatchPos = k
                            if (mismatch > allowed) { ok = false; break }
                        }
                    }
                }
                if (ok && charDiff >= 1) {
                    // 全部同音 → 直接吸附；仅 1–2 处发音不同时，3 字词只允许「中间字」不同，避免「固化了→固化剂」误伤
                    val safe = mismatch == 0 || n != 3 || mismatchPos == 1
                    if (safe) {
                        for (k in 0 until n) chars[i + k] = term[k]
                        changed = true
                        i += n
                        continue
                    }
                }
                i++
            }
        }
        return if (changed) String(chars) else text
    }

    // ───────────────────────── 事实护栏 ─────────────────────────

    /**
     * AI 输出是否破坏了原话的关键事实（数字数值/顺序、否定关系）。命中则调用方应回退识别原文。
     */
    fun violatesFacts(raw: String, out: String): Boolean {
        val rawNums = NUMBER.findAll(raw).map { it.value }.toList()
        if (rawNums.isNotEmpty()) {
            val outNums = NUMBER.findAll(out).map { it.value }.toList()
            var idx = 0
            for (n in outNums) {
                if (idx < rawNums.size && n == rawNums[idx]) idx++
            }
            if (idx < rawNums.size) return true
        }
        val rawNeg = raw.count { it in NEGATION_CHARS }
        val outNeg = out.count { it in NEGATION_CHARS }
        if (outNeg > rawNeg) return true
        if (outNeg < rawNeg && CORRECTION_MARKERS.none { raw.contains(it) }) return true
        return false
    }
}
