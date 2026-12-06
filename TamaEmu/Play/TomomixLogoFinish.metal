#include <metal_stdlib>
#include <SwiftUI/SwiftUI_Metal.h>
using namespace metal;

// The Tomomix logo's finish: a holographic glitter sticker. A thin rounded
// edge, a silver holographic foil whose rainbow bands slide as the phone
// tilts (ShellLogo), and fine glitter scattered over it at random (no grid),
// each grain a tiny mirror tipped its own way, so different grains flash
// as the phone moves. Android has the same shader
// in AGSL (TomomixLogo.kt); keep the two in step.
//
// The layer is the logo drawn in plain white. Its alpha, blurred over the
// bevel width, is treated as height, and its slope gives the edge normal.

static float logoAlpha(SwiftUI::Layer layer, float2 p) {
    return layer.sample(p).a;
}

static float flakeHash(float2 p) {
    p = fract(p * float2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

[[ stitchable ]] half4 tomomixLogoFinish(float2 pos, SwiftUI::Layer layer,
                                         float4 box, float2 tilt, float bevel, float dark, float flakeSize) {
    float a = logoAlpha(layer, pos);
    if (a < 0.003) return half4(0);

    // The sticker's edge: slope of the height field from three rings of
    // samples, along both axes and both diagonals.
    float2 g = 0;
    for (int ring = 1; ring <= 3; ring++) {
        float r = bevel * float(ring) / 3.0;
        float w = 1.0 / float(ring);
        float2 q = float2(r, r) * 0.7071;
        float2 q2 = float2(r, -r) * 0.7071;
        float ax = logoAlpha(layer, pos + float2(r, 0)) - logoAlpha(layer, pos - float2(r, 0));
        float ay = logoAlpha(layer, pos + float2(0, r)) - logoAlpha(layer, pos - float2(0, r));
        float d1 = logoAlpha(layer, pos + q) - logoAlpha(layer, pos - q);
        float d2 = logoAlpha(layer, pos + q2) - logoAlpha(layer, pos - q2);
        g += w * float2(ax + 0.7071 * (d1 + d2), ay + 0.7071 * (d1 - d2));
    }
    g /= 3.66;
    float3 n = normalize(float3(-g * 1.1, 1.0));
    float2 uv = (pos - box.xy) / max(box.zw, float2(1));

    // Light from the upper left, swinging with the tilt.
    float3 L = normalize(float3(-0.45 + tilt.x * 0.9, -0.75 + tilt.y * 0.9, 0.9));
    float3 H = normalize(L + float3(0, 0, 1));
    float diff = saturate(dot(n, L));
    float spec = pow(saturate(dot(n, H)), 60.0);

    // Fine glitter: at most one grain per small cell, placed, sized and
    // tipped at random, and some cells left empty, so no grid shows.
    float2 cell = floor(pos / flakeSize);
    float r1 = flakeHash(cell), r2 = flakeHash(cell + 17.3), r3 = flakeHash(cell + 41.7);
    float r4 = flakeHash(cell + 73.1), r5 = flakeHash(cell + 5.9);
    float2 c = (cell + 0.5 + (float2(r4, r5) - 0.5) * 0.7) * flakeSize;
    float rad = mix(0.28, 0.44, r3) * flakeSize;
    float flake = (1.0 - smoothstep(rad * 0.6, rad, length(pos - c))) * step(0.35, r1);
    float3 fn = normalize(float3((r1 - 0.5) * 1.4, (r2 - 0.5) * 1.4, 1.0));
    float glint = smoothstep(0.84, 0.96, dot(fn, H));

    // The foil: one soft rainbow sweep that slides with the tilt and bend
    // around the edge. Each grain takes the band's color, a touch off.
    float ph = uv.x * 0.55 + uv.y * 0.2 + tilt.x * 0.6 + tilt.y * 0.35 + (n.x - n.y) * 0.3;
    float3 rb = 0.5 + 0.5 * cos(6.28318 * (ph + float3(0.0, 0.33, 0.67)));
    float3 rb2 = 0.5 + 0.5 * cos(6.28318 * ((r2 - 0.5) * 0.18 + ph + 0.08 + float3(0.0, 0.33, 0.67)));
    float3 silver = mix(float3(0.78, 0.78, 0.82), float3(0.95, 0.95, 0.97), 1.0 - uv.y);
    float3 foil = silver * mix(float3(1.0), rb * 1.2, 0.12) * (0.78 + 0.30 * diff);
    float s = uv.x * 0.8 + uv.y * 0.45 - (0.62 + tilt.x * 0.75 + tilt.y * 0.3);
    foil += exp(-s * s * 30.0) * 0.22 * mix(float3(1.0), rb, 0.5);
    // Most grains sit quietly in the foil; the ones tipped toward the
    // light flash in their rainbow color.
    float3 lit = mix(float3(1.0), rb2, 0.85) * 1.25 + 0.25;
    float3 grain = mix(foil * (0.93 + 0.14 * r4), lit, glint);
    float3 col3 = mix(foil, grain, flake) + spec * 0.35;
    col3 *= mix(1.0, 0.88, dark);
    return half4(half3(col3 * a), half(a));
}
