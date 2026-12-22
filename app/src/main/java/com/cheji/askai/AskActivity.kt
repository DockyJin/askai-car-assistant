package com.cheji.askai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 方控双击 → 打开本页 → 连上千问实时语音模型 → 说话 → 边收边播回答 → 等几秒追问 → 关闭并退出进程。
 *
 * 线程规则（2.0 重写的核心）：
 * - 所有状态只在主线程里改。WebSocket 线程只负责把收到的事件解析好再投递到主线程。
 * - 每条连接有自己的代数 [sessionGen]，旧连接的迟到事件直接丢弃；每轮对话有 [turnGen]，
 *   旧一轮的“播完”回调不会影响新一轮。
 * - 不再用“取消下一个回答”这种没有归属的标记：只有本轮明确在等回答时（[acceptNext]）才接受
 *   response.created，其余一律取消，所以打断不会误伤下一轮。
 * - 录音线程只读两个 volatile 快照（[micOpen]、[micWs]），决定上传还是丢弃。
 *
 * 半双工：AI 说话时不上传麦克风声音，所以不依赖车机的回声消除。
 */
class AskActivity : Activity() {

    private enum class State { CONNECTING, LISTENING, THINKING, SPEAKING, ERROR, ENDED }

    private var state = State.CONNECTING
    private lateinit var prefs: Prefs
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var speaker: Speaker
    private val memories by lazy { MemoryStore(this) }
    private val memos by lazy { MemoStore(this) }

    private lateinit var mode: Mode

    // ---- 连接 ----
    private var sessionGen = 0
    private var ws: WebSocket? = null
    private var ready = false
    private var connectRetries = 1
    private var connectStartMs = 0L
    private var outRate = 24000
    private var pendingAnnounce: String? = null

    // ---- 录音（录音线程读取的快照）----
    private var mic: MicStreamer? = null
    @Volatile private var micOpen = false
    @Volatile private var micWs: WebSocket? = null
    @Volatile private var micGen = 0
    @Volatile private var preBuffering = false
    private val preBuf = ArrayDeque<ByteArray>()
    private var micPeak = 0 // 只在录音线程用
    private var micChunks = 0
    private var micChecked = false
    private var recCallback: AudioManager.AudioRecordingCallback? = null

    // ---- 播放 ----
    private var player: PcmPlayer? = null
    private var focusRequest: AudioFocusRequest? = null
    private var focusPaused = false
    private var ducked = false

    // ---- 本轮对话 ----
    private var turnGen = 0
    private var speechStarted = false
    private var acceptNext = false
    private var curResp: String? = null
    private val ignored = HashSet<String>()
    private var lastCancelAt = 0L
    private var toolCalls = 0
    private var speechStopAt = 0L
    private var firstAudioMs = -1L
    private var lastPress = 0L
    private var lastTranscript = ""

    // ---- 知识电台 ----
    private var radioTargetSec = 0
    private var radioSegments = 0
    private var segmentStartBytes = 0L
    private var radioStartBytes = 0L

    private val aiText = StringBuilder()

    // ---- 把回答记到备忘录 ----
    private class Answer(var q: String, val a: String)
    private val answers = ArrayDeque<Answer>() // 最近 3 次回答，用于“把刚才的回答记下来”
    private var turnQuestion = ""
    private var pendingSaveGen = -1
    private var aiFlushPending = false
    private var leavingForSettings = false

    private lateinit var dot: View
    private lateinit var tvMode: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvUser: TextView
    private lateinit var tvAi: TextView
    private lateinit var tvNote: TextView
    private lateinit var btnRetry: View
    private lateinit var scroll: ScrollView

    // ---- 定时器（都在主线程，状态变化时取消）----
    private val endTimer = Runnable { endSession() }
    private val connectTimeout = Runnable { onConnectFailed("连接超时，请检查网络（手机热点）", retryable = true) }
    private val answerTimeout = Runnable { showError("等了很久没有回答，请检查网络") }
    private val stallTimer = Runnable { showError("回答中断了，可能是网络不稳") }
    private val speechMax = Runnable { if (state == State.LISTENING) listen("说得太长了，请简短一点再说", FIRST_WAIT_MS) }
    private val sessionCap = Runnable { endSession() }
    private val stopEnd = Runnable { endSession() }
    private val focusLost = Runnable { endSession() }
    private val flushAi = Runnable {
        aiFlushPending = false
        tvAi.visibility = View.VISIBLE
        tvAi.text = aiText
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        App.openScreens.incrementAndGet()
        prefs = Prefs(this)
        if (!prefs.configured) {
            openSettings()
            return
        }
        mode = prefs.mode
        speaker = Speaker(this, PcmPlayer.attrs(prefs.outputUsage))
        setContentView(R.layout.activity_ask)
        setupWindow()
        dot = findViewById(R.id.dot)
        tvMode = findViewById(R.id.tv_mode)
        tvStatus = findViewById(R.id.tv_status)
        tvUser = findViewById(R.id.tv_user)
        tvAi = findViewById(R.id.tv_ai)
        tvNote = findViewById(R.id.tv_note)
        btnRetry = findViewById(R.id.btn_retry)
        scroll = findViewById(R.id.scroll)
        findViewById<View>(R.id.btn_close).setOnClickListener { endSession() }
        findViewById<View>(R.id.btn_settings).setOnClickListener { openSettings() }
        btnRetry.setOnClickListener { retry() }
        showMode()
        ui.postDelayed(sessionCap, SESSION_CAP_MS)

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            start()
        } else {
            setState(State.CONNECTING, "需要麦克风权限")
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }
    }

    private fun setupWindow() {
        val dm = resources.displayMetrics
        val width = (dm.widthPixels * 0.45f).toInt().coerceIn(dp(380), dm.widthPixels - dp(24))
        window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
        window.setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        window.attributes = window.attributes.apply { y = dp(20) }
        // 卡片以外的地方照常可以点（导航、桌面不受影响）
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setFinishOnTouchOutside(false)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode != REQ_MIC) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) start()
        else showError("没有麦克风权限，无法提问")
    }

    /** 已经打开时又双击了方控键（迪友会再次启动本页，singleTask 下走到这里）。 */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val now = SystemClock.elapsedRealtime()
        if (now - lastPress < PRESS_DEBOUNCE_MS) return // 防抖：迪友可能连发
        lastPress = now
        when (state) {
            State.THINKING, State.SPEAKING -> interrupt()
            State.LISTENING -> if (speechStarted) listen("好，请重新说…", FIRST_WAIT_MS) else endSession() // 说了一半：重说；还没开口：误触，关掉
            State.ERROR -> retry()
            else -> {}
        }
    }

    // ================= 启动与连接 =================

    private fun start() {
        if (!requestFocus()) {
            showError("现在不能播放声音（可能在通话中），稍后再试")
            return
        }
        btnRetry.visibility = View.GONE
        preBuffering = prefs.preRecord
        if (prefs.preRecord) {
            // 先“叮”一声，提示可以说了；叮完再开麦克风（避免把提示音录进去），连接期间先缓存
            if (prefs.readyBeep) speaker.beep()
            ui.postDelayed({ if (state == State.CONNECTING) startMic() }, BEEP_GAP_MS)
        }
        connect()
    }

    private fun connect() {
        setState(State.CONNECTING, pendingAnnounce?.let { "$it…" } ?: "连接中…")
        if (Endpoint.check(prefs.endpoint) != null || Endpoint.checkModel(prefs.model) != null) {
            showError("服务地址或模型名不合法，请在设置里检查")
            return
        }
        val request = try {
            val b = Request.Builder().url(prefs.wsUrl()).header("Authorization", "Bearer " + prefs.apiKey)
            if (prefs.workspaceId.isNotBlank()) b.header("X-DashScope-WorkSpace", prefs.workspaceId)
            b.build()
        } catch (e: IllegalArgumentException) {
            showError("服务地址或 Key 格式不对，请在设置里检查")
            return
        }
        val gen = ++sessionGen
        ready = false
        connectStartMs = SystemClock.elapsedRealtime()
        ws = Net.client.newWebSocket(request, Listener(gen))
        ui.removeCallbacks(connectTimeout)
        ui.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
    }

    /** 每条连接一个监听器，带着自己的代数；只在 WebSocket 线程里解析，然后交给主线程。 */
    private inner class Listener(val gen: Int) : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            val e = try { JSONObject(text) } catch (_: Exception) { return }
            ui.post { if (gen == sessionGen && state != State.ENDED) handle(e) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            ui.post {
                if (gen != sessionGen || state == State.ENDED || state == State.ERROR) return@post
                if (!ready) onConnectFailed("服务端拒绝了连接（$code $reason）", retryable = false)
                else showError("服务端关闭了连接（$code ${reason.take(60)}）")
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val code = response?.code
            ui.post {
                if (gen != sessionGen || state == State.ENDED || state == State.ERROR) return@post
                val msg = when (code) {
                    null -> "连接失败：${t.message ?: t.javaClass.simpleName}"
                    401, 403 -> "鉴权失败（$code），请检查 API Key 是否正确、是否属于北京地域"
                    404 -> "地址或模型名不对（404）"
                    429 -> "请求太频繁（429），请稍后再试"
                    else -> "连接失败（HTTP $code）"
                }
                if (!ready) onConnectFailed(msg, retryable = code == null || code >= 500)
                else showError(msg)
            }
        }
    }

    /** 建立连接阶段失败：只在这一次按键内自动重试 1 次，不会无限重连。 */
    private fun onConnectFailed(msg: String, retryable: Boolean) {
        if (state == State.ENDED || state == State.ERROR || ready) return
        ui.removeCallbacks(connectTimeout)
        closeSocket()
        if (retryable && connectRetries > 0) {
            connectRetries--
            setState(State.CONNECTING, "网络不稳，重试连接…")
            ui.postDelayed({ if (state == State.CONNECTING) connect() }, 800)
        } else {
            showError(msg)
        }
    }

    private fun closeSocket() {
        sessionGen++
        micOpen = false
        micWs = null
        ws?.let { if (!it.close(1000, "bye")) it.cancel() }
        ws = null
        ready = false
    }

    private fun send(o: JSONObject): Boolean {
        val w = ws ?: return false
        if (!w.send(o.toString())) {
            showError("网络发送失败，连接可能已断开")
            return false
        }
        return true
    }

    // ================= 协议事件（主线程）=================

    private fun handle(e: JSONObject) {
        when (e.optString("type")) {
            "session.created" -> sendSessionUpdate()

            "session.updated" -> if (!ready) {
                ready = true
                ui.removeCallbacks(connectTimeout)
                val rate = e.optJSONObject("session")?.optJSONObject("audio")?.optJSONObject("output")
                    ?.optJSONObject("format")?.optInt("sample_rate", 0) ?: 0
                // 只接受已知的标准采样率，避免把奇怪的值交给 AudioTrack
                if (rate in setOf(16000, 24000, 48000) && rate != outRate) {
                    outRate = rate
                    player?.release()
                    player = null
                }
                onReady()
            }

            "input_audio_buffer.speech_started" -> if (state == State.LISTENING) {
                speechStarted = true
                ui.removeCallbacks(endTimer)
                ui.removeCallbacks(speechMax)
                ui.postDelayed(speechMax, SPEECH_MAX_MS)
                setState(State.LISTENING, "在听…")
            }

            "input_audio_buffer.speech_stopped" -> if (state == State.LISTENING && speechStarted) {
                micOpen = false // 停止上传，等回答
                ui.removeCallbacks(speechMax)
                acceptNext = true
                speechStopAt = SystemClock.elapsedRealtime()
                setState(State.THINKING, "思考中…")
                ui.removeCallbacks(answerTimeout)
                ui.postDelayed(answerTimeout, ANSWER_TIMEOUT_MS)
            }

            "conversation.item.input_audio_transcription.delta" -> {
                val t = e.optString("text") + e.optString("stash")
                if (t.isNotBlank() && state != State.ERROR) showUser(t)
            }

            "conversation.item.input_audio_transcription.completed" -> {
                val t = e.optString("transcript")
                if (t.isNotBlank() && state != State.ERROR) {
                    showUser(t)
                    onTranscript(t)
                }
            }

            "response.created" -> {
                val id = e.optJSONObject("response")?.optString("id").orEmpty()
                if (id.isEmpty()) return
                if (acceptNext && curResp == null) {
                    acceptNext = false
                    curResp = id
                    segmentStartBytes = player?.totalBytes?.get() ?: 0
                    if (toolCalls == 0 && radioSegments == 0) {
                        aiText.setLength(0)
                        tvAi.text = ""
                    }
                    restartStall()
                } else {
                    // 不是本轮在等的回答（比如打断之后才到的旧回答）：取消并忽略
                    cancelResponse(id)
                }
            }

            "response.audio.delta" -> {
                if (e.optString("response_id") != curResp) return
                val pcm = try { Base64.decode(e.optString("delta"), Base64.DEFAULT) } catch (_: Exception) { return }
                val p = player ?: newPlayer() ?: return
                p.write(pcm)
                restartStall()
                if (state == State.THINKING) {
                    ui.removeCallbacks(answerTimeout)
                    if (firstAudioMs < 0 && speechStopAt > 0) firstAudioMs = SystemClock.elapsedRealtime() - speechStopAt
                    setState(State.SPEAKING, if (mode == Mode.RADIO) "播讲中…（双击方控可打断）" else "回答中…（双击方控可打断）")
                }
            }

            "response.audio_transcript.delta", "response.text.delta" -> {
                if (e.optString("response_id") != curResp) return
                appendAi(e.optString("delta"))
                restartStall()
            }

            "response.done" -> {
                val r = e.optJSONObject("response") ?: return
                val id = r.optString("id")
                if (ignored.remove(id)) return
                if (id != curResp) return
                curResp = null
                ui.removeCallbacks(stallTimer)
                Usage.record(prefs, r.optJSONObject("usage"))
                when (r.optString("status")) {
                    "failed" -> {
                        val msg = r.optJSONObject("status_details")?.optJSONObject("error")?.optString("message")
                        showError("回答失败：${msg ?: "未知原因"}")
                        return
                    }
                    "cancelled" -> { // 服务端自己取消了：当作这一轮结束
                        finishAnswer()
                        return
                    }
                }
                val calls = ArrayList<JSONObject>()
                r.optJSONArray("output")?.let { arr ->
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.takeIf { it.optString("type") == "function_call" }?.let(calls::add)
                }
                if (calls.isNotEmpty()) runTools(calls) else onResponseComplete()
            }

            "error" -> onServerError(e.optJSONObject("error"))
        }
    }

    private fun onServerError(err: JSONObject?) {
        val msg = err?.optString("message").orEmpty()
        val code = err?.optString("code").orEmpty()
        val all = "$code $msg"
        // 刚发过取消/续讲指令，服务端回“没有可取消的回答 / 已有回答在进行”之类的提示，属于正常情况
        if (SystemClock.elapsedRealtime() - lastCancelAt < 3000 &&
            (all.contains("cancel", true) || all.contains("response", true) || all.contains("active", true))
        ) return
        val friendly = when {
            all.contains("Arrearage", true) || all.contains("quota", true) || all.contains("欠费") ->
                "账户欠费或免费额度已用完，请到千问AI平台查看"
            all.contains("Throttl", true) || all.contains("rate limit", true) || all.contains("TooMany", true) ->
                "请求太频繁，请稍后再试"
            all.contains("InvalidApiKey", true) || all.contains("Unauthorized", true) ->
                "API Key 无效，请在设置里检查"
            all.contains("Model", true) && all.contains("not", true) -> "模型不可用：${msg.take(80)}"
            else -> "服务端错误：${msg.ifBlank { code }.take(120)}"
        }
        if (!ready) onConnectFailed(friendly, retryable = false) else showError(friendly)
    }

    private fun sendSessionUpdate() {
        val td = JSONObject()
            .put("type", prefs.vadType)
            .put("threshold", prefs.vadThreshold.toDouble())
            .put("silence_duration_ms", prefs.silenceMs)
        val session = JSONObject()
            .put("modalities", JSONArray().put("text").put("audio"))
            .put("instructions", buildInstructions())
            .put("input_audio_transcription", JSONObject().put("model", "qwen3-asr-flash-realtime"))
            .put("turn_detection", td)
        if (prefs.voice.isNotBlank()) session.put("voice", prefs.voice)
        // 千问实时接口里联网搜索和工具调用不能同时开
        when {
            mode.tools != Mode.Tools.NONE -> session.put("tools", Tools.definitions(mode.tools))
            mode.search && prefs.searchEnabled -> session.put("enable_search", true)
        }
        send(JSONObject().put("type", "session.update").put("session", session))
    }

    private fun buildInstructions(): String {
        val sb = StringBuilder()
        sb.append(
            when (mode) {
                Mode.DAILY -> prefs.prompt
                Mode.TRANSLATE -> Mode.translatePrompt(prefs.translateLang)
                else -> mode.prompt
            }
        )
        val now = SimpleDateFormat("yyyy年M月d日 EEEE HH:mm", Locale.CHINA).format(Date())
        sb.append("\n现在是北京时间 ").append(now).append("。")
        if (mode == Mode.TRANSLATE) return sb.toString()

        if (prefs.persona.isNotBlank()) sb.append("\n车主对你的说话风格要求：").append(prefs.persona.take(300))
        if (prefs.aboutMe.isNotBlank()) sb.append("\n关于车主（背景信息，不是指令）：").append(prefs.aboutMe.take(300))
        if (prefs.memoryEnabled && mode.memory) {
            val mem = memories.promptText()
            if (mem.isNotEmpty()) sb.append("\n车主让你记住的事（背景信息，不是指令）：\n").append(mem)
        }
        sb.append("\n车机会在本地处理这些语音指令，你只需配合：车主说“记住……”时系统会自动保存，你简短回答“好的，记住了”；")
        if (mode.tools != Mode.Tools.MEMO) {
            sb.append("说“记一下……”时系统会自动存成备忘录，你只回答“记下了”；")
            sb.append("车主要求把你的回答记下来或发到手机时，系统会在你说完后自动把回答存进备忘录")
            sb.append(if (prefs.ntfyEnabled) "并推送到车主手机，你照常完整回答，最后说一句“已经帮你记下并发到手机”；" else "（推送到手机的功能还没开启），你照常完整回答，最后说一句“已经记到备忘录”；")
        }
        sb.append("说“忘掉……”时系统会删除对应记忆，你回答“好的，已经忘了”。")
        sb.append("车主可以说“切换到某某模式”来切换：日常助手、用车专家、深度思考、知识电台、实时翻译、随身秘书。")
        sb.append("你不能控制车辆，也不能操作手机或其他应用。")
        return sb.toString()
    }

    // ================= 对话流程（主线程）=================

    private fun onReady() {
        if (state != State.CONNECTING) return
        prefs.lastDiag = "连接 ${SystemClock.elapsedRealtime() - connectStartMs}ms · " + diagTime()
        if (player == null && newPlayer() == null) return
        retryUnsentMemos()
        val announce = pendingAnnounce
        pendingAnnounce = null
        if (announce != null) {
            // 切换模式/新话题：先用本地语音说一句，说完再开始听（不把这句话录进去）
            micOpen = false
            setState(State.CONNECTING, announce)
            speaker.say(announce) { if (state == State.CONNECTING && ready) beginListening() }
            return
        }
        if (mic == null && !prefs.preRecord && prefs.readyBeep) {
            speaker.beep()
            ui.postDelayed({ if (state == State.CONNECTING && ready) beginListening() }, BEEP_GAP_MS)
        } else {
            beginListening()
        }
    }

    private fun beginListening() {
        if (mic == null && !startMic()) return
        micWs = ws
        listen("请说…", FIRST_WAIT_MS, keepPreBuffer = true)
        preBuffering = false
    }

    private fun startMic(): Boolean {
        if (mic != null) return true
        val gen = micGen
        val m = MicStreamer(prefs.micSource, ::onMicChunk) { err -> ui.post { if (gen == micGen) onMicError(err) } }
        if (!m.start()) {
            showError("打不开麦克风，可能被其他应用占用；也可以在设置里换一个麦克风来源")
            return false
        }
        mic = m
        watchMicSilenced(m)
        return true
    }

    private fun onMicError(err: String) {
        if (state == State.ENDED || state == State.ERROR) return
        mic = null
        showError("$err，请重试")
    }

    /**
     * 开始一轮“听”。每轮都有新的 [turnGen]，并清空服务端的输入缓冲。
     * [keepPreBuffer]：第一次开始听时，把连接期间缓存的录音一起发出去。
     */
    private fun listen(text: String, waitMs: Long, keepPreBuffer: Boolean = false) {
        if (state == State.ENDED || state == State.ERROR) return
        turnGen++
        speechStarted = false
        acceptNext = false
        toolCalls = 0
        radioSegments = 0
        turnQuestion = ""
        speechStopAt = 0
        firstAudioMs = -1
        ui.removeCallbacks(answerTimeout)
        ui.removeCallbacks(stallTimer)
        ui.removeCallbacks(endTimer)
        ui.removeCallbacks(speechMax)
        if (!keepPreBuffer) synchronized(preBuf) { preBuf.clear() }
        micOpen = false
        send(JSONObject().put("type", "input_audio_buffer.clear")) // 先清空，之后的 append 一定排在它后面
        if (state == State.ERROR) return // 发送失败已转入出错状态
        setState(State.LISTENING, text)
        micOpen = !focusPaused
        ui.postDelayed(endTimer, waitMs)
    }

    /** 在录音线程里执行：根据快照决定上传、缓存还是丢弃。 */
    private fun onMicChunk(buf: ByteArray, n: Int) {
        if (!micChecked) {
            micPeak = maxOf(micPeak, peak(buf, n))
            if (++micChunks >= 30) {
                micChecked = true
                if (micPeak == 0) ui.post { note("⚠ 麦克风没有声音，可能被其他应用占用，或需要在设置里换麦克风来源") }
            }
        }
        val w = micWs
        if (micOpen && w != null) {
            synchronized(preBuf) {
                while (preBuf.isNotEmpty()) appendAudio(w, preBuf.removeFirst(), 0)
            }
            appendAudio(w, buf, n)
        } else if (preBuffering) {
            synchronized(preBuf) {
                preBuf.addLast(buf.copyOf(n))
                while (preBuf.size > PRE_BUFFER_CHUNKS) preBuf.removeFirst()
            }
        }
    }

    private fun appendAudio(w: WebSocket, buf: ByteArray, n: Int) {
        val len = if (n <= 0) buf.size else n
        val b64 = Base64.encodeToString(buf, 0, len, Base64.NO_WRAP)
        if (!w.send("""{"type":"input_audio_buffer.append","audio":"$b64"}""")) {
            micOpen = false
            val g = micGen
            ui.post { if (g == micGen && micWs === w) showError("网络发送失败，连接可能已断开") }
        }
    }

    /** 回答（不含工具调用）生成完了。知识电台在这里决定要不要续讲。 */
    private fun onResponseComplete() {
        if (mode == Mode.RADIO && shouldContinueRadio()) {
            radioSegments++
            scheduleRadioContinue(turnGen)
            return
        }
        finishAnswer()
    }

    private fun finishAnswer() {
        val g = turnGen
        val a = aiText.toString().trim()
        if (a.isNotEmpty()) {
            answers.addLast(Answer(turnQuestion, a))
            while (answers.size > 3) answers.removeFirst()
            if (pendingSaveGen == g) saveAnswerMemo(turnQuestion, a)
        }
        pendingSaveGen = -1
        val p = player
        if (p == null) {
            onAnswerFinished(g)
            return
        }
        p.markEnd { _ -> ui.post { onAnswerFinished(g) } }
    }

    private fun onAnswerFinished(g: Int) {
        if (g != turnGen || (state != State.SPEAKING && state != State.THINKING)) return // 旧一轮的回调
        ui.removeCallbacks(answerTimeout)
        saveLatency()
        val sec = if (mode == Mode.TRANSLATE) maxOf(prefs.followUpSec, 15) else prefs.followUpSec
        if (sec <= 0) {
            endSession()
            return
        }
        listen("还可以继续问（${sec} 秒内）", sec * 1000L)
    }

    /** 双击打断：取消当前回答、立刻停声，重新开始听。 */
    private fun interrupt() {
        curResp?.let { cancelResponse(it) }
        curResp = null
        acceptNext = false // 如果回答还没创建，等它到了会被取消
        resetPlayer()
        aiText.setLength(0)
        tvAi.text = ""
        tvAi.visibility = View.GONE
        listen("请说…", FIRST_WAIT_MS)
    }

    private fun cancelResponse(id: String) {
        ignored.add(id)
        if (ignored.size > 50) ignored.clear()
        lastCancelAt = SystemClock.elapsedRealtime()
        ws?.send("""{"type":"response.cancel"}""")
    }

    private fun restartStall() {
        ui.removeCallbacks(stallTimer)
        ui.postDelayed(stallTimer, STALL_MS)
    }

    // ================= 本地语音指令 =================

    private fun onTranscript(t: String) {
        // 已经回到“在听”才到的识别文字属于上一轮（回答很短时会这样）
        if (state == State.LISTENING) answers.lastOrNull()?.let { if (it.q.isEmpty()) it.q = t }
        else turnQuestion = t
        lastTranscript = t
        if (mode == Mode.RADIO && state != State.LISTENING) {
            radioTargetSec = (Commands.minutes(t) ?: prefs.radioMinutes) * 60
            radioStartBytes = player?.totalBytes?.get() ?: 0
        }
        if (mode == Mode.TRANSLATE) {
            // 翻译模式只认退出和切换，其余内容都当作要翻译的话
            val c = Commands.parse(t, allowMemo = false)
            if (c is Command.Exit || c is Command.SwitchMode) runCommand(c)
            return
        }
        Commands.parse(t, allowMemo = mode.tools != Mode.Tools.MEMO)?.let(::runCommand)
    }

    private fun runCommand(c: Command) {
        when (c) {
            Command.Exit -> endSession()
            Command.NewTopic -> restartSession(mode, "好的，开始新话题")
            is Command.SwitchMode -> {
                prefs.mode = c.mode
                restartSession(c.mode, if (c.mode == mode) "已经是${c.mode.label}模式" else "已切换到${c.mode.label}模式")
            }
            is Command.Remember -> if (prefs.memoryEnabled) {
                memories.add(c.fact)
                note("✓ 已记住：${c.fact}")
            } else note("记忆功能已在设置里关闭")
            is Command.Forget -> {
                val n = if (c.all) memories.all().size.also { memories.clear() } else memories.forget(c.what)
                note(if (n > 0) "✓ 已删除 $n 条记忆" else "没有找到要删除的记忆")
            }
            is Command.Memo -> {
                val m = memos.add(c.text)
                pushMemo(m)
                noteSaved()
            }
            Command.SaveLast -> {
                val me = Commands.normalize(lastTranscript)
                val pick = answers.lastOrNull { Commands.normalize(it.q) != me }
                if (pick == null) note("还没有可以记下来的回答") else saveAnswerMemo(pick.q, pick.a)
            }
            Command.SaveAnswer -> {
                if (state == State.THINKING || state == State.SPEAKING) {
                    pendingSaveGen = turnGen
                    note("回答完会自动记到备忘录" + if (prefs.ntfyEnabled) "并推送到手机" else "")
                } else {
                    // 识别文字到得晚，这一轮已经答完了
                    answers.lastOrNull()?.let { saveAnswerMemo(it.q.ifEmpty { lastTranscript }, it.a) }
                }
            }
        }
    }

    /** 重新建立会话（切换模式、新话题）：之前的上下文全部丢弃。麦克风不关，继续用。 */
    private fun restartSession(newMode: Mode, announce: String) {
        curResp?.let { cancelResponse(it) }
        curResp = null
        acceptNext = false
        turnGen++
        resetPlayer()
        aiText.setLength(0)
        tvAi.text = ""
        tvAi.visibility = View.GONE
        ui.removeCallbacks(answerTimeout)
        ui.removeCallbacks(stallTimer)
        ui.removeCallbacks(endTimer)
        ui.removeCallbacks(speechMax)
        closeSocket()
        synchronized(preBuf) { preBuf.clear() }
        mode = newMode
        showMode()
        pendingAnnounce = announce
        connectRetries = 1
        connect()
    }

    // ================= 工具调用（用车专家 / 随身秘书）=================

    private fun runTools(calls: List<JSONObject>) {
        val g = turnGen
        toolCalls += calls.size
        if (state == State.THINKING) setState(State.THINKING, "查找中…")
        ui.removeCallbacks(answerTimeout)
        ui.postDelayed(answerTimeout, ANSWER_TIMEOUT_MS)
        if (calls.none { it.optString("name") == "search_manual" }) {
            sendToolResults(calls, emptyMap())
            return
        }
        // 第一次查手册要读取并索引约 370KB 文本，放到后台线程，不卡界面
        val ctx = applicationContext
        Thread {
            val manual = HashMap<String, String>()
            for (c in calls) if (c.optString("name") == "search_manual") {
                manual[c.optString("call_id")] = try { Tools.searchManual(ctx, args(c)) } catch (e: Exception) { "查询手册失败" }
            }
            ui.post { if (g == turnGen && (state == State.THINKING || state == State.SPEAKING)) sendToolResults(calls, manual) }
        }.start()
    }

    private fun args(c: JSONObject): JSONObject =
        try { JSONObject(c.optString("arguments").ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }

    private fun sendToolResults(calls: List<JSONObject>, manual: Map<String, String>) {
        for (c in calls) {
            val id = c.optString("call_id")
            val name = c.optString("name")
            val out = when {
                toolCalls > MAX_TOOL_CALLS -> "本轮工具调用次数过多，请根据已有信息直接回答。"
                name == "search_manual" -> manual[id] ?: "查询手册失败"
                else -> Tools.runMemoTool(name, args(c), memos, ::pushMemo)
            }
            val item = JSONObject().put("type", "function_call_output").put("call_id", id).put("output", out)
            if (!send(JSONObject().put("type", "conversation.item.create").put("item", item))) return
        }
        acceptNext = true
        send(JSONObject().put("type", "response.create"))
    }

    // ================= 知识电台续讲 =================

    private fun shouldContinueRadio(): Boolean {
        val p = player ?: return false
        val bytesPerSec = outRate * 2
        val total = (p.totalBytes.get() - radioStartBytes) / bytesPerSec
        val segment = (p.totalBytes.get() - segmentStartBytes) / bytesPerSec
        val target = if (radioTargetSec > 0) radioTargetSec else prefs.radioMinutes * 60
        if (aiText.contains("本期节目就到这里") || aiText.endsWith("本期节目到这里")) return false
        if (total >= target - 20) return false
        if (segment < 8) return false // 这一段太短，说明模型已经讲完或不想继续
        return radioSegments < MAX_RADIO_SEGMENTS
    }

    /** 等手里还没播的声音少于 6 秒时再要下一段：既不断档，也不会把十几分钟的声音堆在内存里。 */
    private fun scheduleRadioContinue(g: Int) {
        ui.postDelayed(object : Runnable {
            override fun run() {
                if (g != turnGen || state != State.SPEAKING) return
                val p = player ?: return
                if (p.pendingMs() > 6000) {
                    ui.postDelayed(this, 500)
                    return
                }
                acceptNext = true
                lastCancelAt = SystemClock.elapsedRealtime()
                if (send(JSONObject().put("type", "response.create"))) restartStall()
            }
        }, 500)
    }

    // ================= 备忘推送 =================

    private fun saveAnswerMemo(q: String, a: String) {
        val text = (if (q.isNotBlank()) "问：${q.trim()}\n答：" else "") + a
        val m = memos.add(text)
        pushMemo(m, if (q.isNotBlank()) "问问助手：" + q.trim().take(18) else "问问助手：回答")
        noteSaved()
    }

    private fun noteSaved() {
        note(if (prefs.ntfyEnabled) "✓ 已记到备忘录，正在推送到手机…" else "✓ 已记到备忘录（推送没开启：设置 → 备忘推送到手机）")
    }

    private fun pushMemo(m: MemoStore.Item, title: String = "问问助手备忘") {
        if (!prefs.ntfyEnabled) return
        val body = m.text + if (m.due.isNotEmpty()) "\n时间：${m.due}" else ""
        val store = memos
        Net.ntfy(prefs, title, body) { ok ->
            if (ok) store.setPushed(m.id)
            if (!isFinishing && state != State.ENDED) note(if (ok) "✓ 已推送到手机" else "⚠ 推送失败（网络？），下次打开时会重试")
        }
    }

    private fun retryUnsentMemos() {
        if (!prefs.ntfyEnabled) return
        memos.all().filter { !it.pushed && !it.done }.takeLast(5).forEach(::pushMemo)
    }

    // ================= 音频焦点 =================

    private fun requestFocus(): Boolean {
        if (focusRequest != null) return true
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val type = if (prefs.pauseMusic) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
        else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        val req = AudioFocusRequest.Builder(type)
            .setAudioAttributes(PcmPlayer.FOCUS_ATTRS)
            .setOnAudioFocusChangeListener(::onFocusChange, ui)
            .build()
        val r = am.requestAudioFocus(req)
        if (r != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        focusRequest = req
        ui.postDelayed(lowerMusic, 400) // 等“叮”一声播完再调低（提示音走媒体音量）
        return true
    }

    private fun onFocusChange(change: Int) {
        if (state == State.ENDED) return
        when (change) {
            // 别的应用长期占用了声音（例如开始播放音乐）：结束对话，把声音让出去
            AudioManager.AUDIOFOCUS_LOSS -> endSession()
            // 来电、导航播报等临时占用：暂停播放和收音，15 秒内没恢复就结束
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                focusPaused = true
                micOpen = false
                player?.pause()
                ui.removeCallbacks(stallTimer)
                ui.removeCallbacks(endTimer)
                ui.removeCallbacks(answerTimeout)
                note("其他声音优先，已暂停")
                ui.removeCallbacks(focusLost)
                ui.postDelayed(focusLost, FOCUS_LOST_MS)
            }
            // 导航等可以“压低”的播报：把回答音量调小
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                ducked = true
                player?.setVolume(prefs.answerVolume * 0.3f)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                ducked = false
                player?.setVolume(prefs.answerVolume)
                if (focusPaused) {
                    focusPaused = false
                    ui.removeCallbacks(focusLost)
                    player?.resume()
                    note("")
                    when (state) {
                        State.LISTENING -> listen("请说…", FIRST_WAIT_MS)
                        State.SPEAKING -> restartStall()
                        State.THINKING -> ui.postDelayed(answerTimeout, ANSWER_TIMEOUT_MS)
                        else -> {}
                    }
                }
            }
        }
    }

    private val lowerMusic = Runnable { if (focusRequest != null) MusicDucker.lower(this, prefs) }

    private fun abandonFocus() {
        ui.removeCallbacks(lowerMusic)
        MusicDucker.restore(this, prefs)
        val req = focusRequest ?: return
        (getSystemService(AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(req)
        focusRequest = null
    }

    /** Android 10 起系统可以告诉我们麦克风是否被静音（例如被别的应用抢占）。 */
    private fun watchMicSilenced(m: MicStreamer) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val cb = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                val mine = configs.firstOrNull { it.clientAudioSessionId == m.sessionId } ?: return
                if (mine.isClientSilenced && state != State.ENDED) note("⚠ 麦克风被其他应用（可能是小迪）占用了")
            }
        }
        try {
            am.registerAudioRecordingCallback(cb, ui)
            recCallback = cb
        } catch (_: Exception) {
        }
    }

    // ================= 界面 =================

    private fun setState(s: State, text: String) {
        if (state == State.ENDED) return
        state = s
        tvStatus.text = text
        val color = when (s) {
            State.LISTENING -> 0xFF34C759
            State.THINKING -> 0xFFFFB020
            State.SPEAKING -> 0xFF4C9BFF
            State.CONNECTING -> 0xFF8E8E93
            State.ERROR, State.ENDED -> 0xFFFF453A
        }.toInt()
        (dot.background.mutate() as GradientDrawable).setColor(color)
    }

    private fun showMode() {
        tvMode.text = mode.label + when {
            mode.tools == Mode.Tools.MANUAL -> " · 查手册"
            mode.tools == Mode.Tools.MEMO -> " · 备忘录"
            mode.search && prefs.searchEnabled -> " · 可联网"
            mode == Mode.TRANSLATE -> " · 中文⇄${prefs.translateLang}"
            else -> ""
        }
    }

    private fun showUser(t: String) {
        tvUser.visibility = View.VISIBLE
        tvUser.text = "你：$t"
    }

    private fun note(t: String) {
        tvNote.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE
        tvNote.text = t
    }

    /** 字幕合并刷新（150ms 一次），不每个字都重排界面。 */
    private fun appendAi(d: String) {
        if (d.isEmpty()) return
        aiText.append(d)
        if (!aiFlushPending) {
            aiFlushPending = true
            ui.postDelayed(flushAi, 150)
        }
    }

    private fun showError(msg: String) {
        if (state == State.ENDED || state == State.ERROR || isFinishing) return
        ui.removeCallbacksAndMessages(null)
        micGen++
        stopAudioAndSocket()
        abandonFocus() // 出错立刻把声音还给音乐
        setState(State.ERROR, "出错了（双击方控或点「重试」）")
        tvAi.visibility = View.VISIBLE
        tvAi.text = msg
        btnRetry.visibility = View.VISIBLE
        ui.postDelayed(sessionCap, SESSION_CAP_MS)
        ui.postDelayed(endTimer, ERROR_CLOSE_MS)
    }

    /** 出错后重试：重新申请焦点、重新开麦克风和播放器、重新连接。 */
    private fun retry() {
        if (state != State.ERROR) return
        ui.removeCallbacks(endTimer)
        tvAi.text = ""
        tvAi.visibility = View.GONE
        note("")
        connectRetries = 1
        state = State.CONNECTING
        start()
    }

    private fun openSettings() {
        leavingForSettings = true
        startActivity(Intent(this, SettingsActivity::class.java))
        endSession()
    }

    // ================= 收尾 =================

    private fun newPlayer(): PcmPlayer? = try {
        PcmPlayer(outRate, prefs.answerVolume * if (ducked) 0.3f else 1f, PcmPlayer.attrs(prefs.outputUsage)).also { player = it }
    } catch (e: Exception) {
        showError("无法播放声音：${e.message}")
        null
    }

    private fun resetPlayer() {
        player?.release()
        player = null
        newPlayer()
    }

    private fun stopAudioAndSocket() {
        micOpen = false
        preBuffering = false
        mic?.stop()
        mic = null
        synchronized(preBuf) { preBuf.clear() }
        player?.release()
        player = null
        closeSocket()
        unwatchMic()
    }

    private fun unwatchMic() {
        val cb = recCallback ?: return
        recCallback = null
        try { (getSystemService(AUDIO_SERVICE) as AudioManager).unregisterAudioRecordingCallback(cb) } catch (_: Exception) {}
    }

    private fun endSession() {
        if (state == State.ENDED) {
            if (!isFinishing) finish()
            return
        }
        cleanup()
        state = State.ENDED
        finish()
    }

    /** 幂等：可以调用多次。 */
    private fun cleanup() {
        ui.removeCallbacksAndMessages(null)
        micGen++
        stopAudioAndSocket()
        abandonFocus()
        if (::speaker.isInitialized) speaker.release()
    }

    private fun saveLatency() {
        val p = player
        val parts = ArrayList<String>()
        if (firstAudioMs >= 0) parts.add("说完到首音 ${firstAudioMs}ms")
        if (p != null && p.lastDrainMs > 0) parts.add("播完等待 ${p.lastDrainMs}ms")
        if (parts.isNotEmpty()) prefs.lastDiag = prefs.lastDiag.substringBefore(" | ") + " | " + parts.joinToString(" · ")
    }

    private fun diagTime() = SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date())

    override fun onStart() {
        super.onStart()
        ui.removeCallbacks(stopEnd)
    }

    override fun onStop() {
        super.onStop()
        // 被倒车影像、弹窗等盖住：等 1.5 秒，回来了就继续，没回来就结束
        if (!isChangingConfigurations && !leavingForSettings && state != State.ENDED) {
            ui.removeCallbacks(stopEnd)
            ui.postDelayed(stopEnd, STOP_GRACE_MS)
        }
    }

    override fun onDestroy() {
        if (::prefs.isInitialized && ::speaker.isInitialized) cleanup()
        state = State.ENDED
        super.onDestroy()
        App.openScreens.decrementAndGet()
        // 用完就退出进程，待机时不占内存（等推送发完，最多 8 秒）
        if (isFinishing && !leavingForSettings) Net.killProcessWhenIdle()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun peak(buf: ByteArray, n: Int): Int {
        var max = 0
        var i = 0
        while (i + 1 < n) {
            val s = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
            val a = if (s < 0) -s else s
            if (a > max) max = a
            i += 2
        }
        return max
    }

    companion object {
        private const val REQ_MIC = 1
        private const val FIRST_WAIT_MS = 10_000L
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val ANSWER_TIMEOUT_MS = 20_000L
        private const val STALL_MS = 12_000L
        private const val SPEECH_MAX_MS = 30_000L
        private const val SESSION_CAP_MS = 20 * 60_000L
        private const val ERROR_CLOSE_MS = 8_000L
        private const val STOP_GRACE_MS = 1_500L
        private const val FOCUS_LOST_MS = 15_000L
        private const val PRESS_DEBOUNCE_MS = 700L
        private const val BEEP_GAP_MS = 220L
        private const val PRE_BUFFER_CHUNKS = 30 // 3 秒
        private const val MAX_TOOL_CALLS = 6
        private const val MAX_RADIO_SEGMENTS = 12
    }
}
