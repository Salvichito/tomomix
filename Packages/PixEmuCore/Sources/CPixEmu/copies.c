/* Written by Tools/two_copies.py, which says what it's for. */
#include "ios_pix.h"

static _Thread_local int s_copy;

int ios_pix_use_copy(int copy) {
    int before = s_copy;
    s_copy = copy;
    return before;
}

bool ios_pix_start_1(const uint8_t *rom, uint32_t len);
bool ios_pix_start_2(const uint8_t *rom, uint32_t len);
bool ios_pix_start(const uint8_t *rom, uint32_t len) {
    return s_copy ? ios_pix_start_2(rom, len) : ios_pix_start_1(rom, len);
}

void ios_pix_stop_1(void);
void ios_pix_stop_2(void);
void ios_pix_stop(void) {
    if (s_copy) ios_pix_stop_2(); else ios_pix_stop_1();
}

void ios_pix_set_buttons_1(int mask);
void ios_pix_set_buttons_2(int mask);
void ios_pix_set_buttons(int mask) {
    if (s_copy) ios_pix_set_buttons_2(mask); else ios_pix_set_buttons_1(mask);
}

void ios_pix_set_clock_1(int64_t local_epoch);
void ios_pix_set_clock_2(int64_t local_epoch);
void ios_pix_set_clock(int64_t local_epoch) {
    if (s_copy) ios_pix_set_clock_2(local_epoch); else ios_pix_set_clock_1(local_epoch);
}

void ios_pix_fill_hearts_1(void);
void ios_pix_fill_hearts_2(void);
void ios_pix_fill_hearts(void) {
    if (s_copy) ios_pix_fill_hearts_2(); else ios_pix_fill_hearts_1();
}

int ios_pix_pet_stats_1(void);
int ios_pix_pet_stats_2(void);
int ios_pix_pet_stats(void) {
    return s_copy ? ios_pix_pet_stats_2() : ios_pix_pet_stats_1();
}

double ios_pix_fill_hearts_closed_1(void);
double ios_pix_fill_hearts_closed_2(void);
double ios_pix_fill_hearts_closed(void) {
    return s_copy ? ios_pix_fill_hearts_closed_2() : ios_pix_fill_hearts_closed_1();
}

void ios_pix_set_points_1(int value);
void ios_pix_set_points_2(int value);
void ios_pix_set_points(int value) {
    if (s_copy) ios_pix_set_points_2(value); else ios_pix_set_points_1(value);
}

void ios_pix_set_owner_name_1(const uint16_t codes[9]);
void ios_pix_set_owner_name_2(const uint16_t codes[9]);
void ios_pix_set_owner_name(const uint16_t codes[9]) {
    if (s_copy) ios_pix_set_owner_name_2(codes); else ios_pix_set_owner_name_1(codes);
}

void ios_pix_set_speed_1(uint32_t k);
void ios_pix_set_speed_2(uint32_t k);
void ios_pix_set_speed(uint32_t k) {
    if (s_copy) ios_pix_set_speed_2(k); else ios_pix_set_speed_1(k);
}

bool ios_pix_take_call_1(void);
bool ios_pix_take_call_2(void);
bool ios_pix_take_call(void) {
    return s_copy ? ios_pix_take_call_2() : ios_pix_take_call_1();
}

int ios_pix_take_news_1(void);
int ios_pix_take_news_2(void);
int ios_pix_take_news(void) {
    return s_copy ? ios_pix_take_news_2() : ios_pix_take_news_1();
}

int ios_pix_stage_1(void);
int ios_pix_stage_2(void);
int ios_pix_stage(void) {
    return s_copy ? ios_pix_stage_2() : ios_pix_stage_1();
}

uint32_t ios_pix_run_frames_1(uint32_t frames, uint32_t max_ms);
uint32_t ios_pix_run_frames_2(uint32_t frames, uint32_t max_ms);
uint32_t ios_pix_run_frames(uint32_t frames, uint32_t max_ms) {
    return s_copy ? ios_pix_run_frames_2(frames, max_ms) : ios_pix_run_frames_1(frames, max_ms);
}

uint32_t ios_pix_get_frame_rgba_1(uint8_t *out);
uint32_t ios_pix_get_frame_rgba_2(uint8_t *out);
uint32_t ios_pix_get_frame_rgba(uint8_t *out) {
    return s_copy ? ios_pix_get_frame_rgba_2(out) : ios_pix_get_frame_rgba_1(out);
}

uint32_t ios_pix_advance_1(uint32_t frames);
uint32_t ios_pix_advance_2(uint32_t frames);
uint32_t ios_pix_advance(uint32_t frames) {
    return s_copy ? ios_pix_advance_2(frames) : ios_pix_advance_1(frames);
}

bool ios_pix_camera_active_1(void);
bool ios_pix_camera_active_2(void);
bool ios_pix_camera_active(void) {
    return s_copy ? ios_pix_camera_active_2() : ios_pix_camera_active_1();
}

void ios_pix_camera_bgra_1(const uint8_t *bytes, uint32_t stride);
void ios_pix_camera_bgra_2(const uint8_t *bytes, uint32_t stride);
void ios_pix_camera_bgra(const uint8_t *bytes, uint32_t stride) {
    if (s_copy) ios_pix_camera_bgra_2(bytes, stride); else ios_pix_camera_bgra_1(bytes, stride);
}

void ios_pix_camera_nv21_1(const uint8_t *bytes, int width, int height, int rotation, bool mirror);
void ios_pix_camera_nv21_2(const uint8_t *bytes, int width, int height, int rotation, bool mirror);
void ios_pix_camera_nv21(const uint8_t *bytes, int width, int height, int rotation, bool mirror) {
    if (s_copy) ios_pix_camera_nv21_2(bytes, width, height, rotation, mirror); else ios_pix_camera_nv21_1(bytes, width, height, rotation, mirror);
}

void ios_pix_camera_reset_1(void);
void ios_pix_camera_reset_2(void);
void ios_pix_camera_reset(void) {
    if (s_copy) ios_pix_camera_reset_2(); else ios_pix_camera_reset_1();
}

void ios_pix_link_enable_1(bool on);
void ios_pix_link_enable_2(bool on);
void ios_pix_link_enable(bool on) {
    if (s_copy) ios_pix_link_enable_2(on); else ios_pix_link_enable_1(on);
}

void ios_pix_link_give_1(const uint8_t *events, uint32_t len);
void ios_pix_link_give_2(const uint8_t *events, uint32_t len);
void ios_pix_link_give(const uint8_t *events, uint32_t len) {
    if (s_copy) ios_pix_link_give_2(events, len); else ios_pix_link_give_1(events, len);
}

uint32_t ios_pix_link_take_1(uint8_t *out, uint32_t max);
uint32_t ios_pix_link_take_2(uint8_t *out, uint32_t max);
uint32_t ios_pix_link_take(uint8_t *out, uint32_t max) {
    return s_copy ? ios_pix_link_take_2(out, max) : ios_pix_link_take_1(out, max);
}

int ios_pix_firmware_1(const uint8_t *rom, uint32_t len);
int ios_pix_firmware_2(const uint8_t *rom, uint32_t len);
int ios_pix_firmware(const uint8_t *rom, uint32_t len) {
    return s_copy ? ios_pix_firmware_2(rom, len) : ios_pix_firmware_1(rom, len);
}

bool ios_pix_is_v3_1(const uint8_t *rom, uint32_t len);
bool ios_pix_is_v3_2(const uint8_t *rom, uint32_t len);
bool ios_pix_is_v3(const uint8_t *rom, uint32_t len) {
    return s_copy ? ios_pix_is_v3_2(rom, len) : ios_pix_is_v3_1(rom, len);
}

void ios_pix_gesture_1(int gesture);
void ios_pix_gesture_2(int gesture);
void ios_pix_gesture(int gesture) {
    if (s_copy) ios_pix_gesture_2(gesture); else ios_pix_gesture_1(gesture);
}

int ios_pix_touch_1(float x);
int ios_pix_touch_2(float x);
int ios_pix_touch(float x) {
    return s_copy ? ios_pix_touch_2(x) : ios_pix_touch_1(x);
}

void ios_pix_touch_all_1(void);
void ios_pix_touch_all_2(void);
void ios_pix_touch_all(void) {
    if (s_copy) ios_pix_touch_all_2(); else ios_pix_touch_all_1();
}

void ios_pix_shutter_1(bool down);
void ios_pix_shutter_2(bool down);
void ios_pix_shutter(bool down) {
    if (s_copy) ios_pix_shutter_2(down); else ios_pix_shutter_1(down);
}

void ios_pix_sound_live_1(bool on, uint32_t sample_rate);
void ios_pix_sound_live_2(bool on, uint32_t sample_rate);
void ios_pix_sound_live(bool on, uint32_t sample_rate) {
    if (s_copy) ios_pix_sound_live_2(on, sample_rate); else ios_pix_sound_live_1(on, sample_rate);
}

void ios_pix_sound_capture_1(bool on);
void ios_pix_sound_capture_2(bool on);
void ios_pix_sound_capture(bool on) {
    if (s_copy) ios_pix_sound_capture_2(on); else ios_pix_sound_capture_1(on);
}

void ios_pix_sound_speed_1(uint32_t k);
void ios_pix_sound_speed_2(uint32_t k);
void ios_pix_sound_speed(uint32_t k) {
    if (s_copy) ios_pix_sound_speed_2(k); else ios_pix_sound_speed_1(k);
}

uint32_t ios_pix_sound_pull_1(int16_t *out, uint32_t n, uint32_t target);
uint32_t ios_pix_sound_pull_2(int16_t *out, uint32_t n, uint32_t target);
uint32_t ios_pix_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
    return s_copy ? ios_pix_sound_pull_2(out, n, target) : ios_pix_sound_pull_1(out, n, target);
}

bool ios_pix_sound_busy_1(void);
bool ios_pix_sound_busy_2(void);
bool ios_pix_sound_busy(void) {
    return s_copy ? ios_pix_sound_busy_2() : ios_pix_sound_busy_1();
}

void ios_pix_sound_skip_to_1(uint32_t keep);
void ios_pix_sound_skip_to_2(uint32_t keep);
void ios_pix_sound_skip_to(uint32_t keep) {
    if (s_copy) ios_pix_sound_skip_to_2(keep); else ios_pix_sound_skip_to_1(keep);
}

uint32_t ios_pix_save_state_1(uint8_t *buf, uint32_t len);
uint32_t ios_pix_save_state_2(uint8_t *buf, uint32_t len);
uint32_t ios_pix_save_state(uint8_t *buf, uint32_t len) {
    return s_copy ? ios_pix_save_state_2(buf, len) : ios_pix_save_state_1(buf, len);
}

bool ios_pix_load_state_1(const uint8_t *buf, uint32_t len);
bool ios_pix_load_state_2(const uint8_t *buf, uint32_t len);
bool ios_pix_load_state(const uint8_t *buf, uint32_t len) {
    return s_copy ? ios_pix_load_state_2(buf, len) : ios_pix_load_state_1(buf, len);
}

uint32_t ios_pix_save_game_1(uint8_t *buf, uint32_t len);
uint32_t ios_pix_save_game_2(uint8_t *buf, uint32_t len);
uint32_t ios_pix_save_game(uint8_t *buf, uint32_t len) {
    return s_copy ? ios_pix_save_game_2(buf, len) : ios_pix_save_game_1(buf, len);
}

bool ios_pix_load_game_1(const uint8_t *buf, uint32_t len);
bool ios_pix_load_game_2(const uint8_t *buf, uint32_t len);
bool ios_pix_load_game(const uint8_t *buf, uint32_t len) {
    return s_copy ? ios_pix_load_game_2(buf, len) : ios_pix_load_game_1(buf, len);
}

bool ios_pix_validate_save_1(const uint8_t *rom, uint32_t rom_len, const uint8_t *game, uint32_t game_len, const uint8_t *state, uint32_t state_len);
bool ios_pix_validate_save_2(const uint8_t *rom, uint32_t rom_len, const uint8_t *game, uint32_t game_len, const uint8_t *state, uint32_t state_len);
bool ios_pix_validate_save(const uint8_t *rom, uint32_t rom_len, const uint8_t *game, uint32_t game_len, const uint8_t *state, uint32_t state_len) {
    return s_copy ? ios_pix_validate_save_2(rom, rom_len, game, game_len, state, state_len) : ios_pix_validate_save_1(rom, rom_len, game, game_len, state, state_len);
}
