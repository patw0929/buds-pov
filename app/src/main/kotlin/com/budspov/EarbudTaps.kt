package com.budspov

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.view.KeyEvent

/**
 * 從媒體按鍵認出「點一下耳機」。耳機點一下送的是播放或暫停（輪流），點兩下是下一首。
 * 真機看過只收到放開、沒收到按下的情況，所以兩種都算，同一次點按只算一次。
 */
class TapKeys {
    private var down: Int? = null

    /** 這個按鍵事件是不是新的「點一下」。 */
    fun single(key: Int, action: Int, repeat: Int): Boolean {
        val fresh = when (action) {
            KeyEvent.ACTION_DOWN -> repeat == 0
            KeyEvent.ACTION_UP -> down != key
            else -> return false
        }
        down = key.takeIf { action == KeyEvent.ACTION_DOWN }
        return fresh && key in SINGLE
    }

    private companion object {
        val SINGLE = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK,
        )
    }
}

/**
 * 從「正在播放的數量」看出有沒有別的 App 開始播放。
 * 我們重播時先開新的再關舊的，數量不會低於原本，所以不會把自己當成別人。
 */
class PlaybackWatch(private var count: Int) {
    private var low = count

    fun changed(count: Int) {
        this.count = count
        low = minOf(low, count)
    }

    /** 數量穩定後呼叫一次：這段時間有沒有新的播放。 */
    fun started(): Boolean = (count > low).also { low = count }
}

/**
 * 跟隨時接收耳機的點按。系統把按鍵交給最近開始播放的 App，所以要另外播放一段無聲音訊；不要求音訊焦點，音樂不會停。
 * 跟隨途中別的 App 才開始播放時，按鍵會被它拿走（真機遇過），所以要重播一次拿回來。
 * 停止時整個釋放，按鍵才會還給音樂 App。都在主執行緒呼叫。
 */
class EarbudTaps(private val context: Context, private val handler: Handler, private val onTap: () -> Unit) {
    private var session: MediaSession? = null
    private val audio = SilentAudio()
    private val manager = context.getSystemService(AudioManager::class.java)
    private var watch: PlaybackWatch? = null

    private val retake = Runnable {
        if (session != null && watch?.started() == true) {
            Trace.i("earbud taps: another player started, take the keys back")
            audio.restart()
        }
    }

    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            watch?.changed(configs.size)
            handler.removeCallbacks(retake)
            handler.postDelayed(retake, SETTLE_MS)
        }
    }

    fun start() {
        if (session != null) return
        val keys = TapKeys()
        session = MediaSession(context, "budspov").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(intent: Intent): Boolean {
                    val e = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
                    if (keys.single(e.keyCode, e.action, e.repeatCount)) onTap()
                    return true
                }
            }, handler)
            setPlaybackState(
                PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f)
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE).build()
            )
            isActive = true
        }
        audio.start()
        watch = PlaybackWatch(manager.activePlaybackConfigurations.size)
        manager.registerAudioPlaybackCallback(playback, handler)
        Trace.i("earbud taps: on")
    }

    fun stop() {
        val s = session ?: return
        session = null
        manager.unregisterAudioPlaybackCallback(playback)
        handler.removeCallbacks(retake)
        watch = null
        audio.stop()
        s.release()
        Trace.i("earbud taps: off")
    }

    private companion object { const val SETTLE_MS = 250L }
}
