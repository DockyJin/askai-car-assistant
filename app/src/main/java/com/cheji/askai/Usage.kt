package com.cheji.askai

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 用量统计：只记服务端 response.done 里返回的 token 数和次数，不记问答原文和 Key。
 * 费用按北京地域公开价估算（元/百万 token）：输入文字 1.5、输入音频 6、输出文字 4.5、输出音频 12，
 * 联网搜索 4 元/千次。实际以阿里云账单为准。
 */
object Usage {
    private const val IN_TEXT = 1.5
    private const val IN_AUDIO = 6.0
    private const val OUT_TEXT = 4.5
    private const val OUT_AUDIO = 12.0
    private const val SEARCH = 0.004

    private val KEYS = listOf("in_text", "in_audio", "out_text", "out_audio", "search", "answers")

    fun record(prefs: Prefs, usage: JSONObject?) {
        if (usage == null) return
        val inD = usage.optJSONObject("input_token_details")
        val outD = usage.optJSONObject("output_token_details")
        val inAudio = inD?.optLong("audio_tokens") ?: 0
        val inText = inD?.optLong("text_tokens") ?: (usage.optLong("input_tokens") - inAudio)
        val outAudio = outD?.optLong("audio_tokens") ?: 0
        val outText = outD?.optLong("text_tokens") ?: (usage.optLong("output_tokens") - outAudio)
        val search = usage.optJSONObject("plugins")?.optJSONObject("search")?.optLong("count") ?: 0
        val add = mapOf(
            "in_text" to inText.coerceAtLeast(0), "in_audio" to inAudio, "out_text" to outText.coerceAtLeast(0),
            "out_audio" to outAudio, "search" to search, "answers" to 1L,
        )
        val root = try { JSONObject(prefs.usageJson) } catch (_: Exception) { JSONObject() }
        val now = Date()
        for (bucket in listOf("d" + fmt("yyyyMMdd", now), "m" + fmt("yyyyMM", now))) {
            val o = root.optJSONObject(bucket) ?: JSONObject()
            add.forEach { (k, v) -> o.put(k, o.optLong(k) + v) }
            root.put(bucket, o)
        }
        // 只保留今天和本月
        val keep = setOf("d" + fmt("yyyyMMdd", now), "m" + fmt("yyyyMM", now))
        root.keys().asSequence().toList().filter { it !in keep }.forEach { root.remove(it) }
        prefs.usageJson = root.toString()
    }

    fun summary(prefs: Prefs): String {
        val root = try { JSONObject(prefs.usageJson) } catch (_: Exception) { JSONObject() }
        val now = Date()
        fun line(name: String, o: JSONObject?): String {
            if (o == null) return "$name：还没有使用记录"
            val cost = (o.optLong("in_text") * IN_TEXT + o.optLong("in_audio") * IN_AUDIO +
                o.optLong("out_text") * OUT_TEXT + o.optLong("out_audio") * OUT_AUDIO) / 1_000_000.0 +
                o.optLong("search") * SEARCH
            val tokens = KEYS.take(4).sumOf { o.optLong(it) }
            return "$name：回答 ${o.optLong("answers")} 次，${tokens} tokens，搜索 ${o.optLong("search")} 次，约 ${"%.3f".format(cost)} 元"
        }
        return line("今天", root.optJSONObject("d" + fmt("yyyyMMdd", now))) + "\n" +
            line("本月", root.optJSONObject("m" + fmt("yyyyMM", now))) + "\n（估算，以阿里云账单为准；免费额度期间不扣费）"
    }

    private fun fmt(p: String, d: Date) = SimpleDateFormat(p, Locale.CHINA).format(d)
}
