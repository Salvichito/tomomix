/* Written by Tools/two_copies.py, which says what it's for. */
#include "ios_t7.h"
#include "t7.h"

static _Thread_local int s_copy;

int ios_t7_use_copy(int copy) {
    int before = s_copy;
    s_copy = copy;
    return before;
}

bool ios_t7_start_1(const uint8_t *romBytes, uint32_t romLen);
bool ios_t7_start_2(const uint8_t *romBytes, uint32_t romLen);
bool ios_t7_start(const uint8_t *romBytes, uint32_t romLen) {
    return s_copy ? ios_t7_start_2(romBytes, romLen) : ios_t7_start_1(romBytes, romLen);
}

void ios_t7_stop_1(void);
void ios_t7_stop_2(void);
void ios_t7_stop(void) {
    if (s_copy) ios_t7_stop_2(); else ios_t7_stop_1();
}

bool ios_t7_is_friends_1(void);
bool ios_t7_is_friends_2(void);
bool ios_t7_is_friends(void) {
    return s_copy ? ios_t7_is_friends_2() : ios_t7_is_friends_1();
}

uint32_t ios_t7_step_frame_1(void);
uint32_t ios_t7_step_frame_2(void);
uint32_t ios_t7_step_frame(void) {
    return s_copy ? ios_t7_step_frame_2() : ios_t7_step_frame_1();
}

uint32_t ios_t7_step_frames_1(uint32_t n);
uint32_t ios_t7_step_frames_2(uint32_t n);
uint32_t ios_t7_step_frames(uint32_t n) {
    return s_copy ? ios_t7_step_frames_2(n) : ios_t7_step_frames_1(n);
}

void ios_t7_reset_1(void);
void ios_t7_reset_2(void);
void ios_t7_reset(void) {
    if (s_copy) ios_t7_reset_2(); else ios_t7_reset_1();
}

void ios_t7_set_button_1(int btn, bool pressed);
void ios_t7_set_button_2(int btn, bool pressed);
void ios_t7_set_button(int btn, bool pressed) {
    if (s_copy) ios_t7_set_button_2(btn, pressed); else ios_t7_set_button_1(btn, pressed);
}

void ios_t7_get_frame_1(uint8_t *out_pixels, uint8_t *out_icons);
void ios_t7_get_frame_2(uint8_t *out_pixels, uint8_t *out_icons);
void ios_t7_get_frame(uint8_t *out_pixels, uint8_t *out_icons) {
    if (s_copy) ios_t7_get_frame_2(out_pixels, out_icons); else ios_t7_get_frame_1(out_pixels, out_icons);
}

bool ios_t7_tone_on_1(void);
bool ios_t7_tone_on_2(void);
bool ios_t7_tone_on(void) {
    return s_copy ? ios_t7_tone_on_2() : ios_t7_tone_on_1();
}

uint32_t ios_t7_tone_freq_hz_1(void);
uint32_t ios_t7_tone_freq_hz_2(void);
uint32_t ios_t7_tone_freq_hz(void) {
    return s_copy ? ios_t7_tone_freq_hz_2() : ios_t7_tone_freq_hz_1();
}

void ios_t7_sound_live_1(bool on, uint32_t sample_rate);
void ios_t7_sound_live_2(bool on, uint32_t sample_rate);
void ios_t7_sound_live(bool on, uint32_t sample_rate) {
    if (s_copy) ios_t7_sound_live_2(on, sample_rate); else ios_t7_sound_live_1(on, sample_rate);
}

void ios_t7_sound_capture_1(bool on);
void ios_t7_sound_capture_2(bool on);
void ios_t7_sound_capture(bool on) {
    if (s_copy) ios_t7_sound_capture_2(on); else ios_t7_sound_capture_1(on);
}

void ios_t7_sound_speed_1(uint32_t k);
void ios_t7_sound_speed_2(uint32_t k);
void ios_t7_sound_speed(uint32_t k) {
    if (s_copy) ios_t7_sound_speed_2(k); else ios_t7_sound_speed_1(k);
}

uint32_t ios_t7_sound_pull_1(int16_t *out, uint32_t n, uint32_t target);
uint32_t ios_t7_sound_pull_2(int16_t *out, uint32_t n, uint32_t target);
uint32_t ios_t7_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
    return s_copy ? ios_t7_sound_pull_2(out, n, target) : ios_t7_sound_pull_1(out, n, target);
}

void ios_t7_sound_skip_to_1(uint32_t keep);
void ios_t7_sound_skip_to_2(uint32_t keep);
void ios_t7_sound_skip_to(uint32_t keep) {
    if (s_copy) ios_t7_sound_skip_to_2(keep); else ios_t7_sound_skip_to_1(keep);
}

bool ios_t7_sound_busy_1(void);
bool ios_t7_sound_busy_2(void);
bool ios_t7_sound_busy(void) {
    return s_copy ? ios_t7_sound_busy_2() : ios_t7_sound_busy_1();
}

bool ios_t7_attention_on_1(void);
bool ios_t7_attention_on_2(void);
bool ios_t7_attention_on(void) {
    return s_copy ? ios_t7_attention_on_2() : ios_t7_attention_on_1();
}

uint8_t ios_t7_call_reasons_1(void);
uint8_t ios_t7_call_reasons_2(void);
uint8_t ios_t7_call_reasons(void) {
    return s_copy ? ios_t7_call_reasons_2() : ios_t7_call_reasons_1();
}

bool ios_t7_is_sick_1(void);
bool ios_t7_is_sick_2(void);
bool ios_t7_is_sick(void) {
    return s_copy ? ios_t7_is_sick_2() : ios_t7_is_sick_1();
}

bool ios_t7_hatched_1(void);
bool ios_t7_hatched_2(void);
bool ios_t7_hatched(void) {
    return s_copy ? ios_t7_hatched_2() : ios_t7_hatched_1();
}

int ios_t7_stage_1(void);
int ios_t7_stage_2(void);
int ios_t7_stage(void) {
    return s_copy ? ios_t7_stage_2() : ios_t7_stage_1();
}

bool ios_t7_set_clock_1(int hour, int minute, int second);
bool ios_t7_set_clock_2(int hour, int minute, int second);
bool ios_t7_set_clock(int hour, int minute, int second) {
    return s_copy ? ios_t7_set_clock_2(hour, minute, second) : ios_t7_set_clock_1(hour, minute, second);
}

void ios_t7_fill_hearts_1(void);
void ios_t7_fill_hearts_2(void);
void ios_t7_fill_hearts(void) {
    if (s_copy) ios_t7_fill_hearts_2(); else ios_t7_fill_hearts_1();
}

int ios_t7_pet_stats_1(void);
int ios_t7_pet_stats_2(void);
int ios_t7_pet_stats(void) {
    return s_copy ? ios_t7_pet_stats_2() : ios_t7_pet_stats_1();
}

void ios_t7_random_tap_1(uint32_t seed);
void ios_t7_random_tap_2(uint32_t seed);
void ios_t7_random_tap(uint32_t seed) {
    if (s_copy) ios_t7_random_tap_2(seed); else ios_t7_random_tap_1(seed);
}

int ios_t7_random_tap_result_1(void);
int ios_t7_random_tap_result_2(void);
int ios_t7_random_tap_result(void) {
    return s_copy ? ios_t7_random_tap_result_2() : ios_t7_random_tap_result_1();
}

uint32_t ios_t7_eeprom_save_1(uint8_t *out, uint32_t bufsize);
uint32_t ios_t7_eeprom_save_2(uint8_t *out, uint32_t bufsize);
uint32_t ios_t7_eeprom_save(uint8_t *out, uint32_t bufsize) {
    return s_copy ? ios_t7_eeprom_save_2(out, bufsize) : ios_t7_eeprom_save_1(out, bufsize);
}

bool ios_t7_eeprom_load_1(const uint8_t *data, uint32_t len);
bool ios_t7_eeprom_load_2(const uint8_t *data, uint32_t len);
bool ios_t7_eeprom_load(const uint8_t *data, uint32_t len) {
    return s_copy ? ios_t7_eeprom_load_2(data, len) : ios_t7_eeprom_load_1(data, len);
}

uint32_t ios_t7_save_state_1(uint8_t *out, uint32_t bufsize);
uint32_t ios_t7_save_state_2(uint8_t *out, uint32_t bufsize);
uint32_t ios_t7_save_state(uint8_t *out, uint32_t bufsize) {
    return s_copy ? ios_t7_save_state_2(out, bufsize) : ios_t7_save_state_1(out, bufsize);
}

bool ios_t7_load_state_1(const uint8_t *data, uint32_t len);
bool ios_t7_load_state_2(const uint8_t *data, uint32_t len);
bool ios_t7_load_state(const uint8_t *data, uint32_t len) {
    return s_copy ? ios_t7_load_state_2(data, len) : ios_t7_load_state_1(data, len);
}

bool ios_t7_figure_insert_1(const uint8_t *data, uint32_t len);
bool ios_t7_figure_insert_2(const uint8_t *data, uint32_t len);
bool ios_t7_figure_insert(const uint8_t *data, uint32_t len) {
    return s_copy ? ios_t7_figure_insert_2(data, len) : ios_t7_figure_insert_1(data, len);
}

void ios_t7_figure_remove_1(void);
void ios_t7_figure_remove_2(void);
void ios_t7_figure_remove(void) {
    if (s_copy) ios_t7_figure_remove_2(); else ios_t7_figure_remove_1();
}

bool ios_t7_link_take_1(uint8_t *out32);
bool ios_t7_link_take_2(uint8_t *out32);
bool ios_t7_link_take(uint8_t *out32) {
    return s_copy ? ios_t7_link_take_2(out32) : ios_t7_link_take_1(out32);
}

void ios_t7_link_give_1(const uint8_t *in32);
void ios_t7_link_give_2(const uint8_t *in32);
void ios_t7_link_give(const uint8_t *in32) {
    if (s_copy) ios_t7_link_give_2(in32); else ios_t7_link_give_1(in32);
}

uint32_t ios_t7_link_activity_1(void);
uint32_t ios_t7_link_activity_2(void);
uint32_t ios_t7_link_activity(void) {
    return s_copy ? ios_t7_link_activity_2() : ios_t7_link_activity_1();
}

uint64_t ios_t7_step_count_1(void);
uint64_t ios_t7_step_count_2(void);
uint64_t ios_t7_step_count(void) {
    return s_copy ? ios_t7_step_count_2() : ios_t7_step_count_1();
}

void t7_ram_write_1(uint16_t addr, uint8_t v);
void t7_ram_write_2(uint16_t addr, uint8_t v);
void t7_ram_write(uint16_t addr, uint8_t v) {
    if (s_copy) t7_ram_write_2(addr, v); else t7_ram_write_1(addr, v);
}
