package com.budspov

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

class WireTest {
    private val key = Wire.newKey()

    private fun <T> server(serverKey: ByteArray = key, block: (Int, List<Command>) -> T): T {
        val ran = CopyOnWriteArrayList<Command>()
        return Wire.listen(0).use { s ->
            Thread {
                while (!s.isClosed) runCatching { Wire.serve(s.accept(), serverKey) { ran += it; "ok $it 中文" } }
            }.start()
            block(s.localPort, ran)
        }
    }

    @Test fun everyCommandGoesThrough() = server { port, ran ->
        Command.entries.forEach { assertEquals("ok $it 中文", Wire.call(key, it, port)) }
        assertEquals(Command.entries, ran.toList())
    }

    @Test fun wrongKeyNeverRuns() = server { port, ran ->
        assertThrows(IOException::class.java) { Wire.call(Wire.newKey(), Command.UNLOCK, port) }
        assertTrue(ran.isEmpty())
    }

    @Test fun garbageDoesNotRunOrStopTheServer() = server { port, ran ->
        Socket("127.0.0.1", port).use {
            it.getOutputStream().write(ByteArray(64) { 1 })
            // 被拒絕時連線會直接切斷，可能是正常結束或 reset；無論如何都只收到開頭的 16 位元組
            val got = runCatching { it.getInputStream().readBytes().size }.getOrDefault(0)
            assertTrue(got <= 16)
        }
        assertTrue(ran.isEmpty())
        assertEquals("ok PING 中文", Wire.call(key, Command.PING, port))
    }

    @Test fun fakeHelperIsRejected() = Wire.listen(0).use { s ->
        Thread {
            runCatching {
                s.accept().use { c ->
                    val out = java.io.DataOutputStream(c.getOutputStream())
                    out.write(ByteArray(16)); out.flush()
                    c.getInputStream().readNBytes(16 + 1 + 32)
                    out.write(ByteArray(32)); out.writeUTF("exit=0"); out.flush()
                }
            }
        }.start()
        assertThrows(SecurityException::class.java) { Wire.call(key, Command.UNLOCK, s.localPort) }
        Unit
    }

    @Test fun keyIsHexOnly() {
        assertTrue(Wire.unhex(Wire.hex(key)).contentEquals(key))
        assertThrows(IllegalArgumentException::class.java) { Wire.unhex("zz") }
    }

    @Test fun startCommandRejectsOddPaths() {
        val ok = Helper.startCommand("/data/app/~~a_b==/com.x-1==/base.apk", key)
        assertTrue(ok.contains("setsid"))
        assertTrue("重新安裝後要先結束舊的小程式", ok.startsWith("kill \$(pidof budspov_helper) 2>/dev/null; sleep "))
        assertFalse(ok.substringAfter("setsid").contains(Wire.hex(key)))
        assertThrows(IllegalArgumentException::class.java) { Helper.startCommand("/a b;rm", key) }
    }
}
