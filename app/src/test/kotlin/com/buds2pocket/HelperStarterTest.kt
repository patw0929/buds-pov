package com.buds2pocket

import com.buds2pocket.HelperStarter.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HelperStarterTest {
    /** 假的手機：[running] 是目前小程式的版本，null 代表沒有在執行。 */
    private class Phone(var running: Int?, val port: Int? = 5555, val adbWorks: Boolean = true, val starts: Boolean = true) {
        val log = mutableListOf<String>()
        val starter = HelperStarter(
            call = { c ->
                val v = running ?: throw IOException("refused")
                if (c == Command.EXIT) { log += "exit"; running = null }
                "v=$v pid=1 up=0s"
            },
            findPort = { log += "find"; port },
            shell = { _, start ->
                if (!adbWorks) throw IOException("not paired")
                log += if (start) "start" else "check"
                if (start && starts) running = Helper.VERSION
            },
            sleep = {},
        )
    }

    private val old = Helper.VERSION - 1

    @Test fun runningHelperIsUsedWithoutWifi() {
        val p = Phone(Helper.VERSION)
        assertEquals(Outcome.RUNNING, p.starter.ensure(paired = false, adbOn = false))
        assertEquals(emptyList<String>(), p.log)
        assertTrue(p.starter.wasRunning)
    }

    @Test fun startsAfterReboot() {
        val p = Phone(null)
        assertEquals(Outcome.RUNNING, p.starter.ensure(paired = true, adbOn = true))
        assertEquals(listOf("find", "start"), p.log)
        assertFalse(p.starter.wasRunning)
    }

    @Test fun saysWhatIsMissing() {
        assertEquals(Outcome.NOT_PAIRED, Phone(null).starter.ensure(paired = false, adbOn = true))
        assertEquals(Outcome.ADB_OFF, Phone(null).starter.ensure(paired = true, adbOn = false))
        assertEquals(Outcome.NO_PORT, Phone(null, port = null).starter.ensure(paired = true, adbOn = true))
        assertEquals(Outcome.ADB_FAILED, Phone(null, adbWorks = false).starter.ensure(paired = true, adbOn = true))
        assertEquals(Outcome.NO_START, Phone(null, starts = false).starter.ensure(paired = true, adbOn = true))
    }

    @Test fun oldHelperIsReplaced() {
        val p = Phone(old)
        assertEquals(Outcome.RUNNING, p.starter.ensure(paired = true, adbOn = true))
        assertEquals(listOf("find", "check", "exit", "start"), p.log)
        assertEquals(Helper.VERSION, p.running)
    }

    @Test fun oldHelperIsKeptWhenItCannotBeReplaced() {
        for (p in listOf(Phone(old), Phone(old, port = null), Phone(old, adbWorks = false))) {
            assertEquals(Outcome.RUNNING, p.starter.ensure(paired = true, adbOn = p.port == null || !p.adbWorks))
            assertEquals(old, p.running)
        }
    }
}
