package com.cheji.askai

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * 设置页（停车时用）。界面用代码搭建，省掉一大堆布局文件。
 *
 * 安装工具会用 adb 打开本页并预填 API Key（只接受 api_key 和 workspace_id 两项，
 * 服务地址等不接受外部传入），预填后仍需在车机上点「保存」才生效。
 */
class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var root: LinearLayout
    private var launchingAsk = false
    private val memories by lazy { MemoryStore(this) }
    private val memos by lazy { MemoStore(this) }

    private lateinit var etKey: EditText
    private lateinit var etEndpoint: EditText
    private lateinit var etWorkspace: EditText
    private lateinit var etModel: EditText
    private lateinit var etVoice: EditText
    private lateinit var spMode: Spinner
    private lateinit var etPrompt: EditText
    private lateinit var etPersona: EditText
    private lateinit var etAbout: EditText
    private lateinit var cbSearch: CheckBox
    private lateinit var cbMemory: CheckBox
    private lateinit var etRadio: EditText
    private lateinit var spLang: Spinner
    private lateinit var etFollowUp: EditText
    private lateinit var spVad: Spinner
    private lateinit var etSilence: EditText
    private lateinit var etThreshold: EditText
    private lateinit var spMic: Spinner
    private lateinit var etVolume: EditText
    private lateinit var cbPause: CheckBox
    private lateinit var spUsage: Spinner
    private lateinit var etDuck: EditText
    private lateinit var cbBeep: CheckBox
    private lateinit var cbPre: CheckBox
    private lateinit var cbNtfy: CheckBox
    private lateinit var etNtfyServer: EditText
    private lateinit var etTopic: EditText
    private lateinit var memoryBox: LinearLayout
    private lateinit var memoBox: LinearLayout

    private val langs = listOf("英语", "德语")
    private val vads = listOf("server_vad" to "按音量判断（默认，最稳）", "semantic_vad" to "按语义判断（说话停顿多时更好）")
    private val mics = listOf(6 to "6 语音识别（默认）", 1 to "1 普通麦克风", 7 to "7 通话降噪")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        App.openScreens.incrementAndGet()
        prefs = Prefs(this)
        title = getString(R.string.settings_title) + " 2.0"
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(40))
        }
        setContentView(ScrollView(this).apply { addView(root) })
        build()
        fill()

        // adb 预填：只接受 Key 和业务空间 ID
        intent?.extras?.let { x ->
            x.getString("api_key")?.let { etKey.setText(it.trim()) }
            x.getString("workspace_id")?.let { etWorkspace.setText(it.trim()) }
            if (x.containsKey("api_key")) toast("已预填 API Key，请核对后点「保存」")
        }
    }

    // ---------------- 界面 ----------------

    private fun build() {
        section("账号")
        etKey = field("API Key（千问AI平台创建，sk-ws- 或 sk- 开头）", password = true)
        root.addView(CheckBox(this).apply {
            text = "显示 Key"
            setOnCheckedChangeListener { _, on ->
                etKey.inputType = InputType.TYPE_CLASS_TEXT or
                    (if (on) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD)
                etKey.setSelection(etKey.text.length)
            }
        })
        etEndpoint = field("服务地址（一般不用改，只允许阿里官方域名）")
        etWorkspace = field("业务空间 ID（可选，sk-ws- 的 Key 不用填）")
        etModel = field("模型名")
        etVoice = field("音色（默认 Tina；其他官方音色如 Cici、Serena、Raymond、Dylan）")

        section("助手模式")
        spMode = spinner("默认模式（也可以说“切换到知识电台模式”）", Mode.values().map { it.label })
        etPrompt = field("日常助手提示词", lines = 4)
        etPersona = field("自定义 AI 人格（例如：说话幽默一点）", lines = 2)
        etAbout = field("关于我（每次都会告诉 AI）", lines = 2)
        cbSearch = check("允许联网搜索（日常 / 深度 / 电台模式；约 0.4 分钱一次）")
        cbMemory = check("长期记忆（说“记住……”保存，“忘掉……”删除）")
        etRadio = field("知识电台默认时长（分钟，1～15）", number = true)
        spLang = spinner("实时翻译的外语", langs)

        section("对话")
        etFollowUp = field("回答后等待追问的秒数（0～30，0 表示答完就关）", number = true)
        spVad = spinner("怎么判断“说完了”", vads.map { it.second })
        etSilence = field("说完后停顿多久算说完（毫秒，400～2000，默认 700）", number = true)
        etThreshold = field("说话检测灵敏度阈值（0.1～0.9，默认 0.5；车里吵可以调高）", decimal = true)
        spMic = spinner("麦克风来源", mics.map { it.second })
        spUsage = spinner("回答声音走哪个通道（音乐压不低就勾选下面的“暂停音乐”）", PcmPlayer.USAGES.map { it.second })
        etVolume = field("回答音量（0.2～1.0，相对所选通道的音量）", decimal = true)
        etDuck = field("对话时媒体音量降到原来的百分之几（1～90，默认 30；填 0 = 只用车机自带的压低；只对“比亚迪导航通道”有效）", number = true)
        cbPause = check("对话时暂停音乐（不勾选则只压低音乐）")
        note("停车放着音乐，点下面的按钮试听 3 秒：听音乐有没有变小（或暂停），不花 API 费用。")
        row(button("试听：音乐会不会被压低") { testDuck() })
        cbBeep = check("打开时“叮”一声提示可以说话")
        cbPre = check("连接期间先录音（一开口就说也不丢字）")

        section("备忘推送到手机（ntfy）")
        note("手机装 ntfy App，订阅下面的频道名即可收到备忘。频道名相当于密码，不要告诉别人。备忘内容会经过 ntfy 服务器。")
        cbNtfy = check("记备忘时推送到手机")
        etNtfyServer = field("推送服务器")
        etTopic = field("频道名（自动生成）")
        row(
            button("重新生成频道名") { etTopic.setText(Net.randomTopic()) },
            button("测试推送") { testPush() },
        )

        section("长期记忆")
        memoryBox = vbox()
        row(button("清空全部记忆") { confirm("确定清空全部记忆？") { memories.clear(); refreshLists() } })

        section("备忘录")
        memoBox = vbox()
        row(
            button("导出到文件") { exportMemos() },
            button("推送未完成的") { pushPending() },
        )

        section("用量与诊断")
        note(Usage.summary(prefs))
        note("最近一次：" + prefs.lastDiag.ifBlank { "暂无" })

        row(
            button("保存") { if (save()) { toast("已保存，双击方控就能提问"); finish() } },
            button("保存并试一下") {
                if (save()) {
                    launchingAsk = true
                    startActivity(Intent(this, AskActivity::class.java))
                    finish()
                }
            },
        )
    }

    private fun fill() {
        etKey.setText(prefs.apiKey)
        etEndpoint.setText(prefs.endpoint)
        etWorkspace.setText(prefs.workspaceId)
        etModel.setText(prefs.model)
        etVoice.setText(prefs.voice)
        spMode.setSelection(prefs.mode.ordinal)
        etPrompt.setText(prefs.prompt)
        etPersona.setText(prefs.persona)
        etAbout.setText(prefs.aboutMe)
        cbSearch.isChecked = prefs.searchEnabled
        cbMemory.isChecked = prefs.memoryEnabled
        etRadio.setText(prefs.radioMinutes.toString())
        spLang.setSelection(langs.indexOf(prefs.translateLang).coerceAtLeast(0))
        etFollowUp.setText(prefs.followUpSec.toString())
        spVad.setSelection(vads.indexOfFirst { it.first == prefs.vadType }.coerceAtLeast(0))
        etSilence.setText(prefs.silenceMs.toString())
        etThreshold.setText(prefs.vadThreshold.toString())
        spMic.setSelection(mics.indexOfFirst { it.first == prefs.micSource }.coerceAtLeast(0))
        etVolume.setText(prefs.answerVolume.toString())
        cbPause.isChecked = prefs.pauseMusic
        etDuck.setText(prefs.extraDuck.toString())
        spUsage.setSelection(PcmPlayer.USAGES.indexOfFirst { it.first == prefs.outputUsage }.coerceAtLeast(0))
        cbBeep.isChecked = prefs.readyBeep
        cbPre.isChecked = prefs.preRecord
        cbNtfy.isChecked = prefs.ntfyEnabled
        etNtfyServer.setText(prefs.ntfyServer)
        etTopic.setText(prefs.ntfyTopic.ifBlank { Net.randomTopic() })
        refreshLists()
    }

    private fun refreshLists() {
        memoryBox.removeAllViews()
        val ms = memories.all()
        if (ms.isEmpty()) memoryBox.addView(small("（还没有记忆。开车时说“记住我每周六去健身”即可添加）"))
        ms.asReversed().forEach { m ->
            memoryBox.addView(itemRow(m.fact, "删除") { memories.removeId(m.id); refreshLists() })
        }
        memoBox.removeAllViews()
        val list = memos.all()
        if (list.isEmpty()) memoBox.addView(small("（还没有备忘。说“记一下明天检查服务器”即可添加）"))
        list.asReversed().take(50).forEach { m ->
            val text = (if (m.done) "✓ " else "") + (if (m.text.length > 120) m.text.take(120) + "…" else m.text) + (if (m.due.isNotEmpty()) "（${m.due}）" else "") +
                "  · " + MemoStore.time(m.created) + if (m.pushed) " · 已推送" else ""
            memoBox.addView(
                itemRow(text, "删除", if (m.done) null else "完成") { which ->
                    if (which == 0) memos.removeId(m.id) else memos.setDone(m.id)
                    refreshLists()
                }
            )
        }
    }

    // ---------------- 保存 ----------------

    private fun save(): Boolean {
        val key = etKey.text.toString().trim()
        if (key.isEmpty()) return fail("请先填 API Key")
        if (!Regex("^sk-[A-Za-z0-9._-]{8,}$").matches(key)) return fail("API Key 格式不对（应以 sk- 开头）")
        val endpoint = etEndpoint.text.toString().trim().ifBlank { Prefs.DEFAULT_ENDPOINT }
        Endpoint.check(endpoint)?.let { return fail("服务地址：$it") }
        val model = etModel.text.toString().trim().ifBlank { Prefs.DEFAULT_MODEL }
        Endpoint.checkModel(model)?.let { return fail(it) }
        val voice = etVoice.text.toString().trim()
        if (voice.isNotEmpty() && !Regex("^[A-Za-z][A-Za-z ._-]{0,30}$").matches(voice)) return fail("音色名只能是英文名字")
        val ntfyOn = cbNtfy.isChecked
        val server = etNtfyServer.text.toString().trim().ifBlank { "https://ntfy.sh" }
        val topic = etTopic.text.toString().trim()
        if (ntfyOn) {
            Endpoint.checkNtfy(server)?.let { return fail(it) }
            Endpoint.checkTopic(topic)?.let { return fail(it) }
        }

        val duck = duckPct ?: return false

        prefs.apiKey = key
        prefs.endpoint = endpoint
        prefs.workspaceId = etWorkspace.text.toString()
        prefs.model = model
        prefs.voice = voice
        prefs.mode = Mode.values()[spMode.selectedItemPosition]
        prefs.prompt = etPrompt.text.toString()
        prefs.persona = etPersona.text.toString()
        prefs.aboutMe = etAbout.text.toString()
        prefs.searchEnabled = cbSearch.isChecked
        prefs.memoryEnabled = cbMemory.isChecked
        prefs.radioMinutes = etRadio.text.toString().trim().toIntOrNull() ?: 3
        prefs.translateLang = langs[spLang.selectedItemPosition]
        prefs.followUpSec = etFollowUp.text.toString().trim().toIntOrNull() ?: 8
        prefs.vadType = vads[spVad.selectedItemPosition].first
        prefs.silenceMs = etSilence.text.toString().trim().toIntOrNull() ?: 700
        prefs.vadThreshold = etThreshold.text.toString().trim().toFloatOrNull() ?: 0.5f
        prefs.micSource = mics[spMic.selectedItemPosition].first
        prefs.answerVolume = etVolume.text.toString().trim().toFloatOrNull() ?: 1f
        prefs.pauseMusic = cbPause.isChecked
        prefs.extraDuck = duck
        prefs.outputUsage = PcmPlayer.USAGES[spUsage.selectedItemPosition].first
        prefs.readyBeep = cbBeep.isChecked
        prefs.preRecord = cbPre.isChecked
        prefs.ntfyEnabled = ntfyOn
        prefs.ntfyServer = server
        if (topic.isNotEmpty()) prefs.ntfyTopic = topic
        return true
    }

    private fun testPush() {
        val server = etNtfyServer.text.toString().trim().ifBlank { "https://ntfy.sh" }
        val topic = etTopic.text.toString().trim()
        Endpoint.checkNtfy(server)?.let { fail(it); return }
        Endpoint.checkTopic(topic)?.let { fail(it); return }
        prefs.ntfyServer = server
        prefs.ntfyTopic = topic
        toast("正在发送…")
        Net.ntfy(prefs, "问问助手", "测试推送：车机已经能把备忘发到这台手机了。") { ok ->
            toast(if (ok) "已发送，看看手机有没有收到" else "发送失败，请检查网络或服务器地址")
        }
    }

    private fun pushPending() {
        if (!prefs.ntfyEnabled) { fail("请先勾选“记备忘时推送到手机”并保存"); return }
        val list = memos.all().filter { !it.done }
        if (list.isEmpty()) { toast("没有未完成的备忘"); return }
        val text = list.joinToString("\n") { "• " + it.text + if (it.due.isNotEmpty()) "（${it.due}）" else "" }
        Net.ntfy(prefs, "问问助手：未完成的备忘（${list.size} 条）", text) { ok -> toast(if (ok) "已推送" else "推送失败") }
    }

    /** 导出到应用自己的外部目录，电脑上可用 adb pull 取出：/sdcard/Android/data/com.cheji.askai/files/ */
    private fun exportMemos() {
        val dir = getExternalFilesDir(null) ?: filesDir
        val f = File(dir, "memos.txt")
        try {
            f.writeText("时间\t状态\t相关时间\t内容\n" + memos.exportText() + "\n", Charsets.UTF_8)
            toast("已导出到 ${f.absolutePath}")
        } catch (e: Exception) {
            fail("导出失败：${e.message}")
        }
    }

    private var testing = false

    /** 输入框里的百分比；不合法时提示并返回 null。 */
    private val duckPct: Int?
        get() {
            val v = etDuck.text.toString().trim().ifEmpty { "30" }.toIntOrNull()
            if (v == null || v !in 0..90) { fail("音乐压低百分比要填 0～90 的整数"); return null }
            return v
        }

    /** 用当前选的通道申请焦点并播 3 秒提示音，看音乐会不会被压低。 */
    private fun testDuck() {
        if (testing) return
        val attrs = PcmPlayer.attrs(PcmPlayer.USAGES[spUsage.selectedItemPosition].first)
        val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        val req = android.media.AudioFocusRequest.Builder(
            if (cbPause.isChecked) android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            else android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        ).setAudioAttributes(PcmPlayer.FOCUS_ATTRS).setOnAudioFocusChangeListener { }.build()
        if (am.requestAudioFocus(req) != android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            fail("系统没有给声音焦点（可能在通话中）")
            return
        }
        val rate = 24000
        val pcm = ByteArray(rate * 3 * 2)
        for (i in 0 until rate * 3) {
            val t = i.toDouble() / rate
            val f = if ((t * 2.5).toInt() % 2 == 0) 523.0 else 659.0
            val v = (Math.sin(2 * Math.PI * f * t) * 6000).toInt()
            pcm[2 * i] = v.toByte()
            pcm[2 * i + 1] = (v shr 8).toByte()
        }
        val track = try {
            android.media.AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(
                    android.media.AudioFormat.Builder().setSampleRate(rate)
                        .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).build()
                )
                .setBufferSizeInBytes(pcm.size).setTransferMode(android.media.AudioTrack.MODE_STATIC).build()
        } catch (e: Exception) {
            am.abandonAudioFocusRequest(req)
            fail("播放失败：${e.message}")
            return
        }
        testing = true
        MusicDucker.lower(this, prefs, duckPct ?: run { testing = false; am.abandonAudioFocusRequest(req); track.release(); return }, cbPause.isChecked,
            PcmPlayer.USAGES[spUsage.selectedItemPosition].first)
        track.write(pcm, 0, pcm.size)
        track.play()
        toast("正在试听 3 秒，听音乐有没有变小…")
        root.postDelayed({
            try { track.stop() } catch (_: Exception) {}
            track.release()
            MusicDucker.restore(this, prefs)
            am.abandonAudioFocusRequest(req)
            testing = false
        }, 3300)
    }

    // ---------------- 小工具 ----------------

    private fun section(t: String) = root.addView(TextView(this).apply {
        text = t
        textSize = 20f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(0xFF1E6FD9.toInt())
        setPadding(0, dp(28), 0, dp(4))
    })

    private fun label(t: String) = root.addView(TextView(this).apply {
        text = t
        textSize = 16f
        setTextColor(0xFF555555.toInt())
        setPadding(0, dp(14), 0, 0)
    })

    private fun note(t: String) = root.addView(small(t))

    private fun small(t: String) = TextView(this).apply {
        text = t
        textSize = 15f
        setTextColor(0xFF777777.toInt())
        setPadding(0, dp(6), 0, dp(4))
    }

    private fun field(t: String, password: Boolean = false, number: Boolean = false, decimal: Boolean = false, lines: Int = 1): EditText {
        label(t)
        return EditText(this).apply {
            textSize = 19f
            inputType = when {
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                number -> InputType.TYPE_CLASS_NUMBER
                decimal -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                lines > 1 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            if (lines > 1) minLines = lines
            root.addView(this)
        }
    }

    private fun check(t: String) = CheckBox(this).apply {
        text = t
        textSize = 17f
        setPadding(0, dp(8), 0, dp(8))
        root.addView(this)
    }

    private fun spinner(t: String, items: List<String>): Spinner {
        label(t)
        return Spinner(this).apply {
            adapter = ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_dropdown_item, items)
            root.addView(this)
        }
    }

    private fun vbox() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        root.addView(this)
    }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        textSize = 17f
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View) = root.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(10), 0, 0)
        views.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
    })

    private fun itemRow(text: String, a: String, b: String? = null, onClick: (Int) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(4), 0, dp(4))
        addView(TextView(this@SettingsActivity).apply {
            this.text = text
            textSize = 16f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (b != null) addView(Button(this@SettingsActivity).apply { this.text = b; setOnClickListener { onClick(1) } })
        addView(Button(this@SettingsActivity).apply { this.text = a; setOnClickListener { onClick(0) } })
    }

    private fun confirm(msg: String, yes: () -> Unit) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("确定") { _, _ -> yes() }.setNegativeButton("取消", null).show()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun fail(t: String): Boolean {
        toast(t)
        return false
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        App.openScreens.decrementAndGet()
        // 设置页关掉后也退出进程（除非是去“试一下”）
        if (isFinishing && !launchingAsk) Net.killProcessWhenIdle()
    }
}
