package com.cheji.askai

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord

/**
 * 16kHz 单声道 16bit 录音，每 100ms 回调一次（在录音线程里）。
 * 录音线程是 AudioRecord 唯一的所有者：stop() 只发信号，真正的 stop/release 在录音线程里做。
 */
@SuppressLint("MissingPermission")
class MicStreamer(
    private val source: Int,
    private val onChunk: (ByteArray, Int) -> Unit,
    /** 录音出错（read 返回负数等）时回调，在录音线程里。 */
    private val onError: (String) -> Unit,
) {
    @Volatile private var running = false
    @Volatile var sessionId = 0
        private set

    fun start(): Boolean {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val record = try {
            AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK * 4))
        } catch (_: Exception) {
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }
        try {
            record.startRecording()
        } catch (_: Exception) {
            record.release()
            return false
        }
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            record.release()
            return false
        }
        sessionId = record.audioSessionId
        running = true
        Thread({ loop(record) }, "mic").start()
        return true
    }

    fun stop() {
        running = false
    }

    private fun loop(record: AudioRecord) {
        val buf = ByteArray(CHUNK)
        try {
            while (running) {
                val n = record.read(buf, 0, buf.size)
                if (!running) break
                if (n > 0) onChunk(buf, n)
                else if (n < 0) {
                    onError("麦克风读取出错（$n）")
                    break
                }
            }
        } catch (e: Exception) {
            if (running) onError("麦克风出错：${e.javaClass.simpleName}")
        } finally {
            running = false
            try { record.stop() } catch (_: Exception) {}
            record.release()
        }
    }

    companion object {
        const val RATE = 16000
        const val CHUNK = 3200 // 100ms
    }
}
