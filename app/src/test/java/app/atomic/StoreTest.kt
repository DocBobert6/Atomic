package app.atomic

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Atomic — pure JVM unit tests: preset store round-trips and ROM
// header parsing. No Robolectric, no Android classes, no native code.
// SPDX-License-Identifier: GPL-3.0-or-later
class StoreTest {

    private lateinit var tempDir: File
    private lateinit var store: AtomicStore

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("atomic-store-test").toFile()
        store = AtomicStore(tempDir)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    // -- Presets ---------------------------------------------------------

    @Test
    fun `missing preset returns defaults`() {
        val preset = store.loadPreset("no-such-sha")
        assertEquals(PresetStore.defaultPreset(), preset)
    }

    @Test
    fun `preset save and load round-trips`() {
        val preset = GamePreset(
            upscaler = PresetStore.UPSCALER_XBRZ,
            colorCorrection = 0.75f,
            deDither = false,
        )
        store.savePreset("abc123", preset)
        assertEquals(preset, store.loadPreset("abc123"))
    }

    @Test
    fun `preset with only some fields keeps the rest default`() {
        store.savePreset("abc123", GamePreset(upscaler = PresetStore.UPSCALER_MMPX))
        val loaded = store.loadPreset("abc123")
        assertEquals(PresetStore.UPSCALER_MMPX, loaded.upscaler)
        assertNull(loaded.colorCorrection)
        assertNull(loaded.deDither)
    }

    @Test
    fun `preset resolves against global defaults`() {
        // Alpha.58 lock-in: the display fields in a preset are
        // inert — a preset carrying xBRZ / 0.75 / de-dither off
        // still resolves to the locked values. Dedup still
        // resolves preset → global.
        val resolved = PresetStore.resolve(
            GamePreset(
                upscaler = PresetStore.UPSCALER_XBRZ,
                colorCorrection = 0.75f,
                deDither = false,
                tileDedupEnabled = true,
            ),
            GlobalDisplayDefaults(
                upscaler = PresetStore.UPSCALER_SCALFX,
                colorCorrection = 0.5f,
                deDither = true,
            ),
        )
        assertEquals(PresetStore.UPSCALER_SCALFX, resolved.upscaler)
        assertEquals(0.5f, resolved.colorCorrection, 0.001f)
        assertTrue(resolved.deDither)
        assertTrue(resolved.tileDedupEnabled)
    }

    @Test
    fun `preset with every display field non-default still resolves to the locked values`() {
        val resolved = PresetStore.resolve(
            GamePreset(
                upscaler = PresetStore.UPSCALER_MMPX,
                colorCorrection = 0f,
                deDither = false,
                layersEnabled = false,
                temporalStabilisationEnabled = false,
                ditherInversionEnabled = false,
                debandingEnabled = false,
                tileDedupEnabled = false,
            ),
            GlobalDisplayDefaults(
                upscaler = PresetStore.UPSCALER_MMPX,
                colorCorrection = 0f,
                deDither = false,
                layersEnabled = false,
                temporalStabilisationEnabled = false,
                ditherInversionEnabled = false,
                debandingEnabled = false,
                tileDedupEnabled = true,
            ),
        )
        assertEquals(PresetStore.UPSCALER_SCALFX, resolved.upscaler)
        assertEquals(0.5f, resolved.colorCorrection, 0.001f)
        assertTrue(resolved.deDither)
        assertTrue(resolved.layersEnabled)
        assertTrue(resolved.temporalStabilisationEnabled)
        assertTrue(resolved.ditherInversionEnabled)
        assertTrue(resolved.debandingEnabled)
        // Dedup is NOT locked: the preset wins over the global.
        assertFalse(resolved.tileDedupEnabled)
    }

    @Test
    fun `unknown upscaler in a preset falls back to the global default`() {
        val resolved = PresetStore.resolve(
            GamePreset(upscaler = "not-a-real-upscaler"),
            GlobalDisplayDefaults(),
        )
        assertEquals(PresetStore.UPSCALER_SCALFX, resolved.upscaler)
    }

    @Test
    fun `malformed preset file falls back to defaults`() {
        store.presetsDir.mkdirs()
        store.presetFile("bad").writeText("{this is not json")
        assertEquals(PresetStore.defaultPreset(), store.loadPreset("bad"))
    }

    // -- State files ------------------------------------------------------

    @Test
    fun `state save and load round-trips`() {
        val data = byteArrayOf(1, 2, 3, 4)
        assertFalse(store.hasState("abc123", 0))
        store.saveStateFile("abc123", 0, data)
        assertTrue(store.hasState("abc123", 0))
        assertTrue(data.contentEquals(store.loadStateFile("abc123", 0)))
        assertNull(store.loadStateFile("abc123", 1))
    }

    // -- ROM headers ------------------------------------------------------

    @Test
    fun `title parses from a valid header`() {
        val header = fakeHeader("POKEMON FIRE")
        assertEquals("POKEMON FIRE", RomHeader.parseTitle(header))
        assertTrue(RomHeader.isValid(header))
    }

    @Test
    fun `short title is trimmed of NUL padding`() {
        val header = fakeHeader("MARIOKART")
        assertEquals("MARIOKART", RomHeader.parseTitle(header))
    }

    @Test
    fun `bad logo is rejected`() {
        val header = fakeHeader("GOLDEN SUN")
        header[0x04] = 0x00
        assertFalse(RomHeader.isValid(header))
        assertNull(RomHeader.parseTitle(header))
    }

    @Test
    fun `wrong fixed byte is rejected`() {
        val header = fakeHeader("GOLDEN SUN")
        header[RomHeader.FIXED_BYTE_OFFSET] = 0x00
        assertFalse(RomHeader.isValid(header))
    }

    @Test
    fun `bad header checksum is rejected`() {
        val header = fakeHeader("GOLDEN SUN")
        header[RomHeader.CHECKSUM_OFFSET] = 0x00
        assertFalse(RomHeader.isValid(header))
    }

    @Test
    fun `short file is rejected`() {
        assertFalse(RomHeader.isValid(ByteArray(0x40)))
        assertNull(RomHeader.parseTitle(ByteArray(0x40)))
    }

    /** A fake 0xC0-byte header: valid GBA logo, fixed byte, a
     *  title, and a correct header checksum. */
    private fun fakeHeader(title: String): ByteArray {
        val header = ByteArray(RomHeader.HEADER_SIZE)
        RomHeader.NINTENDO_LOGO.copyInto(header, 0x04)
        title.toByteArray(Charsets.US_ASCII)
            .copyInto(header, RomHeader.TITLE_OFFSET)
        header[RomHeader.FIXED_BYTE_OFFSET] = RomHeader.FIXED_BYTE_VALUE
        header[RomHeader.CHECKSUM_OFFSET] = RomHeader.headerChecksum(header)
        return header
    }
}
