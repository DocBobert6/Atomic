package app.atomic

import java.util.zip.CRC32

// Alpha.55 — MP2K HLE detection (Robert 2026-11-19 12:11: "Yes" —
// the per-game MP2K build, detection at import, a small mark on
// the tile, a switch per game that is off until the user flips
// it, the gain trim in, works with the low-pass).
//
// The detection is NanoBoyAdvance's SearchSoundMainRAM, exactly
// as the proof used it (MP2K-PROOF.md §1): scan the ROM in
// 2-byte steps for a 48-byte region with CRC32 0x27EA7FCF; read
// the 32-bit SoundMainRAM pointer at offset +0x74 and adjust it
// for Thumb (odd: clear the bit, +4) or ARM (even: align to 4,
// +8) to get the r15 hook value the fork's atomic_mp2k_set_hook
// wants. Not found -> no hook (null); the fork then gets
// 0xFFFFFFFF and the HLE never engages.
//
// Speed: a naive CRC32 over every 48-byte window costs ~8 s on
// an 8 MiB ROM (measured on the host against Guranbo) — too slow
// to run at import. This scan pre-filters on the first four
// bytes of the proven SoundMainRAM prologue (the real pattern,
// taken from Guranbo at 0x96770 and verified CRC 0x27EA7FCF) and
// CRC-verifies only the candidates. The pre-filter cannot hide
// a true match: any ROM NanoBoyAdvance detects carries these
// exact 48 bytes — the CRC covers them — so a ROM whose first
// four bytes differ has a different CRC with probability
// 1 - 2^-32. The CRC, not the pre-filter, decides.
//
// Pure Kotlin, no Android APIs. The scan runs ONCE per game, at
// import; the result is stored in the game's preset, and the
// library list reads the preset — the ROM is never re-scanned.
// SPDX-License-Identifier: GPL-3.0-or-later

/** CRC32 of NanoBoyAdvance's SoundMainRAM prologue (48 bytes). */
const val MP2K_SOUND_MAIN_CRC32: Int = 0x27EA7FCF

/** Length of the CRC'd SoundMainRAM prologue, in bytes. */
const val MP2K_SOUND_MAIN_LENGTH = 48

/** Offset of the SoundMainRAM pointer from the prologue start. */
const val MP2K_HOOK_POINTER_OFFSET = 0x74

/** The hook value that disables the HLE (no SoundMainRAM hook). */
const val MP2K_HOOK_DISABLED: Long = 0xFFFFFFFFL

/**
 * First four bytes of the proven SoundMainRAM prologue — the
 * pre-filter only (see the file header). Taken from the real
 * pattern in Guranbo at 0x96770; the full 48 bytes are the test
 * fixture in Mp2kHleTest, and their CRC32 is 0x27EA7FCF.
 */
private val MP2K_PROLOGUE_PREFIX = byteArrayOf(0x1A, 0x48, 0x00, 0x68)

/**
 * The NBA hook adjustment for a SoundMainRAM pointer: Thumb
 * (odd) clears the bit and adds 4 (two halfwords); ARM (even)
 * aligns to 4 and adds 8 (two words). Guranbo's pointer
 * 0x03003E39 (Thumb) becomes the hook 0x03003E3C.
 */
fun mp2kHookAddressFromPointer(pointer: Long): Long =
    if (pointer and 1L != 0L) (pointer and -2L) + 4L else (pointer and -4L) + 8L

/**
 * Scans [rom] for the MP2K engine and returns the r15 hook
 * address, or null when the engine is not there. The pointer
 * read at match + 0x74 must fit in the ROM: a truncated ROM
 * whose match sits too close to the end reports null, never a
 * half-read pointer.
 */
fun detectMp2kHookAddress(rom: ByteArray): Long? {
    if (rom.size < MP2K_SOUND_MAIN_LENGTH) return null
    val lastStart = rom.size - MP2K_SOUND_MAIN_LENGTH
    val crc = CRC32()
    var offset = 0
    while (offset <= lastStart) {
        if (rom[offset] == MP2K_PROLOGUE_PREFIX[0] &&
            rom[offset + 1] == MP2K_PROLOGUE_PREFIX[1] &&
            rom[offset + 2] == MP2K_PROLOGUE_PREFIX[2] &&
            rom[offset + 3] == MP2K_PROLOGUE_PREFIX[3]
        ) {
            crc.reset()
            crc.update(rom, offset, MP2K_SOUND_MAIN_LENGTH)
            if (crc.value == MP2K_SOUND_MAIN_CRC32.toLong()) {
                val pointerOffset = offset + MP2K_HOOK_POINTER_OFFSET
                if (pointerOffset + 4 > rom.size) return null
                val pointer = (rom[pointerOffset].toLong() and 0xFF) or
                    ((rom[pointerOffset + 1].toLong() and 0xFF) shl 8) or
                    ((rom[pointerOffset + 2].toLong() and 0xFF) shl 16) or
                    ((rom[pointerOffset + 3].toLong() and 0xFF) shl 24)
                return mp2kHookAddressFromPointer(pointer)
            }
        }
        offset += 2
    }
    return null
}

/** The hook value to hand the core: the detected address, or
 *  0xFFFFFFFF (disabled) for a game with no MP2K engine. */
fun mp2kHookAddressOrDisabled(hookAddress: Long?): Long =
    hookAddress ?: MP2K_HOOK_DISABLED

/** The pause-menu switch exists only for a detected MP2K game. */
fun mp2kSwitchVisible(hookAddress: Long?): Boolean = hookAddress != null

/** The per-game switch, off unless the preset says on. A null
 *  (absent) switch is OFF — the HLE is opt-in per game. */
fun mp2kHleEnabled(enabled: Boolean?): Boolean = enabled ?: false
