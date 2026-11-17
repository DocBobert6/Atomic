#!/usr/bin/env python3
"""Adapt Atomic Phase 1 research GLSL (libretro, MIT) to GLES 3.00.

Reads the fetched research copies under ~/workspace/atomic/research/shaders
(NEVER mdapt — unlicensed, not read by this script) and writes split
vertex/fragment pairs under app/src/main/assets/shaders/.

Adaptation, per file:
  * `#version 130` -> `#version 300 es` (first line of each output).
  * `#pragma parameter ...` lines dropped (RetroArch-only; defaults in the
    code are the shipped values, except RCAS — see below).
  * The single combined file is split at `#elif defined(FRAGMENT)` into
    .vert (VERTEX branch) and .frag (FRAGMENT branch). The leading comment
    block (which carries the MIT licence) is kept in BOTH outputs.
  * JINC2-sharper: `FragColor.xyz = color;` -> `FragColor = vec4(color, 1.0);`
    (the original left alpha unwritten).
  * RCAS (fsr-pass1): FSR_SHARPENING 0.2 -> 0.9. The parameter doc says
    "Lower = Sharper"; 0.2 is FSR's fairly aggressive default. Atomic wants
    the final sharpen GENTLE (plan: sharpen last, gently), so the constant
    is retuned here and the change is recorded in the file header.
  * Nothing else in the shader bodies is changed: the GL_ES branches the
    originals already carry (texture(), varyings, precision) are exactly
    what ES 3.00 needs, and __VERSION__ is 300 so the >=130 branches win.

Run from the repo root: python3 scripts/adapt-shaders.py (or by path).
Idempotent: re-running overwrites the same outputs.
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / "research" / "shaders"
OUT = ROOT / "app" / "src" / "main" / "assets" / "shaders"

# (research relative path, output stem)
FILES = [
    ("scalefx/scalefx-pass0.glsl", "scalefx-pass0"),
    ("scalefx/scalefx-pass1.glsl", "scalefx-pass1"),
    ("scalefx/scalefx-pass2.glsl", "scalefx-pass2"),
    ("scalefx/scalefx-pass3.glsl", "scalefx-pass3"),
    ("scalefx/scalefx-pass4.glsl", "scalefx-pass4"),
    ("raa/reverse-aa-post3x-pass0.glsl", "raa-pass0"),
    ("raa/reverse-aa-post3x-pass1.glsl", "raa-pass1"),
    ("jinc2/jinc2-sharper.glsl", "jinc2-sharper"),
    ("rcas/fsr-pass1-rcas.glsl", "rcas"),
]

ATOMIC_NOTE = """\
// Atomic adaptation: split from the combined RetroArch GLSL source into
// separate ES 3.00 vertex/fragment files; `#version 130` replaced with
// `#version 300 es`; RetroArch `#pragma parameter` lines removed (the
// in-code defaults are the shipped values). Shader bodies are otherwise
// unchanged from the MIT-licensed original (see licence header below).
"""


def split_combined(text: str, name: str):
    lines = text.splitlines()
    # Drop the desktop #version line and RetroArch parameter pragmas.
    lines = [ln for ln in lines
             if not ln.startswith("#version")
             and not ln.lstrip().startswith("#pragma parameter")]
    text = "\n".join(lines)
    m_vert = re.search(r"#if defined\(VERTEX\)", text)
    m_frag = re.search(r"#elif defined\(FRAGMENT\)", text)
    if not m_vert or not m_frag:
        raise SystemExit(f"{name}: VERTEX/FRAGMENT split markers not found")
    leading = text[:m_vert.start()].rstrip() + "\n"
    vert = text[m_vert.end():m_frag.start()]
    frag = text[m_frag.end():]
    # Drop the final #endif (and anything after it) from the fragment.
    frag = re.sub(r"#endif\s*$", "", frag.rstrip()) + "\n"
    vert = vert.rstrip() + "\n"
    return leading, vert, frag


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    for rel, stem in FILES:
        src = SRC / rel
        if not src.exists():
            raise SystemExit(f"missing research source: {src}")
        if "mdapt" in rel:
            raise SystemExit("refusing mdapt (unlicensed)")
        leading, vert, frag = split_combined(src.read_text(), rel)
        if stem == "jinc2-sharper":
            if "FragColor.xyz = color;" not in frag:
                raise SystemExit("jinc2 alpha patch anchor missing")
            frag = frag.replace("FragColor.xyz = color;",
                                "FragColor = vec4(color, 1.0);")
        if stem == "rcas":
            if "#define FSR_SHARPENING 0.2" not in frag:
                raise SystemExit("rcas sharpening anchor missing")
            frag = frag.replace("#define FSR_SHARPENING 0.2",
                                "#define FSR_SHARPENING 0.9  // Atomic: gentle; "
                                "FSR default 0.2 is sharper (lower = sharper)")
        if stem.startswith("raa-"):
            # ES 3.00 (and glslang) rejects an int scalar times a float
            # vector (`7 * vec3`); the desktop original relied on a loose
            # compiler accepting it. Same value, float literals.
            old = "t = (7 * (df[1] + df[2]) - 3 * (df[0] + df[3])) / 16;"
            if old not in frag:
                raise SystemExit(f"{stem}: rAA tilt anchor missing")
            frag = frag.replace(
                old, "t = (7.0 * (df[1] + df[2]) - 3.0 * (df[0] + df[3])) / 16.0;")
            # Same class of strictness error: ivec2 components used in
            # float arithmetic (`i1.x - 1.0`). Cast explicitly.
            old_dw = ("float dw = (i1.x == 0 || i1.y == 0) ? 0.0 : "
                      "2.0 * ((i1.x-1.0)/(i1.x+i1.y-2.0)) - 1.0;")
            if old_dw not in frag:
                raise SystemExit(f"{stem}: rAA dw anchor missing")
            frag = frag.replace(
                old_dw,
                "float dw = (i1.x == 0 || i1.y == 0) ? 0.0 : 2.0 * "
                "((float(i1.x)-1.0)/(float(i1.x)+float(i1.y)-2.0)) - 1.0;")
            # `scl` is a const int used in float arithmetic on the res line.
            old_res = "vec3 res = TX(0) + (scl-1.0)/scl * sw*dw * t;"
            if old_res not in frag:
                raise SystemExit(f"{stem}: rAA res anchor missing")
            frag = frag.replace(
                old_res,
                "vec3 res = TX(0) + (float(scl)-1.0)/float(scl) * sw*dw * t;")
        header = ("#version 300 es\n"
                  "precision highp float;\n"
                  "precision highp int;\n"
                  + ATOMIC_NOTE + leading)
        (OUT / f"{stem}.vert").write_text(header + vert)
        (OUT / f"{stem}.frag").write_text(header + frag)
        print(f"wrote {stem}.vert/.frag from {rel}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
