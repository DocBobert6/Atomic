package app.atomic

// Atomic — JNI binding to the mGBA libretro core.
//
// The native side is a thin binding over the libretro API (a public
// standard defined in mgba's own tree, src/platform/libretro/libretro.h).
// JNI symbol names are Java_app_atomic_Bridge_nativeXxx.
//
// Loading is lazy on purpose: the libraries are loaded only when a game
// starts, never at app launch and never from a static initializer, so
// the app can always open its library with no native code present.
// SPDX-License-Identifier: GPL-3.0-or-later
object Bridge {
    private var loaded = false

    /**
     * Loads the core library ("mgba_libretro") and then the Atomic
     * bridge ("atomic-bridge"). Returns false if either library cannot
     * be loaded. Never throws. Call only when a game starts.
     */
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        return try {
            System.loadLibrary("mgba_libretro")
            System.loadLibrary("atomic-bridge")
            loaded = true
            true
        } catch (e: UnsatisfiedLinkError) {
            false
        }
    }

    external fun nativeInit(systemDir: String, saveDir: String): Boolean
    external fun nativeLoadGame(path: String): Boolean

    /** [width, height, fpsMilli, sampleRate]. fpsMilli is frames per
     *  second times 1000 (for example 59737 for 59.737 fps). */
    external fun nativeGetAvInfo(): IntArray

    external fun nativeRunFrame()
    external fun nativeGetFrame(pixels: IntArray, dims: IntArray): Boolean

    // Per-layer framebuffers (Phase 2.1). nativeGetLayers fills five
    // direct ByteBuffers (BG0-3, then OBJ), each 240*160 RGBA8888
    // bytes with the core's flag byte in the alpha channel, plus one
    // direct ByteBuffer with the 160 per-scanline metadata structs
    // (160 * 144 bytes). Returns false when layers are unavailable
    // (the caller falls back to the composited frame). Call after
    // nativeGetFrame, on the emulation thread, when layer mode is on.
    external fun nativeSetLayersEnabled(enabled: Boolean)
    external fun nativeLayersAvailable(): Boolean
    external fun nativeGetLayers(
        layer0: java.nio.ByteBuffer,
        layer1: java.nio.ByteBuffer,
        layer2: java.nio.ByteBuffer,
        layer3: java.nio.ByteBuffer,
        layer4: java.nio.ByteBuffer,
        meta: java.nio.ByteBuffer,
    ): Boolean
    // Tile dedup (Phase 2.2). nativeGetTiles fills one direct
    // ByteBuffer with the 4 BG tile-key grids (81920 bytes: 4 layers
    // x 160 rows x 32 cols of u32 keys) plus one direct ByteBuffer
    // with the invalidation state (32 palette generations + 3072
    // VRAM-slot generations + epoch + flags, 12424 bytes). Returns
    // false when tiles are unavailable (the caller falls back to the
    // full-screen MMPX pass for the frame). Call after
    // nativeGetLayers, on the emulation thread, when dedup is on.
    external fun nativeTilesAvailable(): Boolean
    external fun nativeGetTiles(
        grid: java.nio.ByteBuffer,
        versions: java.nio.ByteBuffer,
    ): Boolean
    // Affine supersampling (Phase 2.5). nativeGetAffine fills one
    // direct ByteBuffer with the game's 96 KB VRAM (raw bytes), one
    // with the per-scanline palette history (160 rows x 512 entries,
    // RGBA8888 — the core's mColor values expanded like the layer
    // conversion, colour-corrected when the core's correction is
    // on), and one with the invalidation state (VRAM version +
    // epoch + 32 palette generations, 136 bytes). Returns false
    // when affine data is unavailable (the caller falls back to
    // the full-screen MMPX pass for the frame). Call after
    // nativeGetLayers, on the emulation thread, when layers are on.
    external fun nativeAffineAvailable(): Boolean
    external fun nativeGetAffine(
        vram: java.nio.ByteBuffer,
        paletteHistory: java.nio.ByteBuffer,
        versions: java.nio.ByteBuffer,
    ): Boolean
    // Affine sprites (alpha.63, item 17). nativeGetOam fills one
    // direct ByteBuffer with the raw OAM snapshot (1024 bytes: 128
    // sprites x attr0/1/2 + fill), one with the per-pixel winning
    // sprite index plane (240x160 bytes, 0-127 is the winning
    // sprite's OAM index, 0xFF is none), and one with the
    // per-scanline OAM generations (160 u32s, one per scanline).
    // Returns false when OAM data is unavailable (the caller falls
    // back to the ScaleFX pass for the frame — affine sprites just
    // take the 1x plane). Call after nativeGetLayers, on the
    // emulation thread, when layers are on.
    external fun nativeOamAvailable(): Boolean
    external fun nativeGetOam(
        oam: java.nio.ByteBuffer,
        spriteIndex: java.nio.ByteBuffer,
        generations: java.nio.ByteBuffer,
    ): Boolean
    external fun nativeReadAudio(samples: ShortArray, maxFrames: Int): Int
    external fun nativeSetAudioDiscard(discard: Boolean)
    external fun nativeSetInput(mask: Int)
    external fun nativeSetOption(key: String, value: String): Boolean
    // MP2K HLE (alpha.55): the fork's per-game music-mixer
    // rebuild (atomic_mp2k_* in libretro-atomic.h). Available
    // reports whether the core exports the API (1 in the new
    // fork); setHook installs the NBA-style r15 hook value
    // (0xFFFFFFFF disables); setEnabled flips the per-game
    // opt-in, live — the HLE engages on the next SoundMainRAM
    // call. The session calls setHook then setEnabled after
    // every load, before the first frame; the fork clears both
    // on load, so a pre-load call would be wiped.
    external fun nativeMp2kAvailable(): Boolean
    external fun nativeSetMp2kHook(address: Long)
    external fun nativeSetMp2kEnabled(enabled: Boolean)
    external fun nativeSerializeSize(): Int
    external fun nativeSerialize(data: ByteArray): Boolean
    external fun nativeUnserialize(data: ByteArray): Boolean
    external fun nativeSaveRamSize(): Int
    external fun nativeReadSaveRam(data: ByteArray): Boolean
    external fun nativeWriteSaveRam(data: ByteArray): Boolean
    external fun nativeRtcSize(): Int
    external fun nativeReadRtc(data: ByteArray): Boolean
    external fun nativeWriteRtc(data: ByteArray): Boolean
    external fun nativeUnloadGame()
    external fun nativeDeinit()
    external fun nativeLastError(): String
}
