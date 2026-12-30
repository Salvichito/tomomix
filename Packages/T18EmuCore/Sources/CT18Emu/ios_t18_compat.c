#include "two_copies.h" /* first: two of these toys can run at once */
/* iOS port: the platform side of T18Emu for this app -- the guest flash and
 * SRAM buffers the core expects the host to provide, plus the entry points
 * in include/ios_t18.h. Not upstream source; modelled on the core's own PC
 * host (t18/host/ref.c in mameise/Paramix-Studio). See CREDITS.md. */
#include "ios_t18.h"
#include "pet_stats.h"
#include "t18soc.h"
#include "t18cpu.h"
#include "flash_undo.h"
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define SECTOR 4096u
#define SECTORS (IOS_T18_FLASH_SIZE / SECTOR)
#define FLASH_MAGIC 0x46383154u  /* "T18F" */
#define STATE_MAGIC 0x53383154u  /* "T18S" */

static uint8_t *g_flash;
static uint8_t g_written[SECTORS];   /* sectors the game has erased or programmed */
static tg18_t *g_t;
static int g_boost = 1;   /* CPU speed-up for live play, see ios_t18_set_cpu_boost */
static bool s_live, s_capture;   /* sound, see below (tentative definitions) */
static bool s_ble_on; static uint32_t s_bh, s_bt;   /* phone Bluetooth, see below */

/* ---- what the core asks of the platform (t18soc.h) ---- */
uint8_t t18_flash_rd(uint32_t a) { return g_flash[a & (IOS_T18_FLASH_SIZE - 1)]; }
void t18_flash_prog(uint32_t a, uint8_t b) {
    a &= IOS_T18_FLASH_SIZE - 1;
    fu_before(g_t, g_flash, a, 1);
    g_flash[a] &= b;
    g_written[a / SECTOR] = 1;
}
void t18_flash_erase(uint32_t a, uint32_t size) {
    a &= IOS_T18_FLASH_SIZE - 1;
    if (a + size > IOS_T18_FLASH_SIZE) size = IOS_T18_FLASH_SIZE - a;
    fu_before(g_t, g_flash, a, size);
    memset(g_flash + a, 0xFF, size);
    for (uint32_t s = a / SECTOR; s < (a + size + SECTOR - 1) / SECTOR; s++) g_written[s] = 1;
}

static uint32_t rd32(const uint8_t *p) { uint32_t v; memcpy(&v, p, 4); return v; }
static void wr32(uint8_t *p, uint32_t v) { memcpy(p, &v, 4); }

bool ios_t18_is_firmware(const uint8_t *rom, uint32_t len) {
    return rom && len == IOS_T18_FLASH_SIZE && rom[0] == 'S' && rom[1] == 'P' && rom[2] == 'I' && rom[3] == 'I'
        && rd32(rom + 4) == 0x2000000Cu;
}

/* The game's Param block in SRAM (call flags, Gotchi Points). Same search as
 * Paramix Studio's t18Param: the literal pool of DispYobidashiIconInit holds
 * it right before the address of that function's debug text. */
static uint32_t find_param(const uint8_t *fw, uint32_t len) {
    static const char pat[] = "DispYobidashiIconInit() pYobi";
    const uint32_t n = sizeof pat - 1;
    uint32_t s = 0; bool found = false;
    for (uint32_t i = 0; i + n <= len; i++) {
        if (fw[i] == (uint8_t)pat[0] && memcmp(fw + i, pat, n) == 0) { s = i; found = true; break; }
    }
    if (!found) return 0;
    while (s > 0 && fw[s - 1] != 0) s--;
    uint32_t addr = 0x20000000u + s;
    for (uint32_t p = 4; p + 4 <= len; p++) {
        if (rd32(fw + p) == addr) {
            uint32_t v = rd32(fw + p - 4);
            return (v >= 0xF800C000u && v <= 0xF800F000u) ? v : 0;
        }
    }
    return 0;
}

/* ---- the game's picture routine done natively (upstream's T18_HLE_FILL) ----
 * The game copies the routine into SRAM as it runs; t18_hle_find looks for it
 * there and t18_hle_pc says where it is (1 = not found). A firmware it doesn't
 * know runs its own code, as before. With T18_HLE_KEYFAST the first pictures
 * after a button cost almost no game time, so the menus answer at once. */
#define FILL_NONE 1u
#define FILL_LOOK_US 1000000u          /* game time between looks at first... */
#define FILL_LOOK_MAX_US 32000000u     /* ...doubling up to this */
int t18_hle_find(void);

/* ios_t18_attention, ios_t18_run_calls */
static int s_calls = -1;        /* the call flags (bits 0-3) and CALL_SICK as last known, -1 = never seen */
static int s_calls_seen = -1;   /* the last look, waiting for a second one */
static bool s_egg;              /* it hasn't hatched, as last known */
static bool s_touched;          /* ios_t18_touched */
static uint32_t s_fill_wait, s_fill_gap;
/* The core's own note of where a picture was interrupted belongs to the
 * session being replaced: t18_hle_find clears it when it finds the routine. */
static void fill_forget(void) {
    t18_hle_pc = FILL_NONE;
    s_fill_wait = 0;
    s_fill_gap = FILL_LOOK_US;
}
static void fill_look(uint32_t us) {
    if (t18_hle_pc != FILL_NONE) return;
    if (s_fill_wait > us) { s_fill_wait -= us; return; }
    if (!tg18_power(g_t)) return;
    if (t18_hle_find()) { s_fill_gap = FILL_LOOK_US; return; }
    s_fill_wait = s_fill_gap;
    if (s_fill_gap < FILL_LOOK_MAX_US) s_fill_gap *= 2;
}

/* The English fan patches of four Meets got two words of the profile wrong:
 * the ending after a Tama's name (っち, or CHI) should be TCHI, but the game
 * leaves room for two letters there; and the word after the owner's name (the
 * Japanese "'s") is now the last P of "APP", so SALVI reads SALVIP. Put right
 * in the running copy only: the imported firmware file never changes.
 * - owner: the pointers to that word move to the empty space behind the P.
 *   The Sweets patch already shows nothing there.
 * - ending: TCHI goes into the empty bytes in front of the old ending, four
 *   pointers move to it, and those places copy 9 bytes, not 5. The longest
 *   name (6 letters) then takes 21 bytes. All their buffers hold 24 or more
 *   but one (20): it starts 4 bytes earlier, where nothing else is kept. The
 *   fifth pointer fills what is sent to another toy, which has no room for
 *   more, so it stays.
 * Nothing changes unless every byte is as those patches have it. */
typedef struct { uint32_t at; uint16_t was, now; } Edit;
static bool apply_edits(const Edit *e, int n) {
    for (int i = 0; i < n; i++)
        if ((g_flash[e[i].at] | g_flash[e[i].at + 1] << 8) != e[i].was) return false;
    for (int i = 0; i < n; i++) {
        g_flash[e[i].at] = (uint8_t)e[i].now;
        g_flash[e[i].at + 1] = (uint8_t)(e[i].now >> 8);
    }
    return true;
}
static void fix_english_patch(void) {
    enum { ENDINGS = 4, OWNERS = 4 };
    static const struct {
        uint32_t ending, ending_ptr[ENDINGS], owner, owner_ptr[OWNERS];
    } SPOTS[] = {
        /* Sanrio v056, Pastel v055, Fantasy v047, Sweets v062 */
        { 0x1B61A4, { 0x138E84, 0x13BCDC, 0x15B09C, 0x15B138 }, 0x1D2F6C, { 0x15B428, 0x15B81C, 0x15BB1C, 0x15F7D8 } },
        { 0x1BD004, { 0x1464C8, 0x149318, 0x168984, 0x168A20 }, 0x1D7EC0, { 0x168D10, 0x169104, 0x169404, 0x16D0F0 } },
        { 0x1BAB14, { 0x13F2C8, 0x142118, 0x161C0C, 0x161CA8 }, 0x1D7304, { 0x161F98, 0x16238C, 0x16268C, 0x1663D4 } },
        { 0x1BA4D8, { 0x13CE94, 0x13FDC8, 0x15FA50, 0x15FAEC }, 0, { 0 } },
    };
    /* From each ending pointer back to its "copy 5 bytes" (the second place has two). */
    static const struct { uint8_t ptr; uint16_t back; } COPY[] = { { 0, 0x148 }, { 1, 0x246 }, { 1, 0x22C }, { 2, 0x40 }, { 3, 0x3A } };
    /* The short buffer, from the second pointer: where the code names its address. */
    static const struct { int16_t from; uint16_t was, now; } MOVE[] = {
        { -0x388, 0xA80D, 0xA80C }, { -0x37C, 0xA80D, 0xA80C }, { -0x374, 0x242E, 0x242A }, { -0x36C, 0x2622, 0x261E },
        { -0x2F4, 0xA90D, 0xA90C }, { -0x2E4, 0xAB0D, 0xAB0C }, { -0x254, 0xA80D, 0xA80C }, { -0x24C, 0xAB0D, 0xAB0C },
        { -0x23A, 0xA80D, 0xA80C }, { -0x232, 0xAB0D, 0xAB0C }, { 0x3A, 0xAB0D, 0xAB0C }, { 0x7A, 0xAB0D, 0xAB0C },
    };
    static const uint8_t EMPTY[12] = { 0 };
    static const uint8_t KANA[8] = { 4, 52, 4, 17 }, CHI[8] = { 4, 226, 4, 231, 4, 232 };
    static const uint8_t TCHI[8] = { 4, 243, 4, 226, 4, 231, 4, 232 };
    static const uint8_t APP[8] = { 4, 224, 4, 239, 4, 239, 0, 0 };
    for (size_t k = 0; k < sizeof SPOTS / sizeof *SPOTS; k++) {
        const uint32_t end = SPOTS[k].ending, own = SPOTS[k].owner;
        const uint8_t *p = g_flash + end;
        if ((memcmp(p, KANA, 8) && memcmp(p, CHI, 8)) || memcmp(p - 12, EMPTY, 12)) continue;
        Edit e[ENDINGS + 5 + 12];
        int n = 0;
        for (int i = 0; i < ENDINGS; i++) {
            uint32_t at = SPOTS[k].ending_ptr[i];
            if (rd32(g_flash + at) != 0x20000000u + end) return;
            e[n++] = (Edit){ at, (uint16_t)end, (uint16_t)(end - 10) };
        }
        for (int i = 0; i < 5; i++) e[n++] = (Edit){ SPOTS[k].ending_ptr[COPY[i].ptr] - COPY[i].back, 0x2205, 0x2209 };
        for (int i = 0; i < 12; i++) e[n++] = (Edit){ SPOTS[k].ending_ptr[1] + (uint32_t)(int32_t)MOVE[i].from, MOVE[i].was, MOVE[i].now };
        if (apply_edits(e, n)) memcpy(g_flash + end - 10, TCHI, 8);
        if (!own || memcmp(g_flash + own - 4, APP, 8)) return;
        for (int i = 0; i < OWNERS; i++) {
            if (rd32(g_flash + SPOTS[k].owner_ptr[i]) != 0x20000000u + own) return;
            e[i] = (Edit){ SPOTS[k].owner_ptr[i], (uint16_t)own, (uint16_t)(own + 2) };
        }
        apply_edits(e, OWNERS);
        return;
    }
}

void ios_t18__mm_reset(void);   /* ios_t18_marry.c */
bool ios_t18_start(const uint8_t *rom, uint32_t len) {
    if (!ios_t18_is_firmware(rom, len)) return false;
    ios_t18_stop();
    g_flash = malloc(IOS_T18_FLASH_SIZE);
    t18_sram = calloc(1, T18_SRAM_SIZE);
    g_t = calloc(1, tg18_struct_size());
    if (!g_flash || !t18_sram || !g_t) { ios_t18_stop(); return false; }
    s_live = s_capture = false;
    s_calls = s_calls_seen = -1;
    s_egg = false;
    s_touched = false;
    ios_t18_link_enable(false);
    s_ble_on = false; s_bh = s_bt = 0;
    memcpy(g_flash, rom, IOS_T18_FLASH_SIZE);
    fix_english_patch();
    memset(g_written, 0, sizeof g_written);
    for (int i = 0; i < 128; i++) t18_fblk[i] = g_flash + ((uint32_t)i << 16);
    tg18_init(g_t, g_flash, IOS_T18_FLASH_SIZE);
    tg18_set_param_addr(g_t, find_param(g_flash, IOS_T18_FLASH_SIZE));
    g_boost = 1;
    fill_forget();
    return true;
}

void ios_t18_stop(void) {
    fu_end();
    ios_t18__mm_reset();
    free(g_t); g_t = NULL;
    free(t18_sram); t18_sram = NULL;
    free(g_flash); g_flash = NULL;
    for (int i = 0; i < 128; i++) t18_fblk[i] = NULL;
}

bool ios_t18_running(void) { return g_t != NULL; }
tg18_t *ios_t18__core(void) { return g_t; }   /* for ios_t18_marry.c */

/* ---- infrared link to another Meets/On (Connect: Nearby / Game Center) ----
 * Built with upstream's T18_LINK switch: the core's UART (the toy's IrDA
 * port) sends every byte through tg18_link_ir_out and takes incoming ones
 * from tg18_link_ir_in at line rate, the same hooks Paramix's Paradise uses
 * for a visit between two devices. Here they are two rings the stepping
 * thread fills and drains once a frame (ios_t18_link_give / _take). */
#define IRQ_SIZE 4096u
static uint8_t s_ir_in[IRQ_SIZE], s_ir_out[IRQ_SIZE];
static uint32_t s_in_h, s_in_t, s_out_h, s_out_t;
static bool s_link_on;
static uint32_t s_given[3];   /* s_in_t after the last three gives, newest first */
void tg18_link_ir_out(uint8_t b) {
    if (!s_link_on || s_out_t - s_out_h >= IRQ_SIZE) return;   /* nobody listening: the light goes nowhere */
    s_ir_out[s_out_t++ & (IRQ_SIZE - 1)] = b;
}
int tg18_link_ir_avail(void) { return s_in_h != s_in_t; }
int tg18_link_ir_in(uint8_t *b) {
    if (s_in_h == s_in_t) return 0;
    *b = s_ir_in[s_in_h++ & (IRQ_SIZE - 1)];
    return 1;
}
/* T18_LINK_IRSEQ: bytes still unread three gives (frames) later mean this side
 * has fallen behind the other; the core then takes them without the line's
 * pause between bytes, until it has caught up. */
int tg18_link_ir_late(void) { return (int32_t)(s_given[2] - s_in_h) > 0; }
/* The Bluetooth module's side of a phone app (MyMeets-style marriages): the
 * core hands each notification for the phone to tg18_link_out; the phone's
 * writes go in with tg18_ble_from_phone. Notifications wait in a small queue
 * for ios_t18_ble_take. Only while a phone is "connected"; otherwise they go
 * nowhere, as with no phone near the real toy. */
#define BLEQ 256
static uint8_t s_bleq[BLEQ][60];   /* a notification is up to 60 bytes (was cut at 24) */
static uint8_t s_blen[BLEQ];
static uint32_t s_bh, s_bt;
static bool s_ble_on;
void tg18_link_out(const uint8_t *d, int n) {
    if (!s_ble_on || n <= 0 || s_bt - s_bh >= BLEQ) return;
    if (n > 60) n = 60;
    memcpy(s_bleq[s_bt % BLEQ], d, (size_t)n);
    s_blen[s_bt % BLEQ] = (uint8_t)n;
    s_bt++;
}
void ios_t18_ble_connect(bool on) {
    if (on) s_touched = true;
    s_ble_on = on;
    s_bh = s_bt = 0;
    if (g_t) tg18_ble_connect(g_t, on);
}
bool ios_t18_ble_ready(void) { return g_t && s_ble_on && tg18_ble_ready(g_t); }
bool ios_t18_ble_write(const uint8_t *d, uint32_t n) {
    if (!g_t || !s_ble_on || !d || n == 0 || n > 60) return false;
    return tg18_ble_from_phone(g_t, d, (int)n) != 0;
}
uint32_t ios_t18_ble_take(uint8_t *out, uint32_t max) {
    if (s_bh == s_bt) return 0;
    uint32_t n = s_blen[s_bh % BLEQ];
    if (n > max) n = max;
    memcpy(out, s_bleq[s_bh % BLEQ], n);
    s_bh++;
    return n;
}

void ios_t18_link_enable(bool on) {
    if (on) s_touched = true;
    s_link_on = on;
    s_in_h = s_in_t = s_out_h = s_out_t = 0;
    memset(s_given, 0, sizeof s_given);
}
void ios_t18_link_give(const uint8_t *bytes, uint32_t n) {
    if (!s_link_on || !bytes) return;
    for (uint32_t i = 0; i < n && s_in_t - s_in_h < IRQ_SIZE; i++) s_ir_in[s_in_t++ & (IRQ_SIZE - 1)] = bytes[i];
    s_given[2] = s_given[1];
    s_given[1] = s_given[0];
    s_given[0] = s_in_t;
}
uint32_t ios_t18_link_take(uint8_t *out, uint32_t max) {
    uint32_t n = 0;
    while (n < max && s_out_h != s_out_t) out[n++] = s_ir_out[s_out_h++ & (IRQ_SIZE - 1)];
    return n;
}

/* ---- sound: the buzzer's pitch sampled every millisecond of emulated time,
 * rendered as a square wave into a ring the audio thread pulls from (same
 * scheme as the T7 port's t7_snd_pull). Menu beeps last ~32 ms and melody
 * notes ~40 ms, too short for a once-per-frame poll to follow cleanly. ---- */
#define RING 16384u
static int16_t s_ring[RING];
static volatile uint32_t s_w, s_r;   /* writer: stepping thread; reader: audio thread */
static int32_t s_last;
/* Audio thread: whether it waits for enough samples, and for how many samples
 * in a row the toy has been silent. */
static bool s_filling = true;
static uint32_t s_silent;
static bool s_live, s_capture;
static uint32_t s_rate = 48000, s_frac_us;   /* samples owed, in sample-microseconds */
static double s_phase;
static uint32_t s_last_hz, s_quiet_ms;
static uint32_t s_speed = 1;   /* game time per real time (fast-forward) */
#define AMP 26000

/* How much an edge of the square bends the sample `t` (in turns) after or
 * before it: a PolyBLEP. Plain samples of a square can only change on a sample,
 * so the edges jitter, heard as a faint rough sound under the note that isn't in
 * tune with it. */
static double edge(double t, double turn) {
    if (t < turn) { t /= turn; return t + t - t * t - 1; }
    if (t > 1 - turn) { t = (t - 1) / turn; return t * t + t + t + 1; }
    return 0;
}

static void snd_render(uint32_t hz, uint32_t us) {
    s_frac_us += us * s_rate / s_speed;
    uint32_t n = s_frac_us / 1000000u; s_frac_us %= 1000000u;
    uint32_t w = s_w;
    double turn = (double)hz / s_rate;
    for (uint32_t i = 0; i < n; i++) {
        int16_t v = 0;
        if (hz) {
            double level = s_phase < 0.5 ? 1 : -1;
            if (turn < 0.25) level += edge(s_phase, turn) - edge(s_phase < 0.5 ? s_phase + 0.5 : s_phase - 0.5, turn);
            v = (int16_t)(level * AMP);
            s_phase += turn;
            if (s_phase >= 1.0) s_phase -= 1.0;
        }
        s_ring[w & (RING - 1)] = v; w++;
    }
    __atomic_store_n(&s_w, w, __ATOMIC_RELEASE);
}

void ios_t18_sound_live(bool on, uint32_t sample_rate) {
    s_live = on; s_capture = on;
    if (sample_rate) s_rate = sample_rate;
    s_filling = true; s_silent = 0;
    s_frac_us = 0; s_phase = 0; s_last_hz = 0; s_quiet_ms = 1000; s_speed = 1;
}
void ios_t18_sound_capture(bool on) { s_capture = on && s_live; }
void ios_t18_sound_speed(uint32_t k) { s_speed = k < 1 ? 1 : (k > 8 ? 8 : k); }

/* The ring holds samples at the phone's own rate, handed over as they are.
 * `target` is how many to keep waiting between the emulator and the speaker.
 * Until Dec 2026 a short ring was made up for by playing 4-8% slower, which
 * bent the pitch of a note. Now the wait is only put right while the toy is
 * silent, so a tune always keeps its pitch (the same as ios_mix_sound_pull). */
uint32_t ios_t18_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE), have = w - s_r, frame = s_rate / 60;
    if (target < n + 2 * frame) target = n + 2 * frame; /* or a big chunk runs dry every time */
    if (target > RING / 2) target = RING / 2;
    if (have > RING * 3 / 4) { s_r = w - target; have = target; }
    if (s_silent > s_rate / 10) {
        /* too far behind: skip silence, never into the next note */
        while (have > target + frame && s_ring[s_r & (RING - 1)] == 0) { s_r++; have--; }
        if (have < target / 2) s_filling = true;
    }
    if (s_filling && have >= target) s_filling = false;
    uint32_t real = 0;
    for (uint32_t i = 0; i < n; i++) {
        if (!s_filling && have) {
            s_last = s_ring[s_r++ & (RING - 1)];
            have--; real++;
        } else {
            s_filling = true;
            s_last = (s_last * 255) / 256;
        }
        out[i] = (int16_t)s_last;
        s_silent = s_last ? 0 : s_silent + 1;
    }
    return real;
}
void ios_t18_sound_skip_to(uint32_t keep) {
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE);
    if (w - s_r > keep) s_r = w - keep;
}
bool ios_t18_sound_busy(void) { return s_live && s_quiet_ms < 200; }

void ios_t18_run_us(uint32_t us) {
    if (!g_t) return;
    fill_look(us);
    /* A marriage in progress (ios_t18_marry.c) talks to the toy a millisecond at a time, as MyMeets does */
    if (ios_t18_mm_active()) {
        while (us && g_t) {
            uint32_t step = us < 1000 ? us : 1000;
            tg18_run_us(g_t, step);
            us -= step;
            uint32_t hz = tg18_tone_hz(g_t);
            if (hz < 20 || hz > 20000) hz = 0;
            if (hz) s_quiet_ms = 0; else if (s_quiet_ms < 100000) s_quiet_ms++;
            if (s_live && s_capture) snd_render(hz, step);
            ios_t18_mm_run_ms();
        }
        return;
    }
    /* Not live, or the audio engine is asleep (the Tama is quiet nearly all
     * the time): one go, and just note whether a tone is playing so the
     * engine can wake. 1 ms slices only while samples are being made. */
    if (!s_live || !s_capture) {
        tg18_run_us(g_t, us);
        if (s_live) {
            uint32_t hz = tg18_tone_hz(g_t);
            if (hz >= 20 && hz <= 20000) s_quiet_ms = 0;
            else if (s_quiet_ms < 100000) s_quiet_ms += us / 1000;
        }
        return;
    }
    while (us) {
        uint32_t step = us < 1000 ? us : 1000;
        tg18_run_us(g_t, step);
        us -= step;
        uint32_t hz = tg18_tone_hz(g_t);
        if (hz < 20 || hz > 20000) hz = 0;
        if (hz) s_quiet_ms = 0; else if (s_quiet_ms < 100000) s_quiet_ms++;
        s_last_hz = hz;
        if (s_capture) snd_render(hz, step);
    }
}
void ios_t18_set_buttons(int mask) {
    if (!g_t) return;
    if ((mask & 3) || ((mask & 4) && tg18_power(g_t))) s_touched = true;
    tg18_set_buttons(g_t, mask & 7);
}
bool ios_t18_touched(void) { return s_touched; }
void ios_t18__touch(void) { s_touched = true; }   /* for ios_t18_marry.c */

uint32_t ios_t18_get_frame(uint16_t *out) {
    if (!g_t) return 0;
    if (out) memcpy(out, tg18_picture(g_t), IOS_T18_LCD_WIDTH * IOS_T18_LCD_HEIGHT * 2);
    return (uint32_t)tg18_picture_count(g_t);
}
int ios_t18_backlight(void) { return g_t ? tg18_backlight(g_t) : 0; }

/* The last picture as 8-bit RGBX (alpha byte 255), dimmed by the screen
 * light like the real panel: off (0) is black, full light is ~127. Done
 * here rather than in Swift: a per-pixel loop is many times slower in the
 * unoptimized Debug builds Xcode installs (the 2026-11-15 CPU finding). */
uint32_t ios_t18_get_frame_rgba(uint8_t *out) {
    if (!g_t) return 0;
    const uint16_t *px = tg18_picture(g_t);
    int bl = tg18_backlight(g_t);
    /* 256 = full; below the game's full level the screen dims, never below a quarter */
    uint32_t scale = bl <= 0 ? 0 : bl >= 127 ? 256 : 64 + (uint32_t)bl * 192 / 127;
    for (uint32_t i = 0; i < IOS_T18_LCD_WIDTH * IOS_T18_LCD_HEIGHT; i++) {
        uint32_t v = px[i];
        uint32_t r = ((v >> 11) & 0x1F) * 255 / 31, g = ((v >> 5) & 0x3F) * 255 / 63, b = (v & 0x1F) * 255 / 31;
        out[i * 4] = (uint8_t)(r * scale >> 8);
        out[i * 4 + 1] = (uint8_t)(g * scale >> 8);
        out[i * 4 + 2] = (uint8_t)(b * scale >> 8);
        out[i * 4 + 3] = 255;
    }
    return (uint32_t)tg18_picture_count(g_t);
}
uint32_t ios_t18_tone_hz(void) { return g_t ? tg18_tone_hz(g_t) : 0; }
/* Calls. The game keeps its data in SRAM only while it is switched on: for a
 * moment after each once-a-minute wake the call flags still read 0, though the
 * Tama is calling. So they count only once the game has loaded its data and
 * two looks agree; until then the last known ones stand, or after a start the
 * ones in its flash save. An egg has no data in SRAM at all. */
#define CALL_LOOK_US 100000u
#define PARAM_CALLS 0x0C
#define PARAM_FLAGS 0x16        /* bit 0: sick. It lights the attention icon, none of the calls */
#define PARAM_STAGE 0x52        /* 0 = egg */
#define CALL_EGG 0x10
#define CALL_SICK 0x20
static bool dl_sram_live(void);
static uint8_t param_saved(uint32_t off);
static int calls_look(void) {
    if (!g_t) return -1;
    if (s_calls < 0 && param_saved(PARAM_STAGE) != 0xFF) {
        s_calls = (param_saved(PARAM_CALLS) & 0x0F) | ((param_saved(PARAM_FLAGS) & 1) ? CALL_SICK : 0);
        s_egg = param_saved(PARAM_STAGE) == 0;
    }
    int now = -1;
    if (tg18_power(g_t) && dl_sram_live()) {
        int w = tg18_param_get16(g_t, PARAM_CALLS), st = tg18_param_get16(g_t, PARAM_STAGE);
        int fl = tg18_param_get16(g_t, PARAM_FLAGS);
        if (w >= 0 && st >= 0 && fl >= 0) now = (w & 0x0F) | ((st & 0xFF) ? 0 : CALL_EGG) | ((fl & 1) ? CALL_SICK : 0);
    }
    /* an egg can hatch, but nothing untouched turns back into one */
    if (now >= 0 && now == s_calls_seen) { s_calls = now & ~CALL_EGG; s_egg = s_egg && (now & CALL_EGG); }
    s_calls_seen = now;
    return s_calls;
}
bool ios_t18_attention(void) {
    if (!g_t) return false;
    int c = calls_look();
    return c >= 0 ? c != 0 : tg18_attention(g_t);
}

bool ios_t18_run_calls(uint32_t us) {
    bool called = false;
    if (s_calls < 0) calls_look();
    while (us) {
        uint32_t n = us < CALL_LOOK_US ? us : CALL_LOOK_US;
        ios_t18_run_us(n);
        us -= n;
        int before = s_calls;
        bool egg = s_egg;
        int now = calls_look();
        /* a new reason to call, also while it already calls for another one,
         * just got sick, or a newborn: it needs something right away */
        if (before >= 0 && ((now & ~before) || (egg && !s_egg))) called = true;
    }
    return called;
}

int ios_t18_stage(void) {
    if (!g_t || !tg18_power(g_t) || !dl_sram_live()) return 0;
    int w = tg18_param_get16(g_t, PARAM_STAGE);
    return w < 0 || (w & 0xFF) > 8 ? 0 : w & 0xFF;
}

double ios_t18_next_call(double from_secs, double max_secs, double enough_secs, double budget_secs, bool (*stop)(void *), void *ctx, double *looked, double *grew) {
    struct timespec t0, t;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    double call = -1;
    long steps = (long)(max_secs * 2), done = 0;
    int stage = 0, seen = 0;
    double grown = -1;
    while (g_t && done < steps && (call < 0 || (grown < 0 && done / 2.0 < enough_secs))) {
        if (ios_t18_run_calls(500000) && call < 0 && done / 2.0 >= from_secs) call = done / 2.0;
        int now = ios_t18_stage();
        if (now && now == seen) { /* two looks agree */
            if (stage && now > stage && grown < 0 && done / 2.0 >= from_secs) grown = done / 2.0;
            stage = now;
        }
        if (now) seen = now;
        done++;
        if (done % 8 == 0) {
            clock_gettime(CLOCK_MONOTONIC, &t);
            if ((double)(t.tv_sec - t0.tv_sec) + (t.tv_nsec - t0.tv_nsec) / 1e9 >= budget_secs || (stop && stop(ctx))) break;
        }
    }
    if (looked) *looked = done / 2.0;
    if (grew) *grew = grown;
    return call;
}
bool ios_t18_power(void) { return g_t && tg18_power(g_t); }

/* Keep-awake: the core holds the game's home-screen idle counter low, as if
 * a button had been pressed a few seconds ago, so the toy never dims and
 * switches its screen off (upstream's tg18_set_keep_awake, which the Android
 * T18Emu uses the same way). Needs the idle counter, found in the firmware
 * at start (ios_t18_can_keep_awake). */
void ios_t18_set_keep_awake(bool on) { if (g_t) tg18_set_keep_awake(g_t, on); }
bool ios_t18_can_keep_awake(void) { return g_t && tg18_idle_addr(g_t) != 0; }

void ios_t18_set_clock_mult(int k) {
    if (!g_t) return;
    if (k > 1) s_touched = true;
    tg18_set_clock_mult(g_t, k);   /* clamps to 1-600; no-op if unchanged */
}

void ios_t18_set_cpu_boost(int k) {
    if (!g_t) return;
    if (k < 1) k = 1;
    if (k > 4) k = 4;   /* 4x = the chip's top speed; more changes nothing (measured) */
    if (k == g_boost) return;
    g_boost = k;
    tg18_set_cpu_boost(g_t, k);
}

/* For a still picture of a saved Tama (paused page, widget). The finished
 * picture is not part of the session, so right after a load there is none.
 * Runs this (throwaway) core until the game draws one: wakes a toy that is
 * asleep with a short C, then up to 2 s of game time. Never call it on a
 * core whose state will be saved afterwards. */
bool ios_t18_draw_for_peek(void) {
    if (!g_t) return false;
    uint32_t seq0 = (uint32_t)tg18_picture_count(g_t);
    tg18_set_keep_awake(g_t, 1);
    if (!tg18_power(g_t)) {
        tg18_set_buttons(g_t, 4);
        tg18_run_us(g_t, 100000);
        tg18_set_buttons(g_t, 0);
    }
    for (int i = 0; i < 40 && (uint32_t)tg18_picture_count(g_t) == seq0; i++) tg18_run_us(g_t, 50000);
    return (uint32_t)tg18_picture_count(g_t) != seq0;
}

void ios_t18_set_time(int y, int mo, int d, int h, int mi, int s) {
    if (!g_t) return;
    s_touched = true;
    tg18_set_time(g_t, y, mo, d, h, mi, s);
}
void ios_t18_get_time(int out6[6]) {
    if (g_t) tg18_get_time(g_t, out6);
    else memset(out6, 0, 6 * sizeof(int));
}

bool ios_t18_set_owner_name(const uint8_t *pairs, uint32_t len) {
    if (!g_t || !pairs || len != 18) return false;
    s_touched = true;
    /* Only where a set-up toy keeps its name: the first letter's leading
     * byte is 4 (Meets), 8 (On) or 0xB0-0xC8 (Some: Hangul in KS X 1001,
     * with A-Z and 0-9 under 0xB0). Anything else means another layout. */
    int first = tg18_param_get16(g_t, 0x7A), page = first & 0xFF;
    if (first < 0 || (page != 4 && page != 8 && (page < 0xB0 || page > 0xC8))) return false;
    for (uint32_t i = 0; i < 18; i += 2)
        if (tg18_param_set16(g_t, 0x7A + i, pairs[i] | (pairs[i + 1] << 8)) != 0) return false;
    return true;
}

int ios_t18_get_points(void) { return g_t ? tg18_param_get16(g_t, 0x20) : -1; }
bool ios_t18_set_points(int value) {
    if (!g_t) return false;
    s_touched = true;
    if (value < 0) value = 0;
    if (value > 65535) value = 65535;
    return tg18_param_set16(g_t, 0x20, value) == 0;
}

/* One byte of the game's Param block, -1 / no-op if unknown. */
static int param_get8(uint32_t off) {
    int w = tg18_param_get16(g_t, off & ~1u);
    return w < 0 ? -1 : (off & 1) ? w >> 8 : w & 0xFF;
}
static void param_set8(uint32_t off, int v) {
    int w = tg18_param_get16(g_t, off & ~1u);
    if (w >= 0) tg18_param_set16(g_t, off & ~1u, (off & 1) ? (w & 0xFF) | v << 8 : (w & 0xFF00) | v);
}

/* Param offsets from Paramix Studio's FULL CARE (T18Emu): hunger +0x05 (0-6)
 * with its timer +0x06, mood +0x11 (30 when small, 100 for an adult), open
 * calls +0x0C (1 hungry, 2 unhappy, 4 poop, 8 ill), stage +0x52. */
bool ios_t18_fill_hearts(void) {
    if (!g_t || !tg18_power(g_t)) return false;
    s_touched = true;
    int stage = param_get8(0x52);
    if (stage < 1 || stage > 8 || (param_get8(0x16) & 0x10)) return false;   /* egg, or gone */
    int mood = stage >= 4 ? 100 : 30;
    if (param_get8(0x05) < 6) param_set8(0x05, 6);
    tg18_param_set16(g_t, 0x06, 0);
    if (param_get8(0x11) < mood) param_set8(0x11, mood);
    param_set8(0x0C, param_get8(0x0C) & ~3);
    return true;
}
/* Care mistakes: +0x14, one more each time a call runs out (from TamaNest). */
int ios_t18_pet_stats(void) {
    if (!g_t || !tg18_power(g_t)) return PET_STATS_UNREADABLE;
    int stage = param_get8(0x52);
    if (stage < 0 || stage > 8) return PET_STATS_UNREADABLE;
    if (stage == 0 || (param_get8(0x16) & 0x10)) return PET_STATS_NO_PET;
    return pet_stats(param_get8(0x05), 6, param_get8(0x11), stage >= 4 ? 100 : 30, param_get8(0x14));
}
double ios_t18_fill_hearts_closed(void) {
    if (!g_t) return -1;
    double ran = 0;
    if (!tg18_power(g_t)) {
        tg18_set_buttons(g_t, 4);
        tg18_run_us(g_t, 100000);
        tg18_set_buttons(g_t, 0);
        ran = 0.1;
        for (int i = 0; i < 40 && !tg18_power(g_t); i++, ran += 0.05) tg18_run_us(g_t, 50000);
    }
    tg18_run_us(g_t, 500000);
    return ios_t18_fill_hearts() ? ran + 0.5 : -1;
}

/* ---- downloads: MyMeets "TAMAGO" records into the game's own save ----
 * What the toy's CONNECTION > DOWNLOAD receives from the phone app, written
 * where the game keeps it. Layout from Paramix Studio's t18ItemAdd (src/emu.js,
 * measured on the device by the Android T18Emu): the save partition is guest
 * flash 0x5E0000; food, item and accessory slots of fixed size; a slot shows
 * only with its record AND its 2-bit counter (Param+0x53, at most 3); the
 * room at 0x0F0000 with its choice byte Param+0x70 (0 = downloaded, 8 =
 * built-in); games and destinations in two 64 KB slots (TRAVEL TO OTHER
 * TOWN). The counters and the room choice live in the Param block, which the
 * game keeps in SRAM while it runs and copies to flash 0x21E000 when it
 * saves: both copies are written, so the running game sees the item at once. */
#define DL_PART 0x5E0000u
#define DL_PARAM 0x21E000u
#define DL_CNT 0x53u
#define DL_ROOM 0x0F0000u
#define DL_ROOMLEN 0x4000u
#define DL_ROOMSEL 0x70u
#define DL_GAMELEN 0x10000u
static const uint32_t DL_GAME[2] = { 0x130000u, 0x140000u };
static const struct { uint32_t base, step; int n, idx0; } DL_AREA[3] = {
    { 0x050000u, 0x800u, 22, 0 },    /* food (meals, snacks) */
    { 0x0A0000u, 0x2000u, 24, 53 },  /* items */
    { 0x060000u, 0x2000u, 16, 37 },  /* accessories */
};
static uint32_t be32(const uint8_t *p) { return (uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3]; }
static uint16_t be16v(const uint8_t *p) { return (uint16_t)(p[0] << 8 | p[1]); }

static int dl_kind(uint32_t z) {
    switch (z) {
    case 0x81010101u: case 0x81010102u: return IOS_T18_DL_FOOD;
    case 0x81042A01u: case 0x81042A03u: return IOS_T18_DL_ITEM;
    case 0x81023400u: case 0x81023500u: return IOS_T18_DL_ACCESSORY;
    case 0x81071F00u: return IOS_T18_DL_ROOM;
    }
    if ((z >> 24) == 0x94) return IOS_T18_DL_TRAVEL;
    if ((z >> 16) == 0x8101) return IOS_T18_DL_FOOD;
    return 0;
}

uint32_t ios_t18_dl_scan(const uint8_t *b, uint32_t n, uint32_t at, uint32_t *start, uint32_t *len, int *kind) {
    for (uint32_t a = at; b && a + 0x60 <= n; a++) {
        if (memcmp(b + a, "TAMAGO", 7) != 0) continue;
        bool travel = b[a + 0x4E] == 0x94;
        if (b[a + 0x4E] != 0x81 && !travel) continue;
        uint32_t l = be32(b + a + 0x48);
        if (l < 0x100 || l > 0x1F000 || a + l > n) continue;
        uint32_t sum = 0;
        for (uint32_t i = a; i < a + l - 2; i++) sum = (sum + b[i]) & 0xFFFF;
        if (sum != be16v(b + a + l - 2)) {
            /* games and destinations: the sum may sit behind the length, or not
             * match at all; their code starts at 0xB0 (as Paramix) */
            if (!travel || l > DL_GAMELEN - 2) continue;
            uint16_t e = be16v(b + a + 0xB0);
            if (e < 0x200 || e >= l) continue;
            if (a + l + 2 <= n) l += 2;
        }
        int k = dl_kind(be32(b + a + 78));
        if (!k) continue;
        *start = a; *len = l; *kind = k;
        return a + l;
    }
    return 0;
}

static bool dl_has_save(void) {
    if (!g_flash) return false;
    const uint8_t *p = g_flash + DL_PART + DL_PARAM;
    for (int i = 0; i < 0x60; i++) if (p[i] != 0xFF && p[i] != 0) return true;
    return false;
}
static void dl_put(uint32_t off, const uint8_t *rec, uint32_t len, uint32_t room) {
    uint32_t a = DL_PART + off;
    memset(g_flash + a, 0xFF, room);
    memcpy(g_flash + a, rec, len);
    for (uint32_t s = a / SECTOR; s <= (a + room - 1) / SECTOR; s++) g_written[s] = 1;
}
/* The game's SRAM copy of Param is live (it has loaded or made its save).
 * Before the first run after a flash-only load it is still empty, and the
 * game will read Param from flash at boot. */
static bool dl_sram_live(void) {
    if (!g_t) return false;
    for (uint32_t o = 0; o < 0x60; o += 2) { int w = tg18_param_get16(g_t, o); if (w > 0) return true; if (w < 0) return false; }
    return false;
}
/* one Param byte, in flash and (while running) in the game's SRAM copy */
static void dl_param_byte(uint32_t off, uint8_t v) {
    uint32_t a = DL_PART + DL_PARAM + off;
    g_flash[a] = v;
    g_written[a / SECTOR] = 1;
    if (dl_sram_live()) {
        uint32_t even = off & ~1u;
        int w = tg18_param_get16(g_t, even);
        if (w >= 0) tg18_param_set16(g_t, even, (off & 1) ? ((w & 0xFF) | (v << 8)) : ((w & 0xFF00) | v));
    }
}
static uint8_t param_saved(uint32_t off) { return g_flash[DL_PART + DL_PARAM + off]; }
static uint8_t dl_param_get(uint32_t off) {
    if (dl_sram_live()) { int w = tg18_param_get16(g_t, off & ~1u); if (w >= 0) return (uint8_t)((off & 1) ? w >> 8 : w); }
    return g_flash[DL_PART + DL_PARAM + off];
}

int ios_t18_dl_add(const uint8_t *rec, uint32_t len, int count) {
    uint32_t st, l; int kind;
    if (!g_flash || !rec || ios_t18_dl_scan(rec, len, 0, &st, &l, &kind) == 0) return IOS_T18_DL_ERR_NOT_ITEM;
    rec += st;
    if (!dl_has_save()) return IOS_T18_DL_ERR_NO_SAVE;
    if (kind == IOS_T18_DL_ROOM) {
        if (l > DL_ROOMLEN) return IOS_T18_DL_ERR_NOT_ITEM;
        dl_put(DL_ROOM, rec, l, DL_ROOMLEN);
        dl_param_byte(DL_ROOMSEL, 0);
        return kind;
    }
    if (kind == IOS_T18_DL_TRAVEL) {
        if (l > DL_GAMELEN) return IOS_T18_DL_ERR_NOT_ITEM;
        int slot = -1;
        uint16_t cat = be16v(rec + 0x5A);
        for (int i = 0; i < 2 && slot < 0; i++) {   /* the same one again: replace it */
            const uint8_t *o = g_flash + DL_PART + DL_GAME[i];
            if (o[0] == 0x54 && be16v(o + 0x5A) == cat) slot = i;
        }
        for (int i = 0; i < 2 && slot < 0; i++) if (g_flash[DL_PART + DL_GAME[i]] == 0xFF) slot = i;
        if (slot < 0) return IOS_T18_DL_ERR_FULL;
        dl_put(DL_GAME[slot], rec, l, DL_GAMELEN);
        return kind;
    }
    int ai = kind == IOS_T18_DL_FOOD ? 0 : kind == IOS_T18_DL_ITEM ? 1 : 2;
    if (l > DL_AREA[ai].step) return IOS_T18_DL_ERR_NOT_ITEM;
    if (count < 1) count = 1;
    if (count > 3) count = 3;
    for (int n = 0; n < DL_AREA[ai].n; n++) {
        uint32_t o = DL_PART + DL_AREA[ai].base + n * DL_AREA[ai].step;
        int idx = DL_AREA[ai].idx0 + n;
        uint8_t cbyte = dl_param_get(DL_CNT + (uint32_t)(idx >> 2));
        int c = (cbyte >> ((idx & 3) * 2)) & 3;
        bool used = g_flash[o] == 0x54 && c > 0;
        if (used) continue;
        dl_put(DL_AREA[ai].base + n * DL_AREA[ai].step, rec, l, DL_AREA[ai].step);
        int sh = (idx & 3) * 2;
        dl_param_byte(DL_CNT + (uint32_t)(idx >> 2), (uint8_t)((cbyte & ~(3 << sh)) | (count << sh)));
        return kind;
    }
    return IOS_T18_DL_ERR_FULL;
}

int ios_t18_dl_slot_count(int kind) {
    switch (kind) {
    case IOS_T18_DL_FOOD: return DL_AREA[0].n;
    case IOS_T18_DL_ITEM: return DL_AREA[1].n;
    case IOS_T18_DL_ACCESSORY: return DL_AREA[2].n;
    case IOS_T18_DL_ROOM: return 1;
    case IOS_T18_DL_TRAVEL: return 2;
    }
    return 0;
}
/* where slot n of a kind lives (offset in the save partition, size); false for none */
static bool dl_slot_at(int kind, int n, uint32_t *off, uint32_t *size, int *idx) {
    if (n < 0 || n >= ios_t18_dl_slot_count(kind)) return false;
    *idx = -1;
    switch (kind) {
    case IOS_T18_DL_ROOM: *off = DL_ROOM; *size = DL_ROOMLEN; return true;
    case IOS_T18_DL_TRAVEL: *off = DL_GAME[n]; *size = DL_GAMELEN; return true;
    default: {
        int ai = kind - 1;
        *off = DL_AREA[ai].base + (uint32_t)n * DL_AREA[ai].step; *size = DL_AREA[ai].step; *idx = DL_AREA[ai].idx0 + n;
        return true;
    }
    }
}
/* The toy's character codes: page 4 (the Japanese Meets set, the same table as
 * the Meets English ROM tools) and page 8 (the English On set: A-Z, digits,
 * space, star). As UTF-8. */
static const char *const DL_JP[256] = {
    0, /* 0 */
    "\xe3\x81\x82", /* 1 */
    "\xe3\x81\x84", /* 2 */
    "\xe3\x81\x86", /* 3 */
    "\xe3\x81\x88", /* 4 */
    "\xe3\x81\x8a", /* 5 */
    "\xe3\x81\x8b", /* 6 */
    "\xe3\x81\x8d", /* 7 */
    "\xe3\x81\x8f", /* 8 */
    "\xe3\x81\x91", /* 9 */
    "\xe3\x81\x93", /* 10 */
    "\xe3\x81\x95", /* 11 */
    "\xe3\x81\x97", /* 12 */
    "\xe3\x81\x99", /* 13 */
    "\xe3\x81\x9b", /* 14 */
    "\xe3\x81\x9d", /* 15 */
    "\xe3\x81\x9f", /* 16 */
    "\xe3\x81\xa1", /* 17 */
    "\xe3\x81\xa4", /* 18 */
    "\xe3\x81\xa6", /* 19 */
    "\xe3\x81\xa8", /* 20 */
    "\xe3\x81\xaa", /* 21 */
    "\xe3\x81\xab", /* 22 */
    "\xe3\x81\xac", /* 23 */
    "\xe3\x81\xad", /* 24 */
    "\xe3\x81\xae", /* 25 */
    "\xe3\x81\xaf", /* 26 */
    "\xe3\x81\xb2", /* 27 */
    "\xe3\x81\xb5", /* 28 */
    "\xe3\x81\xb8", /* 29 */
    "\xe3\x81\xbb", /* 30 */
    "\xe3\x81\xbe", /* 31 */
    "\xe3\x81\xbf", /* 32 */
    "\xe3\x82\x80", /* 33 */
    "\xe3\x82\x81", /* 34 */
    "\xe3\x82\x82", /* 35 */
    "\xe3\x82\x84", /* 36 */
    "\xe3\x82\x86", /* 37 */
    "\xe3\x82\x88", /* 38 */
    "\xe3\x82\x89", /* 39 */
    "\xe3\x82\x8a", /* 40 */
    "\xe3\x82\x8b", /* 41 */
    "\xe3\x82\x8c", /* 42 */
    "\xe3\x82\x8d", /* 43 */
    "\xe3\x82\x8f", /* 44 */
    "\xe3\x82\x92", /* 45 */
    "\xe3\x82\x93", /* 46 */
    "\xe3\x81\x81", /* 47 */
    "\xe3\x81\x83", /* 48 */
    "\xe3\x81\x85", /* 49 */
    "\xe3\x81\x87", /* 50 */
    "\xe3\x81\x89", /* 51 */
    "\xe3\x81\xa3", /* 52 */
    "\xe3\x82\x83", /* 53 */
    "\xe3\x82\x85", /* 54 */
    "\xe3\x82\x87", /* 55 */
    "\xe3\x81\x8c", /* 56 */
    "\xe3\x81\x8e", /* 57 */
    "\xe3\x81\x90", /* 58 */
    "\xe3\x81\x92", /* 59 */
    "\xe3\x81\x94", /* 60 */
    "\xe3\x81\x96", /* 61 */
    "\xe3\x81\x98", /* 62 */
    "\xe3\x81\x9a", /* 63 */
    "\xe3\x81\x9c", /* 64 */
    "\xe3\x81\x9e", /* 65 */
    "\xe3\x81\xa0", /* 66 */
    "\xe3\x81\xa2", /* 67 */
    "\xe3\x81\xa5", /* 68 */
    "\xe3\x81\xa7", /* 69 */
    "\xe3\x81\xa9", /* 70 */
    "\xe3\x81\xb0", /* 71 */
    "\xe3\x81\xb3", /* 72 */
    "\xe3\x81\xb6", /* 73 */
    "\xe3\x81\xb9", /* 74 */
    "\xe3\x81\xbc", /* 75 */
    "\xe3\x81\xb1", /* 76 */
    "\xe3\x81\xb4", /* 77 */
    "\xe3\x81\xb7", /* 78 */
    "\xe3\x81\xba", /* 79 */
    "\xe3\x81\xbd", /* 80 */
    "\xe3\x83\xbc", /* 81 */
    "\xe3\x80\x9c", /* 82 */
    "\xe2\x80\xa6", /* 83 */
    "\xe3\x80\x81", /* 84 */
    "\xe3\x80\x82", /* 85 */
    "\xef\xbc\x88", /* 86 */
    "\xef\xbc\x89", /* 87 */
    "\xe3\x80\x8c", /* 88 */
    "\xe3\x80\x8d", /* 89 */
    "\x2e", /* 90 */
    "\xe3\x83\xbb", /* 91 */
    "\x21", /* 92 */
    "\x3f", /* 93 */
    "\x26", /* 94 */
    "\xe2\x97\x8b", /* 95 */
    "\xe2\x9c\x95", /* 96 */
    "\xe2\x99\xa5", /* 97 */
    "\xe2\x98\x80", /* 98 */
    "\xe2\x98\x85", /* 99 */
    "\x40", /* 100 */
    "\xe2\x99\xaa", /* 101 */
    0, /* 102 */
    "\xe2\xa4\xb4", /* 103 */
    "\xe2\xa4\xb5", /* 104 */
    "\xe2\x86\x92", /* 105 */
    "\xe2\x86\x90", /* 106 */
    "\x24", /* 107 */
    "\x20", /* 108 */
    "\x30", /* 109 */
    "\x31", /* 110 */
    "\x32", /* 111 */
    "\x33", /* 112 */
    "\x34", /* 113 */
    "\x35", /* 114 */
    "\x36", /* 115 */
    "\x37", /* 116 */
    "\x38", /* 117 */
    "\x39", /* 118 */
    "\xe3\x82\xa2", /* 119 */
    "\xe3\x82\xa4", /* 120 */
    "\xe3\x82\xa6", /* 121 */
    "\xe3\x82\xa8", /* 122 */
    "\xe3\x82\xaa", /* 123 */
    "\xe3\x82\xab", /* 124 */
    "\xe3\x82\xad", /* 125 */
    "\xe3\x82\xaf", /* 126 */
    "\xe3\x82\xb1", /* 127 */
    "\xe3\x82\xb3", /* 128 */
    "\xe3\x82\xb5", /* 129 */
    "\xe3\x82\xb7", /* 130 */
    "\xe3\x82\xb9", /* 131 */
    "\xe3\x82\xbb", /* 132 */
    "\xe3\x82\xbd", /* 133 */
    "\xe3\x82\xbf", /* 134 */
    "\xe3\x83\x81", /* 135 */
    "\xe3\x83\x84", /* 136 */
    "\xe3\x83\x86", /* 137 */
    "\xe3\x83\x88", /* 138 */
    "\xe3\x83\x8a", /* 139 */
    "\xe3\x83\x8b", /* 140 */
    "\xe3\x83\x8c", /* 141 */
    "\xe3\x83\x8d", /* 142 */
    "\xe3\x83\x8e", /* 143 */
    "\xe3\x83\x8f", /* 144 */
    "\xe3\x83\x92", /* 145 */
    "\xe3\x83\x95", /* 146 */
    "\xe3\x83\x98", /* 147 */
    "\xe3\x83\x9b", /* 148 */
    "\xe3\x83\x9e", /* 149 */
    "\xe3\x83\x9f", /* 150 */
    "\xe3\x83\xa0", /* 151 */
    "\xe3\x83\xa1", /* 152 */
    "\xe3\x83\xa2", /* 153 */
    "\xe3\x83\xa4", /* 154 */
    "\xe3\x83\xa6", /* 155 */
    "\xe3\x83\xa8", /* 156 */
    "\xe3\x83\xa9", /* 157 */
    "\xe3\x83\xaa", /* 158 */
    "\xe3\x83\xab", /* 159 */
    "\xe3\x83\xac", /* 160 */
    "\xe3\x83\xad", /* 161 */
    "\xe3\x83\xaf", /* 162 */
    "\xe3\x83\xb2", /* 163 */
    "\xe3\x83\xb3", /* 164 */
    "\xe3\x82\xa1", /* 165 */
    "\xe3\x82\xa3", /* 166 */
    "\xe3\x82\xa5", /* 167 */
    "\xe3\x82\xa7", /* 168 */
    "\xe3\x82\xa9", /* 169 */
    "\xe3\x83\x83", /* 170 */
    "\xe3\x83\xa3", /* 171 */
    "\xe3\x83\xa5", /* 172 */
    "\xe3\x83\xa7", /* 173 */
    "\xe3\x82\xac", /* 174 */
    "\xe3\x82\xae", /* 175 */
    "\xe3\x82\xb0", /* 176 */
    "\xe3\x82\xb2", /* 177 */
    "\xe3\x82\xb4", /* 178 */
    "\xe3\x82\xb6", /* 179 */
    "\xe3\x82\xb8", /* 180 */
    "\xe3\x82\xba", /* 181 */
    "\xe3\x82\xbc", /* 182 */
    "\xe3\x82\xbe", /* 183 */
    "\xe3\x83\x80", /* 184 */
    "\xe3\x83\x82", /* 185 */
    "\xe3\x83\x85", /* 186 */
    "\xe3\x83\x87", /* 187 */
    "\xe3\x83\x89", /* 188 */
    "\xe3\x83\x90", /* 189 */
    "\xe3\x83\x93", /* 190 */
    "\xe3\x83\x96", /* 191 */
    "\xe3\x83\x99", /* 192 */
    "\xe3\x83\x9c", /* 193 */
    "\xe3\x83\x91", /* 194 */
    "\xe3\x83\x94", /* 195 */
    "\xe3\x83\x97", /* 196 */
    "\xe3\x83\x9a", /* 197 */
    "\xe3\x83\x9d", /* 198 */
    "\xe3\x83\xb4", /* 199 */
    0, /* 200 */
    0, /* 201 */
    0, /* 202 */
    0, /* 203 */
    0, /* 204 */
    0, /* 205 */
    0, /* 206 */
    0, /* 207 */
    0, /* 208 */
    0, /* 209 */
    0, /* 210 */
    0, /* 211 */
    0, /* 212 */
    0, /* 213 */
    0, /* 214 */
    0, /* 215 */
    0, /* 216 */
    0, /* 217 */
    0, /* 218 */
    0, /* 219 */
    0, /* 220 */
    0, /* 221 */
    0, /* 222 */
    0, /* 223 */
    "\x41", /* 224 */
    "\x42", /* 225 */
    "\x43", /* 226 */
    "\x44", /* 227 */
    "\x45", /* 228 */
    "\x46", /* 229 */
    "\x47", /* 230 */
    "\x48", /* 231 */
    "\x49", /* 232 */
    "\x4a", /* 233 */
    "\x4b", /* 234 */
    "\x4c", /* 235 */
    "\x4d", /* 236 */
    "\x4e", /* 237 */
    "\x4f", /* 238 */
    "\x50", /* 239 */
    "\x51", /* 240 */
    "\x52", /* 241 */
    "\x53", /* 242 */
    "\x54", /* 243 */
    "\x55", /* 244 */
    "\x56", /* 245 */
    "\x57", /* 246 */
    "\x58", /* 247 */
    "\x59", /* 248 */
    "\x5a", /* 249 */
    0, /* 250 */
    0, /* 251 */
    0, /* 252 */
    0, /* 253 */
    0, /* 254 */
    0, /* 255 */
};
static void dl_name(const uint8_t *r, char *out, int max) {
    int k = 0, unknown = 0, letters = 0;
    for (int i = 0; i < 12; i++) {
        uint16_t v = be16v(r + 94 + 2 * i); if (!v) break;
        uint8_t page = (uint8_t)(v >> 8), c = (uint8_t)v;
        const char *s = 0; char one[2] = { 0, 0 };
        if (page == 8) {
            if (c >= 0xE0 && c <= 0xF9) one[0] = (char)('A' + c - 0xE0);
            else if (c >= 0xC6 && c <= 0xCF) one[0] = (char)('0' + c - 0xC6);
            else if (c == 0x6C) one[0] = ' ';
            else if (c == 0x63) s = "\xe2\x98\x85";
            if (one[0]) s = one;
        } else if (page == 4) s = DL_JP[c];
        letters++;
        if (!s) { unknown++; s = "?"; }
        int n = (int)strlen(s);
        if (k + n >= max) break;
        memcpy(out + k, s, (size_t)n); k += n;
    }
    while (k > 0 && out[k - 1] == ' ') k--;
    out[k] = 0;
    if (!letters || unknown * 2 > letters) out[0] = 0;   /* not readable: the caller shows the file name */
}
int ios_t18_dl_slot(int kind, int n, char *name, int name_max, char *file, int file_max) {
    uint32_t off, size; int idx;
    if (name && name_max) name[0] = 0;
    if (file && file_max) file[0] = 0;
    if (!g_flash || !dl_slot_at(kind, n, &off, &size, &idx)) return 0;
    const uint8_t *r = g_flash + DL_PART + off;
    if (memcmp(r, "TAMAGO", 6) != 0) return 0;
    if (kind == IOS_T18_DL_ROOM && dl_param_get(DL_ROOMSEL) != 0) return 0;
    if (idx >= 0) {
        uint8_t cb = dl_param_get(DL_CNT + (uint32_t)(idx >> 2));
        if (((cb >> ((idx & 3) * 2)) & 3) == 0) return 0;
    }
    if (name && name_max > 8) dl_name(r, name, name_max);
    if (file && file_max > 1) {
        int k = 0;
        for (int i = 0; i < 20 && k < file_max - 1; i++) { uint8_t c = r[52 + i]; if (!c) break; if (c >= 32 && c < 127) file[k++] = (char)c; }
        file[k] = 0;
    }
    /* the start items every toy has (first food and snack, first item) */
    uint16_t cat = be16v(r + 90);
    bool basic = ((kind == IOS_T18_DL_FOOD && n < 2) || (kind == IOS_T18_DL_ITEM && n == 0)) && cat >= 10000 && cat <= 14999;
    return basic ? 2 : 1;
}
bool ios_t18_dl_remove(int kind, int n) {
    uint32_t off, size; int idx;
    if (!g_flash || !dl_slot_at(kind, n, &off, &size, &idx)) return false;
    if (ios_t18_dl_slot(kind, n, NULL, 0, NULL, 0) != 1) return false;   /* empty, or a start item */
    uint32_t a = DL_PART + off;
    memset(g_flash + a, 0xFF, size);
    for (uint32_t s = a / SECTOR; s <= (a + size - 1) / SECTOR; s++) g_written[s] = 1;
    if (kind == IOS_T18_DL_ROOM) dl_param_byte(DL_ROOMSEL, 8);
    if (idx >= 0) {
        uint8_t cb = dl_param_get(DL_CNT + (uint32_t)(idx >> 2));
        dl_param_byte(DL_CNT + (uint32_t)(idx >> 2), (uint8_t)(cb & ~(3 << ((idx & 3) * 2))));
    }
    return true;
}

/* state: magic, core state size, core state, SRAM */
uint32_t ios_t18_save_state(uint8_t *buf, uint32_t len) {
    if (!g_t) return 0;
    uint32_t core = tg18_state_size(g_t), need = 8 + core + T18_SRAM_SIZE;
    if (!buf) return need;
    if (len < need) return 0;
    wr32(buf, STATE_MAGIC); wr32(buf + 4, core);
    /* The core doesn't save its clock's speed, and works the time out from
     * it since a moment up to a second ago: loaded at normal speed, a save
     * made at 600x came back up to 10 minutes earlier (Dec 2026). Changing
     * the speed moves that moment to now, so save at normal speed. */
    int mult = tg18_clock_mult(g_t);
    tg18_set_clock_mult(g_t, 1);
    int saved = tg18_save_state(g_t, buf + 8, core);
    tg18_set_clock_mult(g_t, mult);
    if (saved < 0) return 0;
    memcpy(buf + 8 + core, t18_sram, T18_SRAM_SIZE);
    return need;
}

bool ios_t18_load_state(const uint8_t *buf, uint32_t len) {
    if (!g_t || !buf || len < 8 || rd32(buf) != STATE_MAGIC) return false;
    uint32_t core = rd32(buf + 4);
    if (core != tg18_state_size(g_t) || len < 8 + core + T18_SRAM_SIZE) return false;
    /* SRAM first: load_state hands the DMA channels back in SRAM */
    memcpy(t18_sram, buf + 8 + core, T18_SRAM_SIZE);
    fill_forget();
    return tg18_load_state(g_t, buf + 8, core) == 0;
}

/* flash: magic, count, then count x (word, then 4 KB unless erased). The
 * word is the sector number, with bit 31 set for a sector that is all 0xFF
 * (erased): the first start formats about 2.6 MB of save area, almost all
 * of it left empty. */
#define ERASED_BIT 0x80000000u
static bool sector_erased(uint32_t s) {
    const uint8_t *p = g_flash + s * SECTOR;
    for (uint32_t i = 0; i < SECTOR; i++) if (p[i] != 0xFF) return false;
    return true;
}
uint32_t ios_t18_flash_save(uint8_t *buf, uint32_t len) {
    if (!g_flash) return 0;
    uint32_t count = 0, need = 8;
    for (uint32_t s = 0; s < SECTORS; s++) {
        if (!g_written[s]) continue;
        count++; need += 4 + (sector_erased(s) ? 0 : SECTOR);
    }
    if (!buf) return need;
    if (len < need) return 0;
    wr32(buf, FLASH_MAGIC); wr32(buf + 4, count);
    uint8_t *p = buf + 8;
    for (uint32_t s = 0; s < SECTORS; s++) {
        if (!g_written[s]) continue;
        if (sector_erased(s)) { wr32(p, s | ERASED_BIT); p += 4; continue; }
        wr32(p, s); memcpy(p + 4, g_flash + s * SECTOR, SECTOR); p += 4 + SECTOR;
    }
    return need;
}

bool ios_t18_flash_load(const uint8_t *buf, uint32_t len) {
    if (!g_flash || !buf || len < 8 || rd32(buf) != FLASH_MAGIC) return false;
    uint32_t count = rd32(buf + 4);
    const uint8_t *p = buf + 8, *end = buf + len;
    for (uint32_t i = 0; i < count; i++) {
        if (end - p < 4) return false;
        uint32_t w = rd32(p), s = w & ~ERASED_BIT;
        if (s >= SECTORS) return false;
        if (w & ERASED_BIT) { memset(g_flash + s * SECTOR, 0xFF, SECTOR); p += 4; }
        else {
            if (end - p < 4 + (long)SECTOR) return false;
            memcpy(g_flash + s * SECTOR, p + 4, SECTOR); p += 4 + SECTOR;
        }
        g_written[s] = 1;
    }
    return true;
}

/* ---- copies of the running toy for a quick connection (link_swap.h) ----
 * Everything the game can tell apart, but the flash (flash_undo.h keeps its
 * changes) and the sound. The core's notes of idle rounds check themselves
 * against the memory each time, so they may stay as they are. */
extern uint32_t t18_flash_gen;
typedef struct {
    uint8_t ir_in[IRQ_SIZE], ir_out[IRQ_SIZE];
    uint32_t in_h, in_t, out_h, out_t, given[3];
    int calls, calls_seen;
    bool egg, touched;
    uint32_t fill_wait, fill_gap;
    uint8_t fill[T18_HLE_COPY];
    int boost;
    uint8_t written[SECTORS];
} CopyRest;
uint32_t ios_t18_copy_size(void) { return tg18_struct_size() + T18_SRAM_SIZE + (uint32_t)sizeof(CopyRest); }
void ios_t18_copy_save(uint8_t *to, uint32_t frame, uint32_t settled) {
    if (!g_t) return;
    memcpy(to, g_t, tg18_struct_size()); to += tg18_struct_size();
    memcpy(to, t18_sram, T18_SRAM_SIZE); to += T18_SRAM_SIZE;
    static CopyRest r;
    memcpy(r.ir_in, s_ir_in, IRQ_SIZE); memcpy(r.ir_out, s_ir_out, IRQ_SIZE);
    r.in_h = s_in_h; r.in_t = s_in_t; r.out_h = s_out_h; r.out_t = s_out_t;
    memcpy(r.given, s_given, sizeof s_given);
    r.calls = s_calls; r.calls_seen = s_calls_seen; r.egg = s_egg; r.touched = s_touched;
    r.fill_wait = s_fill_wait; r.fill_gap = s_fill_gap; r.boost = g_boost;
    t18_hle_copy(r.fill, false);
    memcpy(r.written, g_written, sizeof g_written);
    memcpy(to, &r, sizeof r);
    fu_copied(g_t, frame);
    fu_settled(settled);
}
void ios_t18_copy_load(const uint8_t *from, uint32_t frame) {
    if (!g_t) return;
    if (fu_back(g_t, g_flash, frame)) t18_flash_gen++;
    memcpy(g_t, from, tg18_struct_size()); from += tg18_struct_size();
    memcpy(t18_sram, from, T18_SRAM_SIZE); from += T18_SRAM_SIZE;
    tg18_copied_back();
    static CopyRest r;
    memcpy(&r, from, sizeof r);
    memcpy(s_ir_in, r.ir_in, IRQ_SIZE); memcpy(s_ir_out, r.ir_out, IRQ_SIZE);
    s_in_h = r.in_h; s_in_t = r.in_t; s_out_h = r.out_h; s_out_t = r.out_t;
    memcpy(s_given, r.given, sizeof s_given);
    s_calls = r.calls; s_calls_seen = r.calls_seen; s_egg = r.egg; s_touched = r.touched;
    s_fill_wait = r.fill_wait; s_fill_gap = r.fill_gap; g_boost = r.boost;
    t18_hle_copy(r.fill, true);
    memcpy(g_written, r.written, sizeof g_written);
}
void ios_t18_copy_end(void) { fu_end(); }
