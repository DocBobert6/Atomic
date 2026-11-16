# Atomic — core

## What the core is

Atomic emulates the Game Boy Advance, and only the Game Boy Advance,
with the **mGBA** core, version **0.11.0**.

- Upstream project: https://github.com/mgba-emu/mgba
- Fork used by Atomic: https://github.com/DocBobert6/mgba (public)
- Pinned commit: `7a12d6d4b9acb14c0ae62c9166b6a2f3d08007f6`
- Licence: Mozilla Public License, version 2.0 (MPL-2.0).
  The core's `LICENSE` file is the full MPL-2.0 text.

## How it is built

The core is **not vendored** in this repository. CI clones the fork,
checks out the pinned commit, and builds it stock and untouched:

```
git clone --filter=blob:none https://github.com/DocBobert6/mgba.git core/mgba
git -C core/mgba checkout 7a12d6d4b9acb14c0ae62c9166b6a2f3d08007f6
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
libretro core (`-DLIBMGBA_ONLY=ON -DBUILD_LIBRETRO=ON`); Atomic adds
nothing to the core build itself.

Atomic talks to the core only through the libretro API, a public
standard defined in mgba's own tree
(`src/platform/libretro/libretro.h`). The Kotlin `Bridge` object
(`app/src/main/java/app/atomic/Bridge.kt`) is a thin JNI binding over
those operations: init, load game, run frame, read frame, read audio,
set input, set option, save states, save RAM, RTC, unload, deinit.

## Changing the core

Core changes happen in the fork, never in this repository. Atomic
picks them up by bumping the pinned commit in two places, together:

1. `.github/workflows/android.yml` (`CORE_PIN` environment variable)
2. This file, plus the pin line in `NOTICE`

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
