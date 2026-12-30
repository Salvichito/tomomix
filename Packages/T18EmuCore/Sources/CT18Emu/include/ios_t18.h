/* iOS port: the C entry points this port adds on top of T18Emu's own API
 * (t18soc.h), implemented in ios_t18_compat.c. Not upstream source. See
 * CREDITS.md. Same role as ios_t7.h for the Tama-Go/Friends core.
 *
 * There is one Meets/On core per process (the upstream core keeps its
 * guest SRAM and flash map in globals), so callers serialize access the
 * same way they do for the T7 core (EngineGate). */
#ifndef IOS_T18_H
#define IOS_T18_H

#include <stdbool.h>
#include <stdint.h>

/* Two of these toys can run at once (two toys connected on one phone): the
 * core is built twice, and every call here goes to the copy its thread chose
 * last, 0 (what every thread starts with) or 1. Returns the one before. */
int ios_t18_use_copy(int copy);

#define IOS_T18_LCD_WIDTH  128
#define IOS_T18_LCD_HEIGHT 128
#define IOS_T18_FLASH_SIZE 0x800000u

/* True for an 8 MB Meets/On (TG18) firmware: "SPII" header, entry
 * 0x2000000C (the same test Paramix Studio uses, t18Detect in src/emu.js). */
bool ios_t18_is_firmware(const uint8_t *rom, uint32_t len);

/* Copies the 8 MB firmware into a flash buffer this port owns (the game
 * writes its save into that flash, like the real toy) and powers on.
 * Returns false if the bytes are not a Meets/On firmware. */
bool ios_t18_start(const uint8_t *rom, uint32_t len);
void ios_t18_stop(void);
bool ios_t18_running(void);

/* Runs the core for `us` microseconds of emulated time. While the game has
 * switched itself off (screen dark), this skips ahead to the next alarm
 * or key at almost no cost. */
void ios_t18_run_us(uint32_t us);

/* Sound for live play (catch-up runs without it): while on, ios_t18_run_us
 * steps in 1 ms slices and renders the buzzer as 16-bit mono at
 * `sample_rate`. capture pauses making samples (audio engine idle). pull /
 * skip_to: audio thread only; pull is rate-controlled toward `target`
 * buffered samples. busy: a tone played in the last 200 ms. */
void ios_t18_sound_live(bool on, uint32_t sample_rate);
void ios_t18_sound_capture(bool on);
uint32_t ios_t18_sound_pull(int16_t *out, uint32_t n, uint32_t target);
void ios_t18_sound_skip_to(uint32_t keep);
bool ios_t18_sound_busy(void);
/* Fast-forward: k ms of game time make 1 ms of sound, so notes play
 * k times quicker at their own pitch (like the color models). 1 = normal. */
void ios_t18_sound_speed(uint32_t k);

/* Infrared link to another Meets/On (Connect). enable(false) drops the
 * light, as with no other toy in front; enabling (or a new start) empties
 * both directions. give: bytes the other toy sent, played into this one's
 * IrDA port at its line rate. take: what this toy sent since the last take
 * (up to max). Stepping thread only, once a frame, like the T7/V3 ports. */
void ios_t18_link_enable(bool on);
void ios_t18_link_give(const uint8_t *bytes, uint32_t n);
uint32_t ios_t18_link_take(uint8_t *out, uint32_t max);
/* For a quick connection (link_swap.h in TamaCore): a copy of the running toy
 * in ios_t18_copy_size() bytes, made before `frame`, and going back to it. No
 * copy from before `settled` will be gone back to; _end: none will. */
uint32_t ios_t18_copy_size(void);
void ios_t18_copy_save(uint8_t *to, uint32_t frame, uint32_t settled);
void ios_t18_copy_load(const uint8_t *from, uint32_t frame);
void ios_t18_copy_end(void);

/* A phone app over the toy's Bluetooth (what MyMeets does: visits and
 * marriages). connect: a phone is there (or gone). ready: the toy has set up
 * its module and can be talked to. write: one GATT write from the phone
 * (<= 60 bytes); false = not taken yet, try again after running the core.
 * take: the next notification for the phone (0 = none). Stepping thread only. */
void ios_t18_ble_connect(bool on);
bool ios_t18_ble_ready(void);
bool ios_t18_ble_write(const uint8_t *d, uint32_t n);
uint32_t ios_t18_ble_take(uint8_t *out, uint32_t max);

/* MyMeets-style marriages (ios_t18_marry.c). The player's MyMeets part files
 * (assets/characters, copied by the app into one folder) give 4 parts per
 * character: 'B' body, 'M' face, 'A' head, 'K' back/accessory.
 * load: reads the folder, returns how many characters; unload frees them.
 * usable: that part of that character can be used (MyMeets' own rule).
 * render: the partner as MyMeets draws it, 64 x 64 RGBA (see-through
 * outside). render_part: one part's picture centred in 64 x 64 (thumbnails).
 * palette: 13 colour sets (0 = as drawn); swatch: a colour to show for one. */
int ios_t18_mm_load(const char *dir);
void ios_t18_mm_unload(void);
int ios_t18_mm_count(void);
int ios_t18_mm_id(int i);
bool ios_t18_mm_usable(int id, char part);
/* the part takes a colour (has shades MyMeets recolours) */
bool ios_t18_mm_colorable(int id, char part);
int ios_t18_mm_palette_count(void);
void ios_t18_mm_palette_swatch(int i, uint8_t rgb[3]);
bool ios_t18_mm_render(const int ids[4], const int pal[4], uint8_t *rgba64);
bool ios_t18_mm_render_part(int id, char part, int pal, uint8_t *rgba64);
void ios_t18_mm_seed(uint32_t s);

/* The partner: character ids and palettes per part in order B, M, A, K
 * (the face's palette is not used), the baby's sex (0/1), the partner's
 * language (english: the body's English table), and the genes: 0 marry
 * (like the toy's own marriages), 1 get character (the baby grows into
 * this partner), 2 random. */
typedef struct {
    int ids[4];
    int palette[4];
    uint8_t baby_sex;
    bool english;
    int dna_type;
} ios_t18_mm_spec;
enum {
    IOS_T18_MM_FROM_VISIT = 0,       /* the Tama is home: it visits first */
    IOS_T18_MM_FROM_RETURN = 1,      /* the Tama is already away at the "app": marry it */
    IOS_T18_MM_FROM_BRING_BACK = 2,  /* the Tama is away: just bring it home */
};
enum {
    IOS_T18_MM_IDLE = 0,
    IOS_T18_MM_WAIT_VISIT,      /* waiting for CONNECTION > APP > VISIT on the toy */
    IOS_T18_MM_VISITING,
    IOS_T18_MM_AWAY,            /* visit done, the Tama left home */
    IOS_T18_MM_WAIT_RETURN,     /* waiting for GO BACK? YES on the toy */
    IOS_T18_MM_MARRYING,        /* sending the marriage (progress) */
    IOS_T18_MM_BRINGING_BACK,
    IOS_T18_MM_DONE,
    IOS_T18_MM_FAILED,
};
enum { IOS_T18_MM_ERR_NO_ANSWER = 1, IOS_T18_MM_ERR_PARTS = 2 };
/* begin: starts the steps (catalog must be loaded); from: IOS_T18_MM_FROM_*.
 * The steps run inside ios_t18_run_us, so the live engine just keeps
 * stepping. state/error/progress: for the app's instructions. cancel: stops
 * talking (a Tama already away stays away: begin again FROM_RETURN or
 * FROM_BRING_BACK). tama_stage: the game's growth stage, 4 = adult. */
bool ios_t18_mm_begin(const ios_t18_mm_spec *spec, int from);
void ios_t18_mm_cancel(void);
bool ios_t18_mm_active(void);
void ios_t18_mm_run_ms(void);
int ios_t18_mm_state(void);
int ios_t18_mm_error(void);
int ios_t18_mm_progress(void);
int ios_t18_mm_tama_stage(void);

/* Downloads (what CONNECTION > DOWNLOAD receives): MyMeets "TAMAGO"
 * records, the .txt files fans share, written into the game's own save.
 * scan: finds the next record in a file from offset `at` (a file may hold
 * several); returns the offset after it, 0 when there is none; start/len/
 * kind describe it. add: puts one record (rec/len, a whole file is fine:
 * the first record is taken) into the first free slot of its kind with
 * `count` pieces (1-3; food/items/accessories), makes a room the current
 * room, or fills a TRAVEL TO OTHER TOWN slot. Returns the kind (> 0) or an
 * error (< 0). Works on a running game (it sees the item at once) and on a
 * stopped-but-loaded one; save flash and session afterwards as usual. */
enum {
    IOS_T18_DL_FOOD = 1, IOS_T18_DL_ITEM = 2, IOS_T18_DL_ACCESSORY = 3,
    IOS_T18_DL_ROOM = 4, IOS_T18_DL_TRAVEL = 5,
    IOS_T18_DL_ERR_NOT_ITEM = -1, IOS_T18_DL_ERR_NO_SAVE = -2, IOS_T18_DL_ERR_FULL = -3,
};
uint32_t ios_t18_dl_scan(const uint8_t *bytes, uint32_t n, uint32_t at, uint32_t *start, uint32_t *len, int *kind);
int ios_t18_dl_add(const uint8_t *rec, uint32_t len, int count);
/* Slots of one kind (food 22, items 24, accessories 16, room 1, travel 2).
 * slot: 0 free, 1 a download (name: Latin name or "" for Japanese; file:
 * its file name, e.g. tg18_as15003_1), 2 a start item every toy has (not
 * removable). remove: frees a download's slot (a room goes back to the
 * built-in one); false if there was none. */
int ios_t18_dl_slot_count(int kind);
int ios_t18_dl_slot(int kind, int n, char *name, int name_max, char *file, int file_max);
bool ios_t18_dl_remove(int kind, int n);

/* bit 0 = A (left), bit 1 = B (middle), bit 2 = C (right). */
void ios_t18_set_buttons(int mask);

/* The last finished picture, 128x128 RGB565 (row-major). Returns a
 * counter that goes up with every new picture, so callers can skip
 * redraws. out may be NULL to only read the counter. */
uint32_t ios_t18_get_frame(uint16_t *out);
/* The same picture as 8-bit RGBX (4 bytes per pixel, row-major), already
 * dimmed by the screen light (black while the toy is off). out must hold
 * 128*128*4 bytes. Returns the same counter as ios_t18_get_frame. */
uint32_t ios_t18_get_frame_rgba(uint8_t *out);
/* Screen light 0..255; 0 while the game is off (screen dark). */
int ios_t18_backlight(void);
/* Buzzer pitch in Hz right now, 0 = silent. */
uint32_t ios_t18_tone_hz(void);
/* The Tama is calling (the game's call flags), when known for this build. */
bool ios_t18_attention(void);
/* ios_t18_run_us that also watches for calls: true if the Tama started
 * calling, found one more reason to, or hatched meanwhile. For time away. */
bool ios_t18_run_calls(uint32_t us);
/* Throwaway cores only: plays ahead, untouched, until the Tama next calls and
 * says in how many seconds that is, passing over calls before from_secs. -1 if
 * it didn't within max_secs, or when budget_secs of real time ran out or
 * stop(ctx) said so first (looked = how far it got). grew: when it first
 * grows up, or -1; after a call it goes on for that only up to enough_secs. */
double ios_t18_next_call(double from_secs, double max_secs, double enough_secs, double budget_secs, bool (*stop)(void *ctx), void *ctx, double *looked, double *grew);
/* The pet's age group: 1 baby, 2 child... 0 for an egg or if unknown. */
int ios_t18_stage(void);
/* Since ios_t18_start, something changed what the Tama does next: a press, a
 * set clock, points, a connection... A C that only wakes it doesn't count.
 * While false, an earlier ios_t18_next_call still holds, give or take a minute. */
bool ios_t18_touched(void);
/* The game is running (not switched off to save power). */
bool ios_t18_power(void);

/* Keep the screen on: the game never reaches its dim-and-sleep step while
 * this is set. Live play only (catch-up is far cheaper with the toy asleep).
 * can_keep_awake: the idle counter it needs was found in this firmware. */
void ios_t18_set_keep_awake(bool on);
bool ios_t18_can_keep_awake(void);

/* Live play only: runs the CPU up to 4x faster than the game's own clock
 * setting (the firmware uses 24 MHz of the chip's 96), so the game reacts
 * to a press in ~0.2 s instead of ~0.5-0.8 s. Timers, the game clock and
 * animations keep their pace. 1 = like the toy. Not saved: a loaded
 * session runs at the speed set here (tg18_load_state recomputes it), and
 * a new start is back at 1. */
void ios_t18_set_cpu_boost(int k);

/* Settings -> Speed: the game clock runs k times real time (1-600), like the
 * color devices' rtc_mult. Only the clocks: CPU, picture and sound keep
 * their pace. Not saved in the state: the app sets it again after every
 * start (catch-up runs on its own core and stays at real time). */
void ios_t18_set_clock_mult(int k);

/* Throwaway cores only (paused page, widget): runs until the game draws a
 * picture, waking it first if asleep. False if none came within 2 s. */
bool ios_t18_draw_for_peek(void);

/* The toy's battery clock, local wall time. */
void ios_t18_set_time(int y, int mo, int d, int h, int mi, int s);
void ios_t18_get_time(int out6[6]);

/* Gotchi Points (16 bit in the game's Param block, +0x20), -1 if unknown. */
int ios_t18_get_points(void);
/* Owner name (Settings → Your Name): 18 bytes, 8 × (page, code) then
 * (0, 0), written at Param+0x7A (see OwnerName.swift). False if this
 * firmware's Param block doesn't hold a name there. */
bool ios_t18_set_owner_name(const uint8_t *pairs, uint32_t len);
bool ios_t18_set_points(int value);
/* Fills hunger and mood and ends a hungry or unhappy call. Call between runs.
 * False, changing nothing, while the toy is switched off (it reloads these
 * from its flash when it wakes), for an egg, and for a pet that is gone. */
bool ios_t18_fill_hearts(void);
/* Its hunger, happiness and care mistakes, for the line under its name
 * (pet_stats.h). On the thread that steps the core. */
int ios_t18_pet_stats(void);
/* The same for a pet that isn't on screen: wakes the toy if it's switched off
 * and lets it read the pet back first. Returns the seconds that took, or -1
 * if nothing was filled (then the session shouldn't be kept). */
double ios_t18_fill_hearts_closed(void);

/* Session: CPU and chip state plus the 128 KB SRAM. Pass buf=NULL to get
 * the size needed. Load after ios_t18_flash_load. */
uint32_t ios_t18_save_state(uint8_t *buf, uint32_t len);
bool ios_t18_load_state(const uint8_t *buf, uint32_t len);

/* The game's own save: every 4 KB flash sector it has written since the
 * firmware was loaded (on the real toy this is what survives a battery
 * change). Pass buf=NULL to get the size needed. Load right after
 * ios_t18_start, before the first run. */
uint32_t ios_t18_flash_save(uint8_t *buf, uint32_t len);
bool ios_t18_flash_load(const uint8_t *buf, uint32_t len);

#endif
