# Atomic — Fixed Save-State Checkpoints

**Purpose:** every A/B comparison in Atomic compares the *identical frame* —
the same game, the same scene, the same camera position — in every app.
These definitions are the procedure for creating those checkpoints on
Robert's Pixel 10a. They are definitions, not ROMs: no ROM is supplied
here, and the save states themselves are created on the device, by
playing each game to the scene below and saving a state there.

**Slots:** save states live in slots 0–3 and are keyed by the ROM's
SHA-256, so slot 0 is free for every game — each game's primary
checkpoint lives in **slot 0**, its secondary (where defined) in
**slot 1**. In Atomic, save/load from the player overlay (Save state /
Load state use slot 0 today).

**One rule that matters:** save states are **not portable between
apps**. A state saved in Atomic cannot be loaded in mGBA, RetroArch,
or Poing!. Each app gets its *own* state, created by playing to the
same scene described below and saving there. The scene — not the file —
is the checkpoint. When you create a state in an opponent app, stand in
the same spot, facing the same way, with the same dialogue or menu open,
as the Atomic state. If a scene can be reached faster from the game's
own battery save (in-game save file) than from a fresh boot, load that
save and walk to the scene — the route from a fresh boot is given for
the case where no save exists yet.

**Warm-up:** before saving a checkpoint state, play the scene for
about 30 seconds first (walk around, let any intro animation settle).
A state saved the instant a scene loads can catch a transition frame.

---

## 1. Golden Sun — dither-heavy (slot 0, secondary slot 1)

**Why this game:** Golden Sun's painterly backgrounds and overworld are
built on checkerboard dither — gradients faked from two alternating
colours. Upscaling dither as if it were real detail is the classic
failure: it turns smooth gradients into blotchy noise. This checkpoint
is the dither test.

### Primary — Vale village centre (slot 0)

- **Scene:** the village of Vale, outdoors, in daylight, just after
  gaining control for the first time. Isaac stands in the centre of
  the village, facing north toward the Sanctum steps, with the village
  houses, paths, and townspeople in frame. No dialogue box open.
- **How to reach it from a fresh boot:** New Game → the opening
  cutscene plays (a few minutes: the storm over Vale, the boulder).
  Advance the dialogue, and control passes to Isaac in Vale. Walk to
  the middle of the village square and face north.
- **Or from a save:** load any battery save from before leaving Vale
  for the first time and walk back to the village centre.
- **Why this frame stresses the chain:** dithered ground and stone
  gradients across the whole frame; hard tile edges on the paths and
  house roofs; small NPC sprites with 1 px details; the Sanctum steps
  give a long diagonal. A chain that invents detail will speckle the
  gradients; a chain that over-smooths will melt the tile edges.

### Secondary — first random battle on the world map (slot 1)

- **Scene:** the first random battle after leaving Vale, mid-battle,
  with the swirling gradient battle background and an enemy sprite on
  screen and the battle menu open.
- **How to reach it:** leave Vale onto the world map and walk in the
  grass until a battle starts. Save the state on the first turn, with
  the menu open.
- **Why:** the battle backgrounds are the most dither-heavy frames in
  the game — large smooth gradients made entirely of dither. The exact
  enemy varies run to run; judge the gradient handling, not the enemy.

---

## 2. Pokémon FireRed — text-heavy (slot 0, secondary slot 1)

**Why this game:** FireRed lives in small text — dialogue boxes, menus,
signs, HP bars — drawn in 1 px strokes over tiled backgrounds. A chain
that smooths text goes mushy; a chain that invents edges rings the
letters. This checkpoint is the text test.

### Primary — Pallet Town sign, text box open (slot 0)

- **Scene:** Pallet Town, outdoors, in daylight. The player stands in
  front of the town sign (near the south of town, by the pond) and has
  pressed A to open it, so the sign's text box is open over the
  overworld: the small-font text, the box border, and the tiled ground
  and houses behind it are all in frame.
- **How to reach it from a fresh boot:** New Game → Professor Oak's
  introduction (answer the questions, name the player and the rival)
  → the bedroom → walk downstairs (talk to Mom or walk past) → exit
  the house into Pallet Town → walk south to the town sign → press A.
  Save the state while the text box is open.
- **Or from a save:** load any battery save from before leaving Pallet
  Town and walk to the sign.
- **Why this frame stresses the chain:** the open text box is the
  hardest small-text target in the game — thin strokes, high contrast
  against the box, tile edges directly behind it. It also tests the
  chain's honesty: the text must stay exactly as drawn, not
  "improved" into a different font weight.

### Secondary — first rival battle, first turn (slot 1)

- **Scene:** the rival battle on the road out of Pallet Town (after
  receiving the starter in Oak's lab): both battlers' sprites, the HP
  bars, and the FIGHT/POKéMON battle menu open.
- **How to reach it:** from the primary checkpoint, walk north out of
  Pallet Town; Oak stops you, takes you to the lab, you pick a starter,
  and the rival challenges you on the way out.
- **Why:** sprites + text + UI chrome in one frame — the chain must
  keep the sprites clean without softening the menu text or the HP-bar
  digits.

---

## 3. Mario Kart: Super Circuit — affine-heavy (slot 0)

**Why this game:** Super Circuit's tracks are Mode 7-style affine
planes — the road is a flat layer rotated and scaled under the karts
every frame. An upscaler that assumes a static grid smears or kinks
the rotated road; a bad final resample shimmers on every turn. This
checkpoint is the affine test.

### Primary — Mushroom Cup, Peach Circuit, first sweeper (slot 0)

- **Scene:** 1P Grand Prix → Mushroom Cup → Peach Circuit (the first
  track), 50cc, mid-race. The kart is exiting the first sweeping
  right-hand turn after the start line, so the road runs diagonally
  across the frame with the track rotated well off axis — road,
  grass, item box, and the HUD (position, lap, item slot) all visible.
- **How to reach it from a fresh boot:** title screen → 1 Player
  Grand Prix → Mushroom Cup → Peach Circuit → 50cc → race starts on
  "GO!". Drive forward through the first turn; save the state as the
  kart exits the turn with the road at a clear diagonal.
- **Or from a save:** Grand Prix progress is saved per cup; any save
  with the Mushroom Cup unlocked reaches the same track.
- **Why this frame stresses the chain:** the affine-rotated road is
  the whole picture — any scaler that melts tile edges or invents
  steps along the road edge fails here, and the fractional 6.75×/13.5×
  vertical scale makes the road shimmer if the resample is poor. The
  HUD digits test small-text honesty at the same time. The exact kart
  position varies slightly run to run; match the turn and the diagonal,
  not the pixel position.

---

## 4. V-Rally 3 — racing / scrolling stress case (slot 0)

**Why this game:** a proven stress case — fast horizontal scrolling
with roadside objects whipping past, a scrolling road, and a live
speedometer. It is the shimmer test: at Atomic's fractional vertical
scale (6.75× at 1080p, 13.5× at 4K), a scrolling background is where a
bad resample shows first. It previously exposed an off-grid-colour bug
in another app's reconstruction, which is why it is in the corpus.

### Primary — first Arcade track, fast straight (slot 0)

- **Scene:** Arcade → Quick Race → the first track offered (record its
  name when you create the state), mid-race on a fast straight: the
  road ahead, roadside trees/posts scrolling past at speed, and the
  speedometer and position HUD visible.
- **How to reach it from a fresh boot:** title screen → Arcade →
  Quick Race → pick the first track → race starts. Drive until the
  first long straight; save the state mid-straight at speed, with
  roadside objects in frame.
- **Or from a save:** any Arcade save with the track unlocked reaches
  the same stage.
- **Why this frame stresses the chain:** sustained horizontal scroll
  is the single biggest risk in the whole plan (scroll-phase shimmer
  at a fractional scale). Roadside sprites test edge stability while
  moving; the speedometer digits test small text under motion. If the
  chain shimmers here, it will shimmer everywhere.

---

## Checkpoint record

Fill this in on the device as each state is created. One row per app
(Atomic + each opponent) — the scene is the same, the state file is
each app's own.

| Game | Slot | Scene | Created in Atomic? | Created in mGBA? | Created in RetroArch? | Created in Poing!? |
|---|---|---|---|---|---|---|
| Golden Sun | 0 | Vale village centre, facing north | | | | |
| Golden Sun | 1 | First world-map battle, menu open | | | | |
| Pokémon FireRed | 0 | Pallet Town sign, text box open | | | | |
| Pokémon FireRed | 1 | First rival battle, first turn | | | | |
| Mario Kart: Super Circuit | 0 | Peach Circuit, first sweeper exit | | | | |
| V-Rally 3 | 0 | First Arcade track, fast straight | | | | |

Related: `AB-PROTOCOL.md` — how these checkpoints are used in the
blind A/B and the 60 fps gate.
