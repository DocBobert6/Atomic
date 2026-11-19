package app.atomic

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Atomic — manifest test.
//
// v1 declares one permission, deliberately: android.permission.VIBRATE
// (alpha.48) — the haptics need it; without it every
// vibrator.vibrate() throws SecurityException and every button
// press fails silently (the alpha.39 failure: all six probe
// effects Threw, nothing felt, Poing declares it). If any other
// permission ever creeps in — a dependency, a manifest merge, a
// careless edit — this test fails and the addition has to be
// deliberate.
// SPDX-License-Identifier: GPL-3.0-or-later
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ManifestTest {

    @Test
    fun `only deliberately declared permissions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val requested = info.requestedPermissions.orEmpty()
        // Android 13+ adds this one signature permission to a
        // targetSdk 33+ app's manifest itself (it guards
        // non-exported dynamic receivers). It is not a permission
        // the app or any dependency requested, and it grants the
        // app no capability — so it is allowed here, alongside
        // the one deliberate declaration: VIBRATE (alpha.48).
        // Anything else (INTERNET, storage, ...) still fails.
        val allowed = setOf(
            "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
            "android.permission.VIBRATE",
        )
        val unexpected = requested.filter { it !in allowed }
        assertTrue(
            "Expected no permissions beyond the platform-added " +
                "dynamic-receiver one and the deliberate VIBRATE, " +
                "found: ${unexpected.joinToString()}",
            unexpected.isEmpty(),
        )
    }

    @Test
    fun `vibrate permission is declared`() {
        // Alpha.48: the alpha.39 failure — the manifest declared
        // no VIBRATE, so every vibrate() threw SecurityException
        // and every button press failed silently. The merged
        // manifest must carry it; removing it fails this test
        // instead of failing silently on device.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        assertTrue(
            "android.permission.VIBRATE must be declared — without it " +
                "no haptics can fire on device",
            info.requestedPermissions.orEmpty().contains("android.permission.VIBRATE"),
        )
    }

    @Test
    fun `activity is locked to sensor landscape`() {
        // Alpha.34: the whole app — library, player, settings — is
        // locked into landscape, either way round. The merged
        // manifest must say so on the activity; a missing or
        // changed value lets the app rotate freely again (the
        // 11-18 bug report shows it flipping portrait<->landscape
        // five times in one session).
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getActivityInfo(
            ComponentName(context, MainActivity::class.java),
            0,
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            info.screenOrientation,
        )
    }
}
