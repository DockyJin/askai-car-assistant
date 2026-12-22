package com.cheji.askai

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * 边收边播服务端返回的 PCM（24kHz 单声道 16bit）。
 * 网络/主线程只往队列里放数据；写入、等待播完、释放都在播放线程里做，播放线程是 AudioTrack 唯一的释放者。
 * 打断时 release() 立刻暂停出声，旧播放器的“播完”回调不会再触发。
 */
class PcmPlayer(private val sampleRate: Int, volume: Float, private val attrs: AudioAttributes) {

    private val queue = LinkedBlockingQueue<Any>()
    @Volatile private var alive = true
    private val track: AudioTrack
    /** 已经成功写进 AudioTrack 的帧数（只在播放线程里改）。 */
    @Volatile private var framesWritten = 0L
    /** 还在队列里没写进去的字节数。 */
    private val queuedBytes = AtomicLong(0)
    /** 收到过的全部声音字节数（用来估算知识电台讲了多久）。 */
    val totalBytes = AtomicLong(0)
    @Volatile var lastDrainMs = 0L
        private set

    init {
        val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(min, sampleRate)) // 约 0.5 秒缓冲
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            throw IllegalStateException("AudioTrack 初始化失败")
        }
        track.setVolume(volume)
        track.play()
        Thread(::loop, "pcm-player").start()
    }

    fun write(pcm: ByteArray) {
        if (!alive) return
        queuedBytes.addAndGet(pcm.size.toLong())
        totalBytes.addAndGet(pcm.size.toLong())
        queue.offer(pcm)
    }

    /** 当前已排队的声音全部播完后回调（在播放线程里）；[ok] 为 false 表示等待超时。 */
    fun markEnd(onPlayed: (ok: Boolean) -> Unit) {
        if (alive) queue.offer(EndMarker(onPlayed))
    }

    /** 还没播出来的声音有多少毫秒。 */
    fun pendingMs(): Long {
        val frames = queuedBytes.get() / 2 + (framesWritten - head()).coerceAtLeast(0)
        return frames * 1000 / sampleRate
    }

    fun setVolume(v: Float) {
        if (alive) try { track.setVolume(v) } catch (_: Exception) {}
    }

    fun pause() {
        if (alive) try { track.pause() } catch (_: Exception) {}
    }

    fun resume() {
        if (alive) try { track.play() } catch (_: Exception) {}
    }

    fun release() {
        if (!alive) return
        alive = false
        try { track.pause() } catch (_: Exception) {} // 立刻停止出声
        queue.clear()
        queue.offer(Unit) // 唤醒播放线程让它退出并释放
    }

    private fun loop() {
        try {
            while (alive) {
                val item = queue.take()
                if (!alive) break
                when (item) {
                    is ByteArray -> {
                        queuedBytes.addAndGet(-item.size.toLong())
                        writeFully(item)
                    }
                    is EndMarker -> {
                        writeFully(ByteArray(sampleRate / 5 * 2)) // 补 0.2 秒静音，推着最后一点声音播出来
                        val ok = waitDrained()
                        if (alive) item.onPlayed(ok)
                    }
                }
            }
        } catch (_: InterruptedException) {
        } catch (_: Exception) {
        } finally {
            try {
                track.pause()
                track.flush()
                track.stop()
            } catch (_: Exception) {
            }
            track.release()
        }
    }

    private fun writeFully(data: ByteArray) {
        var off = 0
        while (alive && off < data.size) {
            // 非阻塞写：缓冲满时返回 0，稍等再写；这样打断/暂停时线程一定能退出
            val n = track.write(data, off, data.size - off, AudioTrack.WRITE_NON_BLOCKING)
            if (n < 0) { // 出错：丢掉这一块，避免死循环
                break
            }
            if (n == 0) {
                Thread.sleep(10)
                continue
            }
            off += n
            framesWritten += n / 2
        }
    }

    /** 等 AudioTrack 把已写入的声音播完。用单调时钟，最多等“剩余时长 + 1.5 秒”。 */
    private fun waitDrained(): Boolean {
        val start = SystemClock.elapsedRealtime()
        val remainMs = (framesWritten - head()).coerceAtLeast(0) * 1000 / sampleRate
        val deadline = start + remainMs + 1500
        var ok = true
        while (alive && head() < framesWritten) {
            if (SystemClock.elapsedRealtime() > deadline) {
                ok = false
                break
            }
            Thread.sleep(40)
        }
        lastDrainMs = SystemClock.elapsedRealtime() - start
        return ok
    }

    private fun head(): Long = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL

    private class EndMarker(val onPlayed: (Boolean) -> Unit)

    companion object {
        /**
         * 比亚迪 DiLink 3.0 自己加的内容类型 CONTENT_TYPE_NAVI = 6：和 USAGE_MEDIA 一起用时，
         * 车机会把声音放进它的 STREAM_NAVI（导航音量条），比亚迪自带的导航播报就是这样播的。
         * 标准的 USAGE_ASSISTANCE_NAVIGATION_GUIDANCE 在这台车上仍然算“音乐”流，没用。
         */
        const val BYD_NAVI = 1006
        private const val CONTENT_TYPE_BYD_NAVI = 6

        fun attrs(channel: Int): AudioAttributes = if (channel == BYD_NAVI)
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(CONTENT_TYPE_BYD_NAVI).build()
        else AudioAttributes.Builder().setUsage(channel).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

        /**
         * 申请声音焦点固定用“媒体”类型：比亚迪只放行媒体流的“长期/暂时独占”请求，
         * “请别人压低”的请求和导航流的请求都会被它悄悄丢掉。
         */
        val FOCUS_ATTRS: AudioAttributes = attrs(AudioAttributes.USAGE_MEDIA)

        val USAGES = listOf(
            BYD_NAVI to "比亚迪导航通道（默认，和车机导航播报一样；音量跟导航音量）",
            AudioAttributes.USAGE_MEDIA to "媒体通道（音量跟媒体音量；比亚迪不会压低音乐）",
        )
    }
}
