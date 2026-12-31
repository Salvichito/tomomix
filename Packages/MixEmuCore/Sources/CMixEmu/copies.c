/* Written by Tools/two_copies.py, which says what it's for. */
#include "ios_mix.h"

static _Thread_local int s_copy;

int ios_mix_use_copy(int copy) {
    int before = s_copy;
    s_copy = copy;
    return before;
}

bool ios_mix_is_firmware_1(const uint8_t *rom, uint32_t len);
bool ios_mix_is_firmware_2(const uint8_t *rom, uint32_t len);
bool ios_mix_is_firmware(const uint8_t *rom, uint32_t len) {
    return s_copy ? ios_mix_is_firmware_2(rom, len) : ios_mix_is_firmware_1(rom, len);
}

bool ios_mix_start_1(const uint8_t *rom, uint32_t len);
bool ios_mix_start_2(const uint8_t *rom, uint32_t len);
bool ios_mix_start(const uint8_t *rom, uint32_t len) {
    return s_copy ? ios_mix_start_2(rom, len) : ios_mix_start_1(rom, len);
}

void ios_mix_stop_1(void);
void ios_mix_stop_2(void);
void ios_mix_stop(void) {
    if (s_copy) ios_mix_stop_2(); else ios_mix_stop_1();
}

bool ios_mix_running_1(void);
bool ios_mix_running_2(void);
bool ios_mix_running(void) {
    return s_copy ? ios_mix_running_2() : ios_mix_running_1();
}

void ios_mix_set_wall_1(int64_t local_epoch);
void ios_mix_set_wall_2(int64_t local_epoch);
void ios_mix_set_wall(int64_t local_epoch) {
    if (s_copy) ios_mix_set_wall_2(local_epoch); else ios_mix_set_wall_1(local_epoch);
}

void ios_mix_set_clock_1(int64_t local_epoch);
void ios_mix_set_clock_2(int64_t local_epoch);
void ios_mix_set_clock(int64_t local_epoch) {
    if (s_copy) ios_mix_set_clock_2(local_epoch); else ios_mix_set_clock_1(local_epoch);
}

bool ios_mix_fill_hearts_1(void);
bool ios_mix_fill_hearts_2(void);
bool ios_mix_fill_hearts(void) {
    return s_copy ? ios_mix_fill_hearts_2() : ios_mix_fill_hearts_1();
}

int ios_mix_pet_stats_1(void);
int ios_mix_pet_stats_2(void);
int ios_mix_pet_stats(void) {
    return s_copy ? ios_mix_pet_stats_2() : ios_mix_pet_stats_1();
}

bool ios_mix_set_points_1(int value);
bool ios_mix_set_points_2(int value);
bool ios_mix_set_points(int value) {
    return s_copy ? ios_mix_set_points_2(value) : ios_mix_set_points_1(value);
}

bool ios_mix_set_owner_name_1(const uint8_t *pairs, uint32_t len);
bool ios_mix_set_owner_name_2(const uint8_t *pairs, uint32_t len);
bool ios_mix_set_owner_name(const uint8_t *pairs, uint32_t len) {
    return s_copy ? ios_mix_set_owner_name_2(pairs, len) : ios_mix_set_owner_name_1(pairs, len);
}

void ios_mix_set_speed_1(uint32_t k);
void ios_mix_set_speed_2(uint32_t k);
void ios_mix_set_speed(uint32_t k) {
    if (s_copy) ios_mix_set_speed_2(k); else ios_mix_set_speed_1(k);
}

bool ios_mix_take_call_1(void);
bool ios_mix_take_call_2(void);
bool ios_mix_take_call(void) {
    return s_copy ? ios_mix_take_call_2() : ios_mix_take_call_1();
}

int ios_mix_take_news_1(void);
int ios_mix_take_news_2(void);
int ios_mix_take_news(void) {
    return s_copy ? ios_mix_take_news_2() : ios_mix_take_news_1();
}

int ios_mix_stage_1(void);
int ios_mix_stage_2(void);
int ios_mix_stage(void) {
    return s_copy ? ios_mix_stage_2() : ios_mix_stage_1();
}

uint32_t ios_mix_run_frames_1(uint32_t frames, uint32_t max_ms);
uint32_t ios_mix_run_frames_2(uint32_t frames, uint32_t max_ms);
uint32_t ios_mix_run_frames(uint32_t frames, uint32_t max_ms) {
    return s_copy ? ios_mix_run_frames_2(frames, max_ms) : ios_mix_run_frames_1(frames, max_ms);
}

void ios_mix_link_enable_1(bool on);
void ios_mix_link_enable_2(bool on);
void ios_mix_link_enable(bool on) {
    if (s_copy) ios_mix_link_enable_2(on); else ios_mix_link_enable_1(on);
}

void ios_mix_link_plain_1(bool on);
void ios_mix_link_plain_2(bool on);
void ios_mix_link_plain(bool on) {
    if (s_copy) ios_mix_link_plain_2(on); else ios_mix_link_plain_1(on);
}

void ios_mix_link_give_1(const uint8_t *events, uint32_t len);
void ios_mix_link_give_2(const uint8_t *events, uint32_t len);
void ios_mix_link_give(const uint8_t *events, uint32_t len) {
    if (s_copy) ios_mix_link_give_2(events, len); else ios_mix_link_give_1(events, len);
}

uint32_t ios_mix_link_take_1(uint8_t *out, uint32_t max);
uint32_t ios_mix_link_take_2(uint8_t *out, uint32_t max);
uint32_t ios_mix_link_take(uint8_t *out, uint32_t max) {
    return s_copy ? ios_mix_link_take_2(out, max) : ios_mix_link_take_1(out, max);
}

void ios_mix_set_buttons_1(int mask);
void ios_mix_set_buttons_2(int mask);
void ios_mix_set_buttons(int mask) {
    if (s_copy) ios_mix_set_buttons_2(mask); else ios_mix_set_buttons_1(mask);
}

uint32_t ios_mix_get_frame_rgba_1(uint8_t *out);
uint32_t ios_mix_get_frame_rgba_2(uint8_t *out);
uint32_t ios_mix_get_frame_rgba(uint8_t *out) {
    return s_copy ? ios_mix_get_frame_rgba_2(out) : ios_mix_get_frame_rgba_1(out);
}

bool ios_mix_draw_for_peek_1(void);
bool ios_mix_draw_for_peek_2(void);
bool ios_mix_draw_for_peek(void) {
    return s_copy ? ios_mix_draw_for_peek_2() : ios_mix_draw_for_peek_1();
}

void ios_mix_catch_up_1(int64_t seconds);
void ios_mix_catch_up_2(int64_t seconds);
void ios_mix_catch_up(int64_t seconds) {
    if (s_copy) ios_mix_catch_up_2(seconds); else ios_mix_catch_up_1(seconds);
}

bool ios_mix_catching_up_1(void);
bool ios_mix_catching_up_2(void);
bool ios_mix_catching_up(void) {
    return s_copy ? ios_mix_catching_up_2() : ios_mix_catching_up_1();
}

int64_t ios_mix_catch_up_end_1(bool looking_ahead);
int64_t ios_mix_catch_up_end_2(bool looking_ahead);
int64_t ios_mix_catch_up_end(bool looking_ahead) {
    return s_copy ? ios_mix_catch_up_end_2(looking_ahead) : ios_mix_catch_up_end_1(looking_ahead);
}

int64_t ios_mix_owed_seconds_1(void);
int64_t ios_mix_owed_seconds_2(void);
int64_t ios_mix_owed_seconds(void) {
    return s_copy ? ios_mix_owed_seconds_2() : ios_mix_owed_seconds_1();
}

void ios_mix_sound_live_1(bool on, uint32_t sample_rate);
void ios_mix_sound_live_2(bool on, uint32_t sample_rate);
void ios_mix_sound_live(bool on, uint32_t sample_rate) {
    if (s_copy) ios_mix_sound_live_2(on, sample_rate); else ios_mix_sound_live_1(on, sample_rate);
}

void ios_mix_sound_capture_1(bool on);
void ios_mix_sound_capture_2(bool on);
void ios_mix_sound_capture(bool on) {
    if (s_copy) ios_mix_sound_capture_2(on); else ios_mix_sound_capture_1(on);
}

void ios_mix_sound_speed_1(uint32_t k);
void ios_mix_sound_speed_2(uint32_t k);
void ios_mix_sound_speed(uint32_t k) {
    if (s_copy) ios_mix_sound_speed_2(k); else ios_mix_sound_speed_1(k);
}

uint32_t ios_mix_sound_pull_1(int16_t *out, uint32_t n, uint32_t target);
uint32_t ios_mix_sound_pull_2(int16_t *out, uint32_t n, uint32_t target);
uint32_t ios_mix_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
    return s_copy ? ios_mix_sound_pull_2(out, n, target) : ios_mix_sound_pull_1(out, n, target);
}

bool ios_mix_sound_busy_1(void);
bool ios_mix_sound_busy_2(void);
bool ios_mix_sound_busy(void) {
    return s_copy ? ios_mix_sound_busy_2() : ios_mix_sound_busy_1();
}

void ios_mix_sound_skip_to_1(uint32_t keep);
void ios_mix_sound_skip_to_2(uint32_t keep);
void ios_mix_sound_skip_to(uint32_t keep) {
    if (s_copy) ios_mix_sound_skip_to_2(keep); else ios_mix_sound_skip_to_1(keep);
}

uint32_t ios_mix_save_state_1(uint8_t *buf, uint32_t len);
uint32_t ios_mix_save_state_2(uint8_t *buf, uint32_t len);
uint32_t ios_mix_save_state(uint8_t *buf, uint32_t len) {
    return s_copy ? ios_mix_save_state_2(buf, len) : ios_mix_save_state_1(buf, len);
}

bool ios_mix_load_state_1(const uint8_t *buf, uint32_t len);
bool ios_mix_load_state_2(const uint8_t *buf, uint32_t len);
bool ios_mix_load_state(const uint8_t *buf, uint32_t len) {
    return s_copy ? ios_mix_load_state_2(buf, len) : ios_mix_load_state_1(buf, len);
}

uint32_t ios_mix_save_game_1(uint8_t *buf, uint32_t len);
uint32_t ios_mix_save_game_2(uint8_t *buf, uint32_t len);
uint32_t ios_mix_save_game(uint8_t *buf, uint32_t len) {
    return s_copy ? ios_mix_save_game_2(buf, len) : ios_mix_save_game_1(buf, len);
}

bool ios_mix_load_game_1(const uint8_t *buf, uint32_t len);
bool ios_mix_load_game_2(const uint8_t *buf, uint32_t len);
bool ios_mix_load_game(const uint8_t *buf, uint32_t len) {
    return s_copy ? ios_mix_load_game_2(buf, len) : ios_mix_load_game_1(buf, len);
}

int64_t ios_mix_saved_wall_1(void);
int64_t ios_mix_saved_wall_2(void);
int64_t ios_mix_saved_wall(void) {
    return s_copy ? ios_mix_saved_wall_2() : ios_mix_saved_wall_1();
}
