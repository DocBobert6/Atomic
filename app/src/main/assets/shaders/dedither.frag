#version 300 es
precision highp float;
precision highp int;

// Atomic — de-dither, 1x pre-pass (Atomic's own code).
//
// GBA games fake extra colours and fake transparency with 2x2
// checkerboard dither. Upscaling that checkerboard as if it were real
// detail is the classic failure, so this pass runs FIRST, at 1x,
// before any scaler — and nowhere else in the chain.
//
// Algorithm (written from the dither-pattern description in the
// research survey, not from any existing de-dither implementation —
// mdapt is unlicensed and was NOT read, copied, transcribed or
// adapted for this file):
//   A pixel is dithered when its 2x2 block is a checkerboard: the two
//   diagonal pairs each agree with each other and disagree with each
//   other (NW == SE, NE == SW, NW != NE), the centre pixel is one of
//   the two colours, AND every orthogonal neighbour is also one of
//   the two colours. That last condition is the guard against false
//   positives on intentional checkerboard textures: a real dither
//   block is surrounded by the same two colours, a texture usually
//   is not.
//   A dithered pixel is blended halfway toward the mean of the two
//   colours — the colour the artist intended the blurry original
//   screen to show. The blend is deliberately 0.5, not a full
//   replace, so a misdetected texture pixel is only softened, never
//   flattened.
//   Everything else passes through untouched (exact copy).
//
// Sampling is NEAREST at 1x, so the equality tests below compare exact
// source texels. One pass, 240x160 — negligible cost.
// SPDX-License-Identifier: GPL-3.0-or-later

in vec2 vTexCoord;

uniform sampler2D uTexture;
uniform vec2 uTexel; // 1 / source size

out vec4 FragColor;

bool isEither(vec3 c, vec3 a, vec3 b) {
    return c == a || c == b;
}

void main() {
    vec4 c  = texture(uTexture, vTexCoord);
    vec3 e  = c.rgb;
    vec3 nw = texture(uTexture, vTexCoord + vec2(-uTexel.x, -uTexel.y)).rgb;
    vec3 ne = texture(uTexture, vTexCoord + vec2( uTexel.x, -uTexel.y)).rgb;
    vec3 sw = texture(uTexture, vTexCoord + vec2(-uTexel.x,  uTexel.y)).rgb;
    vec3 se = texture(uTexture, vTexCoord + vec2( uTexel.x,  uTexel.y)).rgb;
    vec3 n  = texture(uTexture, vTexCoord + vec2(0.0, -uTexel.y)).rgb;
    vec3 s  = texture(uTexture, vTexCoord + vec2(0.0,  uTexel.y)).rgb;
    vec3 w  = texture(uTexture, vTexCoord + vec2(-uTexel.x, 0.0)).rgb;
    vec3 o  = texture(uTexture, vTexCoord + vec2( uTexel.x, 0.0)).rgb;

    bool checker = (nw == se) && (ne == sw) && (nw != ne)
        && (e == nw || e == ne)
        && isEither(n, nw, ne) && isEither(s, nw, ne)
        && isEither(w, nw, ne) && isEither(o, nw, ne);

    vec3 outCol = checker ? mix(e, 0.5 * (nw + ne), 0.5) : e;
    FragColor = vec4(outCol, c.a);
}
