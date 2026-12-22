package com.cheji.askai

import android.content.Context

/** 所有配置都存在车机本地（应用私有目录），不上传任何地方。 */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("config", Context.MODE_PRIVATE)

    private fun str(k: String, def: String = "") = sp.getString(k, def) ?: def
    private fun put(k: String, v: String) = sp.edit().putString(k, v.trim()).apply()

    // ---------- 账号与服务 ----------
    var apiKey: String
        get() = str("api_key")
        set(v) = put("api_key", v)

    /** 实时语音的 WebSocket 地址（不含 model 参数）。只接受阿里官方域名，见 [Endpoint]。 */
    var endpoint: String
        get() = str("endpoint", DEFAULT_ENDPOINT).ifBlank { DEFAULT_ENDPOINT }
        set(v) = put("endpoint", v)

    /** 业务空间 ID，可选。sk-ws- 开头的新版 Key 一般不用填。 */
    var workspaceId: String
        get() = str("workspace_id")
        set(v) = put("workspace_id", v)

    var model: String
        get() = str("model", DEFAULT_MODEL).ifBlank { DEFAULT_MODEL }
        set(v) = put("model", v)

    var voice: String
        get() = str("voice", DEFAULT_VOICE)
        set(v) = put("voice", v)

    // ---------- 模式与人格 ----------
    /** 当前助手模式（语音切换后会记住）。 */
    var mode: Mode
        get() = Mode.byKey(str("mode", Mode.DAILY.key))
        set(v) = put("mode", v.key)

    /** 日常助手的提示词（可自定义）；其他模式的提示词在 [Mode] 里。 */
    var prompt: String
        get() = str("prompt", Mode.DAILY.prompt).ifBlank { Mode.DAILY.prompt }
        set(v) = put("prompt", v)

    /** 自定义 AI 人格，例如“说话幽默一点”。所有模式都会带上。 */
    var persona: String
        get() = str("persona")
        set(v) = put("persona", v)

    /** 关于我：固定告诉 AI 的车主信息。 */
    var aboutMe: String
        get() = str("about_me", DEFAULT_ABOUT_ME)
        set(v) = put("about_me", v)

    var searchEnabled: Boolean
        get() = sp.getBoolean("search", true)
        set(v) = sp.edit().putBoolean("search", v).apply()

    var memoryEnabled: Boolean
        get() = sp.getBoolean("memory", true)
        set(v) = sp.edit().putBoolean("memory", v).apply()

    /** 知识电台默认时长（分钟）。 */
    var radioMinutes: Int
        get() = sp.getInt("radio_min", 3)
        set(v) = sp.edit().putInt("radio_min", v.coerceIn(1, 15)).apply()

    /** 实时翻译的外语：英语 / 德语。 */
    var translateLang: String
        get() = str("translate_lang", "英语").ifBlank { "英语" }
        set(v) = put("translate_lang", v)

    // ---------- 对话 ----------
    /** 回答完以后等多少秒的追问；0 表示答完立刻关闭。 */
    var followUpSec: Int
        get() = sp.getInt("follow_up_sec", 8)
        set(v) = sp.edit().putInt("follow_up_sec", v.coerceIn(0, 30)).apply()

    /** server_vad（按音量判断说完）或 semantic_vad（按语义判断说完）。 */
    var vadType: String
        get() = str("vad_type", "server_vad").let { if (it == "semantic_vad") it else "server_vad" }
        set(v) = put("vad_type", v)

    /** 说完后静音多久算说完，毫秒。官方范围 200～6000。 */
    var silenceMs: Int
        get() = sp.getInt("silence_ms", 700)
        set(v) = sp.edit().putInt("silence_ms", v.coerceIn(400, 2000)).apply()

    /** 判断“有人在说话”的灵敏度阈值，越大越不容易被噪音触发。 */
    var vadThreshold: Float
        get() = sp.getFloat("vad_threshold", 0.5f)
        set(v) = sp.edit().putFloat("vad_threshold", v.coerceIn(0.1f, 0.9f)).apply()

    /** 6 = VOICE_RECOGNITION（默认），1 = MIC，7 = VOICE_COMMUNICATION。 */
    var micSource: Int
        get() = sp.getInt("mic_source", 6)
        set(v) = sp.edit().putInt("mic_source", if (v == 1 || v == 6 || v == 7) v else 6).apply()

    /** 对话时把媒体音量临时降到原来的百分之几；0 = 只用车机自带的压低。 */
    var extraDuck: Int
        get() = sp.getInt("extra_duck", 30).coerceIn(0, 90)
        set(v) = sp.edit().putInt("extra_duck", v).apply()
    /** 被临时调低前的媒体音量；-1 = 没有调低。用 commit 立即写盘，防止进程被杀后丢失。 */
    var duckSaved: Int
        get() = sp.getInt("duck_saved", -1)
        set(v) { sp.edit().putInt("duck_saved", v).commit() }
    var duckSet: Int
        get() = sp.getInt("duck_set", -1)
        set(v) { sp.edit().putInt("duck_set", v).commit() }

    /** true：对话期间暂停音乐；false：只把音乐压低。 */
    var pauseMusic: Boolean
        get() = sp.getBoolean("pause_music", false)
        set(v) = sp.edit().putBoolean("pause_music", v).apply()

    /** 回答声音走的通道（AudioAttributes usage），见 [PcmPlayer.USAGES]。 */
    var outputUsage: Int
        get() = sp.getInt("output_usage", PcmPlayer.BYD_NAVI)
            .let { u -> if (PcmPlayer.USAGES.any { it.first == u }) u else PcmPlayer.BYD_NAVI }
        set(v) = sp.edit().putInt("output_usage", v).apply()

    /** 打开时“叮”一声提示可以说话。 */
    var readyBeep: Boolean
        get() = sp.getBoolean("ready_beep", true)
        set(v) = sp.edit().putBoolean("ready_beep", v).apply()

    /** 连接期间先录音缓存（最多 3 秒），连上后再发，避免一开口就丢字。 */
    var preRecord: Boolean
        get() = sp.getBoolean("pre_record", true)
        set(v) = sp.edit().putBoolean("pre_record", v).apply()

    /** 回答音量（0.2～1.0，相对媒体音量，只影响本应用）。 */
    var answerVolume: Float
        get() = sp.getFloat("answer_volume", 1f)
        set(v) = sp.edit().putFloat("answer_volume", v.coerceIn(0.2f, 1f)).apply()

    // ---------- 推送到手机（ntfy） ----------
    var ntfyEnabled: Boolean
        get() = sp.getBoolean("ntfy_on", false)
        set(v) = sp.edit().putBoolean("ntfy_on", v).apply()

    var ntfyServer: String
        get() = str("ntfy_server", "https://ntfy.sh").ifBlank { "https://ntfy.sh" }
        set(v) = put("ntfy_server", v.trimEnd('/'))

    var ntfyTopic: String
        get() = str("ntfy_topic")
        set(v) = put("ntfy_topic", v)

    // ---------- 诊断（只存数字，不存问答原文和 Key） ----------
    var lastDiag: String
        get() = str("last_diag")
        set(v) = put("last_diag", v)

    var usageJson: String
        get() = str("usage")
        set(v) = sp.edit().putString("usage", v).apply()

    val configured: Boolean get() = apiKey.isNotBlank()

    fun wsUrl(): String {
        val base = endpoint
        val sep = if (base.contains('?')) '&' else '?'
        return "$base${sep}model=$model"
    }

    companion object {
        const val DEFAULT_ENDPOINT = "wss://cn-beijing.maas.qianwenaiapi.com/api-ws/v1/realtime"
        const val DEFAULT_MODEL = "qwen3.8-omni-flash-realtime"
        const val DEFAULT_VOICE = "Tina"
        const val DEFAULT_ABOUT_ME = "我开的是比亚迪宋 PLUS DM-i（插电混动），车机是 DiLink 3.0。"
    }
}
