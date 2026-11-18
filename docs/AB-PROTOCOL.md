# Atomic — A/B Protocol

**Purpose:** decide, on Robert's eyes and on his Pixel 10a, whether
Atomic's picture actually beats the best existing GBA pictures — before
any further phase is built on top of it. Two gates, both must pass:
the picture gate (blind A/B) and the speed gate (60 fps, measured by
the in-app harness). First at 1080p, then the whole protocol re-run at
4K before v1 can claim the goal.

**The three reference chains to beat** (the A/B opponents):

1. **mGBA (standalone, current release) + its best shaders** — colour
   correction ON (the mGBA core option, before upscaling), then
   ScaleFX 3× (+rAA) and JINC2-sharper to display resolution. Record
   the exact mGBA version and shader preset used.
2. **RetroArch (mGBA core) + its best GBA preset** — the mGBA core with
   GBA colour correction on and the best GBA shader preset available
   (ScaleFX +rAA family, JINC2-sharper final). Record the exact
   RetroArch version, core version, and preset name used.
3. **Poing!'s current GBA picture** — edge smoothing on, and the
   reconstruction (Developer experimental option) on. Record the
   Poing! version. No internals are needed: judge it exactly as
   Robert uses it, with the visible settings as named here.

Atomic's chain under test is whatever the current build's chain is
(Developer screen → Chain under test; the exported benchmark JSON
records it). If the chain changes, the A/B re-runs.

---

## 1. Fixed checkpoints — the identical frame

- Use `CHECKPOINTS.md`: Golden Sun (Vale, slot 0), Pokémon FireRed
  (Pallet Town sign, slot 0), Mario Kart: Super Circuit (Mario Circuit
  first sweeper, slot 0), V-Rally 3 (first Arcade track, fast straight,
  slot 0). Secondary checkpoints (slot 1) are used only if the primary
  leaves a question open.
- **States are not portable between apps.** Create each app's own
  state at the same scene: same spot, same facing, same dialogue or
  menu open. The scene is the checkpoint; the file is not.
- Screenshots are the comparison material: load the checkpoint in
  each app on the same Pixel 10a, take a screenshot of the game area
  (crop the pillarbox identically in every shot, same brightness, no
  filters, no edits). Compare screenshots, not live play across apps —
  memory of a picture seen a minute ago is not a comparison.

## 2. Blind presentation

- For each game, gather the four screenshots (Atomic + the three
  opponents) and shuffle their order — randomise per game, fresh each
  round, no labels, no filenames visible while judging.
- Judge one game at a time. Pick the best picture. A second viewing
  pass is allowed; peeking at which app is which is not.
- **Win rule:** Atomic must be picked best on at least 3 of the 4
  test games, and must not be ranked worst on any game. A genuine tie
  on a game counts as a win for neither side — re-run that game with
  a fresh shuffle; if it ties twice, it is recorded as a tie and the
  other three games must all be Atomic wins.
- Write the pick down per game before moving to the next game.

## 3. Judgement criteria — what "better picture" means

General, every game: no shimmer on scroll, no ringing or halo on
high-contrast edges, no mushy text, colours natural rather than
garish, no invented detail that was not in the art.

- **Golden Sun (dither):** gradients smooth without blotch or speckle;
  dithered skies/grounds read as solid colour, not checkerboard noise;
  tile edges on paths and roofs stay clean, not melted.
- **Pokémon FireRed (text):** the sign's text box is crisp and fully
  legible; 1 px letter strokes intact, not thickened, thinned, or
  blurred; the box border is a clean line; tiles behind the box are
  not smeared into the text.
- **Mario Kart: Super Circuit (affine):** the rotated road edge is a
  smooth diagonal, not stepped or kinked; no shimmer as the track
  rotates; grass and road stay distinct; HUD digits stay crisp.
- **V-Rally 3 (scrolling):** the scrolling background is stable, not
  shimmering or crawling; roadside objects hold clean edges at speed;
  speedometer digits stay readable while moving.

## 4. The 60 fps gate (measured, not claimed)

- Run it with the in-app harness: Developer screen → Start capture,
  then play the checkpoint scene. The capture is 600 frames (~10 s)
  and finishes by itself; the result and the verdict wait on the
  Developer screen, and Export result (JSON) saves the numbers.
- **Pass:** avg ≥ 59.5 fps, p95 frame time ≤ 18.0 ms, dropped frames
  ≤ 1% of the capture (≤ 6 of 600). The Developer screen shows
  PASS/FAIL against exactly these numbers.
- **What is measured:** two clocks on the same capture — frame
  *delivery* from the emu loop (the core plus the chain keeping up
  with the GBA's 59.73 fps tick) and frame *presentation* on the main
  thread (the frames actually reaching the player, including the
  Handler post, recomposition, bitmap copy, and render-gate wait;
  the GL draw itself and vsync are in neither clock). **Pass needs
  both clocks** at the numbers above, and a capture on the fallback
  picture (GL failed) cannot pass. The export carries both interval
  lists (`delivered_intervals_ms`, `presented_intervals_ms`), so
  either clock can be recomputed, and the game / chain / draw path
  in the export are the ones live when the capture finished. The GL
  chain draws on demand from the delivered frame, so a capture taken
  while the GL chain is active is the number that counts for Phase 1
  — run the gate with the chain you are judging, and record it (the
  export carries the draw path).
- **Warm-up and heat:** play the checkpoint scene for ~30 seconds
  before starting a capture, and start from a cool phone. If the phone
  is hot from earlier play, let it cool and re-run — thermal throttle
  is a named risk for this device, and a hot run is not a verdict.
- Run one capture per test game, at the checkpoint scene, at the
  current output target. Then repeat the whole gate at 4K when the
  4K stage lands — the 1080p pass does not carry over.

## 5. Failure consequence

**If Phase 1 can't beat the best existing chains, STOP and reassess —
do not build Phases 2–3 on a losing base.** That is the plan's exit
gate, not a suggestion. A chain that loses the blind A/B, or fails the
60 fps gate, does not get carried forward because it is close, and
the next phase does not start while the current one is losing. The
reassessment is Robert's call: retune the chain, swap a stage, or stop
the project — but not build on top of a loss.

## 6. Robert's step-by-step (on the device)

1. **Create the checkpoints in Atomic** (`CHECKPOINTS.md`): play each
   game to its scene, save slot 0 (slot 1 for the secondaries). Note
   the V-Rally 3 track name.
2. **Recreate the same scenes in mGBA, RetroArch, and Poing!** — each
   app's own save state, same spot, same framing. Record each app's
   version and the exact shader/preset/settings used.
3. **Screenshot each checkpoint in each app** — same device, game area
   only, pillarbox cropped identically, no edits.
4. **Blind-judge per game** (§2, §3): shuffle, pick the best, write it
   down before the next game. Atomic needs ≥ 3 of 4, and never worst.
5. **Run the fps gate per game** (§4): warm up 30 s, capture 600
   frames at the checkpoint, read PASS/FAIL on the Developer screen,
   export the JSON for the record.
6. **Record the verdict** in the table below. Both gates must pass at
   1080p; then the whole protocol re-runs at 4K.

## 7. Results record

| Game | A/B pick (blind) | mGBA | RetroArch | Poing! | fps avg | p95 | drops | Gate |
|---|---|---|---|---|---|---|---|---|
| Golden Sun | | | | | | | | |
| Pokémon FireRed | | | | | | | | |
| Mario Kart: Super Circuit | | | | | | | | |
| V-Rally 3 | | | | | | | | |

Versions / settings used (fill in on the day):

- Atomic version + chain: ______
- mGBA version + shader preset: ______
- RetroArch version + core version + preset: ______
- Poing! version + settings: ______
- Output target: 1080p / 4K (circle one)

Related: `CHECKPOINTS.md` (the scenes), `GBA-4K-PLAN.md` Phase 1
exit gate (the rule this protocol enforces).
