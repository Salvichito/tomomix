/* Written by Tools/two_copies.py, which says what it's for. */
#include "ios_smart.h"

static _Thread_local int s_copy;

int ios_smart_use_copy(int copy) {
    int before = s_copy;
    s_copy = copy;
    return before;
}

bool ios_smart_start_1(const uint8_t *rom, uint32_t len);
bool ios_smart_start_2(const uint8_t *rom, uint32_t len);
bool ios_smart_start(const uint8_t *rom, uint32_t len) {
    return s_copy ? ios_smart_start_2(rom, len) : ios_smart_start_1(rom, len);
}

void ios_smart_stop_1(void);
void ios_smart_stop_2(void);
void ios_smart_stop(void) {
    if (s_copy) ios_smart_stop_2(); else ios_smart_stop_1();
}

void ios_smart_set_buttons_1(int mask);
void ios_smart_set_buttons_2(int mask);
void ios_smart_set_buttons(int mask) {
    if (s_copy) ios_smart_set_buttons_2(mask); else ios_smart_set_buttons_1(mask);
}

uint32_t ios_smart_run_frames_1(uint32_t frames, uint32_t max_ms);
uint32_t ios_smart_run_frames_2(uint32_t frames, uint32_t max_ms);
uint32_t ios_smart_run_frames(uint32_t frames, uint32_t max_ms) {
    return s_copy ? ios_smart_run_frames_2(frames, max_ms) : ios_smart_run_frames_1(frames, max_ms);
}

void ios_smart_set_speed_1(uint32_t k);
void ios_smart_set_speed_2(uint32_t k);
void ios_smart_set_speed(uint32_t k) {
    if (s_copy) ios_smart_set_speed_2(k); else ios_smart_set_speed_1(k);
}

bool ios_smart_take_call_1(void);
bool ios_smart_take_call_2(void);
bool ios_smart_take_call(void) {
    return s_copy ? ios_smart_take_call_2() : ios_smart_take_call_1();
}

int ios_smart_take_news_1(void);
int ios_smart_take_news_2(void);
int ios_smart_take_news(void) {
    return s_copy ? ios_smart_take_news_2() : ios_smart_take_news_1();
}

int ios_smart_stage_1(void);
int ios_smart_stage_2(void);
int ios_smart_stage(void) {
    return s_copy ? ios_smart_stage_2() : ios_smart_stage_1();
}

void ios_smart_skip_fades_1(bool on);
void ios_smart_skip_fades_2(bool on);
void ios_smart_skip_fades(bool on) {
    if (s_copy) ios_smart_skip_fades_2(on); else ios_smart_skip_fades_1(on);
}

uint32_t ios_smart_get_frame_rgba_1(uint8_t *out);
uint32_t ios_smart_get_frame_rgba_2(uint8_t *out);
uint32_t ios_smart_get_frame_rgba(uint8_t *out) {
    return s_copy ? ios_smart_get_frame_rgba_2(out) : ios_smart_get_frame_rgba_1(out);
}

void ios_smart_catch_up_1(int64_t seconds);
void ios_smart_catch_up_2(int64_t seconds);
void ios_smart_catch_up(int64_t seconds) {
    if (s_copy) ios_smart_catch_up_2(seconds); else ios_smart_catch_up_1(seconds);
}

bool ios_smart_catching_up_1(void);
bool ios_smart_catching_up_2(void);
bool ios_smart_catching_up(void) {
    return s_copy ? ios_smart_catching_up_2() : ios_smart_catching_up_1();
}

int64_t ios_smart_owed_seconds_1(void);
int64_t ios_smart_owed_seconds_2(void);
int64_t ios_smart_owed_seconds(void) {
    return s_copy ? ios_smart_owed_seconds_2() : ios_smart_owed_seconds_1();
}

void ios_smart_set_clock_1(int64_t local_epoch);
void ios_smart_set_clock_2(int64_t local_epoch);
void ios_smart_set_clock(int64_t local_epoch) {
    if (s_copy) ios_smart_set_clock_2(local_epoch); else ios_smart_set_clock_1(local_epoch);
}

bool ios_smart_fill_hearts_1(void);
bool ios_smart_fill_hearts_2(void);
bool ios_smart_fill_hearts(void) {
    return s_copy ? ios_smart_fill_hearts_2() : ios_smart_fill_hearts_1();
}

int ios_smart_pet_stats_1(void);
int ios_smart_pet_stats_2(void);
int ios_smart_pet_stats(void) {
    return s_copy ? ios_smart_pet_stats_2() : ios_smart_pet_stats_1();
}

bool ios_smart_set_points_1(int value);
bool ios_smart_set_points_2(int value);
bool ios_smart_set_points(int value) {
    return s_copy ? ios_smart_set_points_2(value) : ios_smart_set_points_1(value);
}

bool ios_smart_set_owner_name_1(const uint8_t codes[8]);
bool ios_smart_set_owner_name_2(const uint8_t codes[8]);
bool ios_smart_set_owner_name(const uint8_t codes[8]) {
    return s_copy ? ios_smart_set_owner_name_2(codes) : ios_smart_set_owner_name_1(codes);
}

void ios_smart_link_enable_1(bool on);
void ios_smart_link_enable_2(bool on);
void ios_smart_link_enable(bool on) {
    if (s_copy) ios_smart_link_enable_2(on); else ios_smart_link_enable_1(on);
}

void ios_smart_link_give_1(const uint8_t *events, uint32_t len);
void ios_smart_link_give_2(const uint8_t *events, uint32_t len);
void ios_smart_link_give(const uint8_t *events, uint32_t len) {
    if (s_copy) ios_smart_link_give_2(events, len); else ios_smart_link_give_1(events, len);
}

uint32_t ios_smart_link_take_1(uint8_t *out, uint32_t max);
uint32_t ios_smart_link_take_2(uint8_t *out, uint32_t max);
uint32_t ios_smart_link_take(uint8_t *out, uint32_t max) {
    return s_copy ? ios_smart_link_take_2(out, max) : ios_smart_link_take_1(out, max);
}

void ios_smart_touch_1(int quad);
void ios_smart_touch_2(int quad);
void ios_smart_touch(int quad) {
    if (s_copy) ios_smart_touch_2(quad); else ios_smart_touch_1(quad);
}

void ios_smart_motion_1(float x, float y, float z);
void ios_smart_motion_2(float x, float y, float z);
void ios_smart_motion(float x, float y, float z) {
    if (s_copy) ios_smart_motion_2(x, y, z); else ios_smart_motion_1(x, y, z);
}

void ios_smart_shake_1(bool on);
void ios_smart_shake_2(bool on);
void ios_smart_shake(bool on) {
    if (s_copy) ios_smart_shake_2(on); else ios_smart_shake_1(on);
}

void ios_smart_mic_level_1(float level);
void ios_smart_mic_level_2(float level);
void ios_smart_mic_level(float level) {
    if (s_copy) ios_smart_mic_level_2(level); else ios_smart_mic_level_1(level);
}

void ios_smart_sound_live_1(bool on, uint32_t sample_rate);
void ios_smart_sound_live_2(bool on, uint32_t sample_rate);
void ios_smart_sound_live(bool on, uint32_t sample_rate) {
    if (s_copy) ios_smart_sound_live_2(on, sample_rate); else ios_smart_sound_live_1(on, sample_rate);
}

void ios_smart_sound_capture_1(bool on);
void ios_smart_sound_capture_2(bool on);
void ios_smart_sound_capture(bool on) {
    if (s_copy) ios_smart_sound_capture_2(on); else ios_smart_sound_capture_1(on);
}

void ios_smart_sound_speed_1(uint32_t k);
void ios_smart_sound_speed_2(uint32_t k);
void ios_smart_sound_speed(uint32_t k) {
    if (s_copy) ios_smart_sound_speed_2(k); else ios_smart_sound_speed_1(k);
}

uint32_t ios_smart_sound_pull_1(int16_t *out, uint32_t n, uint32_t target);
uint32_t ios_smart_sound_pull_2(int16_t *out, uint32_t n, uint32_t target);
uint32_t ios_smart_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
    return s_copy ? ios_smart_sound_pull_2(out, n, target) : ios_smart_sound_pull_1(out, n, target);
}

bool ios_smart_sound_busy_1(void);
bool ios_smart_sound_busy_2(void);
bool ios_smart_sound_busy(void) {
    return s_copy ? ios_smart_sound_busy_2() : ios_smart_sound_busy_1();
}

void ios_smart_sound_skip_to_1(uint32_t keep);
void ios_smart_sound_skip_to_2(uint32_t keep);
void ios_smart_sound_skip_to(uint32_t keep) {
    if (s_copy) ios_smart_sound_skip_to_2(keep); else ios_smart_sound_skip_to_1(keep);
}

int ios_smart_card_check_1(const uint8_t *data, uint32_t len);
int ios_smart_card_check_2(const uint8_t *data, uint32_t len);
int ios_smart_card_check(const uint8_t *data, uint32_t len) {
    return s_copy ? ios_smart_card_check_2(data, len) : ios_smart_card_check_1(data, len);
}

bool ios_smart_card_insert_1(const uint8_t *data, uint32_t len);
bool ios_smart_card_insert_2(const uint8_t *data, uint32_t len);
bool ios_smart_card_insert(const uint8_t *data, uint32_t len) {
    return s_copy ? ios_smart_card_insert_2(data, len) : ios_smart_card_insert_1(data, len);
}

void ios_smart_card_eject_1(void);
void ios_smart_card_eject_2(void);
void ios_smart_card_eject(void) {
    if (s_copy) ios_smart_card_eject_2(); else ios_smart_card_eject_1();
}

uint32_t ios_smart_save_state_1(uint8_t *buf, uint32_t len);
uint32_t ios_smart_save_state_2(uint8_t *buf, uint32_t len);
uint32_t ios_smart_save_state(uint8_t *buf, uint32_t len) {
    return s_copy ? ios_smart_save_state_2(buf, len) : ios_smart_save_state_1(buf, len);
}

bool ios_smart_load_state_1(const uint8_t *buf, uint32_t len);
bool ios_smart_load_state_2(const uint8_t *buf, uint32_t len);
bool ios_smart_load_state(const uint8_t *buf, uint32_t len) {
    return s_copy ? ios_smart_load_state_2(buf, len) : ios_smart_load_state_1(buf, len);
}

uint32_t ios_smart_save_game_1(uint8_t *buf, uint32_t len);
uint32_t ios_smart_save_game_2(uint8_t *buf, uint32_t len);
uint32_t ios_smart_save_game(uint8_t *buf, uint32_t len) {
    return s_copy ? ios_smart_save_game_2(buf, len) : ios_smart_save_game_1(buf, len);
}

bool ios_smart_load_game_1(const uint8_t *buf, uint32_t len);
bool ios_smart_load_game_2(const uint8_t *buf, uint32_t len);
bool ios_smart_load_game(const uint8_t *buf, uint32_t len) {
    return s_copy ? ios_smart_load_game_2(buf, len) : ios_smart_load_game_1(buf, len);
}

bool ios_smart_validate_save_1(const uint8_t *rom, uint32_t rom_len, const uint8_t *game, uint32_t game_len, const uint8_t *state, uint32_t state_len);
bool ios_smart_validate_save_2(const uint8_t *rom, uint32_t rom_len, const uint8_t *game, uint32_t game_len, const uint8_t *state, uint32_t state_len);
bool ios_smart_validate_save(const uint8_t *rom, uint32_t rom_len, const uint8_t *game, uint32_t game_len, const uint8_t *state, uint32_t state_len) {
    return s_copy ? ios_smart_validate_save_2(rom, rom_len, game, game_len, state, state_len) : ios_smart_validate_save_1(rom, rom_len, game, game_len, state, state_len);
}
