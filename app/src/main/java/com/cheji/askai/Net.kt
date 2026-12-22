package com.cheji.askai

import android.os.Handler
import android.os.Looper
import android.os.Process
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object Net {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }

    /** 还没发完的推送数；退出进程前会等它们（最多 8 秒）。 */
    private val pending = AtomicInteger(0)
    private val main = Handler(Looper.getMainLooper())

    /**
     * 通过 ntfy 推送一条通知到手机。用 JSON 方式发布，中文标题不受 HTTP 头的限制。
     * [done] 在主线程回调，参数为是否成功。
     */
    fun ntfy(prefs: Prefs, title: String, message: String, done: (Boolean) -> Unit = {}) {
        if (Endpoint.checkNtfy(prefs.ntfyServer) != null || Endpoint.checkTopic(prefs.ntfyTopic) != null) {
            done(false)
            return
        }
        val body = JSONObject()
            .put("topic", prefs.ntfyTopic)
            .put("title", title)
            .put("message", message.take(3000))
            .put("tags", JSONArray().put("memo"))
            .toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder().url(prefs.ntfyServer + "/").post(body).build()
        pending.incrementAndGet()
        client.newBuilder().readTimeout(8, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()
            .newCall(req).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = finish(false)
                override fun onResponse(call: Call, response: Response) {
                    val ok = response.isSuccessful
                    response.close()
                    finish(ok)
                }

                private fun finish(ok: Boolean) {
                    main.post { done(ok) }
                    pending.decrementAndGet()
                }
            })
    }

    fun randomTopic(): String {
        val abc = "abcdefghijkmnpqrstuvwxyz23456789"
        val r = SecureRandom()
        return "askai-" + (1..22).map { abc[r.nextInt(abc.length)] }.joinToString("")
    }

    /** 等推送发完（最多 8 秒，ntfy.sh 在海外，实测一次 2～5 秒）再结束进程，保证待机时内存为 0。 */
    fun killProcessWhenIdle() {
        Thread {
            val deadline = System.nanoTime() + 8_000_000_000L
            while (pending.get() > 0 && System.nanoTime() < deadline) Thread.sleep(50)
            Thread.sleep(150)
            if (App.openScreens.get() == 0) Process.killProcess(Process.myPid())
        }.start()
    }
}
