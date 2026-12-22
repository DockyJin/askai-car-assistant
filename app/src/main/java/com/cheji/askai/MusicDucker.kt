package com.cheji.askai

import android.content.Context
import android.media.AudioManager
import kotlin.math.roundToInt

/**
 * 车机自带的“导航时压低音乐”幅度是固定的。想压得更低时，对话期间把媒体音量临时调到原来的 N%，
 * 对话结束再调回去。原音量存在设置里：就算进程被杀，下次打开也会先恢复。
 * 对话中车主自己拧了音量，就不再改回去（尊重车主的操作）。
 */
object MusicDucker {
    fun lower(
        ctx: Context, prefs: Prefs,
        pct: Int = prefs.extraDuck, pause: Boolean = prefs.pauseMusic, channel: Int = prefs.outputUsage,
    ) {
        restore(ctx, prefs) // 上次异常退出没来得及恢复
        if (pct <= 0 || pct >= 100 || pause || channel != PcmPlayer.BYD_NAVI) return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (cur <= 1) return
        val target = (cur * pct / 100f).roundToInt().coerceIn(1, cur - 1)
        prefs.duckSaved = cur
        prefs.duckSet = target
        try {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        } catch (_: Exception) {
            prefs.duckSaved = -1
        }
    }

    fun restore(ctx: Context, prefs: Prefs) {
        val orig = prefs.duckSaved
        if (orig < 0) return
        prefs.duckSaved = -1
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.getStreamVolume(AudioManager.STREAM_MUSIC) != prefs.duckSet) return
        try { am.setStreamVolume(AudioManager.STREAM_MUSIC, orig, 0) } catch (_: Exception) {}
    }
}
