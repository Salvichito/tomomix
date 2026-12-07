#include <metal_stdlib>
#include <SwiftUI/SwiftUI_Metal.h>
using namespace metal;

// The Tomomix logo's finish: a holographic glitter sticker with a glowing
// outline. Pearly silver at rest; tilting the phone (ShellLogo) brings in a
// soft pastel glow that slides across. Two layers of random glitter (fine
// and bigger grains), each grain a tiny mirror tipped
// its own way, so different grains flash as the phone moves. A thin white
// sheen along the letters' edges is brightest where the edge faces the
// light and where a soft band of light passes. No shadows and no grey shading. Android has the same
// shader in AGSL (TomomixLogo.kt); keep the two in step.
//
// The layer is the logo drawn in plain white; only its alpha is used.

static float logoAlpha(SwiftUI::Layer layer, float2 p) {
    return layer.sample(p).a;
}

static float flakeHash(float2 p) {
    p = fract(p * float2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

// Apple's card shows soft pastel light, not a hard rainbow: a gentle
// pink, peach, mint, sky, lilac ramp (repeats every 1.0 of x).
static float3 holoPastel(float x) {
    return float3(0.86, 0.84, 0.90) + float3(0.14, 0.13, 0.10) * cos(6.28318 * (x * 0.9 + float3(0.0, 0.3, 0.62)));
}

// A glitter flake's colour for light of wavelength `nm`: the pastel ramp
// across the visible band. Outside it (ultraviolet or infrared) nothing
// shows, so the flake stays silver.
static float3 holoSpectrum(float nm) {
    float x = (nm - 400.0) / 300.0;
    float seen = smoothstep(0.0, 0.15, x) * (1.0 - smoothstep(0.85, 1.0, x));
    return holoPastel(x) * seen;
}

// Holographic foil is a diffraction grating: microscopic parallel grooves
// (spacing `d`, in nm, running at angle `phi`) that split white light into
// a rainbow. The colour you see is the wavelength that leaves toward your
// eye: d * |sin(in) - sin(out)| along the grooves' normal, for the first
// order. `k` is that sine
// difference in the surface plane (light minus view).
static float3 holoGrating(float2 k, float phi, float d) {
    float s = abs(dot(k, float2(cos(phi), sin(phi))));
    return holoSpectrum(d * s);
}

[[ stitchable ]] half4 tomomixLogoFinish(float2 pos, SwiftUI::Layer layer,
                                         float4 box, float2 tilt, float edge, float dark, float flakeSize,
                                         float glitter, float colorful) {
    float a = logoAlpha(layer, pos);
    if (a < 0.003) return half4(0);

    // The outline: how much of a small ring around this pixel lies outside
    // the logo (0 deep inside, rising at the edge), and which way out is.
    float outside = 0.0;
    float2 dir = float2(0);
    for (int i = 0; i < 8; i++) {
        float ang = float(i) * 0.785398;
        float2 d = float2(cos(ang), sin(ang));
        float o = 1.0 - logoAlpha(layer, pos + d * edge);
        outside += o;
        dir += d * o;
    }
    outside /= 8.0;
    float rim = smoothstep(0.04, 0.3, outside);
    float2 en = length(dir) > 0.001 ? normalize(dir) : float2(0);
    float2 uv = (pos - box.xy) / max(box.zw, float2(1));

    // Light from the upper left, swinging with the tilt.
    float3 L = normalize(float3(-0.45 + tilt.x * 0.9, -0.75 + tilt.y * 0.9, 0.9));

    // Forward/back tilt moves the phone's gravity less than side to
    // side, so it counts more.
    float2 tv = float2(tilt.x, tilt.y * 1.4);
    // Where the light comes from, in the surface plane, minus where the
    // eye is: barely off-axis at rest (so the foil looks silver), sweeping
    // out as the phone tilts. The eye sees each part of the logo from a
    // slightly different angle, so the colours also drift across it.
    float2 k = float2(0.15, -0.2) + tv * 0.75 - (uv - 0.5) * float2(0.12, 0.06);

    // The foil. Real holo stickers (Salvador's Pleaser video) show one or
    // two soft colours at a time, not the whole rainbow: the foil is
    // nearly flat, so the whole logo shifts colour together as it tilts,
    // with only a gentle drift (about a quarter of the pastel ramp) from
    // one end of the word to the other, slightly curved so it isn't a
    // straight band.
    float drift = uv.x * 0.8 + uv.y * 0.3 + 0.12 * sin(uv.x * 2.3 + uv.y * 1.7);
    float hx = 0.15 + dot(tv, float2(0.55, 0.4)) + 0.25 * drift;
    float3 spec = holoPastel(hx);
    // A faint pearl sheen stays even at rest, so the logo never melts into a
    // pale shell; tilting brings in more colour, mostly toward silver-white.
    float amount = 0.45 + 0.55 * smoothstep(0.2, 0.6, length(k));
    float3 silver = mix(float3(0.90, 0.90, 0.93), float3(0.98, 0.98, 0.99), 1.0 - uv.y);
    // Logo styles (ShellLogo): `colorful` 0 is plain silver (Silver), 1 the
    // pastel foil; `glitter` 0 skips the glitter entirely (Pearl).
    float3 col3 = mix(silver, spec, 0.65 * amount * colorful);

    // Glitter: two layers of tiny flakes (fine and denser, then bigger),
    // each a little grating of its own at a random angle and spacing, and
    // tipped a little, so each flashes its own pastel at its own angle, and
    // a few catch the light outright in a white sparkle. Placed at random
    // in small cells (some empty), so no grid shows.
    if (glitter > 0.5) {
        for (int n = 0; n < 2; n++) {
            float size = n == 0 ? flakeSize * 0.75 : flakeSize * 1.3;
            float keep = n == 0 ? 0.05 : 0.3;
            float2 home = floor(pos / size);
            float2 cell = home + float(n) * 31.7;
            float r1 = flakeHash(cell), r2 = flakeHash(cell + 17.3), r3 = flakeHash(cell + 41.7);
            float r4 = flakeHash(cell + 73.1), r5 = flakeHash(cell + 5.9);
            float2 c = (home + 0.5 + (float2(r4, r5) - 0.5) * 0.7) * size;
            float rad = mix(0.34, 0.48, r3) * size;
            float flake = (1.0 - smoothstep(rad * 0.55, rad, length(pos - c))) * step(keep, r1);
            float2 kk = k + (float2(r1, r2) - 0.5) * 0.12;
            float3 fspec = holoGrating(kk, r3 * 6.28318, mix(900.0, 2000.0, r4));
            float famt = max(fspec.r, max(fspec.g, fspec.b));
            float3 fn = normalize(float3((r1 - 0.5) * 2.0, (r2 - 0.5) * 2.0, 1.0));
            float3 Lg = normalize(float3(-0.3 + tv.x * 1.8, -0.5 + tv.y * 1.8, 0.9));
            float glint = smoothstep(0.93, 0.985, dot(fn, normalize(Lg + float3(0, 0, 1))));
            // Each grain flashes in the foil's own colour family (a little
            // either side of it), so the glitter adds sparkle, not more hues.
            float3 fcol = mix(float3(0.97), holoPastel(hx + (r3 - 0.5) * 0.2), colorful);
            float3 lit = mix(col3 * (0.97 + 0.06 * r5), fcol, famt * (n == 0 ? 0.8 : 1.0)) * 1.06 + glint * 1.6;
            col3 = mix(col3, lit, flake);
        }
    }

    // The outline's sheen: white light along the edges, strongest where
    // the edge faces the light and where a soft band sweeps past.
    float face = saturate(dot(en, -normalize(L.xy)) * 0.5 + 0.5);
    float sw = uv.x * 0.85 + uv.y * 0.4 - (0.35 + tv.x * 0.8 + tv.y * 0.6);
    float sweep = exp(-sw * sw * 9.0);
    float glow = rim * (0.15 + 0.85 * max(pow(face, 4.0), sweep));
    col3 = mix(col3, float3(1.0), glow);
    // A short, crisp emboss: within the thin outline only, the edges
    // turned away from the light dip slightly, so the letters read as
    // raised without any cast shadow (the lit edges already glow above).
    float away = clamp(dot(en, normalize(L.xy)), 0.0, 1.0);
    col3 *= 1.0 - 0.13 * smoothstep(0.12, 0.3, outside) * away * away;
    col3 *= mix(1.0, 0.92, dark);
    return half4(half3(col3 * a), half(a));
}
