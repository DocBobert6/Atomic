# Atomic

A standalone GBA-only remaster app for Android: the best picture
anyone's ever seen on a GBA game that wasn't officially remastered —
no texture packs, no AI, no CRT/LCD modes.

- **Package:** `app.atomic` · **Licence:** GPL-3.0 (see `LICENSE`)
- **Emulation core:** mGBA, MPL-2.0 — built stock from the fork
  [DocBobert6/mgba](https://github.com/DocBobert6/mgba), pinned commit
  `7a12d6d4b9acb14c0ae62c9166b6a2f3d08007f6` (mGBA 0.11.0).
  See `CORE.md` for the pin, the build route, and the bridge options.
  Third-party notices live in `NOTICE` (also in-app, under Licences).
- **Picture (Phase 1):** GBA colour correction in the core, before
  upscaling, tunable per game; Atomic's own de-dither at 1×; ScaleFX
  3× + rAA (or MMPX 2× per game); JINC2-sharper to the display
  resolution; RCAS gentle sharpen last. Interframe blending is OFF.
  Framing is 1080p first (6.75×, game area 1620×1080, 3:2 exact,
  pillarbox sides), with 4K (13.5×, 3240×2160) as the same chain at a
  different final target — see `OutputTarget.CURRENT_HEIGHT`.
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
