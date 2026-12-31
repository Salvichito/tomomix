/* Tamagotchi Monster's start-up screens (language menu, sound prompt, logo,
 * title, loading), played through without being shown, so the app opens
 * straight on the pet. The game reads the clock, so the caller starts the
 * VM a little in the past and this runs game time forward up to "now".
 *
 * Two builds of the game are known: the 240x320 one (5 languages) and a
 * Nokia Series 40 one for 128x128 screens (English only). Screens are told
 * apart by a few pixels, placed per layout. */
#include "j2me.h"
#include "pet_stats.h"
#include "vm.h"
#include "zipread.h"
#include <stdlib.h>
#include <string.h>

typedef struct { int w, h, lx, ly, lw, lh; } Layout;
static const Layout big = {240, 320, 60, 91, 123, 124};
static const Layout small = {128, 128, 34, 34, 62, 61};

bool j2me_tm_layout(const uint8_t *jar, uint32_t len, int out[6]) {
    /* The Nokia build's title art is 128 wide; the big one's is wider. */
    uint32_t n = 0;
    uint8_t *png = zip_read(jar, len, "title_en_0.png", &n);
    if (!png) return false;
    int width = n >= 24 ? (png[16] << 24 | png[17] << 16 | png[18] << 8 | png[19]) : 0;
    free(png);
    const Layout *l = width > 0 && width <= 128 ? &small : &big;
    int v[6] = {l->w, l->h, l->lx, l->ly, l->lw, l->lh};
    for (int i = 0; i < 6; i++) out[i] = v[i];
    return true;
}

static const Layout *current(void) {
    if (!vm) return NULL;
    if (vm->width == big.w && vm->height == big.h) return &big;
    if (vm->width == small.w && vm->height == small.h) return &small;
    return NULL;
}

static uint32_t px(int x, int y) { return vm->screen[y * vm->width + x] & 0xFFFFFF; }

static bool near(uint32_t c, uint32_t want) {
    int dr = (int)(c >> 16 & 255) - (int)(want >> 16 & 255);
    int dg = (int)(c >> 8 & 255) - (int)(want >> 8 & 255);
    int db = (int)(c & 255) - (int)(want & 255);
    return dr * dr + dg * dg + db * db < 12;
}

/* The pet's device: the pink frame around its LCD, just inside its corners
 * (the app's crop checks the same spots). */
bool j2me_tm_device_showing(void) {
    const Layout *l = current();
    if (!l) return false;
    int xs[2] = {l->lx + 2, l->lx + l->lw - 3}, ys[2] = {l->ly + 2, l->ly + l->lh - 3};
    int hits = 0;
    for (int i = 0; i < 4; i++) {
        uint32_t c = px(xs[i & 1], ys[i >> 1]);
        int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
        if (r > 200 && g > 150 && b > 160 && r > g + 15) hits++;
    }
    return hits >= 3;
}

/* The attention icon: a little black monster face on the pink band in the
 * LCD's bottom-right corner (checked headless on both builds: lit while
 * the pet calls, and on at start when it was left needing care). */
bool j2me_tm_attention(void) {
    const Layout *l = current();
    if (!l || !j2me_tm_device_showing()) return false;
    int x0 = l->lx + l->lw * 70 / 100, x1 = l->lx + l->lw - 2;
    int y0 = l->ly + l->lh * 77 / 100, y1 = l->ly + l->lh - 2;
    int dark = 0, all = 0;
    for (int y = y0; y < y1; y++)
        for (int x = x0; x < x1; x++, all++) {
            uint32_t c = px(x, y);
            if ((c >> 16 & 255) < 90 && (c >> 8 & 255) < 90) dark++;
        }
    return all > 0 && dark * 100 > all * 12;
}

/* ---- the pet's data ----
 * GameMain.aF holds a table of numbers (field b; each entry's value is its
 * field b, its limits c and d) and GameMain.bg a table of timers (field a).
 * Both builds use the same names and places. Found headless 2026-12-22 by
 * feeding the pet and leaving it alone:
 *   numbers 13 = Hungry, 0-4, 14 = Friend, 0-8 for four stars, 15 = the most
 *   Friend can be at this stage (0 = still the bat it hatches from); timers
 *   13 and 15 = time left to answer the call for food or play.
 * Found 2026-12-31 by raising a pet on each build, new pictures and all:
 *   number 11 = which monster it is, 0-11 (0 and 1 the first ones, about
 *   two days awake; then 2-4, then 5-8; 9-11 not seen). It stays when the pet
 *   leaves. */
enum { TM_CHARACTER = 11, TM_HUNGRY = 13, TM_FRIEND = 14, TM_FRIEND_MAX = 15, TM_NUMBERS = 49,
       TM_FOOD_CALL = 13, TM_PLAY_CALL = 15, TM_TIMERS = 33 };

/* The entries of the table that GameMain keeps in the static field `name`. */
static const Ref *tm_table(const char *name, const char *array, uint32_t count) {
    Class *game = vm_class("GameMain");
    Field *f = game ? vm_find_field(game, name) : NULL;
    if (!f || !(f->flags & ACC_STATIC) || !f->ref || !game->statics) return NULL;
    Ref table = (Ref)game->statics[f->slot];
    if (!table) return NULL;
    Field *a = vm_find_field(vm_obj(table)->cls, array);
    if (!a || !a->ref) return NULL;
    Ref list = (Ref)vm_obj(table)->data[a->slot];
    return list && vm_array_len(list) == count ? vm_array_data(list) : NULL;
}

bool j2me_tm_fill_hearts(void) {
    if (!current() || vm->destroyed) return false;
    const Ref *numbers = tm_table("aF", "b", TM_NUMBERS), *timers = tm_table("bg", "a", TM_TIMERS);
    if (!numbers || !timers) return false;
    for (int i = TM_HUNGRY; i <= TM_FRIEND_MAX; i++) if (!numbers[i]) return false;
    if (vm_field_int(numbers[TM_HUNGRY], "d") != 4 || vm_field_int(numbers[TM_FRIEND], "d") != 8) return false;
    jint most = vm_field_int(numbers[TM_FRIEND_MAX], "b");
    if (most <= 0) return false;
    vm_set_field_int(numbers[TM_HUNGRY], "b", 4);
    if (vm_field_int(numbers[TM_FRIEND], "b") < most) vm_set_field_int(numbers[TM_FRIEND], "b", most);
    /* An open call would still count as ignored when its time ran out: stop
     * its timer as the game does (every field to 0). */
    const int calls[2] = {TM_FOOD_CALL, TM_PLAY_CALL};
    for (int i = 0; i < 2; i++) {
        Obj *timer = timers[calls[i]] ? vm_obj(timers[calls[i]]) : NULL;
        if (timer) memset(timer->data, 0, (size_t)timer->cls->nslots * sizeof(jint));
    }
    return true;
}

int j2me_tm_pet_stats(void) {
    if (!current() || vm->destroyed) return PET_STATS_UNREADABLE;
    const Ref *numbers = tm_table("aF", "b", TM_NUMBERS);
    if (!numbers) return PET_STATS_UNREADABLE;
    for (int i = TM_HUNGRY; i <= TM_FRIEND_MAX; i++) if (!numbers[i]) return PET_STATS_UNREADABLE;
    jint most = vm_field_int(numbers[TM_FRIEND_MAX], "b");
    if (most <= 0) return PET_STATS_NO_PET;
    return pet_stats(vm_field_int(numbers[TM_HUNGRY], "b"), 4, vm_field_int(numbers[TM_FRIEND], "b"), most, -1);
}

int j2me_tm_character(void) {
    if (!current() || vm->destroyed) return 0;
    const Ref *numbers = tm_table("aF", "b", TM_NUMBERS);
    if (!numbers || !numbers[TM_CHARACTER] || !numbers[TM_FRIEND_MAX]) return 0;
    if (vm_field_int(numbers[TM_FRIEND_MAX], "b") <= 0) return 0; /* still the bat */
    return vm_field_int(numbers[TM_CHARACTER], "b") + 1;
}

/* A white soft-key label in a bottom corner (left or right). */
static bool label(bool left) {
    int x0 = left ? 0 : vm->width - 30;
    for (int y = vm->height - 10; y < vm->height; y++)
        for (int x = x0; x < x0 + 30; x++) if (px(x, y) == 0xFFFFFF) return true;
    return false;
}

bool j2me_tm_skip_intro(int64_t limit_ms, int language) {
    if (!current()) return false;
    const int64_t step = 1000 / 60;
    int64_t t = vm->now_ms, wait_until = t + 500, release_at = -1, menu_since = -1;
    int held = 0, downs_left = language < 0 ? 0 : language, presses = 0;
    bool language_done = language < 0;   /* the Nokia build has no language menu */
    while (t < limit_ms && presses < 40 && !vm->destroyed) {
        t += step;
        if (release_at >= 0 && t >= release_at) { j2me_key(held, false); release_at = -1; }
        j2me_run(t);
        if (j2me_tm_device_showing()) return true;
        if (release_at >= 0 || t < wait_until) continue;
        int key = 0;
        int64_t pause = 600;
        uint32_t corner = px(2, 2);
        bool both = label(true) && label(false);
        if (near(corner, 0xFFFFFF)) {
            /* logo or loading: wait */
        } else if (near(corner, 0x4E3F6E)) {               /* purple: language menu or sound prompt */
            if (both) { key = J2ME_KEY_SOFT_L; language_done = true; }   /* Sound: ON */
            else if (!language_done) {
                if (menu_since < 0) menu_since = t;
                if (t - menu_since >= 500) {
                    if (downs_left > 0) { key = J2ME_KEY_DOWN; downs_left--; pause = 250; }
                    else { key = J2ME_KEY_FIRE; language_done = true; }
                }
            }
        } else if (both) {
            key = J2ME_KEY_FIRE;                            /* title: Play */
            pause = 1000;
        }
        if (key) {
            j2me_key(key, true);
            held = key; release_at = t + 70; wait_until = t + pause; presses++;
        }
    }
    if (release_at >= 0) j2me_key(held, false);
    return j2me_tm_device_showing();
}
