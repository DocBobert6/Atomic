package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Alpha.28 (audit S5): the battery-save write — what is written,
 *  and that every failure is logged, never swallowed silently. The
 *  log is a recording lambda passed to writeBatterySaveData, never
 *  android.util.Log: the test must compile against the real Android
 *  Log in CI, which has no recording API (the first version of this
 *  test read a pure-test stub's `warnings` list and failed CI's
 *  test compile — see BUILD-LOG.md). */
class BatterySaveWriteTest {
    private val logged = mutableListOf<Pair<String, Throwable?>>()

    private fun write(
        saveRamSize: Int = 512,
        readSaveRam: (ByteArray) -> Boolean = { true },
        writeSaveRam: (ByteArray) -> Unit = {},
        rtcSize: Int = 0,
        readRtc: (ByteArray) -> Boolean = { true },
        writeRtc: (ByteArray) -> Unit = {},
    ) = writeBatterySaveData(
        saveRamSize, readSaveRam, writeSaveRam, rtcSize, readRtc, writeRtc,
        logWarning = { msg, tr -> logged.add(msg to tr) },
    )

    @Test fun `writes save RAM and RTC on success`() {
        var saved: ByteArray? = null
        var rtc: ByteArray? = null
        write(writeSaveRam = { saved = it }, rtcSize = 16, writeRtc = { rtc = it })
        assertNotNull(saved)
        assertEquals(512, saved!!.size)
        assertNotNull(rtc)
        assertEquals(16, rtc!!.size)
        assertTrue(logged.isEmpty())
    }

    @Test fun `a failed save-RAM read logs and skips that write`() {
        var saved: ByteArray? = null
        write(readSaveRam = { false }, writeSaveRam = { saved = it })
        assertNull(saved)
        assertEquals(1, logged.size)
        assertTrue(logged[0].first.contains("save RAM"))
    }

    @Test fun `a failed save-RAM write logs`() {
        write(writeSaveRam = { throw IllegalStateException("disk full") })
        assertEquals(1, logged.size)
        assertTrue(logged[0].first.contains("save RAM"))
        assertNotNull(logged[0].second)
    }

    @Test fun `a failed RTC write logs`() {
        write(rtcSize = 16, writeRtc = { throw IllegalStateException("disk full") })
        assertEquals(1, logged.size)
        assertTrue(logged[0].first.contains("RTC"))
        assertNotNull(logged[0].second)
    }

    @Test fun `a failed RTC read logs and the save-RAM write still happens`() {
        var saved: ByteArray? = null
        write(readRtc = { false }, rtcSize = 16, writeSaveRam = { saved = it })
        assertNotNull(saved)
        assertEquals(1, logged.size)
        assertTrue(logged[0].first.contains("RTC"))
    }

    @Test fun `zero sizes write nothing and log nothing`() {
        var written = 0
        write(
            saveRamSize = 0, writeSaveRam = { written++ },
            rtcSize = 0, writeRtc = { written++ },
        )
        assertEquals(0, written)
        assertTrue(logged.isEmpty())
    }

    @Test fun `the read receives a buffer of the reported size`() {
        var seenSize = -1
        write(readSaveRam = { seenSize = it.size; true })
        assertEquals(512, seenSize)
    }
}
