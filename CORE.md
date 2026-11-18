# Atomic — core

## What the core is

Atomic emulates the Game Boy Advance, and only the Game Boy Advance,
with the **mGBA** core, version **0.11.0**.

- Upstream project: https://github.com/mgba-emu/mgba
- Fork used by Atomic: https://github.com/DocBobert6/mgba (public)
- Pinned commit: `f705b5d69e88116326124ead0fa6bd2ecbd2aa41`
- Licence: Mozilla Public License, version 2.0 (MPL-2.0).
  The core's `LICENSE` file is the full MPL-2.0 text.

## How it is built

The core is **not vendored** in this repository. CI clones the fork,
checks out the pinned commit, and builds it:

```
git clone --filter=blob:none https://github.com/DocBobert6/mgba.git core/mgba
git -C core/mgba checkout f705b5d69e88116326124ead0fa6bd2ecbd2aa41
cmake -S core/mgba -B build-core \
  -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-21 \
  -DLIBMGBA_ONLY=ON \
  -DBUILD_LIBRETRO=ON \
  -DCMAKE_BUILD_TYPE=Release
cmake --build build-core
```

- NDK: 27.2.12479018
- ABI: arm64-v8a only
- Android platform: android-21
- Output: `mgba_libretro.so` (the libretro core)

This is mgba upstream's own documented CMake route for building the
libretro core (`-DLIBMGBA_ONLY=ON -DBUILD_LIBRETRO=ON`).

## The Atomic patch (Phase 2.1, alpha.8)

The pinned commit is **not** stock mGBA: it carries one Atomic patch
on top of upstream mGBA 0.11.0 (parent commit
`7a12d6d4b9acb14c0ae62c9166b6a2f3d08007f6`), on the fork's
`atomic/phase-2.1` branch. The patch adds per-layer framebuffers to
the software renderer — the capture point is the composite funnel
(`GBAVideoSoftwareRendererDrawScanline` and the `_composite*`
helpers), which is the only place pixels are written. It captures
the **pre-blend** colour of each BG/OBJ pixel (never through
`mColorMix5Bit`, `_brighten`, `_darken`, or `variantPalette`) into
five 240×160 RGB565 planes plus a flag-byte plane per layer and a
144-byte per-scanline metadata struct (mode, priorities, blend
effect, BLDA/BLDB/BLDY, backdrop, window ranges/controls, OBJWIN
mask, mosaic, scroll and affine parameters). The composited
`outputBuffer` path is untouched, so the normal frame is still
produced exactly as before and serves as the fallback.

The patch exposes eight `atomic_*` functions from the libretro core
(`src/platform/libretro/libretro-atomic.c`, exported via `link.T`):
`atomic_layers_available`, `atomic_layers_set_enabled`,
`atomic_layers_get_enabled`, `atomic_layers_get_pixels`,
`atomic_layers_get_metadata`, `atomic_layers_metadata_size`, and the
two colour-correction functions
`atomic_layers_apply_color_correction` /
`atomic_layers_clear_color_correction` (the LUT is applied to a
second set of corrected layer planes, never in place). There is no
new libretro core option — the toggle is an Atomic-only API call, so
the 17-option audit is unchanged. The patch is MPL-2.0, like the
rest of the core.

## The Atomic patch (Phase 2.2, alpha.9)

On top of the 2.1 patch (parent commit
`c437357d0a038bb9efd4ba4d9bd73e84ac820aa2`), on the fork's
`atomic/phase-2.2` branch, the pinned commit adds tile dedup: a
per-layer, per-scanline tile-key grid for the four BG layers, plus
the invalidation versions the app-side atlas keys on. The record
point is the tile fetch in the mode-0 draw (`software-mode0.c`),
where the map data is already in scope: for each drawn 8×8 tile it
stores one u32 key (VRAM char byte-address, palette, 8bpp depth,
H/V flip, BG/OBJ tag) into a 4 × 160 × 32 grid (81,920 bytes —
columns are stored at index col+1 so the leading/trailing partial
tiles fit). Mosaic loops record nothing (mosaic layers fall back).
`WriteVRAM` bumps a per-32-byte-slot generation (all VRAM writes
funnel through it — CPU stores and DMA alike) and `WritePalette`
bumps a per-palette generation; a global epoch is bumped in
`Reset`, so a save-state load invalidates the whole atlas. The
grid is per-scanline, so raster scroll, windows and wraparound are
captured exactly with no scroll arithmetic on the app side. OBJ is
excluded (no grid — it keeps its full MMPX pass) and bitmap modes
have no tiles at all.

The patch exposes four more `atomic_*` functions (twelve in total):
`atomic_tiles_available`, `atomic_tiles_get_grid`,
`atomic_tiles_get_versions`, `atomic_tiles_grid_size`. The versions
getter returns 32 palette generations, 3072 VRAM-slot generations,
the epoch, and a flags word (bit 0: grid overflow — the app drops
dedup for the frame), and clears the overflow flag on read. The
app upscales each unique 8×8 tile once into a shared 1024×1024
atlas and stamps it everywhere, instead of MMPX-upscaling whole
layers — the picture is pixel-identical to the 2.1 layer path
(proved by the host CPU oracle and the device screenshot diff).

Atomic talks to the core through the libretro API, a public
standard defined in mgba's own tree
(`src/platform/libretro/libretro.h`), plus the `atomic_*` layer API
above. The Kotlin `Bridge` object
(`app/src/main/java/app/atomic/Bridge.kt`) is a thin JNI binding over
those operations: init, load game, run frame, read frame, read audio,
set input, set option, save states, save RAM, RTC, unload, deinit,
and the three layer functions (`nativeSetLayersEnabled`,
`nativeLayersAvailable`, `nativeGetLayers`).

## The Atomic patch (Phase 2.5, alpha.15)

On top of the 2.2 patch (parent commit
`3644ff5fd1eec052d17c5b7e172b7661c715c693`), on the fork's
`atomic/phase-2.5` branch, the pinned commit adds affine
supersampling: the GPU affine rasteriser's raw inputs. The software
renderer already evaluates affine layers on the CPU per scanline, so
the patch exports what the app-side shader needs to replay that
evaluation per output pixel at 2× — nothing is re-implemented in the
core, and the draw path is untouched. `AtomicSnapshotScanline`
records the BG2CNT/BG3CNT map geometry (`bgCnt[2]`, at offset 132 of
the 144-byte metadata struct — the struct stays 144 bytes) and
memcpys the renderer's 512-entry `normalPalette` into a per-scanline
palette history (one row per scanline); `WriteVRAM` bumps a VRAM
version counter alongside the existing VRAM generation. The
frontend reads the game's VRAM (96 KB) plus the palette history and
the invalidation state (VRAM version, epoch, 32 palette
generations).

The patch exposes seven more `atomic_*` functions (nineteen in
total): `atomic_affine_available`, `atomic_affine_get_vram`,
`atomic_layers_get_palette_history`, `atomic_affine_get_versions`,
`atomic_affine_vram_size`, `atomic_affine_palette_history_size`,
`atomic_affine_versions_size`. The palette history is colour-corrected
with the same LUT as the layer planes when the core's correction is
on. The app evaluates affine BG layers (Mode 1 BG2, Mode 2 BG2/BG3)
per output pixel at 2× in the shader (`affine-upscale-2x.frag`),
blending the four neighbouring texels in linear light; affine
sprites and bitmap-mode affine are not exported (no OAM export
exists, and no affine bitmap content was found to test against), so
those keep their existing paths. The 4× variant was measured on the
host and deferred: it scored worse than 2× on the kink metric and
would need a composite rework for per-layer 960×640 targets.

## The Atomic patch (Phase 2.6, alpha.16)

On top of the 2.5 patch (parent commit
`815c904b86e3a30d448a5cf944e4571c76b0ee5a`), on the fork's
`atomic/phase-2.6` branch, the pinned commit adds mosaic
re-application: the core exports the per-BG mosaic enable, and one
flag bit for OBJ mosaic. `AtomicSnapshotScanline` records a
`mosaicEnable` byte (metadata offset 136, bit i = BGCNT[i] bit 6 —
the struct stays 144 bytes; the old `reserved[8]` tail becomes
`mosaicEnable` + `reserved[7]`), and the OBJ store ORs
`ATOMIC_FLAG_MOSAIC` (0x40, the one flag-byte bit that was free)
into a sprite pixel's flag byte when that sprite was drawn with
mosaic on. No new getter, no new symbol. The app re-applies the
mosaic at display resolution in the composite shader: a mosaic'd BG
layer samples the 1x layer texture at the mosaic block origin
instead of the 2x texture, so the block edge is a single
output-pixel step; an OBJ pixel does the same behind an equality
guard (the remapped texel is used only when it equals the
un-remapped texel, because the OBJ layer is a composite of sprites
and a block origin can belong to a different sprite). Mosaic is
re-applied only — it is never inverted to reveal art the game
intended to hide. The snap gate is per-layer now: a mosaic'd layer
stops snapping, a mosaic-free layer on the same scanline keeps
snapping.

## The Atomic patch (Phase 3, 5.10, alpha.18)

On top of the 2.6 patch (parent commit
`5a0557135e965cfd8b553920a8180498ddd8fbeb`, the previous pin), on the
fork's `atomic/phase-3-5-10` branch, the pinned commit exports
BG0CNT and BG1CNT per scanline:
`AtomicSnapshotScanline` records a `bgCntText[2]` u16 (metadata
offsets 138/140) — the struct stays 144 bytes; the old
`reserved[8]` tail, already shortened to `reserved[7]` by 2.6,
becomes `mosaicEnable` + reserved byte 137 + `bgCntText[2]` +
`reserved[2]`. No new getter, no new symbol. The value is the raw
register (`charBase`, `screenBase`, size, 256-colour depth all
inside it); 0 is a legitimate value (geometry-0), not an "unknown"
marker. The app reads it in `ScanlineMeta` and diffs it in
`MotionField` — the per-scanline motion field, the correctness
layer the later temporal Phase 3 items (5.5 / 5.2 / 5.4) consume.
Host-verified against the old pin: the two cores produce
bit-identical dumps outside meta bytes 138–141, and the scanline
where `bgCntText` flips equals the scanline where `bgHofs` flips on
every test frame (E7).

## Temporal stabilisation (Phase 3, 5.5, alpha.19)

**No fork change. CORE_PIN is unchanged**
(`f705b5d69e88116326124ead0fa6bd2ecbd2aa41`): 5.5 consumes
only data the fork already exports — the per-scanline motion
field from 5.10 (registers + the full 512-entry per-scanline
palette history, so a palette-animated layer is a changed
layer) and the 1x layer planes — plus a per-layer 1x pixel hash
computed app-side (FNV-1a-64 over the 240x160 RGBA8888 plane;
a single-word difference can never collide). The reuse gate is
the conjunction: toggle on, layer static in the motion field,
plane hash equal to the previous frame, predicted producer
equal to the previous frame's producer, and — for affine/bitmap
producers only — global VRAM version + epoch unchanged. A
reused layer skips its upscale pass and the composite reads
the previous frame's 2x texture from a persistent per-layer
target; the picture is pixel-identical either way, and the win
is GPU passes skipped (up to 5 per frame). OBJ reuses too: the
motion field has no per-sprite identity, so the V-hash is what
makes OBJ reuse safe. Host proof: 68/68 checks on a 190-frame
dump (verify-alpha19/temporal_proof.py), zero misfires, so the
toggle defaults ON.

## Exact dither inversion (Phase 3, 5.2, alpha.20)

**No fork change. CORE_PIN is unchanged**
(`f705b5d69e88116326124ead0fa6bd2ecbd2aa41`): 5.2 consumes
only data the fork already exports — the per-layer tile-key
grid from 2.2 plus the flag planes and per-scanline HOFS — and
derives the per-texel palette plane app-side (the 2.3 §2.1
derivation: texel→tile lattice column + palette per tile key).
A 2x2 checkerboard block on a text BG layer inverts iff all
four conjuncts hold: exact RGB checker, all four texels in one
palette, ≥3 same-pair checker neighbours, and a baseline-density
gate (8 samples at ±16/±64 texels whose voted A-fractions take
≥3 distinct values spanning ≥0.5). Inverted blocks become the
linear-light average of the two dither colours (the 2.4 rule).
The inversion runs as a 1x pass (`dither-invert.frag`) before
the layer's MMPX pass; inversion state is part of the 2x
producer identity (`PRODUCER_MMPX_DITHER`), so temporal reuse
can never serve a texture rendered under the other inversion
state. Host proof: 156/156 checks
(verify-alpha20/dither_proof.py) — gradients invert fully,
uniform chessboard / brick / text / isolated checker / noise
invert 0, the brick test holds (mortar rows and px unchanged),
and no real-dump layer inverts over 5% — so the toggle
defaults ON. Dedup-stamped layers skip inversion in v1; OBJ,
affine, bitmap, and mosaic layers are out of scope.

## Debanding in palette space (Phase 3, gated, alpha.21)

**No fork change. CORE_PIN is unchanged**
(`f705b5d69e88116326124ead0fa6bd2ecbd2aa41`): debanding consumes
only data the fork already exports — the layer texture itself
(the RGBA8 colour plane, flag byte in A) plus the metadata the
dither scope reads — and detects + ramps app-side, on the CPU.
A gradient region satisfies all four conjuncts: solid bands ≥ 2
texels wide (1-texel runs break a sequence; uncovered texels
break runs); ≥ 5 consecutive bands, per-channel monotone steps
≤ 1 LSB (8-bit tol 12 R/B, 6 G), total span ≥ 4 LSB (8-bit 32
R/B, 16 G); region coherence (same colour sequence on adjacent
lines, band boundaries within ±2 texels, ≥ 16 lines, area ≥
1,000 texels) plus the full-extent rule (a same-colour sequence
in the neighbouring line rejects a locally-straight span of a
longer drifting feature — what saves the sinusoidal cylinder);
and no texel in a 2x2 exact checker block (5.2's claim). Each
region becomes the linear-light lerp between its first and last
band colours at its fractional position along the gradient axis
(the 2.4 rule). The ramp runs as a CPU pass at 1x into a
per-layer RGBA8 texture before the layer's MMPX pass, and before
the dither pass when both run (the two are disjoint by
construction — a ramp's 2x2 blocks are never checkers — so the
sequential composition is safe); debanding state is part of the
2x producer identity (`PRODUCER_MMPX_DEBAND`,
`PRODUCER_MMPX_DITHER_DEBAND`), so temporal reuse can never
serve a texture rendered under the other debanding state. Host
proof: 77/77 checks (verify-alpha21/deband_proof.py) — skies
fire, cel-disc / cylinder / brick / text / checker / noise do
not, the chain fix is measured (encoded max step 0.03 LSB,
linear max step 0.01 LSB), and the verdicts are warp-identical
under gamma 0.9/1.1 — so the toggle defaults ON. Diagonal
gradients are a documented miss; stacking after dither inversion
is not reachable with the v1 detector (a named follow-up).
Dedup-stamped layers skip debanding in v1; OBJ, affine, bitmap,
and mosaic layers are out of scope.

## Changing the core

Core changes happen in the fork, never in this repository. Atomic
picks them up by bumping the pinned commit in two places, together:

1. `.github/workflows/android.yml` (`CORE_PIN` environment variable)
2. This file, plus the pin line in `NOTICE`

## Bridge options (`Bridge.nativeSetOption`)

The bridge (`bridge/jni/bridge.cpp`) accepts the 17 `mgba_*` core
options the pinned core exposes, seeded with the core's own
defaults. An unknown key is rejected; a changed value is picked up
by the core on its next frame (via `GET_VARIABLE_UPDATE`).

| Option | Default |
| --- | --- |
| `mgba_gb_model` | `Autodetect` |
| `mgba_use_bios` | `ON` |
| `mgba_skip_bios` | `OFF` |
| `mgba_gb_colors` | `Grayscale` |
| `mgba_gb_colors_preset` | `0` |
| `mgba_sgb_borders` | `ON` |
| `mgba_color_correction` | `OFF` (see mapping below) |
| `mgba_interframe_blending` | `OFF` (forced; see below) |
| `mgba_audio_low_pass_filter` | `disabled` |
| `mgba_audio_low_pass_range` | `60` |
| `mgba_allow_opposing_directions` | `no` |
| `mgba_solar_sensor_level` | `0` |
| `mgba_force_gbp` | `OFF` |
| `mgba_idle_optimization` | `Remove Known` |
| `mgba_frameskip` | `disabled` |
| `mgba_frameskip_threshold` | `33` |
| `mgba_frameskip_interval` | `0` |

### Colour correction: per-game strength mapping

Colour correction happens **in the core**, before any upscaling:
mgba builds a 16-bit lookup table from its GBA/GBC colour matrix
plus gamma curve (gamma expansion, 3×3 matrix in linear light,
gamma compression) and applies it to the frame before the video
callback. The core's option is discrete — `OFF` / `GBA` / `GBC` /
`Auto` — while Atomic's per-game strength is a float 0.0–1.0.
Mapping, decided in the bridge:

- strength `<= 0.0` → `OFF` (no correction)
- strength `> 0.0` → `GBA` (the full GBA curve, in-core)
- the literals `OFF`, `GBA`, `GBC`, `Auto` are also accepted
  verbatim (`Auto` resolves to the GBA curve for GBA content)

There is no partial-strength curve in the core, so the float is
effectively a per-game on/off with its threshold at 0. The strength
dial is kept for a future core-side curve parameter; it is never
faked with a bridge-side blend (that would run after the core,
against the plan).

### Interframe blending: always OFF

`mgba_interframe_blending` accepts only `OFF`; any other value is
rejected by `nativeSetOption`. The plan is explicit: blending smears
motion, the opposite of a clean remaster.

### Other bridge facts

- **Frame:** the core delivers RGB565 (`RETRO_PIXEL_FORMAT_RGB565`,
  pitch 512 bytes for its 256-wide buffer); the bridge copies each
  240×160 frame out of the core's buffer immediately and converts it
  to ARGB_8888 for the Kotlin `Bitmap` path.
- **Audio:** stereo 16-bit at a fixed 65536 Hz for GBA
  (`GBA_OUTPUT_RATE`); `nativeGetAvInfo` reports that rate.
- **Input mask** (libretro `RETRO_DEVICE_ID_JOYPAD` order):
  bit 0 = B, 1 = Y, 2 = Select, 3 = Start, 4 = Up, 5 = Down,
  6 = Left, 7 = Right, 8 = A, 9 = X, 10 = L, 11 = R.
- **RTC:** the core reports a zero-size RTC region for GBA (its RTC
  lives inside the save state / savedata), so `nativeRtcSize()`
  returns 0 and the RTC calls return false for GBA games.
- **Threading:** every libretro call runs under one mutex in the
  bridge, so UI-thread calls (save states, battery saves, options)
  can never race the emulation thread's `retro_run`.

## Framing and resolution staging

The renderer's final resample target is a parameter, not a constant
(see `DisplayRenderer.kt`):

- **Stage 1 (now): 1080p** — scale 6.75x, game area 1620x1080.
  The Phase 1 exit gate is met first at 1080p: 60 fps measured
  on-device, plus a blind A/B win.
- **Stage 2 (later): 4K** — scale 13.5x, game area 3240x2160.
  The same gate is re-run at 4K before v1 can claim the goal.

In both stages the framing rule is the same: scale to the limiting
dimension, keep the 3:2 game aspect exactly, pillarbox the sides, and
never stretch or crop. The chain is resolution-independent, so Stage 1
work carries over unchanged — only the final resample target changes.
