package app.atomic

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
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
        val requested = info.requestedPermissions
        assertTrue(
            "Expected no permissions, found: ${requested?.joinToString()}",
            requested == null || requested.isEmpty(),
        )
    }
}
