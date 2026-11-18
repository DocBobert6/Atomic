package app.atomic

import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Alpha.28 (audit S5): the battery-save write — what is written,
 *  and that every failure is logged, never swallowed silently. */
class BatterySaveWriteTest {
    @Before fun clearLog() {
        Log.clearWarnings()
    }

    private fun write(
        saveRamSize: Int = 512,
        readSaveRam: (ByteArray) -> Boolean = { true },
        writeSaveRam: (ByteArray) -> Unit = {},
        rtcSize: Int = 0,
        readRtc: (ByteArray) -> Boolean = { true },
        writeRtc: (ByteArray) -> Unit = {},
    ) = writeBatterySaveData(
        saveRamSize, readSaveRam, writeSaveRam, rtcSize, readRtc, writeRtc,
    )

    @Test fun `writes save RAM and RTC on success`() {
        var saved: ByteArray? = null
        var rtc: ByteArray? = null
        write(writeSaveRam = { saved = it }, rtcSize = 16, writeRtc = { rtc = it })
        assertNotNull(saved)
        assertEquals(512, saved!!.size)
        assertNotNull(rtc)
        assertEquals(16, rtc!!.size)
        assertTrue(Log.warnings.isEmpty())
    }

    @Test fun `a failed save-RAM read logs and skips that write`() {
        var saved: ByteArray? = null
        write(readSaveRam = { false }, writeSaveRam = { saved = it })
        assertNull(saved)
        assertEquals(1, Log.warnings.size)
        assertTrue(Log.warnings[0].message.contains("save RAM"))
    }

    @Test fun `a failed save-RAM write logs`() {
        write(writeSaveRam = { throw IllegalStateException("disk full") })
        assertEquals(1, Log.warnings.size)
        assertTrue(Log.warnings[0].message.contains("save RAM"))
        assertNotNull(Log.warnings[0].throwable)
    }

    @Test fun `a failed RTC write logs`() {
        write(rtcSize = 16, writeRtc = { throw IllegalStateException("disk full") })
        assertEquals(1, Log.warnings.size)
        assertTrue(Log.warnings[0].message.contains("RTC"))
        assertNotNull(Log.warnings[0].throwable)
    }

    @Test fun `a failed RTC read logs and the save-RAM write still happens`() {
        var saved: ByteArray? = null
        write(readRtc = { false }, rtcSize = 16, writeSaveRam = { saved = it })
        assertNotNull(saved)
        assertEquals(1, Log.warnings.size)
        assertTrue(Log.warnings[0].message.contains("RTC"))
    }

    @Test fun `zero sizes write nothing and log nothing`() {
        var written = 0
        write(
            saveRamSize = 0, writeSaveRam = { written++ },
            rtcSize = 0, writeRtc = { written++ },
        )
        assertEquals(0, written)
        assertTrue(Log.warnings.isEmpty())
    }

    @Test fun `the read receives a buffer of the reported size`() {
        var seenSize = -1
        write(readSaveRam = { seenSize = it.size; true })
        assertEquals(512, seenSize)
    }
}
