# Atomic 0.1.0-alpha.1

First skeleton build of Atomic, a standalone Game Boy Advance
emulator for Android, built on the mGBA core.

## New features

- Cartridge-tray game library: import your own `.gba` files, with
  generated cartridge labels and per-game display presets.
- Minimal player with a fading touch overlay, shoulder tabs, and a
  short logo-sweep boot when a game launches.
- Settings for the display chain, audio, storage, and developer tools,
  plus Licences and About screens.
- GBA-only by design: no other system, no network, no accounts.

## Improvements

- Landscape-first layouts throughout: the library lays out as a
  horizontal tray and the player fills the height with pillarboxed
  sides, keeping the 3:2 game picture exact.
- First framing target is 1080p (6.75x, 1620x1080 game area); the
  final resample target is a parameter, so the 4K stage (13.5x,
  3240x2160) needs no replanning.

## Bug fixes

- Various bug fixes and stability improvements.

## Maintenance

- General maintenance.
