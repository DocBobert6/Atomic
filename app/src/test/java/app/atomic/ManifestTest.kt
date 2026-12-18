package app.atomic

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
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
// Permissions are declared deliberately, one at a time:
// android.permission.VIBRATE (alpha.48) — the haptics need it;
// without it every vibrator.vibrate() throws SecurityException
// and every button press fails silently (the alpha.39 failure:
// all six probe effects Threw, nothing felt, Poing declares it).
// android.permission.INTERNET + android.permission.ACCESS_NETWORK_STATE
// (alpha.56) — the cover-art fetch needs them; without INTERNET
// every socket open fails with a permission denial before the
// request leaves the phone, and the tiles stay blank with green
// host tests (the Poing 11-14 incident, audit §3 candidate 1).
// If any other permission ever creeps in — a dependency, a
// manifest merge, a careless edit — this test fails and the
// addition has to be deliberate.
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
        // the three deliberate declarations: VIBRATE (alpha.48)
        // and INTERNET + ACCESS_NETWORK_STATE (alpha.56).
        // Anything else (storage, ...) still fails.
        val allowed = setOf(
            "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
            "android.permission.VIBRATE",
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
        )
        val unexpected = requested.filter { it !in allowed }
        assertTrue(
            "Expected no permissions beyond the platform-added " +
                "dynamic-receiver one and the deliberate VIBRATE + " +
                "INTERNET + ACCESS_NETWORK_STATE, " +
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
    fun `internet permission is declared`() {
        // Alpha.56: the Poing 11-14 incident — the app declared no
        // INTERNET, so every socket open failed with a permission
        // denial before the request left the phone, and no cover
        // ever landed while the host tests stayed green. The
        // merged manifest must carry it; removing it fails this
        // test instead of failing silently on device.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        assertTrue(
            "android.permission.INTERNET must be declared — without it " +
                "no cover art can ever download on device",
            info.requestedPermissions.orEmpty().contains("android.permission.INTERNET"),
        )
    }

    @Test
    fun `access network state permission is declared`() {
        // Alpha.56: the cover gate reads the network state — Wi-Fi
        // vs mobile, metered vs unmetered, validated vs captive —
        // and without ACCESS_NETWORK_STATE every read fails and
        // the gate can never open. The merged manifest must carry it.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        assertTrue(
            "android.permission.ACCESS_NETWORK_STATE must be declared — " +
                "without it the cover gate cannot read the network",
            info.requestedPermissions.orEmpty()
                .contains("android.permission.ACCESS_NETWORK_STATE"),
        )
    }

    @Test
    fun `view intent for a game file resolves to main activity`() {
        // Alpha.76: another app (a library frontend, a file
        // manager) boots straight into a game by handing Atomic
        // a VIEW intent. The mime-type filter must resolve for
        // GBA and zip content URIs; the extension filter and the
        // explicit-component shape are covered by the decision
        // tests and the device gate.
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (mime in listOf(
            "application/x-gameboy-advance-rom",
            "application/x-gameboy-rom",
            "application/x-gameboy-color-rom",
            "application/zip",
        )) {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(
                    Uri.parse("content://com.example.documents/document/game"),
                    mime,
                )
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            val resolved = context.packageManager.queryIntentActivities(intent, 0)
            assertTrue(
                "VIEW $mime must resolve to MainActivity, found: " +
                    resolved.joinToString { it.activityInfo.name },
                resolved.any {
                    it.activityInfo.name == MainActivity::class.java.name
                },
            )
        }
    }

    @Test
    fun `activity is single top for warm launch intents`() {
        // Alpha.76: a game handed over while Atomic is running
        // must arrive via onNewIntent, not stack a second
        // activity (and a second player session) on top.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getActivityInfo(
            ComponentName(context, MainActivity::class.java),
            0,
        )
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, info.launchMode)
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
