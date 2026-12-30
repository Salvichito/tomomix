/* First-generation toys (P1/P2, Angel, Morino, Umino, Yasashii, Digimon,
 * ...): TamaLib. Port of the iOS V1EmulatorEngine. TamaLib keeps its state
 * in globals: a second toy only on its other copy (Eng.copy, fam_gate). */
#include "host.h"
#include "ios_hal.h"
#include "icon_nav.h"
#include "tone_pcm.h"
#include <stdlib.h>
#include <string.h>

typedef struct {
    uint16_t *words;
    uint32_t nwords;
    int model;
    bool batched;
    bool last_tone;
    uint8_t last_mask;
    bool last_attention_known, last_attention;
    bool sick_known, sick;
    bool lamp_lit_known;
    uint32_t lamp_last_lit_us;
    icon_nav_t nav;
    uint8_t last[32 * 16 + 8 + 1];
    int speed_fast;
    double qr_lead;   /* quick-response lead already in ff_extra_secs */
    TonePcm *sound;
    int sample_rate;
    bool sound_on;    /* the last change written to sound */
    float sound_hz;
    bool linked;      /* the Digimon's battle wire is plugged in (link_frame) */
} V1;

#define V1P(e) ((V1 *)(e)->priv)

/* After every run of the core: hands over the sound up to there, and lets go
 * of a press that waits for the toy's beep. */
static void note_tone(Eng *e, V1 *v) {
    bool on = ios_hal_tone_on();
    float hz = ios_hal_tone_freq_dhz() / 10.0f;
    tone_pcm_advance(v->sound, ios_hal_sound_secs());
    if (on != v->sound_on || (on && hz != v->sound_hz)) {
        tone_pcm_change(v->sound, 0, on, hz);
        v->sound_on = on;
        v->sound_hz = hz;
    }
    if (on && !v->last_tone) input_acknowledge(&e->input);
    v->last_tone = on;
}

/* Leaves batched play. A quick-response lead (hal_ios.c) not given back
 * yet is kept for good from here on, so it stays in ff_extra_secs. */
static void unbatch(Eng *e, V1 *v) {
    ios_hal_set_batched(false);
    v->batched = false;
    e->ff_extra_secs += ios_hal_quick_response_lead_us() / 1e6 - v->qr_lead;
    v->qr_lead = 0;
}

static uint32_t fnv1a32(const uint8_t *b, uint32_t n) {
    uint32_t h = 2166136261u;
    for (uint32_t i = 0; i < n; i++) h = (h ^ b[i]) * 16777619u;
    return h;
}

static int model_for(const uint8_t *rom, uint32_t len) {
    if (len == 0x20000) return IOS_HAL_MODEL_SANTACLAUTCH; /* no other first-gen ROM is this big */
    switch (fnv1a32(rom, len)) {
    case 0x0809B7FA: return IOS_HAL_MODEL_ICON_PER_SEGMENT; /* umino */
    case 0x02E0C792: return IOS_HAL_MODEL_GENJINTCH;
    case 0x5E1091E3: return IOS_HAL_MODEL_TAMAOTCH;
    case 0x9EBAAAF8: return IOS_HAL_MODEL_MOTHRA;
    case 0xDFEA1952: return IOS_HAL_MODEL_YASASHII;
    case 0x58200E73: case 0x55DF2A89: case 0xD32D442C: return IOS_HAL_MODEL_DIGIMON;
    default: return IOS_HAL_MODEL_P1;
    }
}

static bool load_into_core(V1 *v, const uint8_t *state, uint32_t n) {
    if (ios_hal_start(v->words, v->nwords, v->model) != 0) return false;
    if (state && !ios_hal_load_state(state, n)) return false;
    return true;
}

static bool f1_boot(Eng *e) {
    char rom[600], st[600];
    path_of(e, rom, sizeof rom, "roms", ".bin");
    path_of(e, st, sizeof st, "saves", ".v1state");
    uint32_t len = 0;
    uint8_t *data = read_file(rom, &len);
    if (!data) return false;
    V1 *v = calloc(1, sizeof *v);
    v->nwords = len / 2;
    v->words = malloc(v->nwords * sizeof(uint16_t));
    for (uint32_t i = 0; i < v->nwords; i++) v->words[i] = (uint16_t)(data[2 * i] << 8 | data[2 * i + 1]);
    v->model = model_for(data, len);
    v->speed_fast = -1;
    v->sound = tone_pcm_new();
    v->sample_rate = 48000;
    free(data);
    e->priv = v;

    InputCtl *in = &e->input;
    if (v->model == IOS_HAL_MODEL_TAMAOTCH) {
        input_set_timing(in, 200, 300);
    } else if (v->model == IOS_HAL_MODEL_YASASHII) {
        input_set_timing(in, 250, 300);
        /* a, b, tap, k10..k13 held until the toy beeps (150..600 ms) */
        input_set_ack_hold(in, 0x01 | 0x02 | 0x08 | 0x10 | 0x20 | 0x40 | 0x80, 150, 600);
    } else {
        input_set_timing(in, 60, 25);
        input_set_hold_override(in, 3, 200);
    }
    if (v->model != IOS_HAL_MODEL_YASASHII) input_set_ack_hold(in, 0, 0, 0);

    uint32_t sn = 0;
    uint8_t *state = read_file(st, &sn);
    bool ok = load_into_core(v, state, sn);
    if (!ok && state) ok = load_into_core(v, NULL, 0); /* unreadable save: fresh start */
    free(state);
    if (!ok) { tone_pcm_free(v->sound); free(v->words); free(v); e->priv = NULL; return false; }
    return true;
}

static bool lamp_calling(V1 *v, uint8_t lamps, uint32_t now_us) {
    if (lamps) { v->lamp_lit_known = true; v->lamp_last_lit_us = now_us; return true; }
    if (!v->lamp_lit_known) return false;
    return now_us - v->lamp_last_lit_us < 5000000u;
}

static void check_attention(V1 *v, bool *called) {
    bool on = ios_hal_get_icon(7) || lamp_calling(v, ios_hal_get_lamps(), ios_hal_elapsed_us());
    if (v->last_attention_known && on && !v->last_attention) *called = true;
    v->last_attention = on;
    v->last_attention_known = true;
}

/* Getting sick is news too, though most of these toys don't call for it. */
static bool got_sick(V1 *v) {
    bool sick = ios_hal_is_sick(), news = v->sick_known && sick && !v->sick;
    v->sick = sick;
    v->sick_known = true;
    return news;
}

static double f1_catchup(Eng *e, double secs, double budget, bool *called) {
    V1 *v = V1P(e);
    if (v->batched) unbatch(e, v);
    double deadline = now_secs() + budget;
    uint64_t advanced_us = 0;
    bool out = false;
    uint32_t size = ios_hal_state_size();
    uint8_t *buf = malloc(size);
    while (!out) {
        double remaining = secs - advanced_us / 1e6;
        if (remaining <= 0.001) break;
        double hop = remaining < 600 ? remaining : 600;
        uint32_t start = ios_hal_elapsed_us();
        uint32_t target = (uint32_t)(hop * 1e6);
        int batches = 0;
        ios_hal_set_fast_forward(true);
        while (ios_hal_elapsed_us() - start < target) {
            ios_hal_step_many(32);
            check_attention(v, called);
            if (++batches >= 64) {
                batches = 0;
                if (got_sick(v)) *called = true;
                if (catch_up_look(e, ios_hal_stage(), (advanced_us + (ios_hal_elapsed_us() - start)) / 1e6, *called)) { out = true; break; }
                if (now_secs() >= deadline || e->stop) { out = true; break; }
            }
        }
        uint32_t got = ios_hal_elapsed_us() - start;
        ios_hal_set_fast_forward(false);
        advanced_us += got;
        /* Re-base TamaLib's 32-bit clock: save, restart, load. */
        uint32_t w = ios_hal_save_state(buf, size);
        ios_hal_stop();
        if (!w || !load_into_core(v, buf, w)) { load_into_core(v, NULL, 0); break; }
    }
    free(buf);
    return advanced_us / 1e6;
}

static uint8_t forward_input(Eng *e, V1 *v, uint8_t mask) {
    pthread_mutex_lock(&e->req_lock);
    int light = e->req_nav_light, count = e->req_nav_count;
    e->req_nav_light = -1;
    bool hearts = e->req_hearts; e->req_hearts = false;
    pthread_mutex_unlock(&e->req_lock);
    if (hearts) ios_hal_fill_hearts();
    if (light >= 0) {
        icon_nav_start(&v->nav, (uint8_t)light, (uint8_t)count, ios_hal_elapsed_us());
        /* B leaves the Digimon's clock screen (icon_nav.h) */
        if (v->model == IOS_HAL_MODEL_DIGIMON) icon_nav_set_flags(&v->nav, ICON_NAV_B_RETRY);
    }
    if (icon_nav_active(&v->nav)) {
        if (mask) icon_nav_cancel(&v->nav);
        else {
            uint16_t lights = 0;
            for (int i = 0; i < 8; i++) if (ios_hal_get_icon((uint8_t)i)) lights |= 1 << i;
            mask = icon_nav_tick(&v->nav, ios_hal_elapsed_us(), lights);
        }
    }
    uint8_t changed = mask ^ v->last_mask;
    for (int b = 0; b < 8; b++)
        if (changed & (1 << b)) ios_hal_set_button(b, (mask >> b) & 1);
    v->last_mask = mask;
    return mask;
}

/* Connected Digimon (the iOS V1EmulatorEngine.runLinkedFrame): a fixed
 * frame of exactly 1/60 s of the toy's own time; link_port.c's burst
 * mode plays the other phone's frames back whole. In: the other side's wire changes for this frame
 * (host.c's link_before put them in link_in); out: this side's, for
 * link_after. Speed and fast-forward don't apply while connected; time
 * spent waiting on the other side is caught up by run_to_now afterwards. */
static void link_frame(Eng *e, V1 *v, uint8_t mask_in) {
    ios_hal_link_frame_begin();
    pthread_mutex_lock(&e->link_lock);
    if (e->link_in_len) { ios_hal_wire_give(e->link_in, (uint32_t)e->link_in_len); e->link_in_len = 0; }
    pthread_mutex_unlock(&e->link_lock);
    forward_input(e, v, mask_in);
    int edges = 0;
    while (ios_hal_link_frame_run(200000) && edges < 256) {
        edges++;
        note_tone(e, v);
        forward_input(e, v, input_mask(&e->input));
    }
    note_tone(e, v);
    uint8_t buf[600];
    uint32_t n = ios_hal_wire_take(buf, sizeof buf);
    if (n) {
        pthread_mutex_lock(&e->link_lock);
        if (e->link_out_len + (int)n <= (int)sizeof e->link_out) {
            memcpy(e->link_out + e->link_out_len, buf, n);
            e->link_out_len += n;
        }
        pthread_mutex_unlock(&e->link_lock);
    }
    e->live_secs += 1.0 / 60;
}

static void f1_frame(Eng *e, uint8_t mask_in, bool fast, bool *called, bool *clock_set) {
    V1 *v = V1P(e);
    if (!v->batched) { ios_hal_set_batched(true); v->batched = true; }
    bool link = e->link_on && ios_hal_has_wire();
    if (link != v->linked) {
        v->linked = link;
        ios_hal_link_reset();
        /* Quick response runs the core ahead and back: nothing may be sent
         * from a stretch that gets rewound. */
        ios_hal_set_quick_response(!link);
    }
    if (link) {
        if (v->speed_fast != 1) { ios_hal_set_speed(1); v->speed_fast = 1; }
        e->muted = false;
        link_frame(e, v, mask_in);
        check_attention(v, called);
        got_sick(v); /* seen: the player is here */
        return;
    }
    /* Settings → Speed, or 2x while fast-forward is held. Only the
     * fast-forward-only stretch is owed back (ff_extra_secs); Speed's lead
     * is kept for good, like Speed on the color devices. */
    int speed = whole_device_speed(e);
    int k = speed > 1 ? speed : fast ? 2 : 1;
    if (v->speed_fast != k) { ios_hal_set_speed((uint8_t)k); v->speed_fast = k; }
    e->muted = k > 2;
    uint32_t t0 = ios_hal_elapsed_us();
    forward_input(e, v, mask_in);
    int edges = 0;
    while (ios_hal_run_to_now(200000) && edges < 256) {
        edges++;
        note_tone(e, v);
        forward_input(e, v, input_mask(&e->input));
    }
    note_tone(e, v);
    /* Real seconds: the core's clock follows real time at any speed. */
    double adv = (uint32_t)(ios_hal_elapsed_us() - t0) / 1e6;
    e->live_secs += adv;
    if (fast && speed <= 1) {
        e->live_secs += adv;
        e->ff_extra_secs += adv;
    }
    /* Quick response (hal_ios.c) runs the core ahead to the moment the
     * toy answers a press and gives the time back over the next second;
     * while it is ahead, it counts like fast-forward's lead. */
    double lead = ios_hal_quick_response_lead_us() / 1e6;
    e->ff_extra_secs += lead - v->qr_lead;
    v->qr_lead = lead;
    check_attention(v, called);
    got_sick(v); /* seen: the player is here */
}

static int f1_render(Eng *e, uint8_t *out, bool *changed) {
    uint8_t bits[64], icons = 0;
    ios_hal_get_frame(bits, &icons);
    for (int i = 0; i < 32 * 16; i++) out[i] = (bits[i / 8] & (0x80 >> (i % 8))) ? 1 : 0;
    for (int i = 0; i < 8; i++) out[512 + i] = (icons >> i) & 1;
    out[520] = ios_hal_get_lamps();
    V1 *v = V1P(e);
    *changed = memcmp(out, v->last, 521) != 0;
    if (*changed) memcpy(v->last, out, 521);
    return 521;
}

static bool f1_save(Eng *e) {
    V1 *v = V1P(e);
    /* The once-a-minute save leaves play as it is. */
    if (v->batched && !save_deferring()) unbatch(e, v);
    uint32_t size = ios_hal_state_size();
    uint8_t *buf = malloc(size);
    uint32_t w = ios_hal_save_state(buf, size);
    char st[600];
    path_of(e, st, sizeof st, "saves", ".v1state");
    bool ok = w && write_file_atomic(st, buf, w);
    free(buf);
    return ok;
}

static void f1_release(Eng *e) {
    V1 *v = V1P(e);
    if (!v) return;
    ios_hal_set_speed(1);
    ios_hal_stop();
    tone_pcm_free(v->sound);
    free(v->words);
    free(v);
    e->priv = NULL;
}

/* Sound: every note at its exact moment (tone_pcm.h). */
static uint32_t f1_pcm(Eng *e, int16_t *out, uint32_t n, bool restarted) {
    V1 *v = V1P(e);
    tone_pcm_pull(v->sound, out, n, v->sample_rate, restarted);
    return n;
}

static void f1_sound_live(Eng *e, bool on, int rate) {
    if (on && rate > 0) V1P(e)->sample_rate = rate;
}

static bool f1_sound_busy(Eng *e) { return tone_pcm_busy(V1P(e)->sound); }

static bool f1_set_clock(Eng *e, int y, int mo, int d, int h, int mi, int s) {
    V1 *v = V1P(e);
    if (v->batched) unbatch(e, v);
    if (!ios_hal_set_clock(h, mi, s)) return false;
    ios_hal_set_date(y, mo, d); /* Santaclautchi only */
    return true;
}

static uint16_t f1_lights(Eng *e) {
    uint16_t l = 0;
    for (int i = 0; i < 8; i++) if (ios_hal_get_icon((uint8_t)i)) l |= 1 << i;
    return l;
}

const FamOps fam_v1_ops = {
    .boot = f1_boot, .catchup = f1_catchup, .frame = f1_frame, .render = f1_render,
    .save = f1_save, .release = f1_release, .pcm = f1_pcm, .sound_live = f1_sound_live,
    .sound_busy = f1_sound_busy, .set_clock = f1_set_clock, .lights = f1_lights,
};
