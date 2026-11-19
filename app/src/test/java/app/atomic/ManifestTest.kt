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
// v1 declares NO permissions: local-only app, ROM import through the
// system document picker, no in-app updater. If any permission ever
// creeps in — a dependency, a manifest merge, a careless edit — this
// test fails and the addition has to be deliberate.
// SPDX-License-Identifier: GPL-3.0-or-later
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ManifestTest {

    @Test
    fun `v1 declares no permissions`() {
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
        // app no capability — so it is the only one allowed here.
        // Anything else (INTERNET, storage, ...) still fails.
        val allowed =
            setOf("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val unexpected = requested.filter { it !in allowed }
        assertTrue(
            "Expected no permissions beyond the platform-added " +
                "dynamic-receiver one, found: ${unexpected.joinToString()}",
            unexpected.isEmpty(),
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
