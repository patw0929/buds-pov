package com.budspov

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/**
 * 循環播放無聲音訊，讓耳機維持在播放狀態。真機上看過播放一停，頭部資料也同時停止。
 * 不要求音訊焦點，所以會和使用者的音樂混音，不會打斷它。
 */
class SilentAudio {
    private var track: AudioTrack? = null
    val playing get() = track != null

    fun start() {
        if (track != null) return
        var t: AudioTrack? = null
        try {
            t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(RATE * FRAME_BYTES)
                .build()
            val silence = ByteArray(RATE * FRAME_BYTES) // 1 秒，全部是 0
            check(t.write(silence, 0, silence.size) == silence.size) { "write failed" }
            check(t.setLoopPoints(0, RATE, -1) == AudioTrack.SUCCESS) { "loop failed" }
            t.play()
            track = t
            Trace.i("silent audio: on")
        } catch (e: RuntimeException) { // 只是輔助功能，失敗也不能影響其他部分
            t?.release()
            Trace.w("silent audio failed", e)
        }
    }

    /** 重新開始播放。先播新的再停舊的，中間不會斷；新的播不了就留著舊的。 */
    fun restart() {
        val old = track
        track = null
        start()
        if (track == null) {
            track = old
        } else if (old != null) {
            runCatching { old.stop() }
            old.release()
        }
    }

    fun stop() {
        val t = track ?: return
        track = null
        runCatching { t.stop() }
        t.release()
        Trace.i("silent audio: off")
    }

    private companion object {
        const val RATE = 48_000
        const val FRAME_BYTES = 4
    }
}
