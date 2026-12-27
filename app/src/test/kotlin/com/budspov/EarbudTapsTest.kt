package com.budspov

import android.view.KeyEvent.ACTION_DOWN
import android.view.KeyEvent.ACTION_UP
import android.view.KeyEvent.KEYCODE_MEDIA_NEXT
import android.view.KeyEvent.KEYCODE_MEDIA_PAUSE
import android.view.KeyEvent.KEYCODE_MEDIA_PLAY
import org.junit.Assert.assertEquals
import org.junit.Test

class EarbudTapsTest {
    private fun count(vararg events: Triple<Int, Int, Int>) = TapKeys().let { k -> events.count { k.single(it.first, it.second, it.third) } }
    private fun down(key: Int, repeat: Int = 0) = Triple(key, ACTION_DOWN, repeat)
    private fun up(key: Int) = Triple(key, ACTION_UP, 0)

    @Test
    fun eachTapCountsOnce() {
        val (pause, play) = KEYCODE_MEDIA_PAUSE to KEYCODE_MEDIA_PLAY
        assertEquals(3, count(down(pause), up(pause), down(play), up(play), down(pause), up(pause)))
        assertEquals("只收到放開", 1, count(up(pause)))
        assertEquals("只收到按下", 2, count(down(pause), down(play), up(play)))
        assertEquals("按住", 1, count(down(pause), down(pause, 1), down(pause, 2), up(pause)))
    }

    @Test
    fun doubleTapsAreIgnored() = assertEquals(0, count(down(KEYCODE_MEDIA_NEXT), up(KEYCODE_MEDIA_NEXT), up(KEYCODE_MEDIA_NEXT)))

    private fun started(w: PlaybackWatch, vararg counts: Int): Boolean {
        counts.forEach(w::changed)
        return w.started()
    }

    @Test
    fun noticesOnlyOtherPlayers() {
        val w = PlaybackWatch(2)
        assertEquals("音樂開始", true, started(w, 3))
        assertEquals("我們重播：先開新的再關舊的", false, started(w, 4, 3))
        assertEquals("音樂暫停", false, started(w, 2))
        assertEquals("音樂繼續", true, started(w, 3))
        assertEquals("很快地停了又播", true, started(w, 2, 3))
        assertEquals("沒有變化", false, started(w, 3))
    }
}
