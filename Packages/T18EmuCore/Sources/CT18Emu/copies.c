/* Written by Tools/two_copies.py, which says what it's for. */
#include "ios_t18.h"

static _Thread_local int s_copy;

int ios_t18_use_copy(int copy) {
    int before = s_copy;
    s_copy = copy;
    return before;
}

bool ios_t18_is_firmware_1(const uint8_t *rom, uint32_t len);
bool ios_t18_is_firmware_2(const uint8_t *rom, uint32_t len);
bool ios_t18_is_firmware(const uint8_t *rom, uint32_t len) {
    return s_copy ? ios_t18_is_firmware_2(rom, len) : ios_t18_is_firmware_1(rom, len);
}

bool ios_t18_start_1(const uint8_t *rom, uint32_t len);
bool ios_t18_start_2(const uint8_t *rom, uint32_t len);
bool ios_t18_start(const uint8_t *rom, uint32_t len) {
    return s_copy ? ios_t18_start_2(rom, len) : ios_t18_start_1(rom, len);
}

void ios_t18_stop_1(void);
void ios_t18_stop_2(void);
void ios_t18_stop(void) {
    if (s_copy) ios_t18_stop_2(); else ios_t18_stop_1();
}

bool ios_t18_running_1(void);
bool ios_t18_running_2(void);
bool ios_t18_running(void) {
    return s_copy ? ios_t18_running_2() : ios_t18_running_1();
}

void ios_t18_run_us_1(uint32_t us);
void ios_t18_run_us_2(uint32_t us);
void ios_t18_run_us(uint32_t us) {
    if (s_copy) ios_t18_run_us_2(us); else ios_t18_run_us_1(us);
}

void ios_t18_sound_live_1(bool on, uint32_t sample_rate);
void ios_t18_sound_live_2(bool on, uint32_t sample_rate);
void ios_t18_sound_live(bool on, uint32_t sample_rate) {
    if (s_copy) ios_t18_sound_live_2(on, sample_rate); else ios_t18_sound_live_1(on, sample_rate);
}

void ios_t18_sound_capture_1(bool on);
void ios_t18_sound_capture_2(bool on);
void ios_t18_sound_capture(bool on) {
    if (s_copy) ios_t18_sound_capture_2(on); else ios_t18_sound_capture_1(on);
}

uint32_t ios_t18_sound_pull_1(int16_t *out, uint32_t n, uint32_t target);
uint32_t ios_t18_sound_pull_2(int16_t *out, uint32_t n, uint32_t target);
uint32_t ios_t18_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
    return s_copy ? ios_t18_sound_pull_2(out, n, target) : ios_t18_sound_pull_1(out, n, target);
}

void ios_t18_sound_skip_to_1(uint32_t keep);
void ios_t18_sound_skip_to_2(uint32_t keep);
void ios_t18_sound_skip_to(uint32_t keep) {
    if (s_copy) ios_t18_sound_skip_to_2(keep); else ios_t18_sound_skip_to_1(keep);
}

bool ios_t18_sound_busy_1(void);
bool ios_t18_sound_busy_2(void);
bool ios_t18_sound_busy(void) {
    return s_copy ? ios_t18_sound_busy_2() : ios_t18_sound_busy_1();
}

void ios_t18_sound_speed_1(uint32_t k);
void ios_t18_sound_speed_2(uint32_t k);
void ios_t18_sound_speed(uint32_t k) {
    if (s_copy) ios_t18_sound_speed_2(k); else ios_t18_sound_speed_1(k);
}

void ios_t18_link_enable_1(bool on);
void ios_t18_link_enable_2(bool on);
void ios_t18_link_enable(bool on) {
    if (s_copy) ios_t18_link_enable_2(on); else ios_t18_link_enable_1(on);
}

void ios_t18_link_give_1(const uint8_t *bytes, uint32_t n);
void ios_t18_link_give_2(const uint8_t *bytes, uint32_t n);
void ios_t18_link_give(const uint8_t *bytes, uint32_t n) {
    if (s_copy) ios_t18_link_give_2(bytes, n); else ios_t18_link_give_1(bytes, n);
}

uint32_t ios_t18_link_take_1(uint8_t *out, uint32_t max);
uint32_t ios_t18_link_take_2(uint8_t *out, uint32_t max);
uint32_t ios_t18_link_take(uint8_t *out, uint32_t max) {
    return s_copy ? ios_t18_link_take_2(out, max) : ios_t18_link_take_1(out, max);
}

uint32_t ios_t18_copy_size_1(void);
uint32_t ios_t18_copy_size_2(void);
uint32_t ios_t18_copy_size(void) {
    return s_copy ? ios_t18_copy_size_2() : ios_t18_copy_size_1();
}

void ios_t18_copy_save_1(uint8_t *to, uint32_t frame, uint32_t settled);
void ios_t18_copy_save_2(uint8_t *to, uint32_t frame, uint32_t settled);
void ios_t18_copy_save(uint8_t *to, uint32_t frame, uint32_t settled) {
    if (s_copy) ios_t18_copy_save_2(to, frame, settled); else ios_t18_copy_save_1(to, frame, settled);
}

void ios_t18_copy_load_1(const uint8_t *from, uint32_t frame);
void ios_t18_copy_load_2(const uint8_t *from, uint32_t frame);
void ios_t18_copy_load(const uint8_t *from, uint32_t frame) {
    if (s_copy) ios_t18_copy_load_2(from, frame); else ios_t18_copy_load_1(from, frame);
}

void ios_t18_copy_end_1(void);
void ios_t18_copy_end_2(void);
void ios_t18_copy_end(void) {
    if (s_copy) ios_t18_copy_end_2(); else ios_t18_copy_end_1();
}

void ios_t18_ble_connect_1(bool on);
void ios_t18_ble_connect_2(bool on);
void ios_t18_ble_connect(bool on) {
    if (s_copy) ios_t18_ble_connect_2(on); else ios_t18_ble_connect_1(on);
}

bool ios_t18_ble_ready_1(void);
bool ios_t18_ble_ready_2(void);
bool ios_t18_ble_ready(void) {
    return s_copy ? ios_t18_ble_ready_2() : ios_t18_ble_ready_1();
}

bool ios_t18_ble_write_1(const uint8_t *d, uint32_t n);
bool ios_t18_ble_write_2(const uint8_t *d, uint32_t n);
bool ios_t18_ble_write(const uint8_t *d, uint32_t n) {
    return s_copy ? ios_t18_ble_write_2(d, n) : ios_t18_ble_write_1(d, n);
}

uint32_t ios_t18_ble_take_1(uint8_t *out, uint32_t max);
uint32_t ios_t18_ble_take_2(uint8_t *out, uint32_t max);
uint32_t ios_t18_ble_take(uint8_t *out, uint32_t max) {
    return s_copy ? ios_t18_ble_take_2(out, max) : ios_t18_ble_take_1(out, max);
}

int ios_t18_mm_load_1(const char *dir);
int ios_t18_mm_load_2(const char *dir);
int ios_t18_mm_load(const char *dir) {
    return s_copy ? ios_t18_mm_load_2(dir) : ios_t18_mm_load_1(dir);
}

void ios_t18_mm_unload_1(void);
void ios_t18_mm_unload_2(void);
void ios_t18_mm_unload(void) {
    if (s_copy) ios_t18_mm_unload_2(); else ios_t18_mm_unload_1();
}

int ios_t18_mm_count_1(void);
int ios_t18_mm_count_2(void);
int ios_t18_mm_count(void) {
    return s_copy ? ios_t18_mm_count_2() : ios_t18_mm_count_1();
}

int ios_t18_mm_id_1(int i);
int ios_t18_mm_id_2(int i);
int ios_t18_mm_id(int i) {
    return s_copy ? ios_t18_mm_id_2(i) : ios_t18_mm_id_1(i);
}

bool ios_t18_mm_usable_1(int id, char part);
bool ios_t18_mm_usable_2(int id, char part);
bool ios_t18_mm_usable(int id, char part) {
    return s_copy ? ios_t18_mm_usable_2(id, part) : ios_t18_mm_usable_1(id, part);
}

bool ios_t18_mm_colorable_1(int id, char part);
bool ios_t18_mm_colorable_2(int id, char part);
bool ios_t18_mm_colorable(int id, char part) {
    return s_copy ? ios_t18_mm_colorable_2(id, part) : ios_t18_mm_colorable_1(id, part);
}

int ios_t18_mm_palette_count_1(void);
int ios_t18_mm_palette_count_2(void);
int ios_t18_mm_palette_count(void) {
    return s_copy ? ios_t18_mm_palette_count_2() : ios_t18_mm_palette_count_1();
}

void ios_t18_mm_palette_swatch_1(int i, uint8_t rgb[3]);
void ios_t18_mm_palette_swatch_2(int i, uint8_t rgb[3]);
void ios_t18_mm_palette_swatch(int i, uint8_t rgb[3]) {
    if (s_copy) ios_t18_mm_palette_swatch_2(i, rgb); else ios_t18_mm_palette_swatch_1(i, rgb);
}

bool ios_t18_mm_render_1(const int ids[4], const int pal[4], uint8_t *rgba64);
bool ios_t18_mm_render_2(const int ids[4], const int pal[4], uint8_t *rgba64);
bool ios_t18_mm_render(const int ids[4], const int pal[4], uint8_t *rgba64) {
    return s_copy ? ios_t18_mm_render_2(ids, pal, rgba64) : ios_t18_mm_render_1(ids, pal, rgba64);
}

bool ios_t18_mm_render_part_1(int id, char part, int pal, uint8_t *rgba64);
bool ios_t18_mm_render_part_2(int id, char part, int pal, uint8_t *rgba64);
bool ios_t18_mm_render_part(int id, char part, int pal, uint8_t *rgba64) {
    return s_copy ? ios_t18_mm_render_part_2(id, part, pal, rgba64) : ios_t18_mm_render_part_1(id, part, pal, rgba64);
}

void ios_t18_mm_seed_1(uint32_t s);
void ios_t18_mm_seed_2(uint32_t s);
void ios_t18_mm_seed(uint32_t s) {
    if (s_copy) ios_t18_mm_seed_2(s); else ios_t18_mm_seed_1(s);
}

bool ios_t18_mm_begin_1(const ios_t18_mm_spec *spec, int from);
bool ios_t18_mm_begin_2(const ios_t18_mm_spec *spec, int from);
bool ios_t18_mm_begin(const ios_t18_mm_spec *spec, int from) {
    return s_copy ? ios_t18_mm_begin_2(spec, from) : ios_t18_mm_begin_1(spec, from);
}

void ios_t18_mm_cancel_1(void);
void ios_t18_mm_cancel_2(void);
void ios_t18_mm_cancel(void) {
    if (s_copy) ios_t18_mm_cancel_2(); else ios_t18_mm_cancel_1();
}

bool ios_t18_mm_active_1(void);
bool ios_t18_mm_active_2(void);
bool ios_t18_mm_active(void) {
    return s_copy ? ios_t18_mm_active_2() : ios_t18_mm_active_1();
}

void ios_t18_mm_run_ms_1(void);
void ios_t18_mm_run_ms_2(void);
void ios_t18_mm_run_ms(void) {
    if (s_copy) ios_t18_mm_run_ms_2(); else ios_t18_mm_run_ms_1();
}

int ios_t18_mm_state_1(void);
int ios_t18_mm_state_2(void);
int ios_t18_mm_state(void) {
    return s_copy ? ios_t18_mm_state_2() : ios_t18_mm_state_1();
}

int ios_t18_mm_error_1(void);
int ios_t18_mm_error_2(void);
int ios_t18_mm_error(void) {
    return s_copy ? ios_t18_mm_error_2() : ios_t18_mm_error_1();
}

int ios_t18_mm_progress_1(void);
int ios_t18_mm_progress_2(void);
int ios_t18_mm_progress(void) {
    return s_copy ? ios_t18_mm_progress_2() : ios_t18_mm_progress_1();
}

int ios_t18_mm_tama_stage_1(void);
int ios_t18_mm_tama_stage_2(void);
int ios_t18_mm_tama_stage(void) {
    return s_copy ? ios_t18_mm_tama_stage_2() : ios_t18_mm_tama_stage_1();
}

uint32_t ios_t18_dl_scan_1(const uint8_t *bytes, uint32_t n, uint32_t at, uint32_t *start, uint32_t *len, int *kind);
uint32_t ios_t18_dl_scan_2(const uint8_t *bytes, uint32_t n, uint32_t at, uint32_t *start, uint32_t *len, int *kind);
uint32_t ios_t18_dl_scan(const uint8_t *bytes, uint32_t n, uint32_t at, uint32_t *start, uint32_t *len, int *kind) {
    return s_copy ? ios_t18_dl_scan_2(bytes, n, at, start, len, kind) : ios_t18_dl_scan_1(bytes, n, at, start, len, kind);
}

int ios_t18_dl_add_1(const uint8_t *rec, uint32_t len, int count);
int ios_t18_dl_add_2(const uint8_t *rec, uint32_t len, int count);
int ios_t18_dl_add(const uint8_t *rec, uint32_t len, int count) {
    return s_copy ? ios_t18_dl_add_2(rec, len, count) : ios_t18_dl_add_1(rec, len, count);
}

int ios_t18_dl_slot_count_1(int kind);
int ios_t18_dl_slot_count_2(int kind);
int ios_t18_dl_slot_count(int kind) {
    return s_copy ? ios_t18_dl_slot_count_2(kind) : ios_t18_dl_slot_count_1(kind);
}

int ios_t18_dl_slot_1(int kind, int n, char *name, int name_max, char *file, int file_max);
int ios_t18_dl_slot_2(int kind, int n, char *name, int name_max, char *file, int file_max);
int ios_t18_dl_slot(int kind, int n, char *name, int name_max, char *file, int file_max) {
    return s_copy ? ios_t18_dl_slot_2(kind, n, name, name_max, file, file_max) : ios_t18_dl_slot_1(kind, n, name, name_max, file, file_max);
}

bool ios_t18_dl_remove_1(int kind, int n);
bool ios_t18_dl_remove_2(int kind, int n);
bool ios_t18_dl_remove(int kind, int n) {
    return s_copy ? ios_t18_dl_remove_2(kind, n) : ios_t18_dl_remove_1(kind, n);
}

void ios_t18_set_buttons_1(int mask);
void ios_t18_set_buttons_2(int mask);
void ios_t18_set_buttons(int mask) {
    if (s_copy) ios_t18_set_buttons_2(mask); else ios_t18_set_buttons_1(mask);
}

uint32_t ios_t18_get_frame_1(uint16_t *out);
uint32_t ios_t18_get_frame_2(uint16_t *out);
uint32_t ios_t18_get_frame(uint16_t *out) {
    return s_copy ? ios_t18_get_frame_2(out) : ios_t18_get_frame_1(out);
}

uint32_t ios_t18_get_frame_rgba_1(uint8_t *out);
uint32_t ios_t18_get_frame_rgba_2(uint8_t *out);
uint32_t ios_t18_get_frame_rgba(uint8_t *out) {
    return s_copy ? ios_t18_get_frame_rgba_2(out) : ios_t18_get_frame_rgba_1(out);
}

int ios_t18_backlight_1(void);
int ios_t18_backlight_2(void);
int ios_t18_backlight(void) {
    return s_copy ? ios_t18_backlight_2() : ios_t18_backlight_1();
}

uint32_t ios_t18_tone_hz_1(void);
uint32_t ios_t18_tone_hz_2(void);
uint32_t ios_t18_tone_hz(void) {
    return s_copy ? ios_t18_tone_hz_2() : ios_t18_tone_hz_1();
}

bool ios_t18_attention_1(void);
bool ios_t18_attention_2(void);
bool ios_t18_attention(void) {
    return s_copy ? ios_t18_attention_2() : ios_t18_attention_1();
}

bool ios_t18_run_calls_1(uint32_t us);
bool ios_t18_run_calls_2(uint32_t us);
bool ios_t18_run_calls(uint32_t us) {
    return s_copy ? ios_t18_run_calls_2(us) : ios_t18_run_calls_1(us);
}

double ios_t18_next_call_1(double from_secs, double max_secs, double enough_secs, double budget_secs, bool (*stop)(void *ctx), void *ctx, double *looked, double *grew);
double ios_t18_next_call_2(double from_secs, double max_secs, double enough_secs, double budget_secs, bool (*stop)(void *ctx), void *ctx, double *looked, double *grew);
double ios_t18_next_call(double from_secs, double max_secs, double enough_secs, double budget_secs, bool (*stop)(void *ctx), void *ctx, double *looked, double *grew) {
    return s_copy ? ios_t18_next_call_2(from_secs, max_secs, enough_secs, budget_secs, stop, ctx, looked, grew) : ios_t18_next_call_1(from_secs, max_secs, enough_secs, budget_secs, stop, ctx, looked, grew);
}

int ios_t18_stage_1(void);
int ios_t18_stage_2(void);
int ios_t18_stage(void) {
    return s_copy ? ios_t18_stage_2() : ios_t18_stage_1();
}

bool ios_t18_touched_1(void);
bool ios_t18_touched_2(void);
bool ios_t18_touched(void) {
    return s_copy ? ios_t18_touched_2() : ios_t18_touched_1();
}

bool ios_t18_power_1(void);
bool ios_t18_power_2(void);
bool ios_t18_power(void) {
    return s_copy ? ios_t18_power_2() : ios_t18_power_1();
}

void ios_t18_set_keep_awake_1(bool on);
void ios_t18_set_keep_awake_2(bool on);
void ios_t18_set_keep_awake(bool on) {
    if (s_copy) ios_t18_set_keep_awake_2(on); else ios_t18_set_keep_awake_1(on);
}

bool ios_t18_can_keep_awake_1(void);
bool ios_t18_can_keep_awake_2(void);
bool ios_t18_can_keep_awake(void) {
    return s_copy ? ios_t18_can_keep_awake_2() : ios_t18_can_keep_awake_1();
}

void ios_t18_set_cpu_boost_1(int k);
void ios_t18_set_cpu_boost_2(int k);
void ios_t18_set_cpu_boost(int k) {
    if (s_copy) ios_t18_set_cpu_boost_2(k); else ios_t18_set_cpu_boost_1(k);
}

void ios_t18_set_clock_mult_1(int k);
void ios_t18_set_clock_mult_2(int k);
void ios_t18_set_clock_mult(int k) {
    if (s_copy) ios_t18_set_clock_mult_2(k); else ios_t18_set_clock_mult_1(k);
}

bool ios_t18_draw_for_peek_1(void);
bool ios_t18_draw_for_peek_2(void);
bool ios_t18_draw_for_peek(void) {
    return s_copy ? ios_t18_draw_for_peek_2() : ios_t18_draw_for_peek_1();
}

void ios_t18_set_time_1(int y, int mo, int d, int h, int mi, int s);
void ios_t18_set_time_2(int y, int mo, int d, int h, int mi, int s);
void ios_t18_set_time(int y, int mo, int d, int h, int mi, int s) {
    if (s_copy) ios_t18_set_time_2(y, mo, d, h, mi, s); else ios_t18_set_time_1(y, mo, d, h, mi, s);
}

void ios_t18_get_time_1(int out6[6]);
void ios_t18_get_time_2(int out6[6]);
void ios_t18_get_time(int out6[6]) {
    if (s_copy) ios_t18_get_time_2(out6); else ios_t18_get_time_1(out6);
}

int ios_t18_get_points_1(void);
int ios_t18_get_points_2(void);
int ios_t18_get_points(void) {
    return s_copy ? ios_t18_get_points_2() : ios_t18_get_points_1();
}

bool ios_t18_set_owner_name_1(const uint8_t *pairs, uint32_t len);
bool ios_t18_set_owner_name_2(const uint8_t *pairs, uint32_t len);
bool ios_t18_set_owner_name(const uint8_t *pairs, uint32_t len) {
    return s_copy ? ios_t18_set_owner_name_2(pairs, len) : ios_t18_set_owner_name_1(pairs, len);
}

bool ios_t18_set_points_1(int value);
bool ios_t18_set_points_2(int value);
bool ios_t18_set_points(int value) {
    return s_copy ? ios_t18_set_points_2(value) : ios_t18_set_points_1(value);
}

bool ios_t18_fill_hearts_1(void);
bool ios_t18_fill_hearts_2(void);
bool ios_t18_fill_hearts(void) {
    return s_copy ? ios_t18_fill_hearts_2() : ios_t18_fill_hearts_1();
}

int ios_t18_pet_stats_1(void);
int ios_t18_pet_stats_2(void);
int ios_t18_pet_stats(void) {
    return s_copy ? ios_t18_pet_stats_2() : ios_t18_pet_stats_1();
}

double ios_t18_fill_hearts_closed_1(void);
double ios_t18_fill_hearts_closed_2(void);
double ios_t18_fill_hearts_closed(void) {
    return s_copy ? ios_t18_fill_hearts_closed_2() : ios_t18_fill_hearts_closed_1();
}

uint32_t ios_t18_save_state_1(uint8_t *buf, uint32_t len);
uint32_t ios_t18_save_state_2(uint8_t *buf, uint32_t len);
uint32_t ios_t18_save_state(uint8_t *buf, uint32_t len) {
    return s_copy ? ios_t18_save_state_2(buf, len) : ios_t18_save_state_1(buf, len);
}

bool ios_t18_load_state_1(const uint8_t *buf, uint32_t len);
bool ios_t18_load_state_2(const uint8_t *buf, uint32_t len);
bool ios_t18_load_state(const uint8_t *buf, uint32_t len) {
    return s_copy ? ios_t18_load_state_2(buf, len) : ios_t18_load_state_1(buf, len);
}

uint32_t ios_t18_flash_save_1(uint8_t *buf, uint32_t len);
uint32_t ios_t18_flash_save_2(uint8_t *buf, uint32_t len);
uint32_t ios_t18_flash_save(uint8_t *buf, uint32_t len) {
    return s_copy ? ios_t18_flash_save_2(buf, len) : ios_t18_flash_save_1(buf, len);
}

bool ios_t18_flash_load_1(const uint8_t *buf, uint32_t len);
bool ios_t18_flash_load_2(const uint8_t *buf, uint32_t len);
bool ios_t18_flash_load(const uint8_t *buf, uint32_t len) {
    return s_copy ? ios_t18_flash_load_2(buf, len) : ios_t18_flash_load_1(buf, len);
}
