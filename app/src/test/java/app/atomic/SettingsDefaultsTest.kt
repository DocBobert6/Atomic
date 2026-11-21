package app.atomic

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Alpha.35 — default flip, runtime half (Robolectric, CI).
//
// Alpha.58 — graphics + sound lock-in: the locked display values
// are read-only constants (LockedDisplay), so a fresh
// SharedPreferences reads them AND a stored non-default value
// still reads them — a user who picked MMPX, or turned layers off,
// gets the locked values after this build; that IS the lock-in,
// decided. Stored values are left in SharedPreferences, ignored.
// The kept rows (render resolution, dedup, FPS counter, cover
// art, volume, controls) still read and write normally, and the
// low-pass strength slider defaults to 60 and coerces on read.
// The source half (the locked getters, the KDoc) is pinned
// host-side by DefaultFlipTest and LockInTest.
// SPDX-License-Identifier: GPL-3.0-or-later
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsDefaultsTest {

    private fun freshStore(): SettingsStore {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("atomic-settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
        return SettingsStore(context)
    }

    @Before
    fun clearPrefs() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("atomic-settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun `fresh preferences read the locked picture`() {
        val store = freshStore()
        assertEquals(PresetStore.UPSCALER_SCALFX, store.upscaler)
        assertEquals(50, store.colorCorrectionPercent)
        assertTrue(store.deDither)
        assertTrue(store.layersEnabled)
        assertTrue(store.temporalStabilisationEnabled)
        assertTrue(store.ditherInversionEnabled)
        assertTrue(store.debandingEnabled)
    }

    @Test
    fun `fresh global defaults carry the locked picture`() {
        val defaults = freshStore().globalDefaults()
        assertEquals(PresetStore.UPSCALER_SCALFX, defaults.upscaler)
        assertEquals(0.5f, defaults.colorCorrection, 0.001f)
        assertTrue(defaults.deDither)
        assertTrue(defaults.layersEnabled)
        assertTrue(defaults.temporalStabilisationEnabled)
        assertTrue(defaults.ditherInversionEnabled)
        assertTrue(defaults.debandingEnabled)
    }

    @Test
    fun `stored non-default display values still read the locked values`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("atomic-settings", Context.MODE_PRIVATE)
        prefs.edit()
            .putString(SettingsStore.KEY_UPSCALER, PresetStore.UPSCALER_MMPX)
            .putInt(SettingsStore.KEY_COLOR_CORRECTION, 0)
            .putBoolean(SettingsStore.KEY_DE_DITHER, false)
            .putBoolean(SettingsStore.KEY_LAYERS_ENABLED, false)
            .putBoolean(SettingsStore.KEY_TEMPORAL_STABILISATION_ENABLED, false)
            .putBoolean(SettingsStore.KEY_DITHER_INVERSION_ENABLED, false)
            .putBoolean(SettingsStore.KEY_DEBANDING_ENABLED, false)
            .commit()
        val store = SettingsStore(context)
        assertEquals(PresetStore.UPSCALER_SCALFX, store.upscaler)
        assertEquals(50, store.colorCorrectionPercent)
        assertTrue(store.deDither)
        assertTrue(store.layersEnabled)
        assertTrue(store.temporalStabilisationEnabled)
        assertTrue(store.ditherInversionEnabled)
        assertTrue(store.debandingEnabled)
        val defaults = store.globalDefaults()
        assertEquals(PresetStore.UPSCALER_SCALFX, defaults.upscaler)
        assertTrue(defaults.layersEnabled)
    }

    @Test
    fun `low-pass strength defaults to 60 and coerces on read`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = freshStore()
        assertEquals(60, store.lowPassRangePercent)
        store.lowPassRangePercent = 30
        assertEquals(30, SettingsStore(context).lowPassRangePercent)
        store.lowPassRangePercent = 100
        assertEquals(95, SettingsStore(context).lowPassRangePercent)
        store.lowPassRangePercent = 62
        assertEquals(60, SettingsStore(context).lowPassRangePercent)
        context.getSharedPreferences("atomic-settings", Context.MODE_PRIVATE)
            .edit().putInt(SettingsStore.KEY_LOW_PASS_RANGE, 0).commit()
        assertEquals(5, SettingsStore(context).lowPassRangePercent)
    }

    @Test
    fun `kept rows still read and write normally`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = freshStore()
        assertEquals(PresetStore.RESOLUTION_AUTO, store.renderResolution)
        // Alpha.61: dedup defaults ON (was OFF).
        assertTrue(store.tileDedupEnabled)
        assertFalse(store.fpsCounterEnabled)
        store.renderResolution = PresetStore.RESOLUTION_4K
        store.tileDedupEnabled = true
        store.fpsCounterEnabled = true
        store.volumePercent = 42
        val reread = SettingsStore(context)
        assertEquals(PresetStore.RESOLUTION_4K, reread.renderResolution)
        assertTrue(reread.tileDedupEnabled)
        assertTrue(reread.fpsCounterEnabled)
        assertEquals(42, reread.volumePercent)
    }
}
