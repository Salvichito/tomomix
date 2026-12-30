#include "two_copies.h" /* first: two of these toys can run at once */
/* iOS port: TamaLib's required hal_t implementation for this port (see
 * hal.h's own doc comment on what this layer is), plus the small public C
 * API (ios_hal.h) the Swift side calls. Not upstream source. See
 * CREDITS.md.
 *
 * This first pass is a headless smoke test's HAL: it stores LCD/icon/tone
 * state in plain static buffers and logs errors to stderr. It has no
 * button/save wiring yet -- see the integration-research memory for the
 * staged plan.
 */
#include "ios_hal.h"
#include "pet_stats.h"
#include "tamalib.h"
#include "hal.h"
#include "hw.h"
#include "cpu.h"

#include <os/lock.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

static bool s_lcd[IOS_HAL_LCD_HEIGHT][IOS_HAL_LCD_WIDTH];
static bool s_icons[IOS_HAL_ICON_COUNT];
static bool s_skull_seen;       /* Tamaotch: s_tamaotch_sick() */
static uint32_t s_skull_us;
static int s_model;
static bool s_is_morino = false;
static bool s_tone_on;
static uint32_t s_tone_freq_dhz;

/* Where the sound has got to (ios_hal_sound_secs): the moment on the clock
 * the last run stopped at, and the seconds not collected yet. */
static bool s_sound_at_valid;
static uint32_t s_sound_at;
static double s_sound_secs;

static uint64_t s_step_count;
static uint64_t s_screen_update_count;
static uint64_t s_error_count;

static struct timespec s_start_ts;

/* iOS port: TamaLib has no unpaced "catch up" mode of its own -- every
 * tamalib_step() call paces itself to the real chip's actual speed via
 * sleep_until(), which is right for live play but means fast-forwarding
 * (background catch-up, or just testing past a long boot sequence) would
 * otherwise cost real wall-clock minutes per simulated minute. Faking the
 * clock here instead of actually sleeping gives the same effect as the
 * other core's cpu_step_catchup(), without touching TamaLib itself: the
 * firmware still sees a correctly-advancing clock, just one that jumps
 * straight to each requested wake time instead of waiting for it. */
static bool s_fast_forward;
static timestamp_t s_ff_now;

/* iOS port: batched live play. TamaLib paces itself by sleeping until each
 * instruction's deadline -- about 5,800 sleeps (thread wake-ups) a second
 * on a P1, measured 2026-11-28, against 60 for the app's other cores. In
 * this mode sleep_until() only moves a stand-in clock (like fast-forward),
 * and ios_hal_run_to_now() runs every instruction that is due up to the
 * real present in one go; the app calls it once per 1/60 s and sleeps in
 * between. The Tama's clock still follows real time exactly. */
static bool s_batched;
static timestamp_t s_batch_now;

/* iOS port: s_start_ts/s_ff_now/s_fast_forward are read on the emulator's
 * own stepping thread (every single step, via s_get_timestamp/
 * s_sleep_until) and written from whatever thread calls
 * ios_hal_set_fast_forward -- a UI button, typically. Without a lock that's
 * a data race on a multi-field struct (s_start_ts): a step reading it
 * mid-write can see a torn, inconsistent combination of its two fields,
 * which the signed/unsigned arithmetic below turns into a wildly wrong
 * "now" -- in practice, a sleep_until() deadline so far in the future that
 * the engine looks permanently frozen, surviving even toggling fast-forward
 * back on, since the thread is already blocked inside that one nanosleep()
 * and won't re-check anything until it returns on its own. Found exactly
 * this way: toggling the button while live. */
static os_unfair_lock s_clock_lock = OS_UNFAIR_LOCK_INIT;

static timestamp_t s_get_timestamp(void)
{
	os_unfair_lock_lock(&s_clock_lock);
	bool ff = s_fast_forward;
	timestamp_t ff_now = s_ff_now;
	struct timespec start = s_start_ts;
	os_unfair_lock_unlock(&s_clock_lock);

	if (ff) {
		return ff_now;
	}
	os_unfair_lock_lock(&s_clock_lock);
	bool batched = s_batched;
	timestamp_t batch_now = s_batch_now;
	os_unfair_lock_unlock(&s_clock_lock);
	if (batched) {
		return batch_now;
	}
	struct timespec now;
	clock_gettime(CLOCK_MONOTONIC, &now);
	/* Signed throughout, clamped to 0 -- a torn read elsewhere should be
	 * impossible now that every access is lock-guarded, but a negative
	 * "elapsed" is cheap to make harmless anyway rather than relying on
	 * that alone. */
	int64_t us = (int64_t)(now.tv_sec - start.tv_sec) * 1000000LL
		+ (int64_t)(now.tv_nsec - start.tv_nsec) / 1000LL;
	if (us < 0) {
		us = 0;
	}
	return (timestamp_t)us;
}

static void s_sleep_until(timestamp_t ts)
{
	os_unfair_lock_lock(&s_clock_lock);
	bool ff = s_fast_forward;
	/* Never back: the first deadline after a load can lie just before the
	 * time read since, and callers measure what they played unsigned, so a
	 * step back counted as 71 minutes the pet never lived (Dec 2026). */
	if (ff && (int32_t)(ts - s_ff_now) > 0) {
		s_ff_now = ts;
	}
	bool batched = !ff && s_batched;
	if (batched) {
		s_batch_now = ts;
	}
	os_unfair_lock_unlock(&s_clock_lock);
	if (ff || batched) {
		return;
	}

	/* Signed 32-bit delta of the two wrapping 32-bit timestamps -- NOT a
	 * 64-bit subtraction. timestamp_t is 32-bit microseconds, so it wraps
	 * every ~71.6 minutes, and this clock keeps counting across saves
	 * (ios_hal_load_state rebases it), so a live session crosses a wrap
	 * regularly. Widening both to 64 bits first breaks exactly there: a
	 * deadline just below the wrap against a "now" that has just wrapped
	 * to a small number came out as a ~71-minute sleep, freezing the
	 * stepping thread (and the Tama's clock) for that long. The 32-bit
	 * difference is correct on both sides of a wrap, and still negative
	 * for an already-past deadline. */
	int32_t delta_us = (int32_t)(ts - s_get_timestamp());
	if (delta_us > 0) {
		struct timespec req;
		req.tv_sec = delta_us / 1000000;
		req.tv_nsec = (delta_us % 1000000) * 1000;
		nanosleep(&req, NULL);
	}
}

void ios_hal_set_fast_forward(bool enabled)
{
	os_unfair_lock_lock(&s_clock_lock);
	if (enabled == s_fast_forward) {
		os_unfair_lock_unlock(&s_clock_lock);
		return;
	}
	if (enabled) {
		/* Enter fast-forward from whatever real time it is now (inlined
		 * rather than calling s_get_timestamp(), which would re-enter
		 * this same non-recursive lock). */
		struct timespec now;
		clock_gettime(CLOCK_MONOTONIC, &now);
		int64_t us = (int64_t)(now.tv_sec - s_start_ts.tv_sec) * 1000000LL
			+ (int64_t)(now.tv_nsec - s_start_ts.tv_nsec) / 1000LL;
		s_ff_now = (timestamp_t)(us < 0 ? 0 : us);
	} else {
		/* Leaving fast-forward: rebase the real clock so it continues
		 * from s_ff_now instead of jumping back to true elapsed time. */
		struct timespec now;
		clock_gettime(CLOCK_MONOTONIC, &now);
		uint64_t back_us = s_ff_now;
		s_start_ts = now;
		s_start_ts.tv_sec -= back_us / 1000000;
		int64_t rem_ns = (int64_t)(back_us % 1000000) * 1000;
		if (rem_ns > s_start_ts.tv_nsec) {
			s_start_ts.tv_sec -= 1;
			s_start_ts.tv_nsec += 1000000000;
		}
		s_start_ts.tv_nsec -= rem_ns;
	}
	s_fast_forward = enabled;
	os_unfair_lock_unlock(&s_clock_lock);
}

/* Real elapsed time since s_start_ts. Caller holds s_clock_lock. */
static timestamp_t s_real_elapsed_locked(void)
{
	struct timespec now;
	clock_gettime(CLOCK_MONOTONIC, &now);
	int64_t us = (int64_t)(now.tv_sec - s_start_ts.tv_sec) * 1000000LL
		+ (int64_t)(now.tv_nsec - s_start_ts.tv_nsec) / 1000LL;
	return (timestamp_t)(us < 0 ? 0 : us);
}

static uint8_t s_qr_pending;
static bool s_link_valid = false; /* see ios_hal_link_frame_begin */
static uint32_t s_qr_left_lead;
static void s_qr_apply_pending(void);

void ios_hal_set_batched(bool enabled)
{
	/* Quick response: presses still waiting go in as they are. */
	if (!enabled && s_qr_pending) {
		s_qr_apply_pending();
	}
	os_unfair_lock_lock(&s_clock_lock);
	if (enabled == s_batched) {
		os_unfair_lock_unlock(&s_clock_lock);
		return;
	}
	if (enabled) {
		s_batch_now = s_real_elapsed_locked();
		s_qr_left_lead = 0;
	} else {
		/* Quick response time not yet given back becomes a lead for good
		 * (ios_hal_quick_response_lead_us), like hold fast-forward's. */
		int32_t l = (int32_t)(s_batch_now - s_real_elapsed_locked());
		s_qr_left_lead = l > 0 ? (uint32_t)l : 0;
		/* Same rebasing as leaving fast-forward: the real clock continues
		 * from where the batched run got to. */
		struct timespec now;
		clock_gettime(CLOCK_MONOTONIC, &now);
		uint64_t back_us = s_batch_now;
		s_start_ts = now;
		s_start_ts.tv_sec -= back_us / 1000000;
		int64_t rem_ns = (int64_t)(back_us % 1000000) * 1000;
		if (rem_ns > s_start_ts.tv_nsec) {
			s_start_ts.tv_sec -= 1;
			s_start_ts.tv_nsec += 1000000000;
		}
		s_start_ts.tv_nsec -= rem_ns;
	}
	s_batched = enabled;
	os_unfair_lock_unlock(&s_clock_lock);
}

/* iOS port: quick response (2026-12-07). The P1, P2, Angel, Morino and
 * Tamaotch firmware reads the buttons ~30 times a second but only acts on
 * a press at its next screen beat, about twice a second: measured
 * headless, the screen answers 0.3-0.7 s after the press (Mothra,
 * Genjintch, Umino: ~30 ms), and a second tap inside the same beat is
 * sometimes lost, sometimes counted. That is the real toys' firmware, but
 * on glass it reads as "my tap didn't take", the player taps again and
 * lands on the wrong option.
 *
 * So in live (batched) play a new press is not handed straight to the
 * core. Instead the core is run ahead from the same point twice: once
 * without the press, once with it. The first moment the screen (or
 * buzzer) differs is when the toy answered; the core is kept there, so
 * the answer shows at once. The press stays down in Tama time until then,
 * which is also "hold the pin until the firmware has taken it". The
 * time run ahead (the lead, at most QR_MAX_LEAD_US) is given back by not
 * stepping until real time catches up -- but never while a tone sounds,
 * so beeps keep their length. Over any stretch longer than a second the
 * Tama's clock is exactly where it was before.
 *
 * Not used: on the Yasashii (its own beep-acknowledged hold in
 * InputController/input.c), with fast-forward or Speed above 1x, outside
 * batched play (catch-up, headless tools), or when the press changes
 * nothing within the look-ahead (it is then applied normally). */
#define QR_CHECK_US      4000u
#define QR_MAX_BOOST_US  800000u
#define QR_MAX_LEAD_US   1600000
#define QR_MIN_BOOST_US  40000u
#define QR_AFTER_BEEP_EXTRA_US 200000u
#define QR_MAX_CHECKS    (QR_MAX_BOOST_US / QR_CHECK_US + 2)

static bool s_qr_enabled;
static uint8_t s_speed = 1;
/* s_qr_pending (declared above ios_hal_set_batched): presses waiting for the look-ahead */
static uint8_t s_qr_release_after;  /* ...that were already let go */
static uint8_t s_btn_down;          /* K00-K03 as the core sees them */
static timestamp_t s_btn_up_at[4];
static uint8_t s_btn_up_known;      /* s_btn_up_at[b] set this session */
static uint32_t s_qr_gap_us = 60000;
static bool s_keep_valid;
static bool s_qr_continue_valid;   /* see the end of s_qr_flush */
static timestamp_t s_qr_continue_to;
static int32_t s_keep_lead;
static uint8_t *s_cpu_snap;
static uint32_t s_cpu_snap_size;
static uint32_t s_qr_sig[QR_MAX_CHECKS];
static uint64_t s_qr_boosts, s_qr_boost_us;

typedef struct {
	bool lcd[IOS_HAL_LCD_HEIGHT][IOS_HAL_LCD_WIDTH];
	bool icons[IOS_HAL_ICON_COUNT];
	bool tone_on;
	uint32_t tone_freq_dhz;
	timestamp_t batch_now;
	uint64_t steps, screens, errors;
	timestamp_t screen_ts;
	u8_t hw[2];
} qr_hal_snap_t;
static qr_hal_snap_t s_hal_snap;

static timestamp_t s_batch_get(void)
{
	os_unfair_lock_lock(&s_clock_lock);
	timestamp_t v = s_batch_now;
	os_unfair_lock_unlock(&s_clock_lock);
	return v;
}

static void s_qr_snap_save(void)
{
	if (!s_cpu_snap) {
		s_cpu_snap_size = cpu_snapshot_size();
		s_cpu_snap = malloc(s_cpu_snap_size);
	}
	cpu_snapshot_save(s_cpu_snap);
	memcpy(s_hal_snap.lcd, s_lcd, sizeof(s_lcd));
	memcpy(s_hal_snap.icons, s_icons, sizeof(s_icons));
	s_hal_snap.tone_on = s_tone_on;
	s_hal_snap.tone_freq_dhz = s_tone_freq_dhz;
	s_hal_snap.batch_now = s_batch_get();
	s_hal_snap.steps = s_step_count;
	s_hal_snap.screens = s_screen_update_count;
	s_hal_snap.errors = s_error_count;
	s_hal_snap.screen_ts = tamalib_get_screen_ts();
	hw_snapshot_get(s_hal_snap.hw);
}

static void s_qr_snap_load(void)
{
	cpu_snapshot_load(s_cpu_snap);
	memcpy(s_lcd, s_hal_snap.lcd, sizeof(s_lcd));
	memcpy(s_icons, s_hal_snap.icons, sizeof(s_icons));
	s_tone_on = s_hal_snap.tone_on;
	s_tone_freq_dhz = s_hal_snap.tone_freq_dhz;
	os_unfair_lock_lock(&s_clock_lock);
	s_batch_now = s_hal_snap.batch_now;
	os_unfair_lock_unlock(&s_clock_lock);
	s_step_count = s_hal_snap.steps;
	s_screen_update_count = s_hal_snap.screens;
	s_error_count = s_hal_snap.errors;
	tamalib_set_screen_ts(s_hal_snap.screen_ts);
	hw_snapshot_set(s_hal_snap.hw);
}

/* What the player sees and hears, in one number. */
static uint32_t s_qr_signature(void)
{
	uint32_t h = 2166136261u;
	const bool *p = &s_lcd[0][0];
	for (uint32_t i = 0; i < sizeof(s_lcd); i++) h = (h ^ p[i]) * 16777619u;
	for (int i = 0; i < IOS_HAL_ICON_COUNT; i++) h = (h ^ s_icons[i]) * 16777619u;
	return (h ^ s_tone_on) * 16777619u;
}

/* The picture alone (no tone). */
static uint32_t s_qr_screen_signature(void)
{
	uint32_t h = 2166136261u;
	const bool *p = &s_lcd[0][0];
	for (uint32_t i = 0; i < sizeof(s_lcd); i++) h = (h ^ p[i]) * 16777619u;
	for (int i = 0; i < IOS_HAL_ICON_COUNT; i++) h = (h ^ s_icons[i]) * 16777619u;
	return h;
}

/* Quick response stops at the first changed pixel, but these toys write
 * a new picture over several ms: holding there (the lead is given back
 * by pausing) showed half an old and half a new frame -- "tearing",
 * Salvador, 2026-12-07. So step on until the picture has stayed the same
 * for QR_SETTLE_QUIET_US (at most QR_SETTLE_MAX_US), stopping at any tone
 * edge so no beep is skipped. True if it stopped at a tone edge. */
static void s_qr_step(void);
#define QR_SETTLE_QUIET_US 40000u
#define QR_SETTLE_MAX_US   250000u
static bool s_qr_settle(void)
{
	timestamp_t start = s_batch_get(), last_change = start;
	uint32_t sig = s_qr_screen_signature();
	bool tone = s_tone_on;
	for (uint32_t i = 0; i < 400000; i++) {
		timestamp_t now = s_batch_get();
		if ((uint32_t)(now - last_change) >= QR_SETTLE_QUIET_US || (uint32_t)(now - start) >= QR_SETTLE_MAX_US) {
#ifdef QR_DEBUG
			fprintf(stderr, "settle: last change at +%u us, stopped at +%u us\n", (uint32_t)(last_change - start), (uint32_t)(now - start));
#endif
			return false;
		}
		s_qr_step();
		if (s_tone_on != tone) return true;
		uint32_t n = s_qr_screen_signature();
		if (n != sig) { sig = n; last_change = s_batch_get(); }
	}
	return false;
}

static void s_qr_set_pin(int btn, bool pressed)
{
	tamalib_set_button((button_t)btn, pressed ? BTN_STATE_PRESSED : BTN_STATE_RELEASED);
	if (btn < 4) {
		if (pressed) {
			s_btn_down |= (uint8_t)(1 << btn);
		} else {
			if (s_btn_down & (1 << btn)) {
				s_btn_up_at[btn] = s_batch_get();
				s_btn_up_known |= (uint8_t)(1 << btn);
			}
			s_btn_down &= (uint8_t)~(1 << btn);
		}
	}
}

static void s_qr_step(void)
{
	tamalib_step();
	s_step_count++;
}

static void s_qr_apply_pending(void)
{
	for (int b = 0; b < 4; b++) {
		if (!(s_qr_pending & (1 << b))) continue;
		s_qr_set_pin(b, true);
		if (s_qr_release_after & (1 << b)) s_qr_set_pin(b, false);
	}
	s_qr_pending = 0;
	s_qr_release_after = 0;
}

static bool s_qr_active(void)
{
	os_unfair_lock_lock(&s_clock_lock);
	bool ok = s_batched && !s_fast_forward;
	os_unfair_lock_unlock(&s_clock_lock);
	return ok && s_qr_enabled && s_speed == 1;
}

/* Runs at the top of ios_hal_run_to_now when presses are waiting. */
static void s_qr_flush(void)
{
	s_qr_continue_valid = false;
	if (!s_qr_active()) {
		s_qr_apply_pending();
		return;
	}
	/* The firmware must see the button up for a moment between two taps
	 * (it scans ~every 27 ms): step on with it up if it only just let go. */
	for (int b = 0; b < 4; b++) {
		if (!(s_qr_pending & (1 << b))) continue;
		/* Only after a release this session has seen: the clock is a
		 * wrapping 32-bit count, so against the never-set 0 a running
		 * time past ~36 min read as "just released" and this stepped
		 * ~30 s of Tama time ahead on every first press -- found
		 * 2026-12-07 as "tapping any button freezes" on an iPhone. */
		if (!(s_btn_up_known & (1 << b))) continue;
		timestamp_t since = s_btn_up_at[b];
		for (uint32_t i = 0; i < 200000; i++) {
			int32_t d = (int32_t)(s_batch_get() - since);
			if (d < 0 || d >= (int32_t)s_qr_gap_us) break;
			s_qr_step();
		}
	}

	os_unfair_lock_lock(&s_clock_lock);
	int32_t lead = (int32_t)(s_batch_now - s_real_elapsed_locked());
	os_unfair_lock_unlock(&s_clock_lock);
	if (lead < 0) lead = 0;
	int32_t room = QR_MAX_LEAD_US - lead;
	uint32_t limit = room < (int32_t)QR_MAX_BOOST_US ? (uint32_t)(room < 0 ? 0 : room) : QR_MAX_BOOST_US;
	if (limit < QR_MIN_BOOST_US) {
		s_qr_apply_pending();
		return;
	}

	s_qr_snap_save();
	timestamp_t t0 = s_hal_snap.batch_now;

	/* 1. Without the press: what the screen would show at each check,
	 * and where the first tone edge is (the look-ahead stops before it,
	 * so no beep that was coming anyway is skipped). */
	uint32_t checks = limit / QR_CHECK_US;
	uint32_t k = 0;
	bool tone = s_tone_on;
	while (k < checks) {
		s_qr_step();
		if (s_tone_on != tone) break;
		uint32_t el = (uint32_t)(s_batch_get() - t0);
		while (k < checks && el >= (k + 1) * QR_CHECK_US) {
			s_qr_sig[k++] = s_qr_signature();
		}
	}
	checks = k;

	/* 2. With the press, from the same point, through the whole window:
	 * where the menu icons first differ, where anything first differs,
	 * and where the press's own beep starts. On the main screen a press
	 * often nudges the pet's animation a beat before it moves the icon
	 * cursor, so the icon change wins when there is one. */
	s_qr_snap_load();
	for (int b = 0; b < 4; b++) {
		if (s_qr_pending & (1 << b)) s_qr_set_pin(b, true);
	}
	uint32_t icon_sig0 = 0;
	for (int i = 0; i < IOS_HAL_ICON_COUNT; i++) icon_sig0 = icon_sig0 * 2 + s_icons[i];
	int32_t first_any = -1, first_icon = -1, tone_at = -1;
	k = 0;
	tone = s_tone_on;
	while (k < checks) {
		s_qr_step();
		if (s_tone_on != tone) {   /* a beep that only the press made */
			tone_at = (int32_t)(s_batch_get() - t0);
			break;
		}
		uint32_t el = (uint32_t)(s_batch_get() - t0);
		while (k < checks && el >= (k + 1) * QR_CHECK_US) {
			if (first_any < 0 && s_qr_signature() != s_qr_sig[k]) first_any = (int32_t)((k + 1) * QR_CHECK_US);
			if (first_icon < 0) {
				uint32_t is = 0;
				for (int i = 0; i < IOS_HAL_ICON_COUNT; i++) is = is * 2 + s_icons[i];
				if (is != icon_sig0 && s_qr_signature() != s_qr_sig[k]) first_icon = (int32_t)((k + 1) * QR_CHECK_US);
			}
			k++;
		}
		if (first_icon >= 0) break;
	}
	/* After its beep the two runs can't be compared any more (the run
	 * without the press stopped before any tone edge), so look on for the
	 * icon change alone, to the end of the window. */
	int32_t icon_after_tone = -1, screen_after_tone = -1;
	if (tone_at >= 0 && first_icon < 0) {
		/* Inside a menu (no icons move) these toys beep at once but only
		 * redraw at their next beat, ~0.5 s later (Angel, P1, measured
		 * 2026-12-07): look on for that redraw too, a little past the
		 * window, so the picture follows the beep instead of the beat. */
		uint32_t px0 = s_qr_screen_signature();
		uint32_t after_end = limit + QR_AFTER_BEEP_EXTRA_US;
		if ((int32_t)after_end > room) after_end = (uint32_t)room;
		while ((uint32_t)(s_batch_get() - t0) < after_end) {
			s_qr_step();
			uint32_t is = 0;
			for (int i = 0; i < IOS_HAL_ICON_COUNT; i++) is = is * 2 + s_icons[i];
			if (is != icon_sig0) { icon_after_tone = (int32_t)(s_batch_get() - t0); break; }
			if (screen_after_tone < 0 && s_qr_screen_signature() != px0) {
				screen_after_tone = (int32_t)(s_batch_get() - t0);
			}
			/* The first redraw is the answer unless an icon moves soon
			 * after it (main screen: the pet's frame changes first). */
			if (screen_after_tone >= 0 && (int32_t)(s_batch_get() - t0) - screen_after_tone > 150000) break;
		}
		if (icon_after_tone < 0) icon_after_tone = screen_after_tone;
	}
#ifdef QR_DEBUG
	fprintf(stderr, "qr: limit %u checks %u any %d icon %d tone %d icon-after-tone %d\n", limit, checks, first_any, first_icon, tone_at, icon_after_tone);
#endif
	/* Stop at the icon change; else at the press's beep (heard at once,
	 * at its own length), jumping on to the icon change once the beep
	 * has ended (s_qr_continue_to); else at the first change of any kind.
	 * (first_icon is only ever found before the beep: that loop stops
	 * at the first tone edge.) */
	int32_t stop_at = first_icon >= 0 ? first_icon : tone_at >= 0 ? tone_at : first_any;
	s_qr_continue_valid = false;
	if (tone_at >= 0 && stop_at == tone_at && icon_after_tone > tone_at) {
		s_qr_continue_to = t0 + (timestamp_t)icon_after_tone;
		s_qr_continue_valid = true;
	}
	bool answered = stop_at >= 0;
	if (answered && (int32_t)(s_batch_get() - t0) > stop_at) {
		/* Ran past it: same run again from the start, up to there. */
		s_qr_snap_load();
		for (int b = 0; b < 4; b++) {
			if (s_qr_pending & (1 << b)) s_qr_set_pin(b, true);
		}
		while ((int32_t)(s_batch_get() - t0) < stop_at) s_qr_step();
	}
	/* A stop at a changed picture: let the toy finish drawing it. (A stop
	 * at the beep shows nothing new yet; the continuation settles.) */
	if (answered && stop_at != tone_at) {
		s_qr_settle();
	}

	if (answered) {
		s_qr_boosts++;
		s_qr_boost_us += (uint32_t)(s_batch_get() - t0);
		for (int b = 0; b < 4; b++) {
			if (s_qr_release_after & (1 << b)) s_qr_set_pin(b, false);
		}
		s_qr_pending = 0;
		s_qr_release_after = 0;
	} else {
		/* Nothing to see in time: as if the look-ahead never ran. */
		s_qr_snap_load();   /* pin states are part of the snapshot */
		s_btn_down &= (uint8_t)~s_qr_pending;
		s_qr_apply_pending();
	}
}

void ios_hal_set_quick_response(bool enabled)
{
	s_qr_enabled = enabled;
}

uint32_t ios_hal_quick_response_lead_us(void)
{
	os_unfair_lock_lock(&s_clock_lock);
	uint32_t v = s_qr_left_lead;
	if (s_batched) {
		int32_t l = (int32_t)(s_batch_now - s_real_elapsed_locked());
		v = l > 0 ? (uint32_t)l : 0;
	}
	os_unfair_lock_unlock(&s_clock_lock);
	return v;
}

uint64_t ios_hal_quick_response_count(void)
{
	return s_qr_boosts;
}

uint64_t ios_hal_quick_response_us(void)
{
	return s_qr_boost_us;
}

static bool s_tone_changed(bool on, uint32_t freq_dhz)
{
	return s_tone_on != on || (on && s_tone_freq_dhz != freq_dhz);
}

/* `at` is in units of 1/per_sec s on whichever clock is in use; a change of
 * clock clears s_sound_at_valid. */
static void s_sound_reached(uint32_t at, double per_sec)
{
	int32_t d = s_sound_at_valid ? (int32_t)(at - s_sound_at) : 0;
	if (d < 0) {
		return;
	}
	s_sound_secs += d / per_sec;
	s_sound_at = at;
	s_sound_at_valid = true;
}

static void s_sound_reached_now(void)
{
	os_unfair_lock_lock(&s_clock_lock);
	timestamp_t real = s_real_elapsed_locked();
	os_unfair_lock_unlock(&s_clock_lock);
	s_sound_reached(real, 1e6);
}

double ios_hal_sound_secs(void)
{
	double secs = s_sound_secs;
	s_sound_secs = 0;
	return secs;
}

bool ios_hal_run_to_now(uint32_t max_steps)
{
	/* A beep that starts in the look-ahead below keeps the lead it starts
	 * with, not the last beep's: that one stretched it by the difference
	 * (a Digimon's 31 ms beep sounded for up to 0.8 s). */
	if (!s_tone_on) {
		s_keep_valid = false;
	}
	if (s_qr_pending) {
		s_qr_flush();
	}
	/* The press's beep has ended: on to where the look-ahead saw the
	 * menu icon move (stopping at any new tone edge). */
	if (s_qr_continue_valid && !s_tone_on) {
		s_qr_continue_valid = false;
		for (uint32_t i = 0; i < 400000 && (int32_t)(s_batch_get() - s_qr_continue_to) < 0; i++) {
			s_qr_step();
			if (s_tone_on) {
				s_sound_reached_now();
				return true;
			}
		}
		if (s_qr_settle()) {
			s_sound_reached_now();
			return true;
		}
	}
	os_unfair_lock_lock(&s_clock_lock);
	timestamp_t real = s_real_elapsed_locked();
	/* Quick response's lead is given back by not stepping until real time
	 * catches up -- except while a tone sounds, which keeps whatever lead
	 * there was when it started, so a beep is never stretched. */
	timestamp_t target = real;
	if (s_tone_on) {
		if (!s_keep_valid) {
			int32_t l = (int32_t)(s_batch_now - real);
			s_keep_lead = l > 0 ? l : 0;
			s_keep_valid = true;
		}
		target = real + (timestamp_t)s_keep_lead;
	} else {
		s_keep_valid = false;
	}
	int32_t ahead = (int32_t)(s_batch_now - target);
	os_unfair_lock_unlock(&s_clock_lock);
	if (!s_sound_at_valid) {
		s_sound_reached(real + (timestamp_t)(ahead < 0 ? ahead : 0), 1e6);
	}
	bool tone = s_tone_on, changed = false;
	uint32_t freq = s_tone_freq_dhz;
	for (uint32_t i = 0; i < max_steps && ahead < 0 && !changed; i++) {
		tamalib_step();
		s_step_count++;
		ahead = (int32_t)(s_batch_get() - target);
		changed = s_tone_changed(tone, freq);
	}
	/* Heard when it happened: this far before the present. Time the core is
	 * ahead (quick response) doesn't count. */
	s_sound_reached(real + (timestamp_t)(ahead < 0 ? ahead : 0), 1e6);
	return changed;
}

static void *s_malloc(u32_t size)
{
	return malloc(size);
}

static void s_free(void *ptr)
{
	free(ptr);
}

static void s_halt(void)
{
	/* Firmware entered its own halt/sleep; nothing to do headlessly. */
}

static bool_t s_is_log_enabled(log_level_t level)
{
	return level == LOG_ERROR;
}

static void s_log(log_level_t level, char *buff, ...)
{
	/* iOS port: cpu.c calls log() unconditionally on every memory access
	 * (LOG_MEMORY/LOG_CPU/LOG_INT) -- it never checks is_log_enabled()
	 * itself for those, only for the one disassembly-trace call site.
	 * Filtering here, not just counting, is what actually keeps a live
	 * run from formatting and writing a line per RAM/display access. */
	if (level == LOG_ERROR) {
		s_error_count++;
	}
	if (!s_is_log_enabled(level)) {
		return;
	}
	/* The Yasashii's start-up code clears 32 nibbles (0xE60-0xE7F) that
	 * aren't RAM on this chip -- harmless, the real chip ignores them too,
	 * but it filled Xcode's console with dozens of scary-looking lines on
	 * every launch. Print the first few errors of a run, then stay quiet. */
	if (level == LOG_ERROR && s_error_count > 4) {
		if (s_error_count == 5) {
			fputs("(further core memory warnings hidden)\n", stderr);
		}
		return;
	}
	va_list args;
	va_start(args, buff);
	vfprintf(stderr, buff, args);
	va_end(args);
}

static void s_update_screen(void)
{
	s_screen_update_count++;
}

static void s_set_lcd_matrix(u8_t x, u8_t y, bool_t val)
{
	if (x < IOS_HAL_LCD_WIDTH && y < IOS_HAL_LCD_HEIGHT) {
		/* These toys' LCD sits the other way round (per Paramix Studio's
		 * V1Emu, checked there against every known ROM). */
		if (s_model == IOS_HAL_MODEL_DIGIMON || s_model == IOS_HAL_MODEL_YASASHII) {
			x = IOS_HAL_LCD_WIDTH - 1 - x;
			y = IOS_HAL_LCD_HEIGHT - 1 - y;
		}
		s_lcd[y][x] = val ? true : false;
	}
}

static void s_set_lcd_icon(u8_t icon, bool_t val)
{
	if (icon < IOS_HAL_ICON_COUNT) {
		/* Turned LCD: the icons run the other way too. The Digimon's are
		 * already numbered by place in hw.c. */
		if (s_model == IOS_HAL_MODEL_YASASHII) {
			icon = IOS_HAL_ICON_COUNT - 1 - icon;
		}
		s_icons[icon] = val ? true : false;
	}
}

static void s_set_frequency(u32_t freq)
{
	s_tone_freq_dhz = freq;
}

static void s_play_frequency(bool_t en)
{
	s_tone_on = en ? true : false;
}

static int s_handler(void)
{
	/* Only tamalib_mainloop() calls this; this port drives ios_hal_step()
	 * itself instead, so it's never actually invoked -- hal.h still
	 * requires every pointer to be non-NULL. */
	return 0;
}

static hal_t s_hal = {
	.malloc = s_malloc,
	.free = s_free,
	.halt = s_halt,
	.is_log_enabled = s_is_log_enabled,
	.log = s_log,
	.sleep_until = s_sleep_until,
	.get_timestamp = s_get_timestamp,
	.update_screen = s_update_screen,
	.set_lcd_matrix = s_set_lcd_matrix,
	.set_lcd_icon = s_set_lcd_icon,
	.set_frequency = s_set_frequency,
	.play_frequency = s_play_frequency,
	.handler = s_handler,
};

int ios_hal_start(const uint16_t *program, uint32_t program_words, int model)
{
	/* TamaLib's own program buffer spans a fixed MEMORY_SIZE (4096 words);
	 * sizing/padding it is the caller's job, same as every upstream front
	 * end. Kept as a parameter here for a future bounds check once real
	 * ROM loading lands. */
	(void)program_words;

	memset(s_lcd, 0, sizeof(s_lcd));
	memset(s_icons, 0, sizeof(s_icons));
	s_tone_on = false;
	s_tone_freq_dhz = 0;
	s_sound_at_valid = false;
	s_sound_secs = 0;
	s_step_count = 0;
	s_screen_update_count = 0;
	s_error_count = 0;
	s_fast_forward = false;
	s_ff_now = 0;
	s_batched = false;
	s_batch_now = 0;
	clock_gettime(CLOCK_MONOTONIC, &s_start_ts);
	s_speed = 1;
	s_qr_pending = 0;
	s_qr_release_after = 0;
	s_btn_down = 0;
	memset(s_btn_up_at, 0, sizeof(s_btn_up_at));
	s_btn_up_known = 0;
	s_keep_valid = false;
	s_keep_lead = 0;
	s_qr_continue_valid = false;
	s_qr_left_lead = 0;
	s_qr_boosts = 0;
	s_qr_boost_us = 0;
	s_qr_enabled = (model != IOS_HAL_MODEL_YASASHII);
	/* Tamaotch: needs ~0.3 s between taps (InputController). */
	s_qr_gap_us = (model == IOS_HAL_MODEL_TAMAOTCH) ? 300000u : 60000u;
	/* Never 0: TamaLib reads 0 as "don't pace at all". */
	tamalib_set_speed(1);

	/* Per-model wiring (see hw.c / cpu.c). Set before tamalib_init() so the
	 * very first LCD writes already use it. */
	s_model = model;
	/* The Morino shares the P1's model; told apart by its own code that
	 * counts how often the pet went hungry (see ios_hal_fill_hearts), which
	 * is the same in the English ROM. */
	s_is_morino = model == IOS_HAL_MODEL_P1 && program_words > 0xFB6
	              && program[0x73D] == 0xB1F && program[0xFB4] == 0xB1F
	              && program[0xFB5] == 0xC21 && program[0xFB6] == 0x83D;
	hw_set_model((model == IOS_HAL_MODEL_ICON_PER_SEGMENT || model == IOS_HAL_MODEL_MOTHRA
	              || model == IOS_HAL_MODEL_TAMAOTCH || model == IOS_HAL_MODEL_GENJINTCH)
	               ? HW_MODEL_ICON_PER_SEGMENT
	           : model == IOS_HAL_MODEL_YASASHII ? HW_MODEL_DIRECT
	           : model == IOS_HAL_MODEL_DIGIMON ? HW_MODEL_DIGIMON
	           : HW_MODEL_P1);
	/* Not for every model: on the Yasashii, key interrupts made a resumed
	 * save drift from the run it was saved from (Tools/v1check). */
	cpu_kmask_fix = (model == IOS_HAL_MODEL_DIGIMON || model == IOS_HAL_MODEL_MOTHRA
	                 || model == IOS_HAL_MODEL_GENJINTCH);
	cpu_prog_timer_sel_fix = (model == IOS_HAL_MODEL_TAMAOTCH || model == IOS_HAL_MODEL_MOTHRA
	                          || model == IOS_HAL_MODEL_GENJINTCH || model == IOS_HAL_MODEL_SANTACLAUTCH);
	cpu_wire_enabled = (model == IOS_HAL_MODEL_DIGIMON);
	cpu_bank_ext = (model == IOS_HAL_MODEL_SANTACLAUTCH);
	if (cpu_bank_ext && program_words < 0x10000) {
		return 1;
	}
	s_link_valid = false;

	tamalib_register_hal(&s_hal);
	/* 0 = success, matching tamalib_init's own convention (ORs cpu_init's
	 * and hw_init's results, both 0 on success). */
	return tamalib_init((const u12_t *)program, NULL, 1000000);
}

/* Linked play (the Digimon's battle wire): fixed frames of exactly 1/60 s
 * of the toy's own time, counted on the core's 32,768 Hz tick counter
 * (546 or 547 ticks, alternating so 60 make a second). Events are stamped
 * relative to the frame's nominal start, and the other side's are played
 * back at the same offsets into this side's frame, so the waveform arrives
 * exactly as sent, only later by whole frames. */
static uint32_t s_link_frame_start = 0;
static uint32_t s_link_frame_end = 0;
static uint32_t s_link_frame_index = 0;

void ios_hal_link_reset(void)
{
	s_link_valid = false;
	s_sound_at_valid = false;
	cpu_wire_reset();
}

void ios_hal_link_frame_begin(void)
{
	if (!s_link_valid) {
		s_link_valid = true;
		s_link_frame_end = cpu_wire_tick();
		s_link_frame_index = 0;
	}
	s_link_frame_start = s_link_frame_end;
	uint32_t i = s_link_frame_index % 60;
	uint32_t len = ((i + 1) * 32768u) / 60u - (i * 32768u) / 60u;
	s_link_frame_end = s_link_frame_start + len;
	s_link_frame_index++;
}

bool ios_hal_link_frame_run(uint32_t max_steps)
{
	if (s_qr_pending) {
		s_qr_flush();
	}
	if (!s_sound_at_valid) {
		s_sound_reached(cpu_wire_tick(), 32768.0);
	}
	bool tone = s_tone_on, changed = false;
	uint32_t freq = s_tone_freq_dhz;
	for (uint32_t i = 0; i < max_steps && !changed && (int32_t)(cpu_wire_tick() - s_link_frame_end) < 0; i++) {
		tamalib_step();
		s_step_count++;
		changed = s_tone_changed(tone, freq);
	}
	s_sound_reached(cpu_wire_tick(), 32768.0);
	return changed;
}

uint32_t ios_hal_wire_take(uint8_t *out, uint32_t cap)
{
	u32_t ticks[64];
	u8_t lows[64];
	uint32_t n = cpu_wire_take(ticks, lows, cap / 3 < 64 ? cap / 3 : 64);
	for (uint32_t i = 0; i < n; i++) {
		uint32_t off = ticks[i] - s_link_frame_start;
		if (off > 0xFFFF) off = 0xFFFF;
		out[3 * i] = (uint8_t)off;
		out[3 * i + 1] = (uint8_t)(off >> 8);
		out[3 * i + 2] = lows[i];
	}
	return n * 3;
}

void ios_hal_wire_give(const uint8_t *data, uint32_t len)
{
	for (uint32_t i = 0; i + 3 <= len; i += 3) {
		uint32_t off = (uint32_t)data[i] | (uint32_t)data[i + 1] << 8;
		cpu_wire_peer_at(s_link_frame_start + off, data[i + 2]);
	}
}

uint32_t ios_hal_wire_activity(void)
{
	return cpu_wire_activity();
}

bool ios_hal_has_wire(void)
{
	return cpu_wire_enabled != 0;
}

void ios_hal_step(void)
{
	tamalib_step();
	s_step_count++;
}

void ios_hal_step_many(uint32_t count)
{
	for (uint32_t i = 0; i < count; i++) {
		tamalib_step();
	}
	s_step_count += count;
}

void ios_hal_stop(void)
{
	tamalib_set_speed(1);
	tamalib_release();
}

void ios_hal_set_speed(uint8_t multiplier)
{
	/* A single byte the stepping thread only ever reads (cpu.c's
	 * speed_ratio), so no lock: it just starts dividing each step's wait
	 * by the new value from the next step on. */
	tamalib_set_speed(multiplier < 1 ? 1 : multiplier);
	s_speed = multiplier < 1 ? 1 : multiplier;
}

bool ios_hal_get_pixel(uint8_t x, uint8_t y)
{
	if (x >= IOS_HAL_LCD_WIDTH || y >= IOS_HAL_LCD_HEIGHT) {
		return false;
	}
	return s_lcd[y][x];
}

void ios_hal_get_frame(uint8_t *out_bits_64, uint8_t *out_icons)
{
	memset(out_bits_64, 0, 64);
	for (uint8_t y = 0; y < IOS_HAL_LCD_HEIGHT; y++) {
		for (uint8_t x = 0; x < IOS_HAL_LCD_WIDTH; x++) {
			if (s_lcd[y][x]) {
				uint32_t bit = (uint32_t)y * IOS_HAL_LCD_WIDTH + x;
				out_bits_64[bit / 8] |= (uint8_t)(0x80 >> (bit % 8));
			}
		}
	}
	uint8_t icons = 0;
	for (uint8_t i = 0; i < IOS_HAL_ICON_COUNT; i++) {
		if (s_icons[i]) {
			icons |= (uint8_t)(1 << i);
		}
	}
	*out_icons = icons;
}

bool ios_hal_get_icon(uint8_t icon)
{
	if (icon >= IOS_HAL_ICON_COUNT) {
		return false;
	}
	return s_icons[icon];
}

void ios_hal_set_button(int btn, bool pressed)
{
	if (btn < 0 || btn > 7) {
		return;
	}
	/* K10-K13 only exist as buttons on the Yasashii; elsewhere upstream
	 * leaves them low and the ROM may read them, so never touch them. */
	if (btn > 3 && s_model != IOS_HAL_MODEL_YASASHII) {
		return;
	}
	/* Quick response (see s_qr_flush): a new press waits for the next
	 * ios_hal_run_to_now, which runs the look-ahead. Same thread. */
	if (btn < 4 && s_qr_active()) {
		uint8_t bit = (uint8_t)(1 << btn);
		if (pressed) {
			if (!(s_btn_down & bit)) {
				s_qr_pending |= bit;
				s_qr_release_after &= (uint8_t)~bit;
			}
			return;
		}
		if (s_qr_pending & bit) {
			s_qr_release_after |= bit;
			return;
		}
	} else if (s_qr_pending) {
		s_qr_apply_pending();
	}
	s_qr_set_pin(btn, pressed);
}

uint8_t ios_hal_get_lamps(void)
{
	if (s_model != IOS_HAL_MODEL_YASASHII) {
		return 0;
	}
	/* Port index (cpu_get_out_port) per lamp, in IOS_HAL_LAMP_* bit order.
	 * Active low: a lamp is lit while its port isn't all ones. */
	static const uint8_t ports[6] = {
		4, /* P0: meal */
		5, /* P1: happiness */
		6, /* P2: affection */
		2, /* R2: toilet */
		1, /* R1: lights */
		0, /* R0: status */
	};
	uint8_t lamps = 0;
	for (int i = 0; i < 6; i++) {
		if (cpu_get_out_port(ports[i]) != 0xF) {
			lamps |= (uint8_t)(1 << i);
		}
	}
	return lamps;
}

/* Every one of these toys keeps its clock as a run of RAM nibbles: seconds
 * (ones, tens), minutes (ones, tens), then the hour. Only where the run
 * starts and how the hour is written differ. Found 2026-11-26 by running
 * each ROM headless for 26 emulated hours after setting the clock and
 * watching which nibbles change every 1 s / 10 s / 1 min / 10 min / 1 h:
 *   P1, P2, Angel, Morino  at 0x010: hour 0-23 as one binary byte (lo, hi)
 *   Genjintch, Mothra,
 *   Yasashii, Digimon     at 0x01A: hour 1-12, then a PM flag nibble (0/1)
 *   Tamaotch              at 0x102: hour 0-11 as two decimal digits, PM =
 *                                   bit 3 of the tens nibble
 *   Umino                 at 0x011: hour 1-12 as two decimal digits, then
 *                                   the same hour 0-23 as two more, and a
 *                                   PM flag (0/1) just before, at 0x010
 *                                   (without it the ROM rebuilt the 0-23
 *                                   copy 12 hours off at the next noon)
 * Digimon (V1-V3) also has a run that counts hours past 24 and never wraps;
 * that one isn't its clock. The one at 0x01A is (2026-12-22: 50 emulated
 * hours, right through noon and midnight, matching its clock screen). */
enum { CLK_NONE, CLK_BIN24, CLK_12_PMFLAG, CLK_BCD11_PMBIT, CLK_UMINO };

static void s_ram_put(u12_t addr, u4_t v)
{
	MEM_BUFFER_TYPE *mem = cpu_get_state()->memory;
	SET_RAM_MEMORY(mem, addr, v);
}

static u4_t s_ram_get(u12_t addr)
{
	MEM_BUFFER_TYPE *mem = cpu_get_state()->memory;
	return GET_RAM_MEMORY(mem, addr);
}

/* Where each toy keeps its hunger and happiness (Digimon: strength) and
 * their full values, from Paramix Studio's FULL CARE table (V1Emu); checked
 * on every toy's own status pages, headless, 2026-12-21. P1, P2, Angel and
 * Morino share one layout. The Mothra's were found on its status pages too,
 * 2026-12-22. */
bool ios_hal_fill_hearts(void)
{
	u12_t hunger, happy;
	u4_t hunger_full = 4, happy_full = 4;
	switch (s_model) {
	case IOS_HAL_MODEL_P1:               hunger = 0x040; happy = 0x041; hunger_full = happy_full = 15; break;
	case IOS_HAL_MODEL_GENJINTCH:        hunger = 0x03E; happy = 0x03D; happy_full = 5; break;
	case IOS_HAL_MODEL_MOTHRA:           hunger = 0x03E; happy = 0x03D; break;
	case IOS_HAL_MODEL_ICON_PER_SEGMENT: hunger = 0x07E; happy = 0x07F; break;
	case IOS_HAL_MODEL_YASASHII:         hunger = 0x031; happy = 0x032; break;
	case IOS_HAL_MODEL_TAMAOTCH:         hunger = 0x1E0; happy = 0x1E1; break;
	case IOS_HAL_MODEL_DIGIMON:          hunger = 0x03E; happy = 0x03D; break;
	case IOS_HAL_MODEL_SANTACLAUTCH:
		/* Addresses from TamaNest (classic_eztools.h, santa_policy.h; Rurounik
		 * and WavieGotchi). Not before Santa has come (0x002 reaches 11) or
		 * once he's gone (0x069, 0x066; mode 12 is his farewell). */
		if (s_ram_get(0x002) != 11 || !s_ram_get(0x069) || s_ram_get(0x066) || s_ram_get(0x005) == 12
		    || s_ram_get(0x008) > 4 || s_ram_get(0x009) > 4) return false;
		s_ram_put(0x008, 4);
		s_ram_put(0x009, 4);
		return true;
	default: return false;
	}
	bool calling = s_ram_get(hunger) == 0 || s_ram_get(happy) == 0;
	if (s_ram_get(hunger) < hunger_full) s_ram_put(hunger, hunger_full);
	if (s_ram_get(happy) < happy_full) s_ram_put(happy, happy_full);
	if (s_model == IOS_HAL_MODEL_GENJINTCH || s_model == IOS_HAL_MODEL_MOTHRA
	    || s_model == IOS_HAL_MODEL_DIGIMON) {
		/* What eating and playing do in these ROMs (Genjintch 0x647, Mothra
		 * 0x647, Digimon V1 0x6DC): drop the two empty-heart calls (0x065
		 * bits 2 and 1) and, on the first two, their time to answer (0x07A,
		 * 0x07C; 0xFF = none), then, unless the third call (bit 0) is open,
		 * the flags they raised in 0x006. Bit 0 there runs a clock at 0x040
		 * that ends the pet's life at 16 waking hours, so leaving it on
		 * killed a pet with full hearts. Done even when nothing is empty
		 * now, to save pets filled before this was known (2026-12-23). */
		u4_t calls = s_ram_get(0x065) & 0x9;
		s_ram_put(0x065, calls);
		if (s_model != IOS_HAL_MODEL_DIGIMON) {
			for (u12_t i = 0; i < 4; i++) s_ram_put(0x07A + i, 0xF);
		}
		if (!(calls & 0x1)) s_ram_put(0x006, s_ram_get(0x006) & 0x6);
		return true;
	}
	if (s_model == IOS_HAL_MODEL_ICON_PER_SEGMENT) {
		/* Umino, as eating (ROM 0xA06) and playing (0xA23) do: stop the time
		 * to answer both calls (0x152, 0x154), drop the calls (0x1EF bits 0
		 * and 1) and stop the hungry countdown (0x15C, ~19 waking hours). At
		 * 0 the pet leaves, and only a meal stops it, so it used to leave
		 * with full hearts. Done even when nothing is empty now, to save
		 * pets filled before this was known (2026-12-24). */
		for (u12_t i = 0; i < 4; i++) s_ram_put(0x152 + i, 0);
		s_ram_put(0x15C, 0);
		s_ram_put(0x15D, 0);
		u4_t calls = s_ram_get(0x1EF) & 0xC;
		s_ram_put(0x1EF, calls);
		if (calling && !calls) {
			/* The icon is only drawn once, so put it out here. */
			MEM_BUFFER_TYPE *mem = cpu_get_state()->memory;
			SET_DISP2_MEMORY(mem, 0xEB8, 0);
			SET_DISP2_MEMORY(mem, 0xEB9, 0);
			cpu_refresh_hw();
		}
		return true;
	}
	/* Morino: a meal clears how many times it went hungry (0x01F, ROM
	 * 0x73D). At 3 the pet dies, so filling hearts instead of feeding used to
	 * kill it the third time (2026-12-24). */
	if (s_is_morino) s_ram_put(0x01F, 0);
	/* P1 family: end the call for empty hearts, as feeding does; the game
	 * then puts the attention icon out itself. The Yasashii and
	 * Tamaotch need nothing: they notice full hearts by themselves (the
	 * Tamaotch only once it has had a lesson too, as on the toy). */
	if (calling && s_model == IOS_HAL_MODEL_P1) s_ram_put(0x208, 0);
	return true;
}

/* The Tamaotch shows its skull on and off while the pet is sick, and no
 * lasting flag for it was found in its memory: this looks for the skull. */
static bool s_skull_showing(void)
{
	static const char *const skull[4] = { ".#####.", "#######", "#..#..#", "#######" };
	for (int y = 0; y + 4 <= IOS_HAL_LCD_HEIGHT; y++) {
		for (int x = 0; x + 7 <= IOS_HAL_LCD_WIDTH; x++) {
			int same = 0;
			while (same < 28 && s_lcd[y + same / 7][x + same % 7] == (skull[same / 7][same % 7] == '#')) same++;
			if (same == 28) return true;
		}
	}
	return false;
}

/* Hidden for up to 15 minutes at a time, so it stays sick for 40 after each
 * look, also over the restarts of a long catch-up. */
static bool s_tamaotch_sick(void)
{
	uint32_t now = ios_hal_elapsed_us();
	if (s_skull_showing()) {
		s_skull_seen = true;
		s_skull_us = now;
	} else if (now - s_skull_us > 2400000000u) {
		s_skull_seen = false;
	}
	return s_skull_seen;
}

/* Found headless on 2026-12-24 by leaving pets alone until the skull came:
 * these turn on with it and off with the cure, and stay on while it's asleep
 * and the skull is hidden. The Morino has the P1's code for it, but its pet
 * was never seen sick. */
bool ios_hal_is_sick(void)
{
	switch (s_model) {
	case IOS_HAL_MODEL_P1:               return s_ram_get(0x048) != 0;
	case IOS_HAL_MODEL_GENJINTCH:
	case IOS_HAL_MODEL_MOTHRA:
	case IOS_HAL_MODEL_DIGIMON:          return (s_ram_get(0x005) & 0x1) != 0;
	case IOS_HAL_MODEL_ICON_PER_SEGMENT: return (s_ram_get(0x070) & 0x4) != 0;
	case IOS_HAL_MODEL_TAMAOTCH:         return s_tamaotch_sick();
	default:                             return false;
	}
}

/* Which character it is, not a real age group, but they are numbered in the
 * order they grow. Followed headless for a week each on 2026-12-24, hearts
 * kept full: every change here was a new character on screen. */
int ios_hal_stage(void)
{
	int who;
	switch (s_model) {
	case IOS_HAL_MODEL_P1:               return s_ram_get(0x05D);   /* 0 once it's gone */
	case IOS_HAL_MODEL_GENJINTCH:
	case IOS_HAL_MODEL_MOTHRA:
	case IOS_HAL_MODEL_YASASHII:
	case IOS_HAL_MODEL_DIGIMON:          who = s_ram_get(0x00B); return who == 15 ? 0 : who;   /* 15: gone */
	case IOS_HAL_MODEL_ICON_PER_SEGMENT: return s_ram_get(0x0C6) + 1;   /* 0 for the baby */
	case IOS_HAL_MODEL_TAMAOTCH:         return s_ram_get(0x1EA);
	default:                             return 0;
	}
}

/* The same places as ios_hal_fill_hearts. Care mistakes, over the pet's whole
 * life, only where they are known: P1, P2 and Angel (TamaKit by
 * SuperCodingBear, and TamaNest). */
int ios_hal_pet_stats(void)
{
	if (s_model == IOS_HAL_MODEL_SANTACLAUTCH) {
		if (s_ram_get(0x002) != 11 || !s_ram_get(0x069) || s_ram_get(0x066) || s_ram_get(0x005) == 12) return PET_STATS_NO_PET;
		return pet_stats(s_ram_get(0x008), 4, s_ram_get(0x009), 4, -1);
	}
	if (!ios_hal_stage()) return PET_STATS_NO_PET;
	switch (s_model) {
	case IOS_HAL_MODEL_P1:               return pet_stats(s_ram_get(0x040), 15, s_ram_get(0x041), 15, s_is_morino ? -1 : s_ram_get(0x042));
	/* 0x03F: a second hunger digit, for a pet fuller than full. Happiness goes
	 * to 5, but the status page is full at 4 hearts. */
	case IOS_HAL_MODEL_GENJINTCH:        return pet_stats(s_ram_get(0x03F) ? 4 : s_ram_get(0x03E), 4, s_ram_get(0x03D), 4, -1);
	case IOS_HAL_MODEL_MOTHRA:
	case IOS_HAL_MODEL_DIGIMON:          return pet_stats(s_ram_get(0x03F) ? 4 : s_ram_get(0x03E), 4, s_ram_get(0x03D), 4, -1);
	case IOS_HAL_MODEL_ICON_PER_SEGMENT: return pet_stats(s_ram_get(0x07E), 4, s_ram_get(0x07F), 4, -1);
	case IOS_HAL_MODEL_YASASHII:         return pet_stats(s_ram_get(0x031), 4, s_ram_get(0x032), 4, -1);
	case IOS_HAL_MODEL_TAMAOTCH:         return pet_stats(s_ram_get(0x1E0), 4, s_ram_get(0x1E1), 4, -1);
	default:                             return PET_STATS_NO_PET;
	}
}

/* The Santaclautchi's clock: 0x00C-0x011 hold hour, minute and second (24 h)
 * and 0x0C0-0x0C5 month, day and year, each as two digits, tens first. */
#define SANTA_CLOCK 0x00C
#define SANTA_DATE  0x0C0

static int s_santa_pair(u12_t n)
{
	u4_t tens = s_ram_get(n), ones = s_ram_get(n + 1);
	return tens > 9 || ones > 9 ? -1 : tens * 10 + ones;
}

static void s_santa_put(u12_t n, int value)
{
	s_ram_put(n, (u4_t)(value / 10));
	s_ram_put(n + 1, (u4_t)(value % 10));
}

/* Set by the player and past the date and time screens (mode 1)? */
static bool s_santa_clock_valid(void)
{
	int h = s_santa_pair(SANTA_CLOCK), m = s_santa_pair(SANTA_CLOCK + 2), s = s_santa_pair(SANTA_CLOCK + 4);
	int mo = s_santa_pair(SANTA_DATE), d = s_santa_pair(SANTA_DATE + 2), y = s_santa_pair(SANTA_DATE + 4);
	return h >= 0 && h < 24 && m >= 0 && m < 60 && s >= 0 && s < 60
	       && mo >= 1 && mo <= 12 && d >= 1 && d <= 31 && y >= 0 && s_ram_get(0x005) != 1;
}

bool ios_hal_set_date(int year, int month, int day)
{
	if (s_model != IOS_HAL_MODEL_SANTACLAUTCH || year < 0 || month < 1 || month > 12 || day < 1 || day > 31
	    || !s_santa_clock_valid()) return false;
	s_santa_put(SANTA_DATE, month);
	s_santa_put(SANTA_DATE + 2, day);
	s_santa_put(SANTA_DATE + 4, year % 100);
	return true;
}

bool ios_hal_set_clock(int hour, int minute, int second)
{
	if (hour < 0 || hour > 23 || minute < 0 || minute > 59 || second < 0 || second > 59) return false;
	if (s_model == IOS_HAL_MODEL_SANTACLAUTCH) {
		if (!s_santa_clock_valid()) return false;
		s_santa_put(SANTA_CLOCK, hour);
		s_santa_put(SANTA_CLOCK + 2, minute);
		s_santa_put(SANTA_CLOCK + 4, second);
		return true;
	}
	int kind;
	u12_t b;
	switch (s_model) {
	case IOS_HAL_MODEL_P1:               kind = CLK_BIN24;       b = 0x010; break;
	case IOS_HAL_MODEL_GENJINTCH:
	case IOS_HAL_MODEL_MOTHRA:
	case IOS_HAL_MODEL_DIGIMON:
	case IOS_HAL_MODEL_YASASHII:         kind = CLK_12_PMFLAG;   b = 0x01A; break;
	case IOS_HAL_MODEL_TAMAOTCH:         kind = CLK_BCD11_PMBIT; b = 0x102; break;
	case IOS_HAL_MODEL_ICON_PER_SEGMENT: kind = CLK_UMINO;       b = 0x011; break;
	default: return false;
	}

	/* Refuse unless what's there already reads as a valid time, so a wrong
	 * guess about a ROM can't scribble over unrelated RAM. */
	u4_t s0 = s_ram_get(b), s1 = s_ram_get(b + 1), m0 = s_ram_get(b + 2), m1 = s_ram_get(b + 3);
	u4_t h0 = s_ram_get(b + 4), h1 = s_ram_get(b + 5);
	if (s0 > 9 || s1 > 5 || m0 > 9 || m1 > 5) return false;
	int h12 = hour % 12 == 0 ? 12 : hour % 12;
	switch (kind) {
	case CLK_BIN24:
		if ((h1 << 4 | h0) > 23) return false;
		break;
	case CLK_12_PMFLAG:
		if (h0 < 1 || h0 > 12 || h1 > 1) return false;
		break;
	case CLK_BCD11_PMBIT:
		if (h0 > 9 || (h1 & 7) > 1 || (h1 & 7) * 10 + h0 > 11) return false;
		break;
	case CLK_UMINO: {
		u4_t g0 = s_ram_get(b + 6), g1 = s_ram_get(b + 7);
		int v12 = h1 * 10 + h0, v24 = g1 * 10 + g0;
		if (h0 > 9 || g0 > 9 || v12 < 1 || v12 > 12 || v24 > 23 || s_ram_get(b - 1) > 1) return false;
		break;
	}
	}

	s_ram_put(b,     (u4_t)(second % 10));
	s_ram_put(b + 1, (u4_t)(second / 10));
	s_ram_put(b + 2, (u4_t)(minute % 10));
	s_ram_put(b + 3, (u4_t)(minute / 10));
	switch (kind) {
	case CLK_BIN24:
		s_ram_put(b + 4, (u4_t)(hour & 0xF));
		s_ram_put(b + 5, (u4_t)(hour >> 4));
		break;
	case CLK_12_PMFLAG:
		s_ram_put(b + 4, (u4_t)h12);
		s_ram_put(b + 5, hour >= 12);
		break;
	case CLK_BCD11_PMBIT:
		s_ram_put(b + 4, (u4_t)(hour % 12 % 10));
		s_ram_put(b + 5, (u4_t)(hour % 12 / 10 | (hour >= 12 ? 8 : 0)));
		break;
	case CLK_UMINO:
		s_ram_put(b + 4, (u4_t)(h12 % 10));
		s_ram_put(b + 5, (u4_t)(h12 / 10));
		s_ram_put(b + 6, (u4_t)(hour % 10));
		s_ram_put(b + 7, (u4_t)(hour / 10));
		s_ram_put(b - 1, hour >= 12);
		break;
	}
	return true;
}

bool ios_hal_tone_on(void)
{
	return s_tone_on;
}

uint32_t ios_hal_tone_freq_dhz(void)
{
	return s_tone_freq_dhz;
}

uint64_t ios_hal_step_count(void)
{
	return s_step_count;
}

uint32_t ios_hal_elapsed_us(void)
{
	return s_get_timestamp();
}

uint64_t ios_hal_screen_update_count(void)
{
	return s_screen_update_count;
}

uint64_t ios_hal_error_count(void)
{
	return s_error_count;
}

/* iOS port: save/restore, on top of TamaLib's own cpu_get_state() -- see
 * that function's own doc comment in cpu.h for why its fields (not
 * next_pc, not the input pins, not the speed/ref-timestamp bookkeeping)
 * are exactly what's needed to resume correctly: cpu_step() always
 * recomputes next_pc fresh from pc at the start of each step, button pins
 * are correctly reset to "released" by hw_init() on the next
 * ios_hal_start(), and the speed/ref-timestamp fields are re-derived from
 * the freq passed to that same call. Fixed, manually-laid-out format
 * (not a struct dump) so there's no compiler-dependent padding to worry
 * about matching between a save and a later load. */

#define IOS_HAL_STATE_VERSION 1

/* Santaclautchi only, at the end of its saves: the bank of every return
 * address on the stack (cpu_bank_ext in cpu.c), two to a byte. */
#define BANK_TAG_BYTES 128

static uint32_t s_cursor_put_u8(uint8_t *buf, uint32_t pos, uint32_t cap, uint8_t v)
{
	if (pos < cap) {
		buf[pos] = v;
	}
	return pos + 1;
}

static uint32_t s_cursor_put_u16(uint8_t *buf, uint32_t pos, uint32_t cap, uint16_t v)
{
	pos = s_cursor_put_u8(buf, pos, cap, (uint8_t)(v & 0xFF));
	pos = s_cursor_put_u8(buf, pos, cap, (uint8_t)((v >> 8) & 0xFF));
	return pos;
}

static uint32_t s_cursor_put_u32(uint8_t *buf, uint32_t pos, uint32_t cap, uint32_t v)
{
	pos = s_cursor_put_u16(buf, pos, cap, (uint16_t)(v & 0xFFFF));
	pos = s_cursor_put_u16(buf, pos, cap, (uint16_t)((v >> 16) & 0xFFFF));
	return pos;
}

static uint32_t s_cursor_get_u8(const uint8_t *buf, uint32_t pos, uint32_t len, uint8_t *out)
{
	*out = (pos < len) ? buf[pos] : 0;
	return pos + 1;
}

static uint32_t s_cursor_get_u16(const uint8_t *buf, uint32_t pos, uint32_t len, uint16_t *out)
{
	uint8_t lo, hi;
	pos = s_cursor_get_u8(buf, pos, len, &lo);
	pos = s_cursor_get_u8(buf, pos, len, &hi);
	*out = (uint16_t)(lo | (hi << 8));
	return pos;
}

static uint32_t s_cursor_get_u32(const uint8_t *buf, uint32_t pos, uint32_t len, uint32_t *out)
{
	uint16_t lo, hi;
	pos = s_cursor_get_u16(buf, pos, len, &lo);
	pos = s_cursor_get_u16(buf, pos, len, &hi);
	*out = (uint32_t)lo | ((uint32_t)hi << 16);
	return pos;
}

uint32_t ios_hal_state_size(void)
{
	/* version(4) + pc,x,y(2 each=6) + a,b,np,sp,flags(1 each=5) +
	 * tick_counter + 8 clk timers + prog_timer_timestamp (4 each=40) +
	 * prog_timer_enabled,data,rld(1 each=3) + call_depth(4) +
	 * INT_SLOT_NUM interrupts x 4 bytes each + cpu_halted(1) +
	 * MEM_BUFFER_SIZE memory + LCD bits + icons + tone_on(1) +
	 * tone_freq_dhz(4) + saved elapsed_us(4) */
	return 4 + 6 + 5 + 40 + 3 + 4 + (INT_SLOT_NUM * 4) + 1 + MEM_BUFFER_SIZE
		+ (IOS_HAL_LCD_WIDTH * IOS_HAL_LCD_HEIGHT) + IOS_HAL_ICON_COUNT + 1 + 4 + 4
		+ (cpu_bank_ext ? BANK_TAG_BYTES : 0);
}

uint32_t ios_hal_save_state(uint8_t *out_buffer, uint32_t out_capacity)
{
	state_t *state = cpu_get_state();
	uint32_t pos = 0;
	uint32_t needed = ios_hal_state_size();

	if (out_capacity < needed) {
		return 0;
	}

	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, IOS_HAL_STATE_VERSION);
	pos = s_cursor_put_u16(out_buffer, pos, out_capacity, *state->pc);
	pos = s_cursor_put_u16(out_buffer, pos, out_capacity, *state->x);
	pos = s_cursor_put_u16(out_buffer, pos, out_capacity, *state->y);
	pos = s_cursor_put_u8(out_buffer, pos, out_capacity, *state->a);
	pos = s_cursor_put_u8(out_buffer, pos, out_capacity, *state->b);
	pos = s_cursor_put_u8(out_buffer, pos, out_capacity, *state->np);
	pos = s_cursor_put_u8(out_buffer, pos, out_capacity, *state->sp);
	pos = s_cursor_put_u8(out_buffer, pos, out_capacity, *state->flags);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, *state->tick_counter);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, *state->clk_timer_2hz_timestamp);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, *state->clk_timer_4hz_timestamp);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, *state->clk_timer_8hz_timestamp);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, *state->clk_timer_16hz_timestamp);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, *state->clk_timer_32hz_timestamp);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, *state->clk_timer_64hz_timestamp);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, *state->clk_timer_128hz_timestamp);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, *state->clk_timer_256hz_timestamp);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, *state->prog_timer_timestamp);
	pos = s_cursor_put_u8(out_buffer, pos, out_capacity, *state->prog_timer_enabled);
	pos = s_cursor_put_u8(out_buffer, pos, out_capacity, *state->prog_timer_data);
	pos = s_cursor_put_u8(out_buffer, pos, out_capacity, *state->prog_timer_rld);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, *state->call_depth);
	for (int i = 0; i < INT_SLOT_NUM; i++) {
		pos = s_cursor_put_u8(out_buffer, pos, out_capacity, state->interrupts[i].factor_flag_reg);
		pos = s_cursor_put_u8(out_buffer, pos, out_capacity, state->interrupts[i].mask_reg);
		pos = s_cursor_put_u8(out_buffer, pos, out_capacity, state->interrupts[i].triggered);
		pos = s_cursor_put_u8(out_buffer, pos, out_capacity, state->interrupts[i].vector);
	}
	pos = s_cursor_put_u8(out_buffer, pos, out_capacity, *state->cpu_halted);
	for (uint32_t i = 0; i < MEM_BUFFER_SIZE; i++) {
		pos = s_cursor_put_u8(out_buffer, pos, out_capacity, state->memory[i]);
	}
	for (uint8_t y = 0; y < IOS_HAL_LCD_HEIGHT; y++) {
		for (uint8_t x = 0; x < IOS_HAL_LCD_WIDTH; x++) {
			pos = s_cursor_put_u8(out_buffer, pos, out_capacity, s_lcd[y][x] ? 1 : 0);
		}
	}
	for (int i = 0; i < IOS_HAL_ICON_COUNT; i++) {
		pos = s_cursor_put_u8(out_buffer, pos, out_capacity, s_icons[i] ? 1 : 0);
	}
	pos = s_cursor_put_u8(out_buffer, pos, out_capacity, s_tone_on ? 1 : 0);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, s_tone_freq_dhz);
	pos = s_cursor_put_u32(out_buffer, pos, out_capacity, s_get_timestamp());
	if (cpu_bank_ext) {
		const u8_t *tags = cpu_get_bank_tags();
		for (int i = 0; i < BANK_TAG_BYTES; i++) {
			pos = s_cursor_put_u8(out_buffer, pos, out_capacity, (uint8_t)(tags[2 * i] | tags[2 * i + 1] << 4));
		}
	}

	return pos;
}

bool ios_hal_load_state(const uint8_t *data, uint32_t len)
{
	state_t *state = cpu_get_state();
	uint32_t pos = 0;
	uint32_t version;
	uint16_t u16;
	uint8_t u8;
	uint32_t saved_elapsed_us;

	if (len < ios_hal_state_size()) {
		return false;
	}

	pos = s_cursor_get_u32(data, pos, len, &version);
	if (version != IOS_HAL_STATE_VERSION) {
		return false;
	}

	pos = s_cursor_get_u16(data, pos, len, &u16); *state->pc = u16;
	pos = s_cursor_get_u16(data, pos, len, &u16); *state->x = u16;
	pos = s_cursor_get_u16(data, pos, len, &u16); *state->y = u16;
	pos = s_cursor_get_u8(data, pos, len, &u8); *state->a = u8;
	pos = s_cursor_get_u8(data, pos, len, &u8); *state->b = u8;
	pos = s_cursor_get_u8(data, pos, len, &u8); *state->np = u8;
	pos = s_cursor_get_u8(data, pos, len, &u8); *state->sp = u8;
	pos = s_cursor_get_u8(data, pos, len, &u8); *state->flags = u8;
	pos = s_cursor_get_u32(data, pos, len, state->tick_counter);
	pos = s_cursor_get_u32(data, pos, len, state->clk_timer_2hz_timestamp);
	pos = s_cursor_get_u32(data, pos, len, state->clk_timer_4hz_timestamp);
	pos = s_cursor_get_u32(data, pos, len, state->clk_timer_8hz_timestamp);
	pos = s_cursor_get_u32(data, pos, len, state->clk_timer_16hz_timestamp);
	pos = s_cursor_get_u32(data, pos, len, state->clk_timer_32hz_timestamp);
	pos = s_cursor_get_u32(data, pos, len, state->clk_timer_64hz_timestamp);
	pos = s_cursor_get_u32(data, pos, len, state->clk_timer_128hz_timestamp);
	pos = s_cursor_get_u32(data, pos, len, state->clk_timer_256hz_timestamp);
	pos = s_cursor_get_u32(data, pos, len, state->prog_timer_timestamp);
	pos = s_cursor_get_u8(data, pos, len, &u8); *state->prog_timer_enabled = u8;
	pos = s_cursor_get_u8(data, pos, len, &u8); *state->prog_timer_data = u8;
	pos = s_cursor_get_u8(data, pos, len, &u8); *state->prog_timer_rld = u8;
	pos = s_cursor_get_u32(data, pos, len, state->call_depth);
	for (int i = 0; i < INT_SLOT_NUM; i++) {
		pos = s_cursor_get_u8(data, pos, len, &u8); state->interrupts[i].factor_flag_reg = u8;
		pos = s_cursor_get_u8(data, pos, len, &u8); state->interrupts[i].mask_reg = u8;
		pos = s_cursor_get_u8(data, pos, len, &u8); state->interrupts[i].triggered = u8;
		pos = s_cursor_get_u8(data, pos, len, &u8); state->interrupts[i].vector = u8;
	}
	pos = s_cursor_get_u8(data, pos, len, &u8); *state->cpu_halted = u8;
	for (uint32_t i = 0; i < MEM_BUFFER_SIZE; i++) {
		pos = s_cursor_get_u8(data, pos, len, &u8);
		state->memory[i] = u8;
	}
	/* The CPU clock (OSC1/OSC3) lives in 0xF70 of the memory just restored. */
	cpu_sync_clock_from_io();
	for (uint8_t y = 0; y < IOS_HAL_LCD_HEIGHT; y++) {
		for (uint8_t x = 0; x < IOS_HAL_LCD_WIDTH; x++) {
			pos = s_cursor_get_u8(data, pos, len, &u8);
			s_lcd[y][x] = u8 ? true : false;
		}
	}
	for (int i = 0; i < IOS_HAL_ICON_COUNT; i++) {
		pos = s_cursor_get_u8(data, pos, len, &u8);
		s_icons[i] = u8 ? true : false;
	}
	pos = s_cursor_get_u8(data, pos, len, &u8); s_tone_on = u8 ? true : false;
	pos = s_cursor_get_u32(data, pos, len, &s_tone_freq_dhz);
	pos = s_cursor_get_u32(data, pos, len, &saved_elapsed_us);
	if (cpu_bank_ext) {
		u8_t *tags = cpu_get_bank_tags();
		for (int i = 0; i < BANK_TAG_BYTES; i++) {
			pos = s_cursor_get_u8(data, pos, len, &u8);
			tags[2 * i] = u8 & 0xF;
			tags[2 * i + 1] = u8 >> 4;
		}
	}

	/* Rebase the HAL's clock so ios_hal_elapsed_us() continues from
	 * saved_elapsed_us instead of the near-0 value ios_hal_start() just
	 * set it to -- same rebasing math ios_hal_set_fast_forward() already
	 * uses when leaving fast-forward, applied here to s_start_ts
	 * directly since there's no real/fast-forward split to go through
	 * yet (this runs right after ios_hal_start(), before any stepping). */
	os_unfair_lock_lock(&s_clock_lock);
	{
		struct timespec now;
		clock_gettime(CLOCK_MONOTONIC, &now);
		uint64_t back_us = saved_elapsed_us;
		s_start_ts = now;
		s_start_ts.tv_sec -= (time_t)(back_us / 1000000);
		int64_t rem_ns = (int64_t)(back_us % 1000000) * 1000;
		if (rem_ns > s_start_ts.tv_nsec) {
			s_start_ts.tv_sec -= 1;
			s_start_ts.tv_nsec += 1000000000;
		}
		s_start_ts.tv_nsec -= rem_ns;
	}
	os_unfair_lock_unlock(&s_clock_lock);

	/* cpu.c's own pacing baseline (ref_ts, static to cpu.c, not part of
	 * state_t) was just synced to ~0 by ios_hal_start()'s cpu_init() --
	 * correct for a fresh boot, but now stale against the elapsed value
	 * this just rebased s_start_ts to. Left unsynced, the first step
	 * after a load computes a deadline near ref_ts (~0) and hands it to
	 * sleep_until(): harmless under real-time pacing (a negative delta
	 * just skips sleeping and ref_ts organically catches up over
	 * subsequent steps), but under fast-forward, sleep_until()
	 * unconditionally overwrites the HAL's clock with that near-0
	 * deadline -- snapping ios_hal_elapsed_us() straight back down and
	 * making a catch-up pass's own elapsed-time bookkeeping think it's
	 * already past its target after a single step. Found exactly this
	 * way: a synthetic backlog produced a resumed Tama barely advanced
	 * at all. cpu_sync_ref_timestamp() is TamaLib's own public function
	 * for this resync, called from cpu_reset() for the same reason. */
	cpu_sync_ref_timestamp();
	/* The clock just jumped: earlier release times mean nothing now. */
	s_btn_up_known = 0;

	return true;
}
