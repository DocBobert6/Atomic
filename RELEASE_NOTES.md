# Atomic 0.1.0-alpha.8

Standalone Game Boy Advance emulator for Android, built on the
mGBA core — with the Phase 1 display chain: GBA colour correction
in the core, original de-dither at 1x, ScaleFX 3x upscaling, and a
gentle final sharpen, targeting 1080p first. Now with Phase 2.1:
per-layer framebuffers, an experimental path that captures each BG
and OBJ layer pre-blend and composites once at the display
resolution.

## New features

- Per-layer framebuffers (experimental, off by default): Settings →
  Per-layer framebuffers. When on, the core captures each BG and OBJ
  layer before blending, and the app composites them once at the
  display resolution — a per-layer 2x upscale, one composite pass,
  and the existing RCAS sharpen last. Applies on the next launch.
  With the toggle off, the picture is exactly the alpha.7 Phase 1
  chain.
- Render resolution setting in Settings → Display: Auto, 1080p, or
  4K. Auto follows the display; 1080p locks the 6.75x internal
  path; 4K forces the 13.5x internal render (3240x2160 game area),
  downsampled to the panel on a 1080p display. The benchmark
  records which resolution a capture was measured at.
- Cartridge-tray game library: import your own `.gba` files, with
  generated cartridge labels and per-game display presets.
- Minimal player with a fading touch overlay, shoulder tabs, and a
  short logo-sweep boot when a game launches.
- Phase 1 display chain, tunable per game: GBA colour correction
  before upscaling, de-dither at 1x, ScaleFX 3x (+rAA) or MMPX 2x,
  JINC2-sharper to the game area, gentle RCAS sharpen last.
- On-device benchmark harness: frame-time capture with a PASS/FAIL
  gate (avg 59.5 fps, p95 18 ms, drops 1% or less), plus a blind
  A/B protocol and fixed save-state checkpoints for the four test
  games.
- Settings for the display chain, audio, storage, and developer tools,
  plus Licences and About screens.
- Import trace screen under Settings → Developer: every step of
  Add game / Add folder is logged with timestamps, with Copy and
  Clear, so a failed import can be screenshotted and diagnosed.
- On a rejected header, the trace now names the failing check
  (logo mismatch position with expected and actual bytes, fixed
  byte, stored vs computed checksum), shows the title bytes as
  text, and dumps the full 192-byte header as hex — so the next
  failed import screenshot shows the actual bytes.
- GBA-only by design: no other system, no network, no accounts.

## Improvements

- Landscape-first layouts throughout: the library lays out as a
  horizontal tray and the player fills the height with pillarboxed
  sides, keeping the 3:2 game picture exact.
- First framing target is 1080p (6.75x, 1620x1080 game area); the
  4K stage (13.5x, 3240x2160) is now selectable in Settings as the
  Render resolution, so the Phase 1 gate can be re-run at 4K on a
  1080p display.
- The core is mGBA 0.11.0 plus the Atomic Phase 2.1 patch (per-layer
  capture at the composite funnel, pre-blend colours only, with
  per-scanline metadata); the composited frame path is untouched,
  so the Phase 1 picture is unchanged when layers are off.

## Bug fixes

- Various bug fixes and stability improvements.

## Maintenance

- General maintenance.
