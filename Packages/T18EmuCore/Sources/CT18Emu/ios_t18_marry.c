#include "two_copies.h" /* first: two of these toys can run at once */
/* iOS/Android port: MyMeets-style marriages for the Meets/On, done by the app
 * itself. Not upstream source (see CREDITS.md).
 *
 * MyMeets (by Bolter, a Windows program) marries a Tama to a partner the
 * player puts together from character parts. This file does the same three
 * things, following what MyMeets 2.3.7 does (read from its program):
 *
 * 1. Catalog: the player's own MyMeets part files (assets/characters, e.g.
 *    01c0016_Offset_B.txt), read from a folder the app copied them into.
 *    Each character has four parts: B body, M face, A head, K back/accessory,
 *    each with three files: Offset, Tbl (B also Tbl_B_en) and Char (the
 *    toy's own sprites).
 * 2. Pictures: a part's sprites decoded and put together the way MyMeets
 *    does (marker pixels on the body say where the others go; colours are
 *    swapped through 13 palettes of 8 shades), for previews and for the two
 *    "parent" pictures the partner carries.
 * 3. The marriage itself, as the phone side of the toy's Bluetooth (the
 *    emulated module, ios_t18_ble_*): visit (op 20), then after the player
 *    sends the Tama back (GO BACK? YES) the marriage package (op 22, 39334
 *    bytes) or just the way home (op 21). Runs a millisecond at a time inside
 *    ios_t18_run_us while active. */
#include "ios_t18.h"
#include "t18soc.h"
#include <dirent.h>
#include <strings.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/* the running core (ios_t18_compat.c) */
tg18_t *ios_t18__core(void);
#define g_t (ios_t18__core())

/* ---------------- catalog ---------------- */
#define MM_MAXCHAR 256
static const char MM_PARTS[4] = { 'B', 'M', 'A', 'K' };
static const int MM_COUNT[4] = { 14, 19, 11, 7 };    /* sprites a usable part has */
static const int MM_SMALL[4] = { 9, 15, 7, 6 };      /* sprite used in the small (parent) picture */

typedef struct { uint8_t *d; uint32_t n; } blob_t;
typedef struct {
    int id;
    blob_t off[4], tbl[4], tbl_en, chr[4];
    /* sprite start offsets inside chr, per part */
    uint32_t spr[4][24]; int nspr[4];
    bool usable[4];
} mmchar_t;
static mmchar_t *g_ch; static int g_nch;

static blob_t read_all(const char *path) {
    blob_t b = { 0, 0 };
    FILE *f = fopen(path, "rb"); if (!f) return b;
    fseek(f, 0, SEEK_END); long n = ftell(f); fseek(f, 0, SEEK_SET);
    if (n > 0 && n < (1 << 20)) { b.d = malloc((size_t)n); if (b.d && fread(b.d, 1, (size_t)n, f) == (size_t)n) b.n = (uint32_t)n; else { free(b.d); b.d = 0; } }
    fclose(f);
    return b;
}
static int part_index(char p) { for (int i = 0; i < 4; i++) if (MM_PARTS[i] == p) return i; return -1; }
static mmchar_t *find_char(int id) { for (int i = 0; i < g_nch; i++) if (g_ch[i].id == id) return &g_ch[i]; return 0; }

/* TamagoImage header: w, h, colours, u16 (1 or 256), then the palette (big-endian 16 bit) and the pixels */
static uint32_t spr_size(const uint8_t *h) {
    uint16_t k = (uint16_t)(h[3] << 8 | h[4]);
    if (k != 1 && k != 256) return 0;
    uint32_t px = (uint32_t)h[0] * h[1], nc = h[2];
    if (nc <= 16) px /= 2;
    return 6 + px + nc * 2;
}
static void rgb565(uint16_t v, uint8_t *r, uint8_t *g, uint8_t *b) {
    /* MyMeets' Convert16BitTo24BitColor: low 5 bits red */
    *b = (uint8_t)(((v & 0xF800) >> 11) * 255 / 31);
    *g = (uint8_t)(((v & 0x07E0) >> 5) * 255 / 63);
    *r = (uint8_t)((v & 0x1F) * 255 / 31);
}
/* decodes sprite at chr+o into RGBA (alpha 0 where the colour of pixel (0,0) is) */
static bool spr_decode(const blob_t *chr, uint32_t o, int *w, int *h, uint8_t *rgba, int max) {
    if (o + 6 > chr->n) return false;
    const uint8_t *s = chr->d + o;
    uint32_t sz = spr_size(s); if (!sz || o + sz > chr->n) return false;
    int W = s[0], H = s[1], nc = s[2];
    if (W * H > max) return false;
    uint8_t pal[256][3];
    for (int i = 0; i < nc; i++) rgb565((uint16_t)(s[6 + 2 * i] << 8 | s[7 + 2 * i]), &pal[i][0], &pal[i][1], &pal[i][2]);
    const uint8_t *px = s + 6 + 2 * nc;
    for (int i = 0; i < W * H; i++) {
        int c = nc <= 16 ? ((px[i >> 1] >> ((i & 1) * 4)) & 15) : px[i];
        if (c >= nc) c = 0;
        rgba[i * 4] = pal[c][0]; rgba[i * 4 + 1] = pal[c][1]; rgba[i * 4 + 2] = pal[c][2]; rgba[i * 4 + 3] = 255;
    }
    for (int i = W * H - 1; i >= 0; i--)
        if (rgba[i * 4] == rgba[0] && rgba[i * 4 + 1] == rgba[1] && rgba[i * 4 + 2] == rgba[2]) rgba[i * 4 + 3] = 0;
    rgba[3] = 0;
    *w = W; *h = H;
    return true;
}
static bool spr_empty(const blob_t *chr, uint32_t o) {
    uint8_t *buf = malloc(128 * 128 * 4); int w, h; bool empty = true;
    if (buf && spr_decode(chr, o, &w, &h, buf, 128 * 128)) for (int i = 0; i < w * h; i++) if (buf[i * 4 + 3]) { empty = false; break; }
    free(buf);
    return empty;
}
static void index_sprites(mmchar_t *c, int p) {
    blob_t *chr = &c->chr[p];
    c->nspr[p] = 0;
    for (uint32_t o = 0; o + 6 <= chr->n && c->nspr[p] < 24;) {
        uint32_t sz = spr_size(chr->d + o);
        if (!sz || o + sz > chr->n) break;
        /* MyMeets drops empty sprites of the body and face, keeps the others' */
        if (!(spr_empty(chr, o) && MM_PARTS[p] != 'K' && MM_PARTS[p] != 'A')) c->spr[p][c->nspr[p]++] = o;
        o += sz + sz % 4;
    }
    c->usable[p] = c->off[p].n && c->tbl[p].n && c->nspr[p] == MM_COUNT[p];
}

void ios_t18_mm_unload(void) {
    for (int i = 0; i < g_nch; i++) {
        mmchar_t *c = &g_ch[i];
        for (int p = 0; p < 4; p++) { free(c->off[p].d); free(c->tbl[p].d); free(c->chr[p].d); }
        free(c->tbl_en.d);
    }
    free(g_ch); g_ch = 0; g_nch = 0;
}

static int cmp_char(const void *a, const void *b) { return ((const mmchar_t *)a)->id - ((const mmchar_t *)b)->id; }

int ios_t18_mm_load(const char *dir) {
    ios_t18_mm_unload();
    DIR *d = opendir(dir); if (!d) return 0;
    g_ch = calloc(MM_MAXCHAR, sizeof(mmchar_t));
    struct dirent *e;
    while (g_ch && (e = readdir(d))) {
        /* NNcIIII_Type_P[ _en].txt, Type Offset / Tbl / TBL / Char */
        int pre, id; char type[16], part, rest[16] = "";
        if (sscanf(e->d_name, "%dc%d_%15[A-Za-z]_%c%15s", &pre, &id, type, &part, rest) < 4) continue;
        int p = part_index(part); if (p < 0) continue;
        bool en = strncmp(rest, "_en", 3) == 0;
        if (strcmp(rest, ".txt") != 0 && strcmp(rest, "_en.txt") != 0) continue;
        mmchar_t *c = find_char(id);
        if (!c) { if (g_nch >= MM_MAXCHAR) continue; c = &g_ch[g_nch++]; c->id = id; }
        char path[1024]; snprintf(path, sizeof path, "%s/%s", dir, e->d_name);
        blob_t b = read_all(path); if (!b.n) continue;
        blob_t *slot = 0;
        if (!strcasecmp(type, "Offset")) slot = &c->off[p];
        else if (!strcasecmp(type, "Tbl")) slot = en ? &c->tbl_en : &c->tbl[p];
        else if (!strcasecmp(type, "Char")) slot = &c->chr[p];
        if (slot && !slot->n) *slot = b; else free(b.d);
    }
    closedir(d);
    if (!g_ch) return 0;
    for (int i = 0; i < g_nch; i++) for (int p = 0; p < 4; p++) index_sprites(&g_ch[i], p);
    qsort(g_ch, (size_t)g_nch, sizeof(mmchar_t), cmp_char);
    return g_nch;
}
int ios_t18_mm_count(void) { return g_nch; }
int ios_t18_mm_id(int i) { return i >= 0 && i < g_nch ? g_ch[i].id : -1; }
bool ios_t18_mm_usable(int id, char part) {
    mmchar_t *c = find_char(id); int p = part_index(part);
    return c && p >= 0 && c->usable[p];
}

/* ---------------- pictures ---------------- */
static const uint8_t MM_PAL[13][8][3] = {
    {{0xff,0xff,0xd1},{0xff,0xff,0x6d},{0xe0,0xe0,0x00},{0xff,0xff,0x63},{0xff,0xdb,0x00},{0xff,0xbf,0x00},{0xf4,0xea,0x4c},{0xd6,0xcc,0x00}},
    {{0xff,0x8e,0x99},{0xff,0x77,0x82},{0xf2,0x3a,0x49},{0xff,0x59,0x66},{0xe5,0x00,0x11},{0xb7,0x00,0x0f},{0x87,0x00,0x00},{0x68,0x00,0x00}},
    {{0x9b,0xcc,0xff},{0x6b,0xa5,0xe8},{0x49,0x82,0xc1},{0x49,0x60,0xff},{0x3f,0x54,0xe0},{0x19,0x2d,0xba},{0x00,0x14,0xa0},{0x00,0x11,0x84}},
    {{0xc6,0xc6,0xc6},{0xa0,0xa0,0xa0},{0x84,0x84,0x84},{0x77,0x77,0x77},{0x66,0x66,0x66},{0x4f,0x4f,0x4f},{0x49,0x38,0x38},{0x21,0x21,0x21}},
    {{0xff,0xff,0xff},{0xff,0xff,0xff},{0xf4,0xf2,0xf2},{0xff,0xff,0xff},{0xf2,0xef,0xef},{0xdb,0xd8,0xd8},{0xd3,0xd1,0xd1},{0xdb,0xd6,0xbf}},
    {{0xff,0xff,0xff},{0xff,0xdb,0xef},{0xf4,0xba,0xd1},{0xf9,0xc1,0xdb},{0xff,0xaa,0xcc},{0xef,0x7c,0xaf},{0xff,0x82,0xa5},{0xe0,0x54,0x77}},
    {{0xff,0xea,0x7f},{0xff,0xba,0x00},{0xff,0x87,0x00},{0xff,0xc1,0x00},{0xff,0x91,0x00},{0xe5,0x70,0x00},{0x9e,0x5b,0x00},{0x7f,0x49,0x00}},
    {{0xff,0xff,0xed},{0xff,0xf9,0xc6},{0xf2,0xea,0x87},{0xff,0xff,0xe5},{0xff,0xf9,0xba},{0xdd,0xd3,0x59},{0xfc,0xf7,0xc9},{0xf9,0xf2,0x72}},
    {{0xaf,0xf4,0x44},{0x8c,0xd1,0x23},{0x63,0xaa,0x00},{0x7a,0xaa,0x4f},{0x66,0x8e,0x44},{0x28,0x70,0x19},{0x54,0x8e,0x00},{0x42,0x72,0x00}},
    {{0xf2,0xf9,0xff},{0xce,0xea,0xf9},{0x99,0xc6,0xe2},{0xd6,0xf4,0xff},{0x82,0xd1,0xff},{0x5e,0xaf,0xd6},{0x6b,0x9e,0xd3},{0x3d,0x72,0xad}},
    {{0xff,0xea,0xff},{0xe5,0xbf,0xd6},{0xc6,0x91,0xba},{0xe5,0xa5,0xd6},{0xbf,0x68,0xa5},{0x93,0x44,0x7c},{0xd1,0x44,0xaa},{0xbf,0x33,0x8c}},
    {{0xff,0xff,0xf9},{0xe0,0xe0,0xe0},{0xaf,0xaa,0xad},{0xff,0xff,0xff},{0xd3,0xd3,0xd3},{0xbc,0xbc,0xbc},{0xed,0xed,0xed},{0xd6,0xd6,0xd6}},
    {{0xef,0xef,0xdb},{0xd8,0xd8,0xc4},{0xaa,0xaa,0x96},{0x8e,0x8e,0x7c},{0x75,0x75,0x60},{0x49,0x49,0x35},{0x35,0x35,0x21},{0x1e,0x1e,0x0a}},
};
int ios_t18_mm_palette_count(void) { return 13; }
void ios_t18_mm_palette_swatch(int i, uint8_t rgb[3]) {
    if (i < 0 || i >= 13) i = 0;
    memcpy(rgb, MM_PAL[i][4], 3);
}
/* MyMeets' GetColorFromPallet: a shade near one of the default palette's becomes the chosen palette's */
static void colorize(uint8_t *px, int n, int pal) {
    if (pal <= 0 || pal >= 13) return;
    for (int i = 0; i < n; i++) {
        uint8_t *c = px + i * 4;
        if (!c[3]) continue;
        for (int k = 0; k < 8; k++) {
            double dr = c[0] - MM_PAL[0][k][0], dg = c[1] - MM_PAL[0][k][1], db = c[2] - MM_PAL[0][k][2];
            if (sqrt(0.3 * dr * dr + 0.59 * dg * dg + 0.11 * db * db) <= 10.0) { memcpy(c, MM_PAL[pal][k], 3); break; }
        }
    }
}
static bool k_front(mmchar_t *c) { return c && c->tbl[3].n > 6 && c->tbl[3].d[6] != 0; }

/* MyMeets' ComposeCharacterImage: canvas w x h filled with pure green (the toy's see-through colour), the body
 * at (x0, y0), the others centred on the body's marker pixels (red head, yellow face, blue back). Returns false if a
 * needed part is missing. Output RGBA, green kept (the caller decides). */
static bool compose_into(uint8_t (*img)[128 * 128 * 4], const int ids[4], const int pal[4], bool small, uint8_t *out, int W, int H, int x0, int y0);
/* its own buffers each call: previews (main thread) and a marriage (stepping thread) can draw at the same time */
static bool compose(const int ids[4], const int pal[4], bool small, uint8_t *out, int W, int H, int x0, int y0) {
    uint8_t (*img)[128 * 128 * 4] = malloc(4 * 128 * 128 * 4);
    if (!img) return false;
    bool ok = compose_into(img, ids, pal, small, out, W, H, x0, y0);
    free(img);
    return ok;
}
static bool compose_into(uint8_t (*img)[128 * 128 * 4], const int ids[4], const int pal[4], bool small, uint8_t *out, int W, int H, int x0, int y0) {
    int iw[4] = {0}, ih[4] = {0}; bool have[4] = {0};
    for (int p = 0; p < 4; p++) {
        mmchar_t *c = find_char(ids[p]);
        if (!c || !c->usable[p]) { if (MM_PARTS[p] == 'K') continue; return false; }
        int si = small ? MM_SMALL[p] : 0;
        if (si >= c->nspr[p] || !spr_decode(&c->chr[p], c->spr[p][si], &iw[p], &ih[p], img[p], 128 * 128)) { if (MM_PARTS[p] == 'K') continue; return false; }
        have[p] = true;
    }
    /* the body's marker pixels: red head (A), yellow face (M), blue back (K); the first four pixels of row 0 hold
     * the colours to put back in their place */
    int ax[4] = {0}, ay[4] = {0};
    uint8_t *b = img[0]; int bw = iw[0], bh = ih[0];
    uint8_t rep[4][4]; for (int i = 0; i < 4 && i < bw; i++) memcpy(rep[i], b + i * 4, 4);
    for (int i = 0; i < 4 && i < bw; i++) memcpy(b + i * 4, rep[0], 4);
    for (int y = 0; y < bh; y++) for (int x = 0; x < bw; x++) {
        uint8_t *q = b + (y * bw + x) * 4; if (!q[3]) continue;
        int k = -1, r = -1;
        if (q[0] == 255 && q[1] == 0 && q[2] == 0) { k = 2; r = 1; }        /* A */
        else if (q[0] == 255 && q[1] == 255 && q[2] == 0) { k = 1; r = 2; } /* M */
        else if (q[0] == 0 && q[1] == 0 && q[2] == 255) { k = 3; r = 3; }   /* K */
        if (k >= 0) { ax[k] = x; ay[k] = y; memcpy(q, rep[r], 4); }
    }
    for (int i = 0; i < W * H; i++) { out[i * 4] = 0; out[i * 4 + 1] = 255; out[i * 4 + 2] = 0; out[i * 4 + 3] = 255; }
    int order[4] = { 3, 0, 2, 1 };                     /* K, B, A, M */
    if (k_front(find_char(ids[3]))) { order[0] = 0; order[1] = 2; order[2] = 1; order[3] = 3; }
    for (int o = 0; o < 4; o++) {
        int p = order[o]; if (!have[p]) continue;
        colorize(img[p], iw[p] * ih[p], pal[p]);
        int px = x0, py = y0;
        if (p != 0) { px += ax[p] - iw[p] / 2; py += ay[p] - ih[p] / 2; }
        for (int y = 0; y < ih[p]; y++) for (int x = 0; x < iw[p]; x++) {
            const uint8_t *s = img[p] + (y * iw[p] + x) * 4; if (!s[3]) continue;
            int X = px + x, Y = py + y; if (X < 0 || Y < 0 || X >= W || Y >= H) continue;
            memcpy(out + (Y * W + X) * 4, s, 4);
        }
    }
    return true;
}
/* the part has shades of the default palette (MyMeets recolours only those) */
bool ios_t18_mm_colorable(int id, char part) {
    int w, h;
    mmchar_t *c = find_char(id); int p = part_index(part);
    if (!c || p < 0 || !c->usable[p]) return false;
    uint8_t *img = malloc(128 * 128 * 4); if (!img) return false;
    for (int k = 0; k < c->nspr[p]; k++) {
        if (!spr_decode(&c->chr[p], c->spr[p][k], &w, &h, img, 128 * 128)) continue;
        for (int i = 0; i < w * h; i++) {
            const uint8_t *q = img + i * 4; if (!q[3]) continue;
            for (int j = 0; j < 8; j++) {
                double dr = q[0] - MM_PAL[0][j][0], dg = q[1] - MM_PAL[0][j][1], db = q[2] - MM_PAL[0][j][2];
                if (sqrt(0.3 * dr * dr + 0.59 * dg * dg + 0.11 * db * db) <= 10.0) { free(img); return true; }
            }
        }
    }
    free(img);
    return false;
}
bool ios_t18_mm_render(const int ids[4], const int pal[4], uint8_t *rgba64) {
    if (!compose(ids, pal, false, rgba64, 64, 64, 8, 6)) return false;
    for (int i = 0; i < 64 * 64; i++) if (rgba64[i * 4] == 0 && rgba64[i * 4 + 1] == 255 && rgba64[i * 4 + 2] == 0) rgba64[i * 4 + 3] = 0;
    return true;
}
/* one part's first sprite, coloured, centred on a 64 x 64 square (thumbnails) */
bool ios_t18_mm_render_part(int id, char part, int pal, uint8_t *rgba64) {
    int w, h;
    mmchar_t *c = find_char(id); int p = part_index(part);
    memset(rgba64, 0, 64 * 64 * 4);
    uint8_t *img = malloc(128 * 128 * 4); if (!img) return false;
    if (!c || p < 0 || !c->usable[p] || !spr_decode(&c->chr[p], c->spr[p][0], &w, &h, img, 128 * 128)) { free(img); return false; }
    if (p == 0) for (int i = 0; i < w * h; i++) {  /* hide the body's marker pixels */
        uint8_t *q = img + i * 4;
        if ((q[0] == 255 && q[1] == 0 && q[2] == 0) || (q[0] == 255 && q[1] == 255 && q[2] == 0) || (q[0] == 0 && q[1] == 0 && q[2] == 255) || i < 4) q[3] = 0;
    }
    colorize(img, w * h, pal);
    int x0 = (64 - w) / 2, y0 = (64 - h) / 2;
    for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
        int X = x0 + x, Y = y0 + y; if (X < 0 || Y < 0 || X >= 64 || Y >= 64) continue;
        memcpy(rgba64 + (Y * 64 + X) * 4, img + (y * w + x) * 4, 4);
    }
    free(img);
    return true;
}
/* MyMeets' TamagoImage.FromBitmap: palette in column order, 4 or 8 bits a pixel */
static uint32_t encode_image(const uint8_t *rgba, int W, int H, uint8_t *out, uint32_t cap) {
    uint32_t pal[256]; int n = 0;
    for (int x = 0; x < W; x++) for (int y = 0; y < H; y++) {
        const uint8_t *c = rgba + (y * W + x) * 4; uint32_t v = (uint32_t)c[0] << 16 | c[1] << 8 | c[2];
        int k = 0; while (k < n && pal[k] != v) k++;
        if (k == n) { if (n == 256) return 0; pal[n++] = v; }
    }
    uint32_t px = (uint32_t)(W * H), size = 6 + (uint32_t)n * 2 + (n <= 16 ? px / 2 : px);
    size += size % 4;
    if (size > cap) return 0;
    memset(out, 0, size);
    out[0] = (uint8_t)W; out[1] = (uint8_t)H; out[2] = (uint8_t)n;
    if (n <= 16) { out[3] = 1; out[4] = 0; } else { out[3] = 0; out[4] = 1; }
    out[5] = 0xFF;
    for (int i = 0; i < n; i++) {
        uint32_t r = pal[i] >> 16, g = (pal[i] >> 8) & 255, b = pal[i] & 255;
        uint16_t v = (uint16_t)(((b >> 3) & 31) << 11 | ((g >> 2) & 63) << 5 | ((r >> 3) & 31));
        out[6 + 2 * i] = (uint8_t)(v >> 8); out[7 + 2 * i] = (uint8_t)v;
    }
    uint8_t *p = out + 6 + 2 * n;
    for (uint32_t i = 0; i < px; i++) {
        const uint8_t *c = rgba + i * 4; uint32_t v = (uint32_t)c[0] << 16 | c[1] << 8 | c[2];
        int k = 0; while (k < n && pal[k] != v) k++;
        if (n <= 16) p[i >> 1] |= (uint8_t)((k & 15) << ((i & 1) * 4)); else p[i] = (uint8_t)k;
    }
    return size;
}

/* ---------------- the marriage package ---------------- */
static uint32_t g_rng = 0x2545F491u;
static int rnd(int lo, int hi) { g_rng ^= g_rng << 13; g_rng ^= g_rng >> 17; g_rng ^= g_rng << 5; return hi <= lo ? lo : lo + (int)(g_rng % (uint32_t)(hi - lo)); }
void ios_t18_mm_seed(uint32_t s) { g_rng = s ? s : 0x2545F491u; }

static const uint8_t DNA[4][4][8] = {
    {{0,1,10,11,8,9,2,3},{8,9,2,3,0,1,10,11},{0,9,10,3,8,1,2,11},{8,1,2,11,0,9,10,3}},
    {{0,1,10,11,12,9,6,3},{8,9,2,3,4,1,14,11},{0,9,10,3,12,1,6,11},{8,1,2,11,4,9,14,3}},
    {{0,1,10,11,12,1,2,11},{8,1,2,11,4,9,10,3},{0,1,10,11,12,9,2,3},{8,9,2,3,4,1,10,11}},
    {{0,9,10,3,8,1,6,11},{8,1,2,11,0,9,14,3},{0,1,10,11,8,9,6,3},{8,9,2,3,0,1,14,11}},
};
/* CharacterDNA.GetDNAFromType (MyMeets 2.3.7, checked against its decompiled code): the genes the toy gets with the partner.
 * 0 marry like the toy's own marriages: a pattern of the toy's tables (each part's shape and colour from one of the
 *   two sides, so the baby grows into a mix), with its group;
 * 1 get character: every byte 8, the baby grows into this partner exactly;
 * 2 random genes. */
static uint8_t dna_for(int type, uint8_t pat[8]) {
    if (type == 0) {
        int r = rnd(0, 100), g = r < 25 ? 0 : r < 50 ? 1 : r < 75 ? 2 : 3, s = r % 10 > 3 ? (r % 10) % 3 + 1 : 0;
        memcpy(pat, DNA[g][s], 8); return (uint8_t)g;
    }
    if (type == 2) { for (int i = 0; i < 8; i++) pat[i] = (uint8_t)rnd(0, 12); return 255; }
    memset(pat, 8, 8); return 255;
}
static void w16(uint8_t *p, uint32_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }
static void w32(uint8_t *p, uint32_t v) { for (int i = 0; i < 4; i++) p[i] = (uint8_t)(v >> (8 * i)); }
static const uint8_t MM_SEC[8] = {0x7c,0x68,0x48,0x97,0x75,0xa6,0x4e,0x99}, MM_FMT[8] = {0,0,0,0,0x10,0,1,4};
#define PKT_SMALL 258
#define PKT_MARRY 39334

static void finish(uint8_t *p, uint32_t len) {
    uint16_t s = 0; for (uint32_t i = 0; i < len - 2; i++) s = (uint16_t)(s + p[i]);
    w16(p + len - 2, s);
}
static void header(uint8_t *p, uint32_t len, int op, int cmd) {
    memcpy(p, "TAMAGO", 6); w32(p + 72, len); p[76] = (uint8_t)op; memcpy(p + 82, MM_SEC, 8); p[94] = (uint8_t)cmd; memcpy(p + 248, MM_FMT, 8);
}
static void small_packet(uint8_t *p, int op, int cmd) { memset(p, 0, PKT_SMALL); header(p, PKT_SMALL, op, cmd); finish(p, PKT_SMALL); }

/* MyMeets: CharacterManager.ComposeCharacterData + TamagoVisit + BLETmgcPacket.Compile (SetMarriage) */
static bool marriage_packet(uint8_t *p, const ios_t18_mm_spec *s, uint8_t tama_sex) {
    static const uint32_t SLOT[4][3] = {{0x10,0x100,0x400},{0x48,0x1E4,0x3850},{0x94,0x1E8,0x5300},{0xC0,0x1F4,0x7200}};
    int ids[4] = { s->ids[0], s->ids[1], s->ids[2], s->ids[3] };
    memset(p, 0, PKT_MARRY);
    uint8_t *cd = p + 268;   /* 32 KB character data */
    w32(cd, 0x100); w32(cd + 4, 0x1E4); w32(cd + 8, 0x1E8); w32(cd + 12, 0x1F4);
    /* copied one after another like MyMeets: a block longer than its slot runs into the next one, which the next
     * part's block then writes over */
    for (int i = 0; i < 4; i++) {
        mmchar_t *c = find_char(ids[i]); if (!c || !c->usable[i]) return false;
        const blob_t *t = (i == 0 && s->english && c->tbl_en.n) ? &c->tbl_en : &c->tbl[i];
        const blob_t *b[3] = { &c->off[i], t, &c->chr[i] };
        for (int j = 0; j < 3; j++) {
            uint32_t n = b[j]->n;
            if (SLOT[i][j] + n > 32768) n = 32768 - SLOT[i][j];
            memcpy(cd + SLOT[i][j], b[j]->d, n);
            if (i == 0 && j == 1) cd[SLOT[0][1] + 6] = s->baby_sex;
        }
    }
    uint8_t partner = (uint8_t)(1 - tama_sex);
    uint8_t colors[3] = { (uint8_t)s->palette[0], (uint8_t)s->palette[2], (uint8_t)s->palette[3] };   /* B, A, K */
    uint8_t vis_pat[8], pk_pat[8];
    /* The chosen genes go at +165 (zeroed when the partner is the boy, as MyMeets does) and also at +152, the visit
     * data's pattern. MyMeets puts a separate normal-marriage pattern at +152, but on the toy the baby followed +152:
     * with all 8s there it grew into the partner whatever +165 held (Salvador and a player, Dec 2026). So +152 carries
     * the chosen genes, and the options do what they say. */
    uint8_t pk_dna = dna_for(s->dna_type, pk_pat);
    memcpy(vis_pat, pk_pat, 8);
    if (!partner) memset(pk_pat, 0, 8);
    static const uint8_t NAME[8] = { 8, 0xF3, 8, 0xE0, 8, 0xEC, 8, 0xE0 };   /* "TAMA" */
    header(p, PKT_MARRY, 22, 56);
    memcpy(p + 66, colors, 3);
    p[95] = partner; memcpy(p + 96, NAME, 8);
    w16(p + 116, (uint32_t)ids[0]); w16(p + 122, 2); p[124] = 4; w16(p + 138, 257);
    memcpy(p + 152, vis_pat, 8); p[160] = pk_dna; p[161] = s->baby_sex; memcpy(p + 162, colors, 3); memcpy(p + 165, pk_pat, 8); p[173] = pk_dna;
    w32(p + 204, 256); w32(p + 208, 33036); w32(p + 236, 33176);
    w32(p + 256, 0); w32(p + 260, 1); w32(p + 264, 32768);
    uint8_t *info = p + 33036;   /* TamagoVisit.CreateCharacterInformation */
    w32(info, 1); w32(info + 4, 1); w32(info + 8, 128); w16(info + 12, partner); w16(info + 14, 3);
    w16(info + 80, 257); w16(info + 82, 2); memcpy(info + 84, NAME, 8); memcpy(info + 104, NAME, 8);
    uint8_t *par = p + 33176;    /* TamagoVisit.CreateParentImages: two fake parents, small pictures */
    w32(par, 8); w32(par + 4, 1); w32(par + 8, 6144);
    for (int k = 0; k < 2; k++) {
        int pid[4], ppal[4];
        for (int q = 0; q < 4; q++) {
            /* CharacterManager.CreateSemiRandomCharacter: a random part and colour, unless a 30-100 roll says keep the partner's */
            int share = rnd(0, 100), cshare = rnd(0, 100);
            if (k == 1) { share = 100 - share; cshare = 100 - cshare; }
            int rid = g_nch ? g_ch[rnd(0, g_nch - 1)].id : ids[q];
            if (!ios_t18_mm_usable(rid, MM_PARTS[q])) rid = ids[q];
            pid[q] = rnd(30, 100) > share ? ids[q] : rid;
            ppal[q] = rnd(30, 100) > cshare ? s->palette[q] : rnd(0, 12);
        }
        uint8_t img[48 * 40 * 4];
        if (!compose(pid, ppal, true, img, 48, 40, 8, 4) && !compose(ids, s->palette, true, img, 48, 40, 8, 4)) continue;
        encode_image(img, 48, 40, par + 12 + 3072 * k, 3072);
    }
    finish(p, PKT_MARRY);
    return true;
}

/* ---------------- the phone side of the toy's Bluetooth ---------------- */
enum { TX_IDLE, TX_START, TX_GAP1, TX_CHUNK, TX_CHUNK_WAIT, TX_GAP2, TX_END, TX_RESP1, TX_RESP2, TX_OK, TX_FAIL };
static struct {
    int state, msg;                     /* ios_t18_mm_state, last failure */
    ios_t18_mm_spec spec;
    bool active, back_only;
    /* transfer */
    int tx, wait_ms, timer;
    uint8_t *pkt; uint32_t len, off;
    uint8_t ans[8192]; int ans_len, ans_off, fin, recv, have;
    int want_rr;                        /* a read request still to write */
    int step;                           /* inside a phase */
    uint8_t tama_sex; bool have_sex;
    int ready_seen;
} M;
static uint8_t g_pkt[PKT_MARRY];

static void tx_begin(uint8_t *p, uint32_t len) {
#ifdef MM_DEBUG
    fprintf(stderr, "    mm send op %d cmd %d len %u (state %d)\n", p[76], p[94], len, M.state);
#endif
    M.pkt = p; M.len = len; M.off = 0; M.tx = TX_START; M.timer = 0;
}
static bool raw(const uint8_t *d, int n) { return ios_t18_ble_write(d, (uint32_t)n); }
static void notes(void) {
    uint8_t v[32]; uint32_t n;
    while ((n = ios_t18_ble_take(v, sizeof v))) {
        M.recv = 1;
#ifdef MM_DEBUG
        if (v[0] == 0xF0) { fprintf(stderr, "    mm << "); for (uint32_t i = 0; i < n; i++) fprintf(stderr, "%02x ", v[i]); fprintf(stderr, "(state %d tx %d)\n", M.state, M.tx); }
#endif
        if (n < 2) continue;
        uint16_t h = (uint16_t)(v[0] | v[1] << 8), a = n >= 4 ? (uint16_t)(v[2] | v[3] << 8) : 0;
        /* a status with data to fetch: ask for it, but only while waiting for an answer (asking again later makes the
         * toy offer the same answer over and over) */
        if (h == 0x0CF0) { if (a == 0x0200) M.fin = 1; else if (M.tx == TX_RESP1 || M.tx == TX_RESP2) M.want_rr = 1; }
        else if (h == 0x0DF0) { if (a > 0) { M.ans_len = a > (int)sizeof M.ans ? (int)sizeof M.ans : a; M.ans_off = 0; M.have = 1; memset(M.ans, 0, sizeof M.ans); } }
        else if (h == 0x4DF0 || h == 0x5CF0) M.fin = 1;
        else if (M.have && M.ans_off + (int)n <= M.ans_len) { memcpy(M.ans + M.ans_off, v, n); M.ans_off += (int)n; }
    }
    static const uint8_t rr[3] = { 0xF0, 0x8E, 0x0D };
    if (M.want_rr && raw(rr, 3)) M.want_rr = 0;
}
/* one millisecond of the transfer (BLETmgcDevice.SendBuffer + GetResponse) */
static void tx_ms(void) {
    static const uint8_t st[2] = { 0xF0, 0x8D }, en[2] = { 0xF0, 0xCD };
    M.timer++;
    switch (M.tx) {
    case TX_START: if (raw(st, 2)) { M.tx = TX_GAP1; M.timer = 0; } else if (M.timer > 5000) M.tx = TX_FAIL; break;
    case TX_GAP1: if (M.timer >= 60) { M.tx = TX_CHUNK; M.timer = 0; } break;
    case TX_CHUNK: {
        int k = M.len - M.off < 20 ? (int)(M.len - M.off) : 20;
        if (raw(M.pkt + M.off, k)) { M.off += (uint32_t)k; M.tx = TX_CHUNK_WAIT; M.timer = 0; }
        else if (M.timer > 5000) M.tx = TX_FAIL;
        break; }
    case TX_CHUNK_WAIT: if (M.timer >= 15) { M.tx = M.off < M.len ? TX_CHUNK : TX_GAP2; M.timer = 0; } break;
    case TX_GAP2: if (M.timer >= 60) { M.tx = TX_END; M.timer = 0; } break;
    case TX_END:
        if (raw(en, 2)) { M.tx = TX_RESP1; M.timer = 0; M.ans_len = M.ans_off = M.fin = M.recv = M.have = 0; }
        else if (M.timer > 5000) M.tx = TX_FAIL;
        break;
    case TX_RESP1:
        if (M.recv) { M.tx = TX_RESP2; M.timer = 0; }
        else if (M.timer >= 1500) { M.want_rr = 1; M.tx = TX_RESP2; M.timer = 0; }
        break;
    case TX_RESP2: if (M.fin) M.tx = TX_OK; else if (M.timer >= 1500) M.tx = TX_FAIL; break;
    }
}
static void fail(int why) {
#ifdef MM_DEBUG
    fprintf(stderr, "    mm fail %d in state %d\n", why, M.state);
#endif
    M.state = IOS_T18_MM_FAILED; M.msg = why; M.tx = TX_IDLE;
}

/* the phases (BLEMarriageForm.TamaVisit / TamaMarry / TamaBack) */
static void mm_ms(void) {
    if (!M.active || !g_t) return;
    notes();
    if (M.tx != TX_IDLE && M.tx != TX_OK && M.tx != TX_FAIL) {
        /* the toy reset its module under the first message of a step (the GO BACK? prompt brings it up briefly) */
        if (M.step == 0 && !ios_t18_ble_ready()) M.tx = TX_FAIL; else { tx_ms(); return; }
    }
    bool ok = M.tx == TX_OK, bad = M.tx == TX_FAIL;
    /* the first message of a step not answered: the toy wasn't waiting for the app after all (its module comes and
     * goes around the GO BACK? prompt). Back to waiting, quietly. */
#ifdef MM_DEBUG
    if (bad) fprintf(stderr, "    mm no answer (state %d step %d)\n", M.state, M.step);
#endif
    if (bad && M.step == 0 && (M.state == IOS_T18_MM_VISITING || M.state == IOS_T18_MM_MARRYING || M.state == IOS_T18_MM_BRINGING_BACK)) {
        M.state = M.state == IOS_T18_MM_VISITING ? IOS_T18_MM_WAIT_VISIT : IOS_T18_MM_WAIT_RETURN;
        M.tx = TX_IDLE; M.ready_seen = 0;
        return;
    }
    switch (M.state) {
    case IOS_T18_MM_WAIT_VISIT:      /* CONNECTION > APP > VISIT on the toy */
    case IOS_T18_MM_WAIT_RETURN:     /* GO BACK? YES on the toy */
        /* the phone stays "connected" (as MyMeets after its Connect click): once the toy's module has been up half a
         * second, talk */
        if (!ios_t18_ble_ready()) { M.ready_seen = 0; break; }
        if (++M.ready_seen < 500) break;
        M.ready_seen = 0; M.step = 0;
        M.state = M.state == IOS_T18_MM_WAIT_VISIT ? IOS_T18_MM_VISITING : (M.back_only ? IOS_T18_MM_BRINGING_BACK : IOS_T18_MM_MARRYING);
        small_packet(g_pkt, M.state == IOS_T18_MM_VISITING ? 20 : M.state == IOS_T18_MM_MARRYING ? 22 : 21, 0);
        tx_begin(g_pkt, PKT_SMALL);
        break;
    case IOS_T18_MM_VISITING:
        if (bad) { fail(IOS_T18_MM_ERR_NO_ANSWER); break; }
        if (!ok) break;
        if (M.step == 0) {
            if (M.ans_len > 95) { M.tama_sex = M.ans[95]; M.have_sex = true; }
            M.step = 1; small_packet(g_pkt, 20, 52); tx_begin(g_pkt, PKT_SMALL);
        } else {
            if (M.ans_len > 95) { M.tama_sex = M.ans[95]; M.have_sex = true; }
            M.tx = TX_IDLE; M.state = IOS_T18_MM_AWAY; M.ready_seen = 0;
        }
        break;
    case IOS_T18_MM_AWAY:            /* the Tama is at the "app": wait for the toy to drop the link, then for GO BACK */
        if (!ios_t18_ble_ready()) M.state = IOS_T18_MM_WAIT_RETURN;
        break;
    case IOS_T18_MM_MARRYING:
        if (bad) { fail(IOS_T18_MM_ERR_NO_ANSWER); break; }
        if (!ok) break;
        if (M.step == 0) {
            if (!M.have_sex && M.ans_len > 95) { M.tama_sex = M.ans[95]; M.have_sex = true; }
            if (!marriage_packet(g_pkt, &M.spec, M.have_sex ? M.tama_sex : 1)) { fail(IOS_T18_MM_ERR_PARTS); break; }
            M.step = 1; tx_begin(g_pkt, PKT_MARRY);
        } else { M.tx = TX_IDLE; M.state = IOS_T18_MM_DONE; ios_t18_ble_connect(false); M.active = false; }
        break;
    case IOS_T18_MM_BRINGING_BACK:
        if (bad) { fail(IOS_T18_MM_ERR_NO_ANSWER); break; }
        if (!ok) break;
        if (M.step == 0) { M.step = 1; small_packet(g_pkt, 21, 54); tx_begin(g_pkt, PKT_SMALL); }
        else { M.tx = TX_IDLE; M.state = IOS_T18_MM_DONE; ios_t18_ble_connect(false); M.active = false; }
        break;
    }
}

bool ios_t18_mm_active(void) { return M.active; }
/* a core starts or stops: whatever marriage was going on belonged to the old one */
void ios_t18__mm_reset(void) { memset(&M, 0, sizeof M); }
void ios_t18_mm_run_ms(void) { mm_ms(); }

void ios_t18__touch(void);
bool ios_t18_mm_begin(const ios_t18_mm_spec *spec, int from) {
    if (!g_t || !spec) return false;
    ios_t18__touch();
    for (int p = 0; p < 4; p++) if (!ios_t18_mm_usable(spec->ids[p], MM_PARTS[p])) return false;
    bool keep_sex = M.have_sex; uint8_t sex = M.tama_sex;
    memset(&M, 0, sizeof M);
    M.spec = *spec;
    if (from != IOS_T18_MM_FROM_VISIT) { M.have_sex = keep_sex; M.tama_sex = sex; }
    M.back_only = from == IOS_T18_MM_FROM_BRING_BACK;
    M.state = from == IOS_T18_MM_FROM_VISIT ? IOS_T18_MM_WAIT_VISIT : IOS_T18_MM_WAIT_RETURN;
    M.active = true;
    ios_t18_ble_connect(true);
    return true;
}
void ios_t18_mm_cancel(void) {
    if (M.active) ios_t18_ble_connect(false);
    M.active = false; M.state = IOS_T18_MM_IDLE; M.tx = TX_IDLE;
}
int ios_t18_mm_state(void) { return M.state; }
int ios_t18_mm_error(void) { return M.msg; }
int ios_t18_mm_progress(void) { return M.len ? (int)((uint64_t)M.off * 100 / M.len) : 0; }
/* the game's own growth stage (Param + 0x52): 4 = adult */
int ios_t18_mm_tama_stage(void) { return g_t ? (tg18_param_get16(g_t, 0x52) & 0xFF) : -1; }
