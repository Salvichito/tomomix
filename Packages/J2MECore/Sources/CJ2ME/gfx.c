/* MIDP drawing: Graphics, Image and Font natives, rasterised in C onto the
 * phone screen (ARGB) or a mutable image. */
#include "vm.h"
#include "font.h"
#include "png.h"
#include <stdlib.h>
#include <string.h>

typedef struct { int w, h; uint32_t *px; bool mutable_; } Img;

static void img_free(void *p) { Img *i = p; if (i) { free(i->px); free(i); } }

/* ---- the Graphics state, read from the Java object's fields --------------- */

typedef struct { uint32_t *px; int w, h; int tx, ty, cx0, cy0, cx1, cy1; uint32_t color; Ref font; } G;

static Field *f_tx, *f_ty, *f_color, *f_cx, *f_cy, *f_cw, *f_ch, *f_font;

static void g_fields(void) {
    if (f_tx) return;
    Class *c = vm_class("javax/microedition/lcdui/Graphics");
    f_tx = vm_find_field(c, "tx"); f_ty = vm_find_field(c, "ty"); f_color = vm_find_field(c, "color");
    f_cx = vm_find_field(c, "cx"); f_cy = vm_find_field(c, "cy"); f_cw = vm_find_field(c, "cw");
    f_ch = vm_find_field(c, "ch"); f_font = vm_find_field(c, "font");
}

static bool g_load(Ref gr, G *g) {
    g_fields();
    Obj *o = vm_obj(gr);
    if (!o) return false;
    Img *target = o->native;
    if (target) { g->px = target->px; g->w = target->w; g->h = target->h; }
    else { g->px = vm->screen; g->w = vm->width; g->h = vm->height; vm->frame_seq++; }
    g->tx = o->data[f_tx->slot]; g->ty = o->data[f_ty->slot];
    g->color = 0xFF000000u | (uint32_t)o->data[f_color->slot];
    int cx = o->data[f_cx->slot], cy = o->data[f_cy->slot], cw = o->data[f_cw->slot], ch = o->data[f_ch->slot];
    g->cx0 = cx < 0 ? 0 : cx; g->cy0 = cy < 0 ? 0 : cy;
    g->cx1 = cx + cw > g->w ? g->w : cx + cw; g->cy1 = cy + ch > g->h ? g->h : cy + ch;
    g->font = (Ref)o->data[f_font->slot];
    return true;
}

static inline void blend(uint32_t *d, uint32_t s) {
    uint32_t a = s >> 24;
    if (a == 255) { *d = s; return; }
    if (!a) return;
    uint32_t dv = *d, ia = 255 - a;
    uint32_t r = ((s >> 16 & 255) * a + (dv >> 16 & 255) * ia) / 255;
    uint32_t gg = ((s >> 8 & 255) * a + (dv >> 8 & 255) * ia) / 255;
    uint32_t b = ((s & 255) * a + (dv & 255) * ia) / 255;
    *d = 0xFF000000u | r << 16 | gg << 8 | b;
}

static void span(G *g, int y, int x0, int x1) {   /* device coords, x1 exclusive */
    if (y < g->cy0 || y >= g->cy1) return;
    if (x0 < g->cx0) x0 = g->cx0;
    if (x1 > g->cx1) x1 = g->cx1;
    uint32_t *row = g->px + (size_t)y * g->w;
    for (int x = x0; x < x1; x++) row[x] = g->color;
}

static void plot(G *g, int x, int y) {
    if (x >= g->cx0 && x < g->cx1 && y >= g->cy0 && y < g->cy1) g->px[(size_t)y * g->w + x] = g->color;
}

static void Graphics_fillRect(Thread *t, jint *a, jint *r) {
    G g; if (!g_load((Ref)a[0], &g)) return;
    int x = a[1] + g.tx, y = a[2] + g.ty, w = a[3], h = a[4];
    if (w <= 0 || h <= 0) return;
    for (int yy = y; yy < y + h; yy++) span(&g, yy, x, x + w);
}

static void Graphics_drawLine(Thread *t, jint *a, jint *r) {
    G g; if (!g_load((Ref)a[0], &g)) return;
    int x0 = a[1] + g.tx, y0 = a[2] + g.ty, x1 = a[3] + g.tx, y1 = a[4] + g.ty;
    int dx = abs(x1 - x0), sx = x0 < x1 ? 1 : -1, dy = -abs(y1 - y0), sy = y0 < y1 ? 1 : -1, e = dx + dy;
    for (;;) {
        plot(&g, x0, y0);
        if (x0 == x1 && y0 == y1) break;
        int e2 = 2 * e;
        if (e2 >= dy) { e += dy; x0 += sx; }
        if (e2 <= dx) { e += dx; y0 += sy; }
    }
}

static void Graphics_fillRoundRect(Thread *t, jint *a, jint *r) {
    G g; if (!g_load((Ref)a[0], &g)) return;
    int x = a[1] + g.tx, y = a[2] + g.ty, w = a[3], h = a[4];
    int rx = a[5] / 2, ry = a[6] / 2;
    if (rx > w / 2) rx = w / 2;
    if (ry > h / 2) ry = h / 2;
    for (int yy = 0; yy < h; yy++) {
        int inset = 0;
        int dy = yy < ry ? ry - yy : yy >= h - ry ? yy - (h - ry - 1) : 0;
        if (dy && ry) {
            double f = 1.0 - (double)(dy * dy) / (ry * ry);
            inset = rx - (int)(rx * (f > 0 ? __builtin_sqrt(f) : 0) + 0.5);
        }
        span(&g, y + yy, x + inset, x + w - inset);
    }
}

/* Angles in degrees, counter-clockwise from 3 o'clock (MIDP). */
static bool in_arc(double ang, int start, int arc) {
    if (arc >= 360 || arc <= -360) return true;
    if (arc < 0) { start += arc; arc = -arc; }
    double s = start % 360; if (s < 0) s += 360;
    double d = ang - s; while (d < 0) d += 360;
    return d <= arc;
}

static void Graphics_fillArc(Thread *t, jint *a, jint *r) {
    G g; if (!g_load((Ref)a[0], &g)) return;
    int x = a[1] + g.tx, y = a[2] + g.ty, w = a[3], h = a[4], start = a[5], arc = a[6];
    if (w <= 0 || h <= 0) return;
    double cx = x + w / 2.0, cy = y + h / 2.0, rx = w / 2.0, ry = h / 2.0;
    for (int yy = y; yy < y + h; yy++)
        for (int xx = x; xx < x + w; xx++) {
            double dx = (xx + 0.5 - cx) / rx, dy = (yy + 0.5 - cy) / ry;
            if (dx * dx + dy * dy > 1.0) continue;
            double ang = __builtin_atan2(-dy, dx) * 57.29577951308232;
            if (ang < 0) ang += 360;
            if (in_arc(ang, start, arc)) plot(&g, xx, yy);
        }
}

static void Graphics_drawArc(Thread *t, jint *a, jint *r) {
    G g; if (!g_load((Ref)a[0], &g)) return;
    int x = a[1] + g.tx, y = a[2] + g.ty, w = a[3], h = a[4], start = a[5], arc = a[6];
    double cx = x + w / 2.0, cy = y + h / 2.0, rx = w / 2.0, ry = h / 2.0;
    int steps = (w + h) * 3 + 8;
    for (int i = 0; i <= steps; i++) {
        double ang = 360.0 * i / steps;
        if (!in_arc(ang, start, arc)) continue;
        double rad = ang / 57.29577951308232;
        plot(&g, (int)(cx + rx * __builtin_cos(rad)), (int)(cy - ry * __builtin_sin(rad)));
    }
}

static void Graphics_fillTriangle(Thread *t, jint *a, jint *r) {
    G g; if (!g_load((Ref)a[0], &g)) return;
    int xs[3] = {a[1] + g.tx, a[3] + g.tx, a[5] + g.tx}, ys[3] = {a[2] + g.ty, a[4] + g.ty, a[6] + g.ty};
    int y0 = ys[0], y1 = ys[0];
    for (int i = 1; i < 3; i++) { if (ys[i] < y0) y0 = ys[i]; if (ys[i] > y1) y1 = ys[i]; }
    for (int y = y0; y <= y1; y++) {
        int lo = 1 << 30, hi = -(1 << 30);
        for (int i = 0; i < 3; i++) {
            int xa = xs[i], ya = ys[i], xb = xs[(i + 1) % 3], yb = ys[(i + 1) % 3];
            if ((y < ya && y < yb) || (y > ya && y > yb)) continue;
            if (ya == yb) { if (xa < lo) lo = xa; if (xb < lo) lo = xb; if (xa > hi) hi = xa; if (xb > hi) hi = xb; continue; }
            int xx = xa + (xb - xa) * (y - ya) / (yb - ya);
            if (xx < lo) lo = xx; if (xx > hi) hi = xx;
        }
        if (lo <= hi) span(&g, y, lo, hi + 1);
    }
}

/* ---- images --------------------------------------------------------------- */

static Img *img_of(Ref r) { Obj *o = vm_obj(r); return o ? o->native : NULL; }

static Ref wrap_img(Img *im) {
    Ref r = vm_new(vm_class("javax/microedition/lcdui/Image"));
    Obj *o = vm_obj(r);
    o->native = im; o->free_native = img_free;
    vm_set_field_int(r, "width", im->w);
    vm_set_field_int(r, "height", im->h);
    return r;
}

static void Image_decode(Thread *t, jint *a, jint *r) {
    Ref arr = (Ref)a[0];
    if (!arr) { r[0] = 0; return; }
    int w, h;
    uint32_t *px = png_decode((uint8_t *)vm_array_data(arr) + a[1], (uint32_t)a[2], &w, &h);
    if (!px) { r[0] = 0; return; }
    Img *im = calloc(1, sizeof *im);
    im->w = w; im->h = h; im->px = px;
    r[0] = (jint)wrap_img(im);
}

static void Image_createMutable(Thread *t, jint *a, jint *r) {
    Img *im = calloc(1, sizeof *im);
    im->w = a[0] > 0 ? a[0] : 1; im->h = a[1] > 0 ? a[1] : 1; im->mutable_ = true;
    im->px = malloc(sizeof(uint32_t) * im->w * im->h);
    for (int i = 0; i < im->w * im->h; i++) im->px[i] = 0xFFFFFFFF;
    r[0] = (jint)wrap_img(im);
}

static void Image_createRGB(Thread *t, jint *a, jint *r) {
    Img *im = calloc(1, sizeof *im);
    im->w = a[1]; im->h = a[2];
    im->px = malloc(sizeof(uint32_t) * im->w * im->h);
    uint32_t *src = vm_array_data((Ref)a[0]);
    for (int i = 0; i < im->w * im->h; i++) im->px[i] = a[3] ? src[i] : (src[i] | 0xFF000000u);
    r[0] = (jint)wrap_img(im);
}

static void Image_getGraphics(Thread *t, jint *a, jint *r) {
    Img *im = img_of((Ref)a[0]);
    Class *gc = vm_class("javax/microedition/lcdui/Graphics");
    vm_init_class(t, gc);
    Ref gr = vm_new(gc);
    Method *init = vm_find_method(gc, "<init>", "()V");
    jint args[1] = {(jint)gr}, ret[2];
    vm_invoke(t, init, args, ret);
    vm_obj(gr)->native = im;
    g_fields();
    vm_obj(gr)->data[f_cw->slot] = im->w;
    vm_obj(gr)->data[f_ch->slot] = im->h;
    r[0] = (jint)gr;
}

static void Image_getRGB(Thread *t, jint *a, jint *r) {
    Img *im = img_of((Ref)a[0]);
    uint32_t *out = vm_array_data((Ref)a[1]);
    int off = a[2], scan = a[3], x = a[4], y = a[5], w = a[6], h = a[7];
    for (int j = 0; j < h; j++) for (int i = 0; i < w; i++)
        if (x + i >= 0 && x + i < im->w && y + j >= 0 && y + j < im->h) out[off + j * scan + i] = im->px[(y + j) * im->w + x + i];
}

enum { HCENTER = 1, VCENTER = 2, LEFT = 4, RIGHT = 8, TOP = 16, BOTTOM = 32, BASELINE = 64 };

static void anchor_xy(int anchor, int w, int h, int *x, int *y) {
    if (anchor & HCENTER) *x -= w / 2; else if (anchor & RIGHT) *x -= w;
    if (anchor & VCENTER) *y -= h / 2; else if (anchor & BOTTOM) *y -= h;
}

/* transform: 0 none, 1 rot180+mirror (MIRROR_ROT180), 2 MIRROR, 3 ROT180,
 * 4 MIRROR_ROT270, 5 ROT90, 6 ROT270, 7 MIRROR_ROT90 */
static void blit(G *g, Img *im, int sx, int sy, int w, int h, int tr, int dx, int dy, int anchor) {
    bool swap = tr >= 4;
    int dw = swap ? h : w, dh = swap ? w : h;
    anchor_xy(anchor, dw, dh, &dx, &dy);
    dx += g->tx; dy += g->ty;
    for (int j = 0; j < dh; j++) {
        int y = dy + j;
        if (y < g->cy0 || y >= g->cy1) continue;
        for (int i = 0; i < dw; i++) {
            int x = dx + i;
            if (x < g->cx0 || x >= g->cx1) continue;
            int u, v;   /* source coords within the region */
            switch (tr) {
            case 0: u = i; v = j; break;
            case 2: u = w - 1 - i; v = j; break;
            case 3: u = w - 1 - i; v = h - 1 - j; break;
            case 1: u = i; v = h - 1 - j; break;
            case 5: u = j; v = h - 1 - i; break;
            case 6: u = w - 1 - j; v = i; break;
            case 4: u = j; v = i; break;
            default: u = w - 1 - j; v = h - 1 - i; break;
            }
            int px = sx + u, py = sy + v;
            if (px < 0 || py < 0 || px >= im->w || py >= im->h) continue;
            blend(&g->px[(size_t)y * g->w + x], im->px[(size_t)py * im->w + px]);
        }
    }
}

static void Graphics_drawImage(Thread *t, jint *a, jint *r) {
    G g; if (!g_load((Ref)a[0], &g)) return;
    Img *im = img_of((Ref)a[1]);
    if (!im) { vm_throw(t, "java/lang/NullPointerException", NULL); return; }
    blit(&g, im, 0, 0, im->w, im->h, 0, a[2], a[3], a[4] ? a[4] : (TOP | LEFT));
}

static void Graphics_drawRegion(Thread *t, jint *a, jint *r) {
    G g; if (!g_load((Ref)a[0], &g)) return;
    Img *im = img_of((Ref)a[1]);
    if (!im) { vm_throw(t, "java/lang/NullPointerException", NULL); return; }
    blit(&g, im, a[2], a[3], a[4], a[5], a[6] & 7, a[7], a[8], a[9] ? a[9] : (TOP | LEFT));
}

static void Graphics_drawRGB(Thread *t, jint *a, jint *r) {
    G g; if (!g_load((Ref)a[0], &g)) return;
    uint32_t *src = vm_array_data((Ref)a[1]);
    int off = a[2], scan = a[3], x = a[4] + g.tx, y = a[5] + g.ty, w = a[6], h = a[7], alpha = a[8];
    for (int j = 0; j < h; j++) {
        if (y + j < g.cy0 || y + j >= g.cy1) continue;
        for (int i = 0; i < w; i++) {
            if (x + i < g.cx0 || x + i >= g.cx1) continue;
            uint32_t s = src[off + j * scan + i];
            blend(&g.px[(size_t)(y + j) * g.w + x + i], alpha ? s : (s | 0xFF000000u));
        }
    }
}

/* ---- fonts ------------------------------------------------------------------ */

static const BitmapFont *font_for(Ref f) {
    int size = f ? vm_field_int(f, "size") : 0;
    return &j2me_fonts[size == 8 ? 0 : size == 16 ? 2 : 1];
}

static int text_width(const BitmapFont *bf, const uint16_t *s, int n) {
    int w = 0;
    for (int i = 0; i < n; i++) { uint16_t c = s[i]; if (c >= 32 && c < 256) w += bf->g[c - 32].adv; else w += bf->g['?' - 32].adv; }
    return w;
}

static void Font_getHeight(Thread *t, jint *a, jint *r) { r[0] = font_for((Ref)a[0])->height; }
static void Font_getBaseline(Thread *t, jint *a, jint *r) { r[0] = font_for((Ref)a[0])->ascent; }
static void Font_stringWidth(Thread *t, jint *a, jint *r) {
    uint16_t buf[512]; int n = vm_string_chars((Ref)a[1], buf, 512);
    r[0] = text_width(font_for((Ref)a[0]), buf, n < 512 ? n : 512);
}

static void Graphics_drawString(Thread *t, jint *a, jint *r) {
    G g; if (!g_load((Ref)a[0], &g)) return;
    uint16_t buf[512]; int n = vm_string_chars((Ref)a[1], buf, 512);
    if (n > 512) n = 512;
    const BitmapFont *bf = font_for(g.font);
    int w = text_width(bf, buf, n);
    int x = a[2], y = a[3], anchor = a[4] ? a[4] : (TOP | LEFT);
    if (anchor & HCENTER) x -= w / 2; else if (anchor & RIGHT) x -= w;
    if (anchor & BASELINE) y -= bf->ascent; else if (anchor & BOTTOM) y -= bf->height; else if (anchor & VCENTER) y -= bf->height / 2;
    x += g.tx; y += g.ty;
    for (int i = 0; i < n; i++) {
        uint16_t c = buf[i];
        if (c < 32 || c >= 256) c = '?';
        const Glyph *gl = &bf->g[c - 32];
        for (int j = 0; j < gl->h; j++) {
            int py = y + gl->y + j;
            if (py < g.cy0 || py >= g.cy1) continue;
            for (int k = 0; k < gl->w; k++) {
                int px = x + gl->x + k;
                if (px < g.cx0 || px >= g.cx1) continue;
                uint8_t al = bf->px[gl->off + j * gl->w + k];
                if (al) blend(&g.px[(size_t)py * g.w + px], (uint32_t)al << 24 | (g.color & 0xFFFFFF));
            }
        }
        x += gl->adv;
    }
}

/* Images held only by native code: none (all are Java objects). */
void gfx_mark_roots(void (*mark)(Ref)) { (void)mark; }

typedef struct { const char *cls, *name, *desc; NativeFn fn; } Native;
#define GR "javax/microedition/lcdui/Graphics"
#define IM "javax/microedition/lcdui/Image"
#define FN "javax/microedition/lcdui/Font"
const Native gfx_natives[] = {
    {GR, "fillRect", "(IIII)V", Graphics_fillRect},
    {GR, "drawLine", "(IIII)V", Graphics_drawLine},
    {GR, "fillRoundRect", "(IIIIII)V", Graphics_fillRoundRect},
    {GR, "fillArc", "(IIIIII)V", Graphics_fillArc},
    {GR, "drawArc", "(IIIIII)V", Graphics_drawArc},
    {GR, "fillTriangle", "(IIIIII)V", Graphics_fillTriangle},
    {GR, "drawString", "(Ljava/lang/String;III)V", Graphics_drawString},
    {GR, "drawImage", "(Ljavax/microedition/lcdui/Image;III)V", Graphics_drawImage},
    {GR, "drawRegion", "(Ljavax/microedition/lcdui/Image;IIIIIIII)V", Graphics_drawRegion},
    {GR, "drawRGB", "([IIIIIIIZ)V", Graphics_drawRGB},
    {IM, "decode", "([BII)Ljavax/microedition/lcdui/Image;", Image_decode},
    {IM, "createImage", "(II)Ljavax/microedition/lcdui/Image;", Image_createMutable},
    {IM, "createRGBImage", "([IIIZ)Ljavax/microedition/lcdui/Image;", Image_createRGB},
    {IM, "getGraphics", "()Ljavax/microedition/lcdui/Graphics;", Image_getGraphics},
    {IM, "getRGB", "([IIIIIII)V", Image_getRGB},
    {FN, "getHeight", "()I", Font_getHeight},
    {FN, "getBaselinePosition", "()I", Font_getBaseline},
    {FN, "stringWidth", "(Ljava/lang/String;)I", Font_stringWidth},
    {0},
};
