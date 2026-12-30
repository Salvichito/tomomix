/* Written by Tools/two_copies.py, which says what it's for. */
#include "ios_hal.h"

static _Thread_local int s_copy;

int ios_hal_use_copy(int copy) {
    int before = s_copy;
    s_copy = copy;
    return before;
}

int ios_hal_start_1(const uint16_t *program, uint32_t program_words, int model);
int ios_hal_start_2(const uint16_t *program, uint32_t program_words, int model);
int ios_hal_start(const uint16_t *program, uint32_t program_words, int model) {
    return s_copy ? ios_hal_start_2(program, program_words, model) : ios_hal_start_1(program, program_words, model);
}

void ios_hal_step_1(void);
void ios_hal_step_2(void);
void ios_hal_step(void) {
    if (s_copy) ios_hal_step_2(); else ios_hal_step_1();
}

void ios_hal_step_many_1(uint32_t count);
void ios_hal_step_many_2(uint32_t count);
void ios_hal_step_many(uint32_t count) {
    if (s_copy) ios_hal_step_many_2(count); else ios_hal_step_many_1(count);
}

void ios_hal_set_batched_1(bool enabled);
void ios_hal_set_batched_2(bool enabled);
void ios_hal_set_batched(bool enabled) {
    if (s_copy) ios_hal_set_batched_2(enabled); else ios_hal_set_batched_1(enabled);
}

bool ios_hal_run_to_now_1(uint32_t max_steps);
bool ios_hal_run_to_now_2(uint32_t max_steps);
bool ios_hal_run_to_now(uint32_t max_steps) {
    return s_copy ? ios_hal_run_to_now_2(max_steps) : ios_hal_run_to_now_1(max_steps);
}

bool ios_hal_has_wire_1(void);
bool ios_hal_has_wire_2(void);
bool ios_hal_has_wire(void) {
    return s_copy ? ios_hal_has_wire_2() : ios_hal_has_wire_1();
}

void ios_hal_link_reset_1(void);
void ios_hal_link_reset_2(void);
void ios_hal_link_reset(void) {
    if (s_copy) ios_hal_link_reset_2(); else ios_hal_link_reset_1();
}

void ios_hal_link_frame_begin_1(void);
void ios_hal_link_frame_begin_2(void);
void ios_hal_link_frame_begin(void) {
    if (s_copy) ios_hal_link_frame_begin_2(); else ios_hal_link_frame_begin_1();
}

bool ios_hal_link_frame_run_1(uint32_t max_steps);
bool ios_hal_link_frame_run_2(uint32_t max_steps);
bool ios_hal_link_frame_run(uint32_t max_steps) {
    return s_copy ? ios_hal_link_frame_run_2(max_steps) : ios_hal_link_frame_run_1(max_steps);
}

uint32_t ios_hal_wire_take_1(uint8_t *out, uint32_t cap);
uint32_t ios_hal_wire_take_2(uint8_t *out, uint32_t cap);
uint32_t ios_hal_wire_take(uint8_t *out, uint32_t cap) {
    return s_copy ? ios_hal_wire_take_2(out, cap) : ios_hal_wire_take_1(out, cap);
}

void ios_hal_wire_give_1(const uint8_t *data, uint32_t len);
void ios_hal_wire_give_2(const uint8_t *data, uint32_t len);
void ios_hal_wire_give(const uint8_t *data, uint32_t len) {
    if (s_copy) ios_hal_wire_give_2(data, len); else ios_hal_wire_give_1(data, len);
}

uint32_t ios_hal_wire_activity_1(void);
uint32_t ios_hal_wire_activity_2(void);
uint32_t ios_hal_wire_activity(void) {
    return s_copy ? ios_hal_wire_activity_2() : ios_hal_wire_activity_1();
}

void ios_hal_stop_1(void);
void ios_hal_stop_2(void);
void ios_hal_stop(void) {
    if (s_copy) ios_hal_stop_2(); else ios_hal_stop_1();
}

bool ios_hal_get_pixel_1(uint8_t x, uint8_t y);
bool ios_hal_get_pixel_2(uint8_t x, uint8_t y);
bool ios_hal_get_pixel(uint8_t x, uint8_t y) {
    return s_copy ? ios_hal_get_pixel_2(x, y) : ios_hal_get_pixel_1(x, y);
}

bool ios_hal_get_icon_1(uint8_t icon);
bool ios_hal_get_icon_2(uint8_t icon);
bool ios_hal_get_icon(uint8_t icon) {
    return s_copy ? ios_hal_get_icon_2(icon) : ios_hal_get_icon_1(icon);
}

void ios_hal_get_frame_1(uint8_t *out_bits_64, uint8_t *out_icons);
void ios_hal_get_frame_2(uint8_t *out_bits_64, uint8_t *out_icons);
void ios_hal_get_frame(uint8_t *out_bits_64, uint8_t *out_icons) {
    if (s_copy) ios_hal_get_frame_2(out_bits_64, out_icons); else ios_hal_get_frame_1(out_bits_64, out_icons);
}

void ios_hal_set_fast_forward_1(bool enabled);
void ios_hal_set_fast_forward_2(bool enabled);
void ios_hal_set_fast_forward(bool enabled) {
    if (s_copy) ios_hal_set_fast_forward_2(enabled); else ios_hal_set_fast_forward_1(enabled);
}

void ios_hal_set_speed_1(uint8_t multiplier);
void ios_hal_set_speed_2(uint8_t multiplier);
void ios_hal_set_speed(uint8_t multiplier) {
    if (s_copy) ios_hal_set_speed_2(multiplier); else ios_hal_set_speed_1(multiplier);
}

void ios_hal_set_button_1(int btn, bool pressed);
void ios_hal_set_button_2(int btn, bool pressed);
void ios_hal_set_button(int btn, bool pressed) {
    if (s_copy) ios_hal_set_button_2(btn, pressed); else ios_hal_set_button_1(btn, pressed);
}

void ios_hal_set_quick_response_1(bool enabled);
void ios_hal_set_quick_response_2(bool enabled);
void ios_hal_set_quick_response(bool enabled) {
    if (s_copy) ios_hal_set_quick_response_2(enabled); else ios_hal_set_quick_response_1(enabled);
}

uint32_t ios_hal_quick_response_lead_us_1(void);
uint32_t ios_hal_quick_response_lead_us_2(void);
uint32_t ios_hal_quick_response_lead_us(void) {
    return s_copy ? ios_hal_quick_response_lead_us_2() : ios_hal_quick_response_lead_us_1();
}

uint64_t ios_hal_quick_response_count_1(void);
uint64_t ios_hal_quick_response_count_2(void);
uint64_t ios_hal_quick_response_count(void) {
    return s_copy ? ios_hal_quick_response_count_2() : ios_hal_quick_response_count_1();
}

uint64_t ios_hal_quick_response_us_1(void);
uint64_t ios_hal_quick_response_us_2(void);
uint64_t ios_hal_quick_response_us(void) {
    return s_copy ? ios_hal_quick_response_us_2() : ios_hal_quick_response_us_1();
}

uint8_t ios_hal_get_lamps_1(void);
uint8_t ios_hal_get_lamps_2(void);
uint8_t ios_hal_get_lamps(void) {
    return s_copy ? ios_hal_get_lamps_2() : ios_hal_get_lamps_1();
}

bool ios_hal_is_sick_1(void);
bool ios_hal_is_sick_2(void);
bool ios_hal_is_sick(void) {
    return s_copy ? ios_hal_is_sick_2() : ios_hal_is_sick_1();
}

int ios_hal_stage_1(void);
int ios_hal_stage_2(void);
int ios_hal_stage(void) {
    return s_copy ? ios_hal_stage_2() : ios_hal_stage_1();
}

bool ios_hal_set_clock_1(int hour, int minute, int second);
bool ios_hal_set_clock_2(int hour, int minute, int second);
bool ios_hal_set_clock(int hour, int minute, int second) {
    return s_copy ? ios_hal_set_clock_2(hour, minute, second) : ios_hal_set_clock_1(hour, minute, second);
}

bool ios_hal_set_date_1(int year, int month, int day);
bool ios_hal_set_date_2(int year, int month, int day);
bool ios_hal_set_date(int year, int month, int day) {
    return s_copy ? ios_hal_set_date_2(year, month, day) : ios_hal_set_date_1(year, month, day);
}

bool ios_hal_fill_hearts_1(void);
bool ios_hal_fill_hearts_2(void);
bool ios_hal_fill_hearts(void) {
    return s_copy ? ios_hal_fill_hearts_2() : ios_hal_fill_hearts_1();
}

int ios_hal_pet_stats_1(void);
int ios_hal_pet_stats_2(void);
int ios_hal_pet_stats(void) {
    return s_copy ? ios_hal_pet_stats_2() : ios_hal_pet_stats_1();
}

bool ios_hal_tone_on_1(void);
bool ios_hal_tone_on_2(void);
bool ios_hal_tone_on(void) {
    return s_copy ? ios_hal_tone_on_2() : ios_hal_tone_on_1();
}

uint32_t ios_hal_tone_freq_dhz_1(void);
uint32_t ios_hal_tone_freq_dhz_2(void);
uint32_t ios_hal_tone_freq_dhz(void) {
    return s_copy ? ios_hal_tone_freq_dhz_2() : ios_hal_tone_freq_dhz_1();
}

double ios_hal_sound_secs_1(void);
double ios_hal_sound_secs_2(void);
double ios_hal_sound_secs(void) {
    return s_copy ? ios_hal_sound_secs_2() : ios_hal_sound_secs_1();
}

uint64_t ios_hal_step_count_1(void);
uint64_t ios_hal_step_count_2(void);
uint64_t ios_hal_step_count(void) {
    return s_copy ? ios_hal_step_count_2() : ios_hal_step_count_1();
}

uint32_t ios_hal_elapsed_us_1(void);
uint32_t ios_hal_elapsed_us_2(void);
uint32_t ios_hal_elapsed_us(void) {
    return s_copy ? ios_hal_elapsed_us_2() : ios_hal_elapsed_us_1();
}

uint64_t ios_hal_screen_update_count_1(void);
uint64_t ios_hal_screen_update_count_2(void);
uint64_t ios_hal_screen_update_count(void) {
    return s_copy ? ios_hal_screen_update_count_2() : ios_hal_screen_update_count_1();
}

uint64_t ios_hal_error_count_1(void);
uint64_t ios_hal_error_count_2(void);
uint64_t ios_hal_error_count(void) {
    return s_copy ? ios_hal_error_count_2() : ios_hal_error_count_1();
}

uint32_t ios_hal_state_size_1(void);
uint32_t ios_hal_state_size_2(void);
uint32_t ios_hal_state_size(void) {
    return s_copy ? ios_hal_state_size_2() : ios_hal_state_size_1();
}

uint32_t ios_hal_save_state_1(uint8_t *out_buffer, uint32_t out_capacity);
uint32_t ios_hal_save_state_2(uint8_t *out_buffer, uint32_t out_capacity);
uint32_t ios_hal_save_state(uint8_t *out_buffer, uint32_t out_capacity) {
    return s_copy ? ios_hal_save_state_2(out_buffer, out_capacity) : ios_hal_save_state_1(out_buffer, out_capacity);
}

bool ios_hal_load_state_1(const uint8_t *data, uint32_t len);
bool ios_hal_load_state_2(const uint8_t *data, uint32_t len);
bool ios_hal_load_state(const uint8_t *data, uint32_t len) {
    return s_copy ? ios_hal_load_state_2(data, len) : ios_hal_load_state_1(data, len);
}
