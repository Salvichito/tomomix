/* Written by Tools/two_copies.py, which says what it's for. */
#include "ios_v3.h"
#include "v3cpu.h"

static _Thread_local int s_copy;

int ios_v3_use_copy(int copy) {
    int before = s_copy;
    s_copy = copy;
    return before;
}

bool ios_v3_is_uratama_1(const uint8_t *rom, uint32_t len);
bool ios_v3_is_uratama_2(const uint8_t *rom, uint32_t len);
bool ios_v3_is_uratama(const uint8_t *rom, uint32_t len) {
    return s_copy ? ios_v3_is_uratama_2(rom, len) : ios_v3_is_uratama_1(rom, len);
}

bool ios_v3_uratama_running_1(void);
bool ios_v3_uratama_running_2(void);
bool ios_v3_uratama_running(void) {
    return s_copy ? ios_v3_uratama_running_2() : ios_v3_uratama_running_1();
}

bool ios_v3_is_firmware_1(const uint8_t *rom, uint32_t len);
bool ios_v3_is_firmware_2(const uint8_t *rom, uint32_t len);
bool ios_v3_is_firmware(const uint8_t *rom, uint32_t len) {
    return s_copy ? ios_v3_is_firmware_2(rom, len) : ios_v3_is_firmware_1(rom, len);
}

bool ios_v3_start_1(const uint8_t *rom, uint32_t len);
bool ios_v3_start_2(const uint8_t *rom, uint32_t len);
bool ios_v3_start(const uint8_t *rom, uint32_t len) {
    return s_copy ? ios_v3_start_2(rom, len) : ios_v3_start_1(rom, len);
}

void ios_v3_stop_1(void);
void ios_v3_stop_2(void);
void ios_v3_stop(void) {
    if (s_copy) ios_v3_stop_2(); else ios_v3_stop_1();
}

bool ios_v3_running_1(void);
bool ios_v3_running_2(void);
bool ios_v3_running(void) {
    return s_copy ? ios_v3_running_2() : ios_v3_running_1();
}

void ios_v3_run_us_1(uint32_t us);
void ios_v3_run_us_2(uint32_t us);
void ios_v3_run_us(uint32_t us) {
    if (s_copy) ios_v3_run_us_2(us); else ios_v3_run_us_1(us);
}

void ios_v3_set_buttons_1(int mask);
void ios_v3_set_buttons_2(int mask);
void ios_v3_set_buttons(int mask) {
    if (s_copy) ios_v3_set_buttons_2(mask); else ios_v3_set_buttons_1(mask);
}

uint32_t ios_v3_get_frame_1(uint8_t *dots , uint8_t *icons);
uint32_t ios_v3_get_frame_2(uint8_t *dots , uint8_t *icons);
uint32_t ios_v3_get_frame(uint8_t *dots , uint8_t *icons) {
    return s_copy ? ios_v3_get_frame_2(dots, icons) : ios_v3_get_frame_1(dots, icons);
}

bool ios_v3_screen_on_1(void);
bool ios_v3_screen_on_2(void);
bool ios_v3_screen_on(void) {
    return s_copy ? ios_v3_screen_on_2() : ios_v3_screen_on_1();
}

uint32_t ios_v3_tone_hz_1(void);
uint32_t ios_v3_tone_hz_2(void);
uint32_t ios_v3_tone_hz(void) {
    return s_copy ? ios_v3_tone_hz_2() : ios_v3_tone_hz_1();
}

void ios_v3_sound_live_1(bool on, uint32_t sample_rate);
void ios_v3_sound_live_2(bool on, uint32_t sample_rate);
void ios_v3_sound_live(bool on, uint32_t sample_rate) {
    if (s_copy) ios_v3_sound_live_2(on, sample_rate); else ios_v3_sound_live_1(on, sample_rate);
}

void ios_v3_sound_capture_1(bool on);
void ios_v3_sound_capture_2(bool on);
void ios_v3_sound_capture(bool on) {
    if (s_copy) ios_v3_sound_capture_2(on); else ios_v3_sound_capture_1(on);
}

void ios_v3_sound_speed_1(uint32_t k);
void ios_v3_sound_speed_2(uint32_t k);
void ios_v3_sound_speed(uint32_t k) {
    if (s_copy) ios_v3_sound_speed_2(k); else ios_v3_sound_speed_1(k);
}

uint32_t ios_v3_sound_pull_1(int16_t *out, uint32_t n, uint32_t target);
uint32_t ios_v3_sound_pull_2(int16_t *out, uint32_t n, uint32_t target);
uint32_t ios_v3_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
    return s_copy ? ios_v3_sound_pull_2(out, n, target) : ios_v3_sound_pull_1(out, n, target);
}

bool ios_v3_sound_busy_1(void);
bool ios_v3_sound_busy_2(void);
bool ios_v3_sound_busy(void) {
    return s_copy ? ios_v3_sound_busy_2() : ios_v3_sound_busy_1();
}

void ios_v3_sound_skip_to_1(uint32_t keep);
void ios_v3_sound_skip_to_2(uint32_t keep);
void ios_v3_sound_skip_to(uint32_t keep) {
    if (s_copy) ios_v3_sound_skip_to_2(keep); else ios_v3_sound_skip_to_1(keep);
}

bool ios_v3_attention_1(void);
bool ios_v3_attention_2(void);
bool ios_v3_attention(void) {
    return s_copy ? ios_v3_attention_2() : ios_v3_attention_1();
}

bool ios_v3_is_sick_1(void);
bool ios_v3_is_sick_2(void);
bool ios_v3_is_sick(void) {
    return s_copy ? ios_v3_is_sick_2() : ios_v3_is_sick_1();
}

int ios_v3_stage_1(void);
int ios_v3_stage_2(void);
int ios_v3_stage(void) {
    return s_copy ? ios_v3_stage_2() : ios_v3_stage_1();
}

bool ios_v3_take_hatched_1(void);
bool ios_v3_take_hatched_2(void);
bool ios_v3_take_hatched(void) {
    return s_copy ? ios_v3_take_hatched_2() : ios_v3_take_hatched_1();
}

bool ios_v3_set_time_1(int month, int day, int hour, int minute, int second);
bool ios_v3_set_time_2(int month, int day, int hour, int minute, int second);
bool ios_v3_set_time(int month, int day, int hour, int minute, int second) {
    return s_copy ? ios_v3_set_time_2(month, day, hour, minute, second) : ios_v3_set_time_1(month, day, hour, minute, second);
}

bool ios_v3_clock_running_1(void);
bool ios_v3_clock_running_2(void);
bool ios_v3_clock_running(void) {
    return s_copy ? ios_v3_clock_running_2() : ios_v3_clock_running_1();
}

void ios_v3_get_time_1(int out5[5]);
void ios_v3_get_time_2(int out5[5]);
void ios_v3_get_time(int out5[5]) {
    if (s_copy) ios_v3_get_time_2(out5); else ios_v3_get_time_1(out5);
}

void ios_v3_link_give_1(const uint8_t *bytes, uint32_t n);
void ios_v3_link_give_2(const uint8_t *bytes, uint32_t n);
void ios_v3_link_give(const uint8_t *bytes, uint32_t n) {
    if (s_copy) ios_v3_link_give_2(bytes, n); else ios_v3_link_give_1(bytes, n);
}

uint32_t ios_v3_link_take_1(uint8_t *out, uint32_t max);
uint32_t ios_v3_link_take_2(uint8_t *out, uint32_t max);
uint32_t ios_v3_link_take(uint8_t *out, uint32_t max) {
    return s_copy ? ios_v3_link_take_2(out, max) : ios_v3_link_take_1(out, max);
}

void ios_v3_set_owner_name_1(const uint8_t codes[5]);
void ios_v3_set_owner_name_2(const uint8_t codes[5]);
void ios_v3_set_owner_name(const uint8_t codes[5]) {
    if (s_copy) ios_v3_set_owner_name_2(codes); else ios_v3_set_owner_name_1(codes);
}

void ios_v3_set_pet_name_1(const uint8_t codes[5]);
void ios_v3_set_pet_name_2(const uint8_t codes[5]);
void ios_v3_set_pet_name(const uint8_t codes[5]) {
    if (s_copy) ios_v3_set_pet_name_2(codes); else ios_v3_set_pet_name_1(codes);
}

int ios_v3_get_points_1(void);
int ios_v3_get_points_2(void);
int ios_v3_get_points(void) {
    return s_copy ? ios_v3_get_points_2() : ios_v3_get_points_1();
}

void ios_v3_set_points_1(int value);
void ios_v3_set_points_2(int value);
void ios_v3_set_points(int value) {
    if (s_copy) ios_v3_set_points_2(value); else ios_v3_set_points_1(value);
}

bool ios_v3_password_1(const uint8_t *eeprom, int item, char out[11]);
bool ios_v3_password_2(const uint8_t *eeprom, int item, char out[11]);
bool ios_v3_password(const uint8_t *eeprom, int item, char out[11]) {
    return s_copy ? ios_v3_password_2(eeprom, item, out) : ios_v3_password_1(eeprom, item, out);
}

bool ios_v3_type_password_1(const char *digits);
bool ios_v3_type_password_2(const char *digits);
bool ios_v3_type_password(const char *digits) {
    return s_copy ? ios_v3_type_password_2(digits) : ios_v3_type_password_1(digits);
}

bool ios_v3_fill_hearts_1(void);
bool ios_v3_fill_hearts_2(void);
bool ios_v3_fill_hearts(void) {
    return s_copy ? ios_v3_fill_hearts_2() : ios_v3_fill_hearts_1();
}

int ios_v3_pet_stats_1(void);
int ios_v3_pet_stats_2(void);
int ios_v3_pet_stats(void) {
    return s_copy ? ios_v3_pet_stats_2() : ios_v3_pet_stats_1();
}

uint32_t ios_v3_save_state_1(uint8_t *buf, uint32_t len);
uint32_t ios_v3_save_state_2(uint8_t *buf, uint32_t len);
uint32_t ios_v3_save_state(uint8_t *buf, uint32_t len) {
    return s_copy ? ios_v3_save_state_2(buf, len) : ios_v3_save_state_1(buf, len);
}

bool ios_v3_load_state_1(const uint8_t *buf, uint32_t len);
bool ios_v3_load_state_2(const uint8_t *buf, uint32_t len);
bool ios_v3_load_state(const uint8_t *buf, uint32_t len) {
    return s_copy ? ios_v3_load_state_2(buf, len) : ios_v3_load_state_1(buf, len);
}

uint32_t ios_v3_eeprom_save_1(uint8_t *buf, uint32_t len);
uint32_t ios_v3_eeprom_save_2(uint8_t *buf, uint32_t len);
uint32_t ios_v3_eeprom_save(uint8_t *buf, uint32_t len) {
    return s_copy ? ios_v3_eeprom_save_2(buf, len) : ios_v3_eeprom_save_1(buf, len);
}

bool ios_v3_eeprom_load_1(const uint8_t *buf, uint32_t len);
bool ios_v3_eeprom_load_2(const uint8_t *buf, uint32_t len);
bool ios_v3_eeprom_load(const uint8_t *buf, uint32_t len) {
    return s_copy ? ios_v3_eeprom_load_2(buf, len) : ios_v3_eeprom_load_1(buf, len);
}

bool ios_v3_eeprom_dirty_1(bool clear);
bool ios_v3_eeprom_dirty_2(bool clear);
bool ios_v3_eeprom_dirty(bool clear) {
    return s_copy ? ios_v3_eeprom_dirty_2(clear) : ios_v3_eeprom_dirty_1(clear);
}

uint32_t v3_pc_1(void);
uint32_t v3_pc_2(void);
uint32_t v3_pc(void) {
    return s_copy ? v3_pc_2() : v3_pc_1();
}
