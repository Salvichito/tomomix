/* Colour Tamas (Plus Color, iD, P's, 4U, ...): the CTama core.
 * Port of the iOS EmulatorEngine. Same files and same build ID, so a save
 * moves between the two apps unchanged. */
#include "host.h"
#include "emu.h"
#include "care.h"
#include "tone_pcm.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static const char *BUILD_ID = "tamaemu-ios-mvp-1";

typedef struct {
    Emu *emu;
    double target_secs;       /* live loop's accumulated target */
    CallDetect calls;
    CallNews news;            /* in a catch-up */
    uint32_t last[PANEL_MAX_W * PANEL_MAX_H];
    Link *link;
    int wake_hold, wake_rest; /* see fc_frame */
    RandomTap tap;            /* random_tap.c */
    DesignerTaps taps;        /* the Pocket Designer's screen; req_lock */
    TonePcm *sound;
    unsigned tones;           /* emu->tone_ev_w already handed to sound */
    int sample_rate;
    volatile bool flash_unsaved; /* a background flash write failed */
} Ct;

#define CT(e) ((Ct *)(e)->priv)

/* Settings → Speed: only the toy's clock chip runs faster (rtc_mult), as in
 * upstream's front ends; pictures, buttons and sound keep their pace. Never
 * while linked, or on time away. iOS: EmulatorEngine.runLoop. */
static int fc_speed(const Eng *e) {
    int k = e->rtc_mult;
    return e->link_on ? 1 : k < 1 ? 1 : k > 600 ? 600 : k;
}

static bool fc_boot(Eng *e) {
    const DeviceProfile *p = device_find(e->model);
    if (!p) return false;
    Ct *c = calloc(1, sizeof *c);
    c->emu = calloc(1, sizeof(Emu));
    c->emu->dev = *p;
    /* Touches the store reader for the 4U's bingo and gashapon, as upstream does. */
    c->emu->auto_touch = true;
    uint32_t rs = p->rom_size;
    /* A station's extra memory follows its ROM (station.c). */
    c->emu->rom = calloc(1, rom_alloc_size(p));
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
    periph_set_crystal(c->emu);
    c->emu->link = NULL;
    c->emu->rtc_mult = 1;
    c->emu->stay_awake = e->stay_awake;
    c->sound = tone_pcm_new();
    c->tones = c->emu->tone_ev_w;
    c->sample_rate = 48000;
    return true;
}

static void fc_apply(Eng *e) {
    CT(e)->emu->stay_awake = e->stay_awake;
}

static void check_call(Eng *e, bool *called) {
    Emu *m = CT(e)->emu;
    if (m->dev.station) return; /* its tunes call nobody */
    if (call_detect_edge(&CT(e)->calls, m->tone_on != 0, m->tone_freq, m->emu_secs)) *called = true;
}

/* Time away: only what it wasn't calling for yet is a call (care.c). */
static void check_news(Eng *e, bool *called) {
    bool rang = false;
    check_call(e, &rang);
    int n = care_call_news(CT(e)->emu, &CT(e)->news, rang);
    if (n == CALL_NEW) *called = true;
    else if (n == CALL_AGAIN) e->catchup_again = 1;
}

static double fc_catchup(Eng *e, double secs, double budget, bool *called) {
    Emu *m = CT(e)->emu;
    double start = m->emu_secs, target = start + secs;
    double deadline = now_secs() + budget;
    /* A station has nobody in it to live through the time away. */
    if (m->dev.designer) designer_time_away(m, secs); /* only its clock moves on */
    if (m->dev.station) return secs;
    /* Time away is aged at real time, whatever Settings -> Speed says:
     * rtc_mult is 1 outside fc_frame. */
    check_news(e, called);
    while (m->emu_secs < target && !m->stopped) {
        cpu_run_catchup(m, target, 4096, 4096);
        check_news(e, called);
        if (catch_up_look(e, care_stage(m), m->emu_secs - start, *called)) break;
        if (now_secs() >= deadline || e->stop) break;
    }
    CT(e)->tones = m->tone_ev_w;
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
    int speed = fc_speed(e);
    double mult = fast ? 2.0 : 1.0;
    double before = m->emu_secs;
    c->target_secs += (1.0 / 60.0) * mult;
    double mclk = m->cmu.mclk_hz > 0 ? m->cmu.mclk_hz : m->dev.osc3_hz;
    uint64_t ceiling = m->cycles + (uint64_t)(mclk / 60.0 * mult) + 100000;
    /* Stay awake (Salvador, Dec 2026): the moment the firmware puts its
     * panel to sleep (Sleep In / Display Off), press C for 9 frames. With
     * the panel off, a press only wakes it, so nothing is chosen, and the
     * pet keeps moving instead of freezing on its last picture (also right
     * after catching up). Then 2 s before another try. iOS: EmulatorEngine.runLoop.
     * Above 1x Speed too, which keeps the toy awake (cpu_run_frame_awake)
     * but can start with it already asleep. */
    bool awake = (m->stay_awake || speed > 1) && !m->dev.station;
    /* Not while linked: C would cancel a connection. */
    if (!mask && awake && !e->link_on && (!m->lcd.sleep_out || !m->lcd.disp_on) && !c->wake_hold && !c->wake_rest) c->wake_hold = 9;
    if (c->wake_hold) { mask |= 4; if (--c->wake_hold == 0) c->wake_rest = 120; }
    else if (c->wake_rest) c->wake_rest--;
    pthread_mutex_lock(&e->req_lock);
    bool tap = e->req_tap; e->req_tap = false;
    if (m->dev.designer) m->touch_type = designer_frame(&c->taps);
    pthread_mutex_unlock(&e->req_lock);
    if (e->link_on) random_tap_stop(m, &c->tap);
    else if (tap) random_tap_start(m, &c->tap);
    if (random_tap_frame(m, &c->tap, &mask) == RANDOM_TAP_MISSED) e->tap_event = EV_TAP_MISSED;
    periph_buttons(m, mask);
    fc_link_sync(e);
    if (c->link) {
        pthread_mutex_lock(&e->link_lock);
        for (int i = 0; i < e->link_in_len; i++) link_tx(c->link, 1, e->link_in[i]);
        e->link_in_len = 0;
        pthread_mutex_unlock(&e->link_lock);
    }
    m->rtc_mult = speed;
    while (m->emu_secs < c->target_secs && m->cycles < ceiling && !m->stopped) {
        if (awake) cpu_run_frame_awake(m, c->target_secs, ceiling);
        else cpu_run_frame(m, c->target_secs, ceiling);
        if (m->tone_ev_w != c->tones) {
            c->tones = m->tone_ev_w;
            tone_pcm_change(c->sound, (m->emu_secs - before) / mult * 60.0, m->tone_on != 0 && !e->hush, m->tone_freq);
        }
        check_call(e, called);
    }
    m->rtc_mult = 1;
    tone_pcm_end_frame(c->sound);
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
    uint32_t px[PANEL_MAX_W * PANEL_MAX_H];
    int w = 0, h = 0;
    lcd_render(c->emu, px, &w, &h);
    int count = w * h;
    *changed = memcmp(px, c->last, (size_t)count * 4) != 0;
    if (!*changed) return count * 4;
    memcpy(c->last, px, (size_t)count * 4);
    for (int i = 0; i < count; i++) {
        uint32_t v = px[i];
        out[i * 4] = (v >> 16) & 0xFF;
        out[i * 4 + 1] = (v >> 8) & 0xFF;
        out[i * 4 + 2] = v & 0xFF;
        out[i * 4 + 3] = 0xFF;
    }
    return count * 4;
}

/* Everything a save writes, copied between two frames, so the once-a-minute
 * save (host.c) can checksum and write it while the toy plays on. */
typedef struct {
    Emu *emu;                 /* a copy, its rom included */
    volatile bool *flash_unsaved;
    bool write_flash;
    char flash[600], base[600];
} Snapshot;

/* Flash first, snapshot second: see the iOS EmulatorEngine.save(). */
static bool write_snapshot(void *arg) {
    Snapshot *s = arg;
    if (s->write_flash && !write_file_atomic(s->flash, s->emu->rom, s->emu->dev.rom_size)) *s->flash_unsaved = true;
    char why[256] = {0};
    return state_save(s->emu, s->base, BUILD_ID, why, sizeof why) != 0;
}

static void free_snapshot(void *arg) {
    Snapshot *s = arg;
    if (s->emu) free(s->emu->rom);
    free(s->emu);
    free(s);
}

static bool save_in_background(Eng *e, const char *flash, const char *base, bool write_flash) {
    Ct *c = CT(e);
    Snapshot *s = calloc(1, sizeof *s);
    if (!s) return false;
    s->emu = malloc(sizeof(Emu));
    if (s->emu) {
        *s->emu = *c->emu;
        s->emu->link = NULL;
        s->emu->rom = malloc(rom_alloc_size(&c->emu->dev));
    }
    if (!s->emu || !s->emu->rom) { free_snapshot(s); return false; }
    memcpy(s->emu->rom, c->emu->rom, rom_alloc_size(&c->emu->dev));
    snprintf(s->flash, sizeof s->flash, "%s", flash);
    snprintf(s->base, sizeof s->base, "%s", base);
    s->write_flash = write_flash;
    s->flash_unsaved = &c->flash_unsaved;
    c->flash_unsaved = false;
    c->emu->flash_dirty = false;
    save_defer(write_snapshot, free_snapshot, s);
    return true;
}

static bool fc_save(Eng *e) {
    Ct *c = CT(e);
    Emu *m = c->emu;
    char flash[600], base[600];
    path_of(e, flash, sizeof flash, "saves", ".sav");
    path_of(e, base, sizeof base, "saves", "");
    bool write_flash = m->flash_dirty || c->flash_unsaved || !file_exists(flash);
    if (save_deferring()) return save_in_background(e, flash, base, write_flash);
    if (write_flash && write_file_atomic(flash, m->rom, m->dev.rom_size)) {
        m->flash_dirty = false;
        c->flash_unsaved = false;
    }
    Link *keep = m->link;
    m->link = NULL;
    char why[256] = {0};
    int ok = state_save(m, base, BUILD_ID, why, sizeof why);
    m->link = keep;
    return ok != 0;
}

/* A finger on the Pocket Designer's screen: its area, 1 to 12 from the top
 * left, or 0 once it lifts. From the UI. iOS: DesignerTouch. */
void fc_touch(Eng *e, int area) {
    pthread_mutex_lock(&e->req_lock);
    if (CT(e) && CT(e)->emu->dev.designer) designer_finger(&CT(e)->taps, area);
    pthread_mutex_unlock(&e->req_lock);
}

static void fc_release(Eng *e) {
    pthread_mutex_lock(&e->req_lock);
    Ct *c = CT(e);
    e->priv = NULL;
    pthread_mutex_unlock(&e->req_lock);
    if (!c) return;
    if (c->link) free(c->link);
    tone_pcm_free(c->sound);
    free(c->emu->rom);
    free(c->emu);
    free(c);
}

/* Quick connections (link_quick.c). */
typedef struct {
    double target_secs;
    CallDetect calls;
    int wake_hold, wake_rest;
    unsigned tones;
} CtCopy;

static size_t fc_copy_size(Eng *e) { (void)e; return sizeof(CtCopy) + emu_copy_size(); }

static void fc_copy_save(Eng *e, uint8_t *to, uint32_t frame, uint32_t settled) {
    Ct *c = CT(e);
    fc_link_sync(e);
    CtCopy k = {c->target_secs, c->calls, c->wake_hold, c->wake_rest, c->tones};
    memcpy(to, &k, sizeof k);
    emu_copy_save(c->emu, to + sizeof k, frame, settled);
}

static void fc_copy_load(Eng *e, const uint8_t *from, uint32_t frame) {
    Ct *c = CT(e);
    CtCopy k;
    memcpy(&k, from, sizeof k);
    c->target_secs = k.target_secs; c->calls = k.calls;
    c->wake_hold = k.wake_hold; c->wake_rest = k.wake_rest; c->tones = k.tones;
    emu_copy_load(c->emu, from + sizeof k, frame);
}

static void fc_copy_end(Eng *e) { (void)e; emu_copy_end(); }

/* Sound: every note at its exact moment (tone_pcm.h). */
static uint32_t fc_pcm(Eng *e, int16_t *out, uint32_t n, bool restarted) {
    Ct *c = CT(e);
    tone_pcm_pull(c->sound, out, n, c->sample_rate, restarted);
    return n;
}

static void fc_sound_live(Eng *e, bool on, int rate) {
    if (on && rate > 0) CT(e)->sample_rate = rate;
}

static bool fc_sound_busy(Eng *e) { return tone_pcm_busy(CT(e)->sound); }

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

static bool fc_fill_hearts(Eng *e) { return care_fill_hearts(CT(e)->emu); }
static int fc_pet_stats(Eng *e) { return care_stats(CT(e)->emu); }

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
    .save = fc_save, .release = fc_release, .pcm = fc_pcm, .sound_live = fc_sound_live, .sound_busy = fc_sound_busy, .set_clock = fc_set_clock,
    .set_points = fc_set_points, .fill_hearts = fc_fill_hearts, .pet_stats = fc_pet_stats, .set_name = fc_set_name, .apply_settings = fc_apply,
    .copy_size = fc_copy_size, .copy_save = fc_copy_save, .copy_load = fc_copy_load, .copy_end = fc_copy_end,
};

/* The booted core's emulator, for the download installer (dlc_jni.c). */
Emu *fc_emu_of(Eng *e) { return e->family == FAM_CTAMA && e->priv ? CT(e)->emu : NULL; }
