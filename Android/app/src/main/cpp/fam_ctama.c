/* Colour Tamas (Plus Color, iD, P's, 4U, ...): the CTama core.
 * Port of the iOS EmulatorEngine. Same files and same build ID, so a save
 * moves between the two apps unchanged. */
#include "host.h"
#include "emu.h"
#include <stdlib.h>
#include <string.h>

static const char *BUILD_ID = "tamaemu-ios-mvp-1";

typedef struct {
    Emu *emu;
    double target_secs;       /* live loop's accumulated target */
    CallDetect calls;
    uint32_t last[PANEL_W * PANEL_H];
    Link *link;
    int wake_hold, wake_rest; /* see fc_frame */
} Ct;

#define CT(e) ((Ct *)(e)->priv)

static bool fc_boot(Eng *e) {
    const DeviceProfile *p = device_find(e->model);
    if (!p) return false;
    Ct *c = calloc(1, sizeof *c);
    c->emu = calloc(1, sizeof(Emu));
    c->emu->dev = *p;
    uint32_t rs = p->rom_size;
    c->emu->rom = malloc(rs);
    memset(c->emu->rom, 0xFF, rs);

    char flash[600], rom[600], base[600];
    path_of(e, flash, sizeof flash, "saves", ".sav");
    path_of(e, rom, sizeof rom, "roms", ".bin");
    path_of(e, base, sizeof base, "saves", "");
    uint32_t len = 0;
    uint8_t *data = read_file(flash, &len);
    if (!data) data = read_file(rom, &len);
    if (!data || len > rs) { free(data); free(c->emu->rom); free(c->emu); free(c); return false; }
    memcpy(c->emu->rom, data, len);
    free(data);
    e->priv = c;

    char why[256] = {0};
    StateResult r = state_load(c->emu, base, BUILD_ID, why, sizeof why);
    if (r != STATE_LOADED) cpu_reset(c->emu);
    c->emu->link = NULL;
    c->emu->rtc_mult = e->rtc_mult > 0 ? e->rtc_mult : 1;
    c->emu->stay_awake = e->stay_awake;
    return true;
}

static void fc_apply(Eng *e) {
    Ct *c = CT(e);
    c->emu->rtc_mult = e->rtc_mult > 0 ? e->rtc_mult : 1;
    c->emu->stay_awake = e->stay_awake;
}

static void check_call(Eng *e, bool *called) {
    Emu *m = CT(e)->emu;
    if (call_detect_edge(&CT(e)->calls, m->tone_on != 0, m->tone_freq, m->emu_secs)) *called = true;
}

static double fc_catchup(Eng *e, double secs, double budget, bool *called) {
    Emu *m = CT(e)->emu;
    double start = m->emu_secs, target = start + secs;
    double deadline = now_secs() + budget;
    /* Time away is aged at real time, whatever Settings -> Speed says (as on
     * iOS, where the speed is applied only after catch-up). */
    int mult = m->rtc_mult;
    m->rtc_mult = 1;
    check_call(e, called);
    while (m->emu_secs < target && !m->stopped) {
        cpu_run_catchup(m, target, 4096, 4096);
        check_call(e, called);
        if (now_secs() >= deadline || e->stop) break;
    }
    m->rtc_mult = mult;
    double advanced = m->emu_secs - start;
    if (m->stopped) { cpu_reset(m); }
    return advanced;
}

static void fc_link_sync(Eng *e) {
    Ct *c = CT(e);
    if (e->link_on && !c->link) {
        c->link = calloc(1, sizeof(Link));
        c->emu->link = c->link;
        c->emu->core_id = 0;
        link_reset(c->link);
    } else if (!e->link_on && c->link) {
        c->emu->link = NULL;
        free(c->link);
        c->link = NULL;
    }
}

static void fc_frame(Eng *e, uint8_t mask, bool fast, bool *called, bool *clock_set) {
    Ct *c = CT(e);
    Emu *m = c->emu;
    if (c->target_secs == 0) c->target_secs = m->emu_secs;
    double mult = fast ? 2.0 : 1.0;
    double before = m->emu_secs;
    c->target_secs += (1.0 / 60.0) * mult;
    double mclk = m->cmu.mclk_hz > 0 ? m->cmu.mclk_hz : m->dev.osc3_hz;
    uint64_t ceiling = m->cycles + (uint64_t)(mclk / 60.0 * mult) + 100000;
    /* Stay awake (Salvador, Dec 2026): the moment the firmware puts its
     * panel to sleep (Sleep In / Display Off), press C for 9 frames. With
     * the panel off, a press only wakes it, so nothing is chosen, and the
     * pet keeps moving instead of freezing on its last picture (also right
     * after catching up). Then 2 s before another try. iOS: EmulatorEngine.runLoop. */
    if (!mask && m->stay_awake && (!m->lcd.sleep_out || !m->lcd.disp_on) && !c->wake_hold && !c->wake_rest) c->wake_hold = 9;
    if (c->wake_hold) { mask |= 4; if (--c->wake_hold == 0) c->wake_rest = 120; }
    else if (c->wake_rest) c->wake_rest--;
    periph_buttons(m, mask);
    fc_link_sync(e);
    if (c->link) {
        pthread_mutex_lock(&e->link_lock);
        for (int i = 0; i < e->link_in_len; i++) link_tx(c->link, 1, e->link_in[i]);
        e->link_in_len = 0;
        pthread_mutex_unlock(&e->link_lock);
    }
    while (m->emu_secs < c->target_secs && m->cycles < ceiling && !m->stopped) {
        cpu_run_frame(m, c->target_secs, ceiling);
        check_call(e, called);
    }
    if (c->link) {
        pthread_mutex_lock(&e->link_lock);
        int b;
        while ((b = link_rx(c->link, 1)) >= 0 && e->link_out_len < (int)sizeof e->link_out)
            e->link_out[e->link_out_len++] = (uint8_t)b;
        pthread_mutex_unlock(&e->link_lock);
    }
    double adv = m->emu_secs - before;
    e->live_secs += adv;
    if (fast) e->ff_extra_secs += adv / 2;
}

static int fc_render(Eng *e, uint8_t *out, bool *changed) {
    Ct *c = CT(e);
    uint32_t px[PANEL_W * PANEL_H];
    int w = 0, h = 0;
    lcd_render(c->emu, px, &w, &h);
    *changed = memcmp(px, c->last, sizeof px) != 0;
    if (!*changed) return PANEL_W * PANEL_H * 4;
    memcpy(c->last, px, sizeof px);
    for (int i = 0; i < PANEL_W * PANEL_H; i++) {
        uint32_t v = px[i];
        out[i * 4] = (v >> 16) & 0xFF;
        out[i * 4 + 1] = (v >> 8) & 0xFF;
        out[i * 4 + 2] = v & 0xFF;
        out[i * 4 + 3] = 0xFF;
    }
    return PANEL_W * PANEL_H * 4;
}

static bool fc_save(Eng *e) {
    Emu *m = CT(e)->emu;
    char flash[600], base[600];
    path_of(e, flash, sizeof flash, "saves", ".sav");
    path_of(e, base, sizeof base, "saves", "");
    /* Flash first, snapshot second: see the iOS EmulatorEngine.save(). */
    if (m->rom && (m->flash_dirty || !file_exists(flash))) {
        if (write_file_atomic(flash, m->rom, m->dev.rom_size)) m->flash_dirty = false;
    }
    Link *keep = m->link;
    m->link = NULL;
    char why[256] = {0};
    int ok = state_save(m, base, BUILD_ID, why, sizeof why);
    m->link = keep;
    return ok != 0;
}

static void fc_release(Eng *e) {
    Ct *c = CT(e);
    if (!c) return;
    if (c->link) free(c->link);
    free(c->emu->rom);
    free(c->emu);
    free(c);
    e->priv = NULL;
}

static void fc_tone(Eng *e, bool *on, float *hz) {
    Ct *c = CT(e);
    if (!c) { *on = false; return; }
    *on = c->emu->tone_on != 0;
    *hz = c->emu->tone_freq;
}

static uint8_t bcd(int v) { return (uint8_t)((v / 10) << 4 | (v % 10)); }

static bool fc_set_clock(Eng *e, int y, int mo, int d, int h, int mi, int s) {
    if (h < 0 || h > 23 || mi < 0 || mi > 59 || s < 0 || s > 59) return false;
    Emu *m = CT(e)->emu;
    periph_write8(m, 0x301910, bcd(s));
    periph_write8(m, 0x301914, bcd(mi));
    periph_write8(m, 0x301918, bcd(h));
    return true;
}

/* Points/wallet total, as a raw offset into the Emu struct: see the iOS
 * EmulatorEngine.pointsField for how each was found. */
static const struct { const char *id; int off, bytes; } POINTS[] = {
    {"plus-color", 45792, 2}, {"id", 45920, 2}, {"4u-plain", 5220, 2},
    {"id-melody", 45920, 2}, {"idl", 46012, 4}, {"ps", 5224, 2},
    {"4u", 4956, 4}, {"plus-color-hexa", 45796, 4},
    {"idl-en", 46048, 4},  /* English iD L "IDLE" (iOS RomLayout.idlEnglish) */
};

/* Which firmware build is running: the model ID, or "idl-en" for the
 * English iD L, whose memory is laid out differently from the Japanese
 * ones. Told apart by the power-up jump address (as at import). */
static const char *layout_of(Eng *e) {
    const Emu *m = CT(e)->emu;
    if (strcmp(e->model, "idl") == 0 && m->rom && m->dev.rom_size >= 0x400004) {
        const uint8_t *v = m->rom + 0x400000;
        if (v[0] == 0x72 && v[1] == 0xAA && v[2] == 0x4C && v[3] == 0x02) return "idl-en";
    }
    return e->model;
}

static bool fc_set_points(Eng *e, int value) {
    for (unsigned i = 0; i < sizeof POINTS / sizeof *POINTS; i++) {
        if (strcmp(POINTS[i].id, layout_of(e)) != 0) continue;
        int max = POINTS[i].bytes == 4 ? 99999 : 65535;
        int v = value < 0 ? 0 : value > max ? max : value;
        uint8_t *p = (uint8_t *)CT(e)->emu + POINTS[i].off;
        for (int b = 0; b < POINTS[i].bytes; b++) p[b] = (uint8_t)(v >> (8 * b));
        return true;
    }
    return false;
}

/* Owner name: Kotlin works out where and what (OwnerName); the first two
 * bytes are the little-endian offset into the Emu struct. */
static bool fc_set_name(Eng *e, const uint8_t *bytes, int len, int kind) {
    if (len < 3) return false;
    int off = bytes[0] | bytes[1] << 8;
    if (off + len - 2 > (int)sizeof(Emu)) return false;
    memcpy((uint8_t *)CT(e)->emu + off, bytes + 2, len - 2);
    return true;
}

const FamOps fam_ctama_ops = {
    .boot = fc_boot, .catchup = fc_catchup, .frame = fc_frame, .render = fc_render,
    .save = fc_save, .release = fc_release, .tone = fc_tone, .set_clock = fc_set_clock,
    .set_points = fc_set_points, .set_name = fc_set_name, .apply_settings = fc_apply,
};

/* The booted core's emulator, for the download installer (dlc_jni.c). */
Emu *fc_emu_of(Eng *e) { return e->family == FAM_CTAMA && e->priv ? CT(e)->emu : NULL; }
