# Atomic

A standalone GBA-only remaster app for Android: the best picture
anyone's ever seen on a GBA game that wasn't officially remastered —
no texture packs, no AI, no CRT/LCD modes.

- **Package:** `app.atomic` · **Licence:** GPL-3.0 (see `LICENSE`)
- **Emulation core:** mGBA, MPL-2.0 — built from the fork
  [DocBobert6/mgba](https://github.com/DocBobert6/mgba), pinned commit
  `f705b5d69e88116326124ead0fa6bd2ecbd2aa41` (mGBA 0.11.0 plus the
  Atomic Phase 2.1 per-layer framebuffer, Phase 2.2 tile-dedup,
  Phase 2.5 affine-supersampling, Phase 2.6 mosaic
  re-application, and Phase 3 5.10 per-scanline BG0CNT/BG1CNT
  export patches).
  See `CORE.md` for the pin, the build route, and the bridge options.
  Third-party notices live in `NOTICE` (also in-app, under Licences).
- **Picture (Phase 1):** GBA colour correction in the core, before
  upscaling, tunable per game; Atomic's own de-dither at 1×; ScaleFX
  3× + rAA (or MMPX 2× per game); JINC2-sharper to the display
  resolution; RCAS gentle sharpen last. Interframe blending is OFF.
  Framing is 1080p first (6.75×, game area 1620×1080, 3:2 exact,
  pillarbox sides), with 4K (13.5×, 3240×2160) as the same chain at a
  different final target — see `OutputTarget.CURRENT_HEIGHT`.
- **Picture (Phase 2.1, experimental):** per-layer framebuffers —
  each BG and OBJ captured pre-blend and composited once at the
  display resolution (Settings → Per-layer framebuffers, off by
  default). See `CORE.md` for the core patch.
- **Picture (Phase 2.2, experimental):** tile dedup — each unique
  8×8 tile is upscaled once into a shared atlas and stamped
  everywhere, instead of upscaling whole layers (Settings → Tile
  dedup, off by default, needs per-layer framebuffers on). Same
  picture, faster. See `CORE.md` for the core patch.
- **Picture (Phase 2.7, experimental):** scroll-phase de-shimmer —
  each text BG layer's composite sample is snapped to the layer's
  tile-space phase, so scrolling backgrounds stop shimmering
  (rides the per-layer framebuffers toggle, off by default; no new
  setting, no new pass). See `PHASE-2-7-PLAN.md` in gba-4k-plan.
- **Picture (Phase 2.3, experimental):** cross-tile sampling guard —
  the atlas fill's UVs are pinned to the cell's exact 8x8 region in
  the layer texture, so the 2x shader's ±2 halo always reads the
  neighbour tile's texels (no picture change by design — the
  palette-aware tile-grid prior was investigated and rejected: it
  changes nothing on real art, or breaks the brick-wall mortar
  grid; rides the per-layer framebuffers toggle, no new setting,
  no new pass). See `PHASE-2-3-PLAN.md` in gba-4k-plan.
- **Picture (Phase 2.4, experimental):** linear-light blending in
  the layer path — the 2x stage stores linear-light colours (the
  MMPX-selected palette colour, decoded at output) and the
  composite resamples and blends in linear light, encoding back to
  sRGB at the output, so the invented colours of the fractional
  resample are perceptually-correct blends of exact palette colours
  (rides the per-layer framebuffers toggle, no new setting, no new
  pass; the index-space upscale was investigated and rejected: an
  index-equality scaler deletes the brick-wall mortar grid exactly
  as the palette-aware prior did). See `PHASE-2-4-PLAN.md` in
  gba-4k-plan.
- **Picture (Phase 2.5, experimental):** affine supersampling —
  affine BG layers (Mode 1 BG2, Mode 2 BG2/BG3) are evaluated per
  output pixel at 2x intermediate res instead of upscaling the
  1x layer, so rotated and scaled backgrounds (the Mario Kart
  road is the test case) get genuinely smoother diagonals instead
  of stair-stepped ones (rides the per-layer framebuffers toggle,
  no new setting, no new pass; affine sprites are not supersampled
  yet, and there is no 4x variant). See `PHASE-2-5-PLAN.md` in
  gba-4k-plan.
- **Device gate:** the in-app benchmark harness (Developer screen)
  measures frame delivery on the device; the Phase 1 gate is
  avg ≥ 59.5 fps, p95 ≤ 18.0 ms, dropped ≤ 1% over a 600-frame
  capture. The blind A/B protocol and fixed save-state checkpoints
  are in `docs/AB-PROTOCOL.md` and `docs/CHECKPOINTS.md`.
- **Privacy:** v1 declares no permissions. Games are user-supplied
  (imported through the system document picker, copied into the
  app's own storage); nothing leaves the device.

## Build

Local Gradle builds are not supported in this environment — CI is
the build route (`.github/workflows/android.yml`): it clones the
core fork at the pinned commit, builds the stock core and the JNI
bridge, verifies every symbol, runs the unit tests (including the
Robolectric startup gate), builds the debug APK, and enforces the
255-register dex guard. Signed release APKs are built only from
`v*` tags, using the release keystore held in CI secrets.

## Design

A hypothetical modern GBA ("the GBA grew up"): landscape-first,
indigo (`#4C2CFF`) on charcoal (`#1A191E`), clean modern sans with
mono for numbers, logo-sweep boot, cartridge-tray library, minimal
player with L/R shoulder tabs.
