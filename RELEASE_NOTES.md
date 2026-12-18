# Atomic 0.1.0-alpha.76

Standalone Game Boy Advance emulator for Android, built on the
mGBA core — with the Phase 1 display chain: GBA colour correction
in the core, original de-dither at 1x, ScaleFX 3x upscaling, and a
gentle final sharpen, targeting 1080p first. Phase 2.1 added
per-layer framebuffers, an experimental path that captures each BG
and OBJ layer pre-blend and composites once at the display
resolution. Now with Phase 2.2: tile dedup, which upscales each
unique 8x8 tile once and stamps it everywhere instead of upscaling
whole layers — the same picture, faster. Phase 2.7 adds
scroll-phase de-shimmer to the layer path: each text BG layer's
composite sample is snapped to that layer's tile-space phase, so
scrolling backgrounds stop shimmering. Phase 2.4 adds linear-light
blending to the layer path: the composite resamples and blends in
linear light, so translucent water, fog, and fade-in/out blends
are perceptually correct instead of gamma-space mixes. Phase 2.5
adds affine supersampling to the layer path: affine BG layers are
evaluated per output pixel at 2x, so rotated and scaled backgrounds
get smoother diagonals instead of stair-stepped ones. Phase 2.6 adds
mosaic re-application to the layer path: mosaic blocks are
re-applied at display resolution instead of upscaling a mosaic'd
image, so mosaic edges are crisp instead of soft and smeared.
Phase 2.8 adds bitmap-mode supersampling to the layer path:
bitmap BG2 (modes 3/4/5) is evaluated per output pixel at 2x
straight from VRAM, so scaled and rotated bitmap backgrounds get
smoother diagonals instead of stair-stepped ones. Phase 3 item
5.5 adds temporal stabilisation to the layer path: a layer that
has not changed — pixels, palette, and producer — reuses the
previous frame's upscaled output instead of being re-upscaled
every frame, so static HUDs and text stop flickering and the GPU
does less work; the picture is pixel-identical either way. Phase 3
item 5.2 adds exact dither inversion to the layer path: a
checkerboard dither on a background layer — the technique GBA games
use to fake extra gradient colours — is replaced with the exact
intended colour, so dithered gradients come out smooth instead of
checkerboarded. Phase 3 debanding adds gradient smoothing to the
layer path: a true gradient on a background layer — a sky, a fade —
is detected in palette space and smoothed with a linear-light ramp,
so the visible steps from only 32 levels per channel disappear.
Alpha.23 changes the layer path's 2x upscale from MMPX to ScaleFX:
each layer is upscaled with ScaleFX 3x and downsampled to 2x, so
diagonal edges, outlines, and text in the layer path are smooth
instead of stair-stepped — the same smoothing the Phase 1 chain
already had. The games' dither grids are preserved, and 1-pixel
details stay intact.
instead of stair-stepping across the sky. Alpha.22 fixes the
double-render flicker in the layer path: each emulated frame used
to draw twice — once per chain — because the frame's deliveries
requested a render four times and the GL thread could wake between
them, so the picture alternated between two renderings about sixty
times a second; now exactly one render is requested per frame, so
the sky, the clouds, and the HUD stop flashing. The benchmark also
now reports the chain that actually drew the frames instead of
always naming the Phase 1 chain. Alpha.24 is a stability release
for the audio and session lifecycle: a game stopped and restarted
quickly can no longer run two emulation loops at once or leak an
audio track, and an audio failure now ends cleanly instead of
crashing the app. The picture is unchanged. Alpha.25 makes the
benchmark gate measure what is actually presented, not just what
the emulator delivers: the gate now needs both the emu-loop clock
and the main-thread presentation clock to hold 60 fps, and the
export carries both interval lists so either clock can be checked.
The picture is unchanged. Alpha.26 cuts the per-frame garbage the
layer path allocates: the tile data, the palette history, and the
deband planes are now reused instead of re-allocated every frame,
so the garbage collector runs less often while a game is playing;
the new code was proven byte-identical to the old code on real
game frames before it shipped. Alpha.27 removes dead weight from
the frame path: on the layer path the per-frame bitmap copy is
skipped (the graphics thread never reads it there), and the player
screen no longer re-draws its overlay and controls sixty times a
second — only the game view updates per frame. The picture is
unchanged, and the fallback picture still draws exactly as before
when layers are off. Alpha.28 is a stability release for the session
lifecycle: leaving a game — Home, lock, or a call — now pauses
emulation and audio instead of letting them run in the background,
the battery save is written after the game thread has finished its
last frame instead of before, and closing a game no longer blocks
the screen while the game threads stop. The picture is unchanged.
Alpha.29 adds benchmark capture to the pause screen: Start capture
and Export capture now sit under the Paused message, so a capture
can start mid-game — with the layer path already up — instead of
only before booting, when the first frames still run on the
fallback picture. The picture is unchanged.
Alpha.30 hardens the GL failure path: if a frame upload or the
chain fails, the player now falls back to the plain picture with
audio instead of running with audio and a black screen, and a
rebuilt GL surface clears the failure so the chain gets a fresh
chance. The picture is unchanged. Alpha.31 hardens file handling:
game copies, save states, battery saves, and benchmark exports are
now written through a temp file and renamed into place, so an
interrupted write can no longer leave a truncated file behind;
imports refuse files over 64 MB instead of loading them whole, two
different games sharing a title no longer overwrite each other, and
a damaged library entry no longer takes down the whole list. The
picture is unchanged. Alpha.32 keeps the player controls on screen at all times: the overlay no longer fades away a few seconds after the last touch, and the game area no longer responds to taps at all — so a missed button no longer paints a ripple over the picture or pops the controls back in. The picture is unchanged.
Alpha.33 is a stability release for the session lifecycle and the player: the volume slider now actually changes the volume, and the system Back button returns to the library instead of leaving the app. The picture is unchanged. Alpha.34 locks the whole app into landscape mode: the library, the player, and Settings stay landscape either way round, so the app no longer rotates to portrait. The picture is unchanged. Alpha.35 turns per-layer framebuffers on by default: a fresh install now plays the full custom remaster mode — the layer chain — without touching any toggle. The picture is unchanged for anyone who already had layers on. Alpha.36 changes what the system Back button does: in a game it now pauses and resumes instead of leaving for the library, and in the library it takes two presses within two seconds to close the app. The picture is unchanged. Alpha.37 adds a crash report to Settings: when the app dies on an uncaught exception, reopening it and going to Settings shows the time and the stack trace of the last crash, with a Clear button — and when nothing has crashed it says so plainly, with the note that a force-stop or swipe-away kill leaves no report. The picture is unchanged. Alpha.38 removes the plain-bitmap fallback: if the graphics layer cannot start, or fails while a game is running, the player now says so with an error screen instead of quietly showing the old picture. The picture is unchanged. Alpha.39 rebuilds the
player's touch overlay from Poing!'s controls, restyled indigo on
charcoal: a D-pad or a virtual stick (your choice per game), A/B,
L/R, Start/Select, haptics with a strength slider, a layout
editor that lets you move and resize every control, and optional
fast-forward, slow-motion, and rewind buttons (hidden by default)
plus a per-game Racing mode — all without touching the picture.
Alpha.40 fixes the player's short messages staying on screen:
"State saved", "State loaded", "No saved state yet", and the
benchmark export notice now disappear after three seconds instead
of lingering until another message replaces them. The picture is
unchanged. Alpha.41 adds a "Test haptics" section to Settings →
Controls, next to the haptics toggle and strength slider: one
button per effect — press click, light click, roll tick, release
tick, shoulder click plus thud, and the envelope click — each
firing that exact effect on the real vibrator, with the word next
to it saying what happened (Played, Rejected, or Threw), and the
phone's own reported facts below (API level, vibrator, envelope
and primitive support, and the effective haptics settings). It is
a diagnostic, not a fix: no haptics behaviour changes, and the
picture is unchanged. Alpha.42 hides both system bars in a game:
the status bar (clock, battery) and the navigation bar disappear
when a game opens — including while paused and while the layout
editor is open — and come back when you leave for the library; a
swipe from the screen edge brings them back briefly and they hide
again on their own. The picture is unchanged. Alpha.43 adds
per-phase timing to the benchmark export: each captured frame now
also records how long the emulator worked, how long the frame
pacing sleep was asked for and how much it overshot, and how long
the graphics draw took, so the next capture can show whether the
slow frames are waiting on the schedule or on the work. The
picture is unchanged, and the gate numbers read the same.
Alpha.44 changes only how the layer path's picture is resampled
to the screen: the five layers are now composited at their own
2x resolution with each sprite boundary decided per 2x pixel,
and a single JINC2 resample takes that composite to the display
resolution instead of the old bilinear resample inside the
composite — so diagonal sprite edges should step less, at the
cost of a softer sprite boundary; everything else in the picture
is unchanged, and the audio is unchanged.
Alpha.45 corrects the colours at junctions in the ScaleFX pass: the
second pass used to read the edge-orientation data from the
vertically mirrored row, so at fence lattices, window frames, text
corners, and sprite boundaries it could pick the wrong neighbour's
colour; it now reads that data from the correct row. The picture
change is junction pixels only — flat areas, straight edges, and
the benchmark numbers are unchanged — and the audio is unchanged.
Alpha.46 changes only how the layer path's picture is resampled
to the screen: the single JINC2 resample is now the jinc2×xBR
hybrid final stage — xBR-lv2 upscaling to 3x, a b-spline guide, a
bilateral JINC2 resample of the 2x composite, and a deblur pass
last — so real edges should look narrower and checkerboard detail
stronger; the tradeoff is five extra graphics passes, so the frame
rate is re-measured with this build. The picture is otherwise
unchanged, and the audio is unchanged.
Alpha.47 fixes a crash-on-launch in alpha.46: the new picture
shaders wouldn't compile on this phone, so every game showed the
graphics error instead of the game. Games run again. The picture
is alpha.46's hybrid picture as designed — no other change.
Alpha.48 fixes the buttons never vibrating: the app was missing
the vibration permission, so every press failed silently. The
permission is declared now, button presses vibrate, and the
error can no longer hide — a refused vibration is logged with
its cause. No picture change.
Alpha.49 fixes the benchmark export naming the wrong upscaler:
a capture's label used to say the upscaler from the game's
launch settings, even when the layer path drew every frame with
ScaleFX — so a capture could say mmpx while every pixel was
ScaleFX. The export now names the upscaler that actually drew
the picture, proven by the draw path, so a capture's label can
never disagree with its pixels again. No picture change.
Alpha.50 removes the top bar from the player: nothing sits on
the picture while you play. Back opens a pause menu with the
game name, Resume, Save state, Load state, and the rest — back
again resumes. No picture change.
Alpha.51 adds save-state slots: save to any of Slots 1–4 from
the pause menu, and when you leave a game an Auto state
remembers where you stopped — load it from the menu when you
come back. No picture change.
Alpha.52 adds a low-pass filter to the game audio, on by
default: it softens the harsh top end the sound core's own
authors identified. Turn it off in Settings → Audio if you
prefer the raw sound. No picture change.
Alpha.53 fixes back on the Settings, Licences, Developer and
Trace screens: back used to close the app from those screens,
because they had no back handler of their own. Back now always
takes you to the previous screen — the only place it closes the
app is the library, on a second press, as before. No picture
change.
Alpha.54 removes the frame-rate gate, adds a live frame-rate
counter, and refines the release tick. Benchmark captures still
record the same numbers — average, p95, drops, and the phase
breakdown — but nothing judges a capture as passing or failing
anymore. New option in Settings → Display: show a live
frame-rate counter on screen while you play. Off by default.
And the release tick on the D-pad and stick now fires only when
your finger actually leaves the screen, and it feels like a soft
settle instead of another tick — so a roll and a release no
longer feel alike. Buttons are unchanged. No picture change.
Alpha.55 adds a per-game sound option for games that use
Nintendo's music mixer: a cleaner rebuild of the game's own
mixer, off by default. Games that support it show a small mark
on their tile, and the switch lives in the pause menu — flip it
on per game if you like what it does. It works with the
low-pass filter. No picture change.
Alpha.56 puts each game's real box art on its library tile:
the tile shows the box art letterboxed in the same box — not
stretched, not cropped, not a taller tile — fetched on Wi-Fi
from the libretro-thumbnails collection, with a snapshot of the
index bundled in the app so the first tile never waits on a
download. Tap a tile's cover to set your own cover from the
photo picker, and remove it to go back to the fetched art.
Settings → Cover art holds the fetch toggle (on by default),
the mobile-data toggle (off by default), and a manual index
refresh. A game with no art in the index keeps the generated
label. The picture in-game is unchanged, and the audio is
unchanged.
Alpha.58 locks in the remastered look: the graphics toggles are
gone — the picture is now always ScaleFX with colour correction,
de-dither, per-layer framebuffers, temporal stabilisation, dither
inversion, and debanding all on, exactly as a fresh install
played in alpha.57 — and the only picture choice left in
Settings → Display is the render resolution (Auto, 1080p, or 4K).
The Tile dedup toggle stays, off by default, until the fill-cap
fix it exists to test ships. The low-pass filter is likewise
always on, with only a strength slider in Settings → Audio (60%
is the same sound as alpha.57 with the filter on); moving the
slider changes how strongly it softens the harsh top end, and it
applies on the next launch. The picture is identical to alpha.57
with everything on or at its default, and the sound at 60% is
identical to alpha.57 with the filter on.
Alpha.59 fixes the tile-dedup fill cap, so dedup finally engages:
with the toggle on, the atlas warms up over the first frames
instead of falling back to the full upscale on every layer. The
picture is identical to the full pass — a stamped tile is the same
ScaleFX output — and the toggle stays off by default until it has
been checked on device.
Alpha.60 fixes the library tiles: tapping anywhere on a tile
launches the game (the art area used to open the cover dialog
instead, so only the title strip launched), and holding a tile
pops a menu — set or remove a custom cover, retry a failed
download, or move the controls. The default layout is now edited
directly in Settings → Controls instead of picked from a list,
the music-mixer mark on a tile is a tiny music note, and cover
art is re-checked when it should be: re-importing a game
re-checks its art, a manual index refresh re-checks the games
still without art even when the index is up to date, and a zip
named after a set still matches by the name of the game inside
it. The picture and audio are unchanged.
Alpha.61 wires the core's colour correction on for real, and adds a
colour profile: Off, 2019, or the April 2026 re-scan. The correction
was never actually running before this build — the bridge seeded it
off and nothing ever switched it on, so the picture was raw
uncorrected GBA colour and the 50% in Settings was a label only.
Off keeps today's picture exactly; 2019 is the original GBA colour
correction the plan always intended; 2026 is the April 2026
re-measured colours, brighter in the mids and shadows. The profile
flips instantly while you play, from Settings or the pause menu.
Tile dedup is now on by default — the fill-cap fix proved it safe,
and the picture is identical with it on.
Alpha.62 fixes screen fades: the composite used to fade in linear
light, but the hardware fades the encoded colour, so transitions
ran too bright in the mids and on dark blues. Fades now track the
original hardware; the Madden 06 wash is the game's own flash and
stays, slightly reduced. Nothing else changes — non-fade frames
are untouched.

## New features

- The remastered look is now the app: the graphics toggles are
  gone from Settings → Display, and the picture is always the
  full remaster — ScaleFX upscaling, colour correction, de-dither,
  per-layer framebuffers, temporal stabilisation, dither inversion,
  and debanding, all on — exactly as a fresh install played in
  alpha.57. The only picture choice left is the render resolution:
  Auto, 1080p, or 4K. If you had picked a different upscaler or
  turned any of those off, the locked picture applies now — the
  old settings are ignored, not deleted. The Tile dedup toggle
  stays, off by default. The low-pass filter in Settings → Audio
  is likewise always on, with only a strength slider (5–95%, at
  60% by default — the same sound as alpha.57 with the filter on):
  a higher value softens the harsh top end more, and it applies
  on the next launch. The picture is unchanged from alpha.57 with
  everything on or at its default.
- Physical gamepad support: pair a Bluetooth or USB gamepad and
  play with it — D-pad, left stick, A, B, Start, Select, L and R
  all work in the game, alongside the touch controls (hold a
  direction on the pad and tap A on the screen at the same time —
  both reach the game). Nothing to turn on: a paired pad simply
  works, and with no pad connected touch is exactly as before.
  Back still pauses, and pausing while holding a pad button never
  leaves it stuck. X, Y, L2 and R2 do nothing in this build —
  the GBA has no X/Y and there is no turbo for them to drive.
  The picture and audio are unchanged.
- A "Default layout" editor in Settings → Controls: arrange the
  layout games with no saved layout of their own use, exactly as
  you like — move and resize the controls in the same editor as
  in-game Move controls, and press Done to save it. Every game
  without its own layout uses it; a game with its own saved
  layout is unaffected. "Factory default" clears your custom
  default and restores the factory layout.
- Real box art on the library tiles: each game shows its box
  art letterboxed in the same tile box — not stretched, not
  cropped, not taller. Art downloads on unmetered Wi-Fi from
  the libretro-thumbnails collection (a snapshot of the index
  ships in the app, so the first tile never waits on a
  download); tapping anywhere on a tile launches the game, and
  holding a tile pops a menu — set your own cover from the photo
  picker (it shows instead of the fetched art), remove it, retry
  a failed download, or move the controls. A game with no art
  keeps the generated label, and removing the game removes its
  custom cover too. Settings → Cover art holds the fetch toggle
  (on by default), the mobile-data toggle (off by default), and
  a manual index refresh, which now re-checks the games still
  without art even when the index is up to date; re-importing a
  game re-checks its art too, and a zip named after a set still
  matches by the name of the game inside it. The picture
  in-game is unchanged, and the audio is unchanged.
- New per-game sound option, for games that use Nintendo's
  music mixer: a cleaner rebuild of the game's own mixer, off
  by default. Games that support it show a tiny music note on
  their tile. Flip it on per game if you like what it does — it works
  with the low-pass filter. No picture change.
- A live frame-rate counter, off by default: turn it on in
  Settings → Display and a small delivered-fps readout shows at
  the top of the screen while you play, updating twice a second.
  During a benchmark capture the benchmark line shows instead.
  The picture is unchanged.
- Rebuilt touch overlay, restyled indigo on charcoal: the D-pad,
  A/B, L/R, Start/Select, and a virtual stick (Settings → Controls
  switches the left side between D-pad and stick, per game if you
  like) now sit on flat charcoal with indigo highlights, and every
  control can be moved and resized in the layout editor (Paused →
  Move controls) — changes are a draft until you press Done, so
  Back discards them, and a per-game layout is remembered for that
  game. Haptics are on by default with a strength slider, the stick
  has an adjustable dead zone and optional proportional steering
  (a half-tilted stick pulses the direction instead of holding it),
  and fast-forward (2x/3x/4x), slow-motion, and rewind buttons can
  be shown from Settings → Controls — all three hidden by default.
  A per-game Racing mode in the editor switches the game to the
  stick with a wider dead zone. The picture is unchanged.
- Debanding for background layers (behind a new
  "Debanding" toggle in Settings, on by default): when
  per-layer framebuffers are on, a true gradient on a text
  background layer — a sky, a fade — is detected in palette space
  and smoothed with a linear-light ramp between its first and last
  band colours, so the visible steps from only 32 levels per
  channel disappear instead of stair-stepping across the sky.
  Only true gradients smooth: flat art, cel-shaded discs, curved
  cylinders, brick walls, text, and checkerboard dither are left
  exactly as they are, and a per-game preset can turn it off for
  any game. Inert when per-layer framebuffers are off.
- Exact dither inversion for background layers (behind a new
  "Dither inversion" toggle in Settings, on by default): when
  per-layer framebuffers are on, a checkerboard dither on a text
  background layer is replaced with the exact intended colour —
  the average of the two dither colours, in linear light — so
  dithered gradients (skies, water, fades) come out smooth
  instead of checkerboarded. Only real dithers invert: uniform
  checkerboard textures, brick walls, text, and isolated speckles
  are left exactly as they are, and a per-game preset can turn it
  off for any game that uses dither as a texture. Inert when
  per-layer framebuffers are off.
- Temporal stabilisation for static layers (behind a new
  "Temporal stabilisation" toggle in Settings, on by default):
  when per-layer framebuffers are on, a layer that has not
  changed since the previous frame — its pixels, its palette,
  and the way it was produced — reuses the previous frame's
  upscaled output instead of being re-upscaled, so static HUDs,
  text, and menus stop flickering and the GPU skips up to five
  upscale passes per frame. Palette-animated layers (blinking
  cursors, pulsing text) and moving sprites are detected as
  changed and keep rendering every frame, so nothing looks
  frozen. The picture is pixel-identical with the toggle on or
  off; only the GPU work changes. Inert when per-layer
  framebuffers are off.
- Bitmap-mode supersampling for scaled and rotated bitmap
  backgrounds (experimental, rides the per-layer framebuffers
  toggle — no new setting): when per-layer framebuffers are on, a
  bitmap BG2 (modes 3/4/5 — the fullscreen bitmap modes a minority
  of games use) is evaluated per output pixel at 2x intermediate
  res straight from VRAM instead of upscaling the 1x layer, so the
  diagonals of scaled and rotated bitmaps come out genuinely
  smoother instead of stair-stepped. Identity (1:1) bitmaps and
  mosaic-on bitmap frames keep the existing pass.
- Mosaic effects (battle swirls, fades) are now re-applied at
  display resolution in the layer path: mosaic blocks have crisp
  edges instead of the soft, smeared look, on both text and sprite
  layers. (Experimental — rides the per-layer framebuffers toggle.)
- Affine supersampling for rotated and scaled backgrounds
  (experimental, rides the per-layer framebuffers toggle — no new
  setting): when per-layer framebuffers are on, affine BG layers
  (Mode 1 BG2, Mode 2 BG2/BG3) are evaluated per output pixel at
  2x intermediate res instead of upscaling the 1x layer, so the
  diagonals of rotated backgrounds — the Mario Kart road is the
  test case — come out genuinely smoother instead of stair-stepped.
  Affine sprites are not supersampled yet, and there is no 4x
  variant.
- Tile dedup (experimental, off by default): Settings → Tile
  dedup. When on (and per-layer framebuffers are on), the core
  records a per-layer tile-key grid and the app upscales each
  unique 8x8 tile once into a shared atlas, then stamps it
  everywhere a cell needs it — instead of MMPX-upscaling whole
  layers. The picture is pixel-identical to the layer path; the
  win is frame time, especially at 4K. Applies on the next
  launch. Affine, mosaic, raster-band and bitmap layers keep
  their full-screen pass, and OBJ is never deduped.
- Per-layer framebuffers (experimental, on by default): Settings →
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
- Minimal player with an always-on touch overlay, shoulder tabs, and a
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
- Crash report in Settings: when the app dies on an uncaught
  exception, reopening it and going to Settings shows the time
  and the stack trace of the last crash, with a Clear button to
  remove it. When nothing has crashed it says "No crash
  recorded" — never "no crash happened" — with the plain note
  that a force-stop or swipe-away kill leaves no report, and
  that a native crash in the game core leaves none either.
  Local only: no send, no network, no new permission.
- On a rejected header, the trace now names the failing check
  (logo mismatch position with expected and actual bytes, fixed
  byte, stored vs computed checksum), shows the title bytes as
  text, and dumps the full 192-byte header as hex — so the next
  failed import screenshot shows the actual bytes.
- GBA-only by design: no other system, no network, no accounts.
- Colour profile (Settings → Display, and in the pause menu while you
  play): Off, 2019, or 2026 re-scan. Off keeps today's picture — the
  colour correction was never actually running before this build, so
  Off is exactly what you have been seeing. 2019 is the original GBA
  colour correction the plan always intended; 2026 is the April 2026
  re-measured colours, brighter in the mids and shadows with bluer
  greens. Flips apply instantly while you play; Off is the default,
  so nothing changes on update.

## Improvements

- Tapping anywhere on a game tile now launches the game: the art
  area used to open the cover dialog instead, so only the title
  strip launched. Holding a tile now pops a menu — set or remove
  a custom cover, retry a failed cover download, or move the
  controls (which opens the game with the layout editor open).
  The tray still scrolls as before.
- Cover art is re-checked when it should be: re-importing a game
  re-checks its art instead of leaving the old no-art verdict in
  place, a manual index refresh re-checks the games still without
  art even when the index is up to date, and a zip named after a
  set still matches by the name of the game inside it.
- Settings headings — and the Licences, Developer, and Import
  trace screens — now clear the status-bar clock instead of
  sitting under it.
- The release tick on the D-pad and stick now fires only when
  your finger actually leaves the screen, and it feels like a
  soft settle instead of another tick — so a roll and a release
  no longer feel alike. Sliding back to neutral while still
  touching stops the direction with no tick. Buttons are
  unchanged. The picture is unchanged.
- Benchmark captures no longer carry a pass/fail verdict: the
  frame-rate gate is gone, so the Developer screen and the
  exported file show the numbers — average, p95, drops, and the
  phase breakdown — with nothing judging them. The picture is
  unchanged.
- The buttons vibrate now: the app never declared the vibration
  permission, so every vibrate call was refused and every press
  failed silently — the "Test haptics" probe in Settings showed
  Threw for all six effects. The permission is declared, so the
  D-pad, A/B, L/R, Start/Select, and stick clicks and ticks play
  as designed, and a refused vibration is now logged with its
  cause instead of disappearing. The picture is unchanged, and
  the audio is unchanged.
- The layer path's final resample is now the jinc2×xBR hybrid: the
  2x composite is upscaled 3x with xBR-lv2, brought back to the
  display resolution as a b-spline guide, and resampled with a
  bilateral JINC2 pass that follows the guide on edges and behaves
  like plain JINC2 on flat areas, with a deblur pass last —
  measured on the host proof, real edges narrow from 1.36 px to
  1.02 px wide, checkerboard detail rises from 1.134 to 1.204, and
  sine-grating detail at 0.2 cycles per pixel rises from 0.9615 to
  0.9827, with no gate regression and the two-layer sprite boundary
  unchanged at 0.60 px. The cost is five extra graphics passes, so
  the frame rate is re-measured with this build; the sharpening
  strength is unchanged, and nothing else in the picture moves.
- The ScaleFX pass-2 junction colours are now correct: the pass
  used to combine each pixel's strength with the edge data of the
  vertically mirrored row, so where a horizontal and a vertical
  edge meet it could draw the wrong arm's colour — measured on
  the host proof, the wrong colour at a two-colour corner was
  128 LSB off at 3x (58 LSB at 2x), and on real game art up to
  8% of a layer's pixels changed, all of them at junctions. The
  pass now samples the edge data at the mirrored coordinates, so
  it draws the true junction colour; the stair, checker, and
  thin-stroke numbers are unchanged, and nothing else in the
  picture moves.
- The layer path's final resample is now JINC2 instead of
  bilinear: the layers are composited at 2x with each sprite
  boundary decided per 2x pixel, and one JINC2 pass resamples
  that composite to the display resolution — measured on the
  host proof, a diagonal sprite-boundary edge steps 0.58 px
  instead of 0.98 px, a single-layer diagonal stays at 0.24 px,
  and checkerboard detail is kept (in fact slightly stronger),
  with flat areas still exactly flat. The tradeoff, also
  measured: the sprite boundary itself is softer (about 4 px
  wide instead of about 1.3 px), so whether it looks better is
  a judgement for the eye, not the numbers. The sharpening
  strength is unchanged, and nothing else in the picture moves.
- The benchmark export now carries per-phase timing for every
  captured frame: emulator work, sleep requested and overshoot,
  and GL draw time, alongside the delivered and presented interval
  lists, with a per-phase mean and p95 summary and a count of slow
  frames that were sleep-bound vs work-bound — so the next capture
  can show whether the frame-time tail is scheduling or work. The
  capture, the gate, and the picture are unchanged.
- In a game the status bar and the navigation bar are now hidden
  completely, so the game fills the whole screen: they hide when
  a game opens and stay hidden while paused and while the layout
  editor is open, come back when you leave for the library, and a
  swipe from the screen edge brings them back briefly before they
  hide again on their own. The top row, the transient messages,
  and the benchmark line sit where they always did — the layout
  does not move when the bars hide or show. The library,
  Settings, Licences, Developer, and Trace screens are unchanged,
  and the picture is unchanged.
- Settings → Controls now has a "Test haptics" section for finding
  out why the haptics do not feel right on a phone: six buttons,
  one per effect (press click, light click, roll tick, release
  tick, shoulder click plus thud, envelope click), each firing
  that exact effect on the real vibrator through the same
  haptics settings above, with the outcome of the last fire
  shown next to the button — Played, Rejected, or Threw — and
  the phone's own reported facts underneath (Android API level,
  whether it has a vibrator, whether envelope effects and the
  CLICK, TICK, and THUD primitives are supported, and the
  effective haptics enabled and strength). No haptics behaviour
  changes: the game still plays exactly what it played, silently.
  The picture is unchanged.
- The player's short messages now disappear on their own after three
  seconds: "State saved", "State loaded", "No saved state yet", and
  the benchmark export notice used to stay on screen until another
  message replaced them; a new message still gets its own full three
  seconds, and the error screen is unchanged. The picture is
  unchanged.
- If the graphics layer cannot start, or fails while a game is
  running, the player now says so instead of quietly showing the
  old picture: an error screen names the problem, with a Back
  button to the library. The game stops when the error shows, so
  there is no sound without a picture. Normal games are
  unchanged.
- The volume slider in Settings → Audio now actually changes the volume: it drives the game's audio track, so a game launched after moving the slider plays at that level. It applies on the next launch, like the other settings.
- The system Back button in a game now pauses the game and shows the Paused screen instead of leaving for the library, and a second press while paused resumes the game; in the library, one press shows "Press back again to exit" and a second press within two seconds closes the app. The Back button in the player itself still returns to the library, and your place in the library is kept when the screen turns or the font size changes.
- The app is now locked into landscape mode: the library, the player, and Settings stay in landscape either way round — rotating the phone no longer flips the app to portrait, and rotating between the two landscape orientations does not restart anything. The picture is unchanged.
- Per-layer framebuffers are now on by default: a fresh install plays the full custom remaster mode — the layer chain — without touching any toggle. The toggle in Settings → Display still turns them off, and an explicit OFF stays off across launches. The picture is unchanged for anyone who already had layers on.
- Benchmark captures can now start from the pause screen: with a
  game paused, "Start capture" arms a 600-frame capture that
  records once play resumes — mid-game, with the layer path
  already up — and "Export capture" saves the finished capture to
  Downloads/benchmarks without leaving the game. A capture used
  to start only from the Developer screen before booting, so its
  first frames ran on the fallback picture before the layer path
  engaged and the capture straddled two draw paths. The buttons
  say what they will do: Start is disabled while a capture runs
  and shows its progress, and Export is disabled until a capture
  has finished, with the reason shown.
- The benchmark gate now measures what is actually presented, not
  just what the emulator delivers: a capture used to pass on the
  emu loop's frame pacing alone, even if the frames never reached
  the screen on pace. The gate now needs both clocks — delivery
  from the emu loop and presentation on the main thread — to hold
  60 fps, and the export carries both interval lists so either one
  can be checked. A capture on the fallback picture can no longer
  pass, and the game and chain in the export are the ones live
  when the capture finished.
- Outlines, text, and borders in the per-layer path are smooth
  again: the layer chain's 2x upscale is now ScaleFX (3x, then a
  downsample to 2x) instead of MMPX, so diagonal edges are drawn
  with smooth interpolated slopes instead of hard stair-steps — the
  roughness that showed up once every frame was the layer chain.
  The games' dither grids are preserved (they are part of the art,
  not noise), and 1-pixel details stay intact. The Phase 1 chain
  is unchanged.
- Blends in the per-layer path are now done in linear light: the
  2x upscale stores linear-light colours (the exact palette colour,
  decoded at output) and the composite resamples and blends in
  linear light, encoding back to sRGB at the end — so translucent
  water and fog, alpha-blended sprites, and fade-in/out blends are
  perceptually-correct mixes of exact palette colours instead of
  gamma-space mixes. Flat areas are bit-identical to before; only
  blend and edge pixels move. The Phase 1 chain is unchanged.
- Scrolling backgrounds in the per-layer path no longer shimmer:
  each text BG layer's composite sample is now snapped to that
  layer's tile-space phase, so a tile (and a dither cell) always
  lands on the same output-pixel phase as scroll advances instead
  of cycling through bilinear weights. Static frames at tile-aligned
  scroll are bit-identical to before; off-phase scroll moves by
  less than one output pixel. The Phase 1 chain is unchanged and
  still shimmers when per-layer framebuffers are off, and sprite
  edges may still breathe while sprites move (per-sprite sub-pixel
  positioning is off by design).
- Landscape-first layouts throughout: the library lays out as a
  horizontal tray and the player fills the height with pillarboxed
  sides, keeping the 3:2 game picture exact.
- First framing target is 1080p (6.75x, 1620x1080 game area); the
  4K stage (13.5x, 3240x2160) is now selectable in Settings as the
  Render resolution, so the Phase 1 gate can be re-run at 4K on a
  1080p display.
- The core is mGBA 0.11.0 plus the Atomic Phase 2.1 patch (per-layer
  capture at the composite funnel, pre-blend colours only, with
  per-scanline metadata), the Phase 2.2 patch (per-layer tile-key
  grid with palette/VRAM versions, recorded at the tile fetch), and
  BG2CNT/BG3CNT geometry the affine shader reads, recorded at the
  per-scanline snapshot), and the Phase 2.6 patch (the per-BG
  mosaic-enable byte and the OBJ mosaic flag bit the composite
  shader reads to re-apply mosaic at display resolution), and the
  Phase 3 5.10 patch (the per-scanline BG0CNT/BG1CNT export the
  motion field reads); the
  composited frame path is untouched, so the Phase 1 picture is
  unchanged when layers are off.
- Tile dedup is now on by default (Settings → Display): it upscales
  each unique 8x8 tile once and reuses it everywhere, instead of
  upscaling whole layers — the same picture, less work. A game with
  its own setting keeps it.
- Screen fades (transitions between scenes) now track the original
  hardware more closely: the fade used to run in linear light,
  which over-brightened mid colours and dark blues; it now fades
  the encoded colour first, as the hardware does. The picture is
  otherwise unchanged.
- Affine sprites — rotated and scaled sprites in games like Mario
  Kart now render smoothly — and the cleaner-music glyph is bigger,
  with its switch in the pause menu where it belongs.
- Library tiles now show the game's full name — the cover-art title
  when there is one, otherwise the filename, instead of the
  12-character header title — on two lines. A long-press menu's
  Rename lets you give a game your own name, which also shows in
  the pause menu. And the tile's background is now a blurred,
  darkened copy of the same box art, instead of blank space around
  a narrower cover.
- If a game's affine sprites stop the graphics layer, the game now
  keeps playing instead of showing a black screen: the sprite layer
  falls back to the plain upscale for the session, and the exact
  failure is recorded — which shader failed, the compiler's own
  message, the game, the device and the GPU — ready to export as
  a text file in Downloads from a button on the error screen or
  from the new Settings → Graphics failure report section. The
  fallback is TEMPORARY and goes away once the exported evidence
  names the root cause. The shader fault itself is also corrected
  in this build: its own comment closed early and left stray text
  where the compiler did not expect it, so the three games that
  stopped on alpha.63 should play again with their sprites
  upscaled.
- The affine-sprite pass is off in this build: on alpha.65 it drew
  rotated and scaled sprites upside-down and mirrored, so the
  sprite layer is back to the plain upscale — the same picture as
  alpha.62 — while the pass itself is fixed properly. The failure
  export and the temporary fallback stay in place.
- A wrong picture with no error can now be reported: "Report
  picture problem" in the pause menu captures the frame exactly
  as shown, plus the 1x frame before the upscale, and saves the
  bundle — the game, the chain, the settings, the device and the
  GPU — to Downloads/picture-report, ready to send on. The same
  bundle can be re-exported from the new Settings → Picture
  problem report section. The failure export stays for things
  that throw; this one is for a picture that draws wrong in
  silence.
- The music note on marked games is bigger and off the art: it now
  sits at 24sp in the tile next to the game name instead of
  16sp on the art's corner. The hold-menu line explaining it and
  the pause-menu switch stay as they were.
- The pause menu is two pages now instead of one long list: the
  first page holds Resume, Save state, Load state, Move controls,
  Exit to library, and a More options button — nothing else — and
  the More options page holds the colour profile, the cleaner-music
  switch on games that support it, Report picture problem, and the
  benchmark capture buttons. Back from the More options page
  returns to the first page; back from the first page resumes the
  game, as before. Nothing scrolls and nothing is cut off at the
  bottom anymore: the report button used to sit below the fold,
  reachable only by scrolling.
- The music note on a marked game's tile is now a drawn pixel-art
  eighth note instead of the text ♪ — same 24dp size, same place
  next to the game name, marked games only. The hold-menu line
  explaining it and the pause-menu switch keep their text ♪ as
  they were.
- The music note on a marked game's tile is redrawn smaller and
  slimmer: the same drawn pixel-art eighth note, now at 16dp with
  a one-cell stem, in the same place next to the game name. The
  24dp note read too large and thick on the tile; the redraw
  keeps the pixel style and still reads as a note at a glance.
- Affine sprites are fixed: the sprite layer renders the right
  way up, upscaled — the alpha.63 promise, now real. The flip
  was in the pass-through, not the affine math: the upscaled
  sprite texture is written flipped once, and the shader sampled
  it as if it were not. The pass is re-enabled.
- The temporary graphics fallback is gone: the final product
  never silently degrades to the plain upscale — if a shader
  fails, the game shows the honest error screen with the failure
  export, as it should. The picture is unchanged.
- The phone runs cooler on static screens — title screens, menus,
  and dialogue boxes: when the emulated frame has not changed at
  all, the picture is re-presented instead of redrawn, so the
  graphics chain rests instead of running the same frame again.
  The picture itself is identical — the exact same frame is
  shown — and a scrolling game never skips: any change, any
  input, or any fade draws fresh, and a full fresh draw happens
  at least every 30 frames.
- The flicker the cooler static screens could cause during a fade
  is fixed: a fade-in now plays smoothly, because the re-present
  check now sees fades and background-memory changes too — a
  frame is only re-presented when the picture is truly unchanged.
  Static screens still run cooler.
- Other apps can now launch a game straight into Atomic: a
  library frontend or file manager handing over a .gba or .zip
  boots directly into that game (it is imported into the library
  exactly as if you had picked it, so saves and covers work as
  usual), and back from the game lands in the library. A file
  Atomic cannot open — unreadable, or not a Game Boy Advance
  game — opens the library with a message saying why instead.

## Bug fixes

- Fixed the flashing in the layer path: with per-layer framebuffers
  on, each emulated frame was drawn twice — once from the composited
  frame and once from the layers — because the frame's four
  deliveries each requested a render and the GL thread could wake
  between them, so the picture alternated between two renderings
  about sixty times a second (the sky, the clouds, and the HUD
  flashing). Now exactly one render is requested per completed
  frame, so every frame is drawn once, from the layers, and the
  flashing is gone. The picture itself is unchanged — the layer
  chain already drew the frame correctly on its turns; it just
  drew it twice.
- The benchmark now reports the chain that actually drew the frames:
  with per-layer framebuffers on, a capture's JSON used to say the
  Phase 1 chain even though the layer chain drew every frame. It
  now names the layer chain when the layer path drew.

- Benchmark results now export to Downloads/benchmarks, where the file can actually be found: "Export result (JSON)" used to save to the app's private storage, which no file manager can see, while the button claimed "Saved to benchmarks/...". The export now goes to the shared Downloads folder on Android 10+, and the message names the true location.
- Fixed a crash when closing a game while a benchmark capture was running: the audio track was stopped twice — once by the audio thread and once as the game closed — and the second stop crashed the app. The audio track now has exactly one owner, and closing a game also cancels any running capture.
- Tile dedup now engages when the toggle is on: the per-frame fill cap used to count every missed cell, so with a cold atlas it was always exhausted and every layer fell back to the full upscale. It now counts distinct tiles, so the atlas warms up over the first frames and layers stamp from it after that. The picture is identical — a stamped tile is the same ScaleFX output the full pass would have produced — and the toggle stays off by default.
- Various bug fixes and stability improvements.
- Further bug fixes and stability improvements.
- Additional bug fixes and stability improvements.
- More bug fixes and stability improvements.

## Maintenance

- General maintenance.
