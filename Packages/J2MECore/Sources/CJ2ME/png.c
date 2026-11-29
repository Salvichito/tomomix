/* PNG to ARGB (non-interlaced; grey, RGB, palette, grey+alpha, RGBA;
 * 1-8 bit depths, tRNS transparency). Enough for phone-game art. */
#include "png.h"
#include <stdlib.h>
#include <string.h>
#include <zlib.h>

static uint32_t be32(const uint8_t *p) { return (uint32_t)p[0] << 24 | p[1] << 16 | p[2] << 8 | p[3]; }

static int paeth(int a, int b, int c) {
    int p = a + b - c, pa = abs(p - a), pb = abs(p - b), pc = abs(p - c);
    return pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
}

uint32_t *png_decode(const uint8_t *d, uint32_t n, int *w, int *h) {
    static const uint8_t sig[8] = {137, 80, 78, 71, 13, 10, 26, 10};
    if (n < 33 || memcmp(d, sig, 8)) return NULL;
    uint32_t W = 0, H = 0; int depth = 0, ctype = 0, interlace = 0;
    uint32_t pal[256]; int npal = 0;
    int trns_key[3] = {-1, -1, -1};
    for (int i = 0; i < 256; i++) pal[i] = 0xFF000000;
    uint8_t *idat = NULL; uint32_t ilen = 0;
    uint32_t p = 8;
    while (p + 12 <= n) {
        uint32_t len = be32(d + p); const uint8_t *type = d + p + 4, *c = d + p + 8;
        if (p + 12 + len > n) break;
        if (!memcmp(type, "IHDR", 4)) { W = be32(c); H = be32(c + 4); depth = c[8]; ctype = c[9]; interlace = c[12]; }
        else if (!memcmp(type, "PLTE", 4)) { npal = len / 3; for (int i = 0; i < npal && i < 256; i++) pal[i] = 0xFF000000 | c[i*3] << 16 | c[i*3+1] << 8 | c[i*3+2]; }
        else if (!memcmp(type, "tRNS", 4)) {
            if (ctype == 3) for (uint32_t i = 0; i < len && i < 256; i++) pal[i] = (pal[i] & 0xFFFFFF) | (uint32_t)c[i] << 24;
            else if (ctype == 0 && len >= 2) trns_key[0] = c[0] << 8 | c[1];
            else if (ctype == 2 && len >= 6) { trns_key[0] = c[0] << 8 | c[1]; trns_key[1] = c[2] << 8 | c[3]; trns_key[2] = c[4] << 8 | c[5]; }
        } else if (!memcmp(type, "IDAT", 4)) { idat = realloc(idat, ilen + len); memcpy(idat + ilen, c, len); ilen += len; }
        else if (!memcmp(type, "IEND", 4)) break;
        p += 12 + len;
    }
    if (!W || !H || W > 4096 || H > 4096 || interlace || !idat) { free(idat); return NULL; }
    int ch = ctype == 0 ? 1 : ctype == 2 ? 3 : ctype == 3 ? 1 : ctype == 4 ? 2 : ctype == 6 ? 4 : 0;
    if (!ch || depth > 8) { free(idat); return NULL; }
    size_t stride = ((size_t)W * ch * depth + 7) / 8;
    int bpp = (ch * depth + 7) / 8;
    size_t rawlen = (stride + 1) * H;
    uint8_t *raw = malloc(rawlen);
    uLongf dl = rawlen;
    if (uncompress(raw, &dl, idat, ilen) != Z_OK || dl < rawlen) { free(raw); free(idat); return NULL; }
    free(idat);
    uint8_t *prev = calloc(stride, 1), *cur;
    uint32_t *out = malloc(sizeof(uint32_t) * W * H);
    for (uint32_t y = 0; y < H; y++) {
        uint8_t f = raw[y * (stride + 1)];
        cur = raw + y * (stride + 1) + 1;
        for (size_t x = 0; x < stride; x++) {
            int a = x >= (size_t)bpp ? cur[x - bpp] : 0, b = prev[x], c = x >= (size_t)bpp ? prev[x - bpp] : 0;
            switch (f) {
            case 1: cur[x] += a; break;
            case 2: cur[x] += b; break;
            case 3: cur[x] += (a + b) / 2; break;
            case 4: cur[x] += paeth(a, b, c); break;
            }
        }
        for (uint32_t x = 0; x < W; x++) {
            int v[4];
            for (int k = 0; k < ch; k++) {
                if (depth == 8) v[k] = cur[x * ch + k];
                else {
                    size_t bit = ((size_t)x * ch + k) * depth;
                    v[k] = (cur[bit / 8] >> (8 - depth - bit % 8)) & ((1 << depth) - 1);
                }
            }
            uint32_t px;
            int scale = depth == 8 ? 1 : 255 / ((1 << depth) - 1);
            switch (ctype) {
            case 3: px = v[0] < 256 ? pal[v[0]] : 0; break;
            case 0: { int g = v[0] * scale; px = 0xFF000000 | g << 16 | g << 8 | g; if (v[0] == trns_key[0]) px = 0; break; }
            case 4: px = (uint32_t)v[1] << 24 | v[0] << 16 | v[0] << 8 | v[0]; break;
            case 2: px = 0xFF000000 | v[0] << 16 | v[1] << 8 | v[2];
                if (v[0] == trns_key[0] && v[1] == trns_key[1] && v[2] == trns_key[2]) px = 0; break;
            default: px = (uint32_t)v[3] << 24 | v[0] << 16 | v[1] << 8 | v[2];
            }
            out[y * W + x] = px;
        }
        memcpy(prev, cur, stride);
    }
    free(prev); free(raw);
    *w = (int)W; *h = (int)H;
    return out;
}
