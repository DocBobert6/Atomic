package app.atomic

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Alpha.35 — default flip, runtime half (Robolectric, CI).
//
// A fresh SharedPreferences — the preference never set — must
// read layersEnabled == true, so a fresh install plays the full
// custom remaster mode without touching any toggle. An explicit
// OFF must still read OFF, from a new SettingsStore instance as
// well as the one that wrote it: the default applies only when
// the preference was never set, never over a stored choice.
// The source half (the getter's default literal, the KDoc) is
// pinned host-side by DefaultFlipTest.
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
    fun `fresh preferences read layers on`() {
        assertTrue(freshStore().layersEnabled)
    }

    @Test
    fun `fresh global defaults carry layers on`() {
        assertTrue(freshStore().globalDefaults().layersEnabled)
    }

    @Test
    fun `explicit OFF sticks across a new store instance`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(context)
        store.layersEnabled = false
        assertFalse(store.layersEnabled)
        assertFalse(SettingsStore(context).layersEnabled)
        assertFalse(SettingsStore(context).globalDefaults().layersEnabled)
    }

    @Test
    fun `explicit OFF can be turned back on`() {
        val store = freshStore()
        store.layersEnabled = false
        assertFalse(store.layersEnabled)
        store.layersEnabled = true
        assertTrue(store.layersEnabled)
    }
}
