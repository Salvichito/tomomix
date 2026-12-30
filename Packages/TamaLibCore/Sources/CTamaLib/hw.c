#include "two_copies.h" /* first: two of these toys can run at once */
/*
 * TamaLIB - A hardware agnostic first-gen Tamagotchi emulation library
 *
 * Copyright (C) 2021 Jean-Christophe Rona <jc@rona.fr>
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.
 */
#include "hw.h"
#include "cpu.h"
#include "hal.h"

/* SEG -> LCD mapping */
#if defined(E0C6S48_SUPPORT)
/* 51 segments */
static u8_t seg_pos[MEM_DISPLAY1_SIZE/2] = {0, 1, 2, 3, 4, 5, 6, 7, 32, 8, 9, 10, 11, 12 ,13 ,14, 15, 33, 34, 35, 31, 30, 29, 28, 27, 26, 25, 24, 36, 23, 22, 21, 20, 19, 18, 17, 16, 37, 38, 39, 40, 41, 42, 43, 44, 45, 46, 47, 48, 49, 50};
#elif defined(E0C6S46_SUPPORT)
/* 40 segments */
static u8_t seg_pos[MEM_DISPLAY1_SIZE/2] = {0, 1, 2, 3, 4, 5, 6, 7, 32, 8, 9, 10, 11, 12 ,13 ,14, 15, 33, 34, 35, 31, 30, 29, 28, 27, 26, 25, 24, 36, 23, 22, 21, 20, 19, 18, 17, 16, 37, 38, 39};
#endif

static bool_t bz_out, bz_shot_on;
static u8_t hw_model; /* iOS port: defined with the per-model wiring below */

/* iOS port: buzzer pins for hal_ios.c's quick-response look-ahead
 * (see cpu_snapshot_save). */
void hw_snapshot_get(u8_t out[2]) { out[0] = bz_out; out[1] = bz_shot_on; }
void hw_snapshot_set(const u8_t in[2]) { bz_out = in[0]; bz_shot_on = in[1]; }

bool_t hw_init(void)
{
	bz_out = 0;
	bz_shot_on = 0;

	/* Buttons/Tap sensor are active LOW */
	cpu_set_input_pin(PIN_K00, PIN_STATE_HIGH);
	cpu_set_input_pin(PIN_K01, PIN_STATE_HIGH);
	cpu_set_input_pin(PIN_K02, PIN_STATE_HIGH);
	cpu_set_input_pin(PIN_K03, PIN_STATE_HIGH);

	/* iOS port: K10-K13 rest high (not pressed) on every model, like
	 * K00-K03. Upstream left them low, which reads as "held down":
	 * - the Yasashii has four buttons there and never got past its start
	 *   screen;
	 * - Mothra and Genjintch read K13 as their factory test pad. With it
	 *   "held", each C press toggled the ROM's own test mode (RAM 0x008
	 *   bit 0), where every main-loop pass counts as a minute, so the
	 *   clock and care timers jumped ahead to the next event (found
	 *   2026-11-26; key scan at 0x0700 stores K13 into RAM 0x014 bit 3,
	 *   toggle at 0x1DF9 / 0x1DCB).
	 * No other ROM reads K1 in play (measured 2026-11-26). Pin states are
	 * not saved, so this also fixes existing saves on their next start. */
	cpu_set_input_pin(PIN_K10, PIN_STATE_HIGH);
	cpu_set_input_pin(PIN_K11, PIN_STATE_HIGH);
	cpu_set_input_pin(PIN_K12, PIN_STATE_HIGH);
	cpu_set_input_pin(PIN_K13, PIN_STATE_HIGH);

	return 0;
}

void hw_release(void)
{
}

/* iOS port: per-model LCD wiring, from Paramix Studio's V1Emu (mameise,
 * GPL-3.0-or-later). Upstream wires every ROM like a P1; these toys differ.
 * Chosen by the front end before the core starts (hw_set_model). See
 * CREDITS.md.
 *
 * - Digimon: segments 1..8, 12..27 and 29..36 are the 32 columns, and the
 *   icons have their own segments.
 * - Direct (Yasashii): segments 0-15 are columns 0-15, 16-31 reversed.
 * - Icon-per-segment (Umino, Genjintch, Tamaotch): each menu icon is lit by
 *   one segment -- top 8, 17, 18, 19 (com 0-7) = icons 0-3, bottom 39, 38,
 *   37, 28 (com 8-15) = icons 4-7 -- not by the P1's combinations. */
static const u8_t seg_pos_digi[40] = {40, 0, 1, 2, 3, 4, 5, 6, 7, 41, 42, 43, 8, 9, 10, 11, 12, 13, 14, 15, 31, 30, 29, 28, 27, 26, 25, 24, 44, 23, 22, 21, 20, 19, 18, 17, 16, 45, 46, 47};
static u8_t hw_model = HW_MODEL_P1;
static unsigned short icon_coms[ICON_NUM];

void hw_set_model(u8_t model)
{
	u8_t i;

	hw_model = model;
	for (i = 0; i < ICON_NUM; i++) {
		icon_coms[i] = 0;
	}
}

void hw_set_lcd_pin(u8_t seg, u8_t com, u8_t val)
{
	if (hw_model == HW_MODEL_DIRECT) {
		/* Segments 0-15 are columns 0-15; 16-31 run backwards (31 is
		 * column 16). Found 2026-11-24 from raw segment dumps: with plain
		 * seg = column, the egg came out in two pieces 16 columns apart and
		 * the clock's right half was mirrored. The HAL then turns the whole
		 * picture 180 degrees for this model. */
		if (seg < LCD_WIDTH) {
			g_hal->set_lcd_matrix(seg < 16 ? seg : 47 - seg, com, val);
		}
		return;
	}

	if (hw_model == HW_MODEL_ICON_PER_SEGMENT && seg < MEM_DISPLAY1_SIZE/2 && seg_pos[seg] >= LCD_WIDTH) {
		int i = com < 8 ? (seg == 8 ? 0 : seg == 17 ? 1 : seg == 18 ? 2 : seg == 19 ? 3 : -1)
		                : (seg == 39 ? 4 : seg == 38 ? 5 : seg == 37 ? 6 : seg == 28 ? 7 : -1);
		if (i >= 0 && com < 16) {
			if (val) {
				icon_coms[i] |= (unsigned short)(1u << com);
			} else {
				icon_coms[i] &= (unsigned short)~(1u << com);
			}
			g_hal->set_lcd_icon((u8_t) i, icon_coms[i] != 0);
		}
		return;
	}

	if (hw_model == HW_MODEL_DIGIMON) {
		if (seg < 40 && seg_pos_digi[seg] < LCD_WIDTH) {
			g_hal->set_lcd_matrix(seg_pos_digi[seg], com, val);
		} else if (com == 15 && (seg == 28 || (seg >= 37 && seg <= 39))) {
			/* status, food, training, battle */
			g_hal->set_lcd_icon(seg == 28 ? 0 : seg - 36, val);
		} else if (com == 0 && seg >= 9 && seg <= 11) {
			/* clean, light, heal */
			g_hal->set_lcd_icon(15 - seg, val);
		} else if (com == 0 && seg == 0) {
			/* call */
			g_hal->set_lcd_icon(7, val);
		}
		return;
	}

	//printf("   hw_set_lcd_pin: seg = %u, com = %u, val = %u\n", seg, com, val);
	if (seg_pos[seg] < LCD_WIDTH) {
		g_hal->set_lcd_matrix(seg_pos[seg], com, val);
	} else {
		/*
		 * IC n -> seg-com|...
		 * IC 0 ->  8-0 |18-3 |19-2
		 * IC 1 ->  8-1 |17-0 |19-3
		 * IC 2 ->  8-2 |17-1 |37-12|38-13|39-14
		 * IC 3 ->  8-3 |17-2 |18-1 |19-0
		 * IC 4 -> 28-12|37-13|38-14|39-15
		 * IC 5 -> 28-13|37-14|38-15
		 * IC 6 -> 28-14|37-15|39-12
		 * IC 7 -> 28-15|38-12|39-13
		 */
		if (seg == 8 && com < 4) {
			g_hal->set_lcd_icon(com, val);
		} else if (seg == 28 && com >= 12) {
			g_hal->set_lcd_icon(com - 8, val);
		}
	}
}

void hw_set_button(button_t btn, btn_state_t state)
{
	pin_state_t pin_state = (state == BTN_STATE_PRESSED) ? PIN_STATE_LOW : PIN_STATE_HIGH;

	switch (btn) {
		case BTN_TAP:
			cpu_set_input_pin(PIN_K03, pin_state);
			break;

		case BTN_LEFT:
			cpu_set_input_pin(PIN_K02, pin_state);
			break;

		case BTN_MIDDLE:
			cpu_set_input_pin(PIN_K01, pin_state);
			break;

		case BTN_RIGHT:
			cpu_set_input_pin(PIN_K00, pin_state);
			break;

		case BTN_K10:
			cpu_set_input_pin(PIN_K10, pin_state);
			break;

		case BTN_K11:
			cpu_set_input_pin(PIN_K11, pin_state);
			break;

		case BTN_K12:
			cpu_set_input_pin(PIN_K12, pin_state);
			break;

		case BTN_K13:
			cpu_set_input_pin(PIN_K13, pin_state);
			break;
	}
}

void hw_set_buzzer_freq(u4_t freq)
{
	u32_t snd_freq = 0;

	switch (freq) {
		case 0:
			/* 4096.0 Hz */
			snd_freq = 40960;
			break;

		case 1:
			/* 3276.8 Hz */
			snd_freq = 32768;
			break;

		case 2:
			/* 2730.7 Hz */
			snd_freq = 27307;
			break;

		case 3:
			/* 2340.6 Hz */
			snd_freq = 23406;
			break;

		case 4:
			/* 2048.0 Hz */
			snd_freq = 20480;
			break;

		case 5:
			/* 1638.4 Hz */
			snd_freq = 16384;
			break;

		case 6:
			/* 1365.3 Hz */
			snd_freq = 13653;
			break;

		case 7:
			/* 1170.3 Hz */
			snd_freq = 11703;
			break;
	}

	if (snd_freq != 0) {
		g_hal->set_frequency(snd_freq);
	}
}

/* iOS port: the one-shot buzzer, from Paramix Studio's V1Emu (mameise). The
 * Digimon beeps only with it; upstream ignored it. The buzzer sounds while
 * either the normal output or a one-shot is on. See CREDITS.md. */
void hw_enable_buzzer(bool_t en)
{
	bz_out = en;
	g_hal->play_frequency(bz_out || bz_shot_on);
}

void hw_buzzer_shot(bool_t on)
{
	bz_shot_on = on;
	g_hal->play_frequency(bz_out || bz_shot_on);
}
