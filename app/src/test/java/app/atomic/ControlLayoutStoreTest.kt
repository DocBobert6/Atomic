package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.39 — the control-layout store: three-tier resolution,
// per-field fallback, sidecars, and the clear-override rule
// (audit bug 9: clear wipes the sidecars too).
class ControlLayoutStoreTest {

    private fun freshStore(): Pair<ControlLayoutStore, File> {
        val dir = createTempDir("atomic-layout-test")
        return ControlLayoutStore(dir) to dir
    }

    @Test
    fun `missing files resolve to the factory default`() {
        val (store, _) = freshStore()
        assertEquals(ControlLayout.DEFAULT, store.loadForGame("abc", ControlSettings.DEFAULT_LAYOUT_FACTORY))
        assertEquals(ControlLayout.DEFAULT, store.loadDefault())
        assertFalse(store.hasOverride("abc"))
        assertFalse(store.hasDefault())
        assertNull(store.leftControlOverride("abc"))
        assertNull(store.stickDeadZoneOverridePct("abc"))
        assertNull(store.proportionalSteeringOverride("abc"))
    }

    @Test
    fun `save load round trip preserves positions sizes and opacity`() {
        val (store, _) = freshStore()
        val layout = ControlLayout.DEFAULT
            .moved(ControlId.A, 0.8f, 0.4f, grouped = false)
            .resized(ControlId.B, 80, grouped = false)
            .withOpacity(75)
        store.save("abc", layout)
        assertEquals(layout, store.load("abc"))
        assertTrue(store.hasOverride("abc"))
    }

    @Test
    fun `bad values fall back per field, never stranding a control`() {
        val (store, dir) = freshStore()
        File(dir, "abc.properties").writeText(
            "a.cx=banana\na.cy=2.5\na.size=zzz\nopacity=nope\n",
        )
        val loaded = store.load("abc")
        val def = ControlLayout.DEFAULT.control(ControlId.A)
        assertEquals(def.cx, loaded.control(ControlId.A).cx, 0.001f)
        // cy 2.5 parses but clamps to the screen edge.
        assertEquals(0.97f, loaded.control(ControlId.A).cy, 0.001f)
        assertEquals(def.sizeDp, loaded.control(ControlId.A).sizeDp)
        assertEquals(100, loaded.opacity)
    }

    @Test
    fun `three tier resolution - game wins, then key layout, then factory`() {
        val (store, _) = freshStore()
        val gameLayout = ControlLayout.DEFAULT.withOpacity(80)
        val keyLayout = ControlLayout.DEFAULT.withOpacity(60)
        store.save("other", keyLayout)
        assertEquals(keyLayout, store.loadForGame("abc", "other"))
        store.save("abc", gameLayout)
        assertEquals(gameLayout, store.loadForGame("abc", "other"))
        store.clearOverride("abc")
        assertEquals(keyLayout, store.loadForGame("abc", "other"))
        assertEquals(ControlLayout.DEFAULT, store.loadForGame("abc", ControlSettings.DEFAULT_LAYOUT_FACTORY))
    }

    // Alpha.57 — the default-layout key (Settings → Controls →
    // "Default layout"): the effective default is the factory
    // layout for "factory", the named game's saved layout for a
    // SHA, and the factory layout again when that game is gone.
    // Alpha.60: "factory" is the customised default file when
    // one exists, else the factory layout.
    @Test
    fun `loadEffectiveDefault factory is the factory layout`() {
        val (store, _) = freshStore()
        assertEquals(ControlLayout.DEFAULT, store.loadEffectiveDefault(ControlSettings.DEFAULT_LAYOUT_FACTORY))
    }

    @Test
    fun `loadEffectiveDefault factory is the customised default when one exists`() {
        val (store, _) = freshStore()
        val custom = ControlLayout.DEFAULT.withOpacity(70)
        store.saveDefault(custom)
        assertTrue(store.hasDefault())
        assertEquals(custom, store.loadEffectiveDefault(ControlSettings.DEFAULT_LAYOUT_FACTORY))
        store.clearOverride(store.defaultBase())
        assertFalse(store.hasDefault())
        assertEquals(ControlLayout.DEFAULT, store.loadEffectiveDefault(ControlSettings.DEFAULT_LAYOUT_FACTORY))
    }

    @Test
    fun `loadForGame without a per-game file uses the customised default`() {
        val (store, _) = freshStore()
        val defaultLayout = ControlLayout.DEFAULT.withOpacity(55)
        store.saveDefault(defaultLayout)
        assertEquals(defaultLayout, store.loadForGame("abc", ControlSettings.DEFAULT_LAYOUT_FACTORY))
        // A per-game file still wins.
        val gameLayout = ControlLayout.DEFAULT.withOpacity(80)
        store.save("abc", gameLayout)
        assertEquals(gameLayout, store.loadForGame("abc", ControlSettings.DEFAULT_LAYOUT_FACTORY))
    }

    @Test
    fun `loadEffectiveDefault reads the named game layout`() {
        val (store, _) = freshStore()
        val layout = ControlLayout.DEFAULT.withOpacity(70)
        store.save("other", layout)
        assertEquals(layout, store.loadEffectiveDefault("other"))
    }

    @Test
    fun `loadEffectiveDefault missing sha degrades to factory`() {
        val (store, _) = freshStore()
        assertEquals(ControlLayout.DEFAULT, store.loadEffectiveDefault("gone"))
    }

    @Test
    fun `loadForGame without a per-game file uses the key layout`() {
        val (store, _) = freshStore()
        val keyLayout = ControlLayout.DEFAULT.withOpacity(60)
        store.save("other", keyLayout)
        assertEquals(keyLayout, store.loadForGame("abc", "other"))
        assertEquals(ControlLayout.DEFAULT, store.loadForGame("abc", ControlSettings.DEFAULT_LAYOUT_FACTORY))
    }

    @Test
    fun `sidecars round trip and resolve over the global value`() {
        val (store, _) = freshStore()
        store.setLeftControlOverride("abc", LeftControl.STICK)
        store.setStickDeadZoneOverridePct("abc", 30)
        store.setProportionalSteeringOverride("abc", true)
        assertEquals(LeftControl.STICK, store.leftControlOverride("abc"))
        assertEquals(30, store.stickDeadZoneOverridePct("abc"))
        assertEquals(true, store.proportionalSteeringOverride("abc"))
        assertEquals(LeftControl.STICK, store.resolvedLeftControl("abc", LeftControl.DPAD))
        assertEquals(30, store.resolvedStickDeadZonePct("abc", 22))
        assertEquals(true, store.resolvedProportionalSteering("abc", false))
        // No override: the global wins.
        assertEquals(LeftControl.DPAD, store.resolvedLeftControl("xyz", LeftControl.DPAD))
        assertEquals(22, store.resolvedStickDeadZonePct("xyz", 22))
        assertEquals(false, store.resolvedProportionalSteering("xyz", false))
        // Clearing one sidecar leaves the others.
        store.setLeftControlOverride("abc", null)
        assertNull(store.leftControlOverride("abc"))
        assertEquals(30, store.stickDeadZoneOverridePct("abc"))
    }

    @Test
    fun `default sidecars are the middle tier between per-game and global`() {
        val (store, _) = freshStore()
        store.setLeftControlOverride(store.defaultBase(), LeftControl.STICK)
        store.setStickDeadZoneOverridePct(store.defaultBase(), 30)
        store.setProportionalSteeringOverride(store.defaultBase(), true)
        // No per-game override: the default tier beats the global.
        assertEquals(LeftControl.STICK, store.resolvedLeftControl("xyz", LeftControl.DPAD))
        assertEquals(30, store.resolvedStickDeadZonePct("xyz", 22))
        assertEquals(true, store.resolvedProportionalSteering("xyz", false))
        // A per-game override still wins over the default tier.
        store.setLeftControlOverride("xyz", LeftControl.DPAD)
        store.setStickDeadZoneOverridePct("xyz", 40)
        store.setProportionalSteeringOverride("xyz", false)
        assertEquals(LeftControl.DPAD, store.resolvedLeftControl("xyz", LeftControl.DPAD))
        assertEquals(40, store.resolvedStickDeadZonePct("xyz", 22))
        assertEquals(false, store.resolvedProportionalSteering("xyz", false))
        // Clearing the per-game override falls back to the default tier.
        store.setLeftControlOverride("xyz", null)
        store.setStickDeadZoneOverridePct("xyz", null)
        store.setProportionalSteeringOverride("xyz", null)
        assertEquals(LeftControl.STICK, store.resolvedLeftControl("xyz", LeftControl.DPAD))
        assertEquals(30, store.resolvedStickDeadZonePct("xyz", 22))
        assertEquals(true, store.resolvedProportionalSteering("xyz", false))
    }

    @Test
    fun `sidecar garbage reads as no override`() {
        val (store, dir) = freshStore()
        File(dir, "abc.leftcontrol").writeText("sideways")
        File(dir, "abc.stickdeadzone").writeText("wide")
        File(dir, "abc.propsteering").writeText("maybe")
        assertNull(store.leftControlOverride("abc"))
        assertNull(store.stickDeadZoneOverridePct("abc"))
        assertNull(store.proportionalSteeringOverride("abc"))
    }

    @Test
    fun `out of range dead zone overrides are ignored`() {
        val (store, _) = freshStore()
        store.setStickDeadZoneOverridePct("abc", 99)
        assertNull(store.stickDeadZoneOverridePct("abc"))
        store.setStickDeadZoneOverridePct("abc", 50)
        assertEquals(50, store.stickDeadZoneOverridePct("abc"))
    }

    @Test
    fun `clearOverride deletes the layout and all three sidecars`() {
        val (store, dir) = freshStore()
        store.save("abc", ControlLayout.DEFAULT.withOpacity(80))
        store.setLeftControlOverride("abc", LeftControl.STICK)
        store.setStickDeadZoneOverridePct("abc", 30)
        store.setProportionalSteeringOverride("abc", true)
        store.clearOverride("abc")
        assertFalse(File(dir, "abc.properties").exists())
        assertFalse(File(dir, "abc.leftcontrol").exists())
        assertFalse(File(dir, "abc.stickdeadzone").exists())
        assertFalse(File(dir, "abc.propsteering").exists())
        assertEquals(ControlLayout.DEFAULT, store.loadForGame("abc", ControlSettings.DEFAULT_LAYOUT_FACTORY))
        assertEquals(LeftControl.DPAD, store.resolvedLeftControl("abc", LeftControl.DPAD))
    }
}
