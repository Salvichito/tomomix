#include "two_copies.h" /* first: two of these toys can run at once */
/* Tamagotchi Smart (GeneralPlus GPL951, u'nSP 2.0) board model, written for
 * this core (GPLv3).
 *
 * Worked out by tracing the Smart firmware, using MAME's GPL951 / GPL162xx
 * drivers as a map of the register layout.  No boot ROM is needed: the SPI
 * flash's own vector table (word 0xFFF0, mapped from byte 0xDFE0) starts the
 * firmware, which then sets everything up itself.
 *
 *   0x000000-0x0027FF  RAM (16-bit words)
 *   0x007000-0x007FFF  I/O: PPU, TFT, timers, DMA, SPI flash controller, RTC,
 *                      capacitive touch, ADC, sound
 *   0x009000-0x1FFFFF  SPI flash, word = flash byte (addr - 0x9000) * 2
 *   0x200000-0x3FFFFF  the same, through the bank register at 0x7810
 */
#include "smart.h"
#include "unsp.h"
#include "gpl_ppu.h"
#include "gpl_spu.h"
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <stdio.h>
#include <math.h>

#define CLK 48000000ull
/* Tomomix (Dec 2026): the app runs the machine 1/60 s at a time (FRAME_CYC),
   but the toy's screen refreshes only about 34.4 times a second: timed on a
   real Smart, idle poses (15 refreshes) take 0.436 s and a Tama Work
   delivery round ~1.7x longer than at 60 Hz. The game paces its animation by
   these refreshes (VB_CYC). */
#define FRAME_CYC (CLK / 60)
#define VB_CYC (CLK * 10 / 344)
#define RAMW 0x2800
#define SECT 4096u
#define NSECT ((16u << 20) / SECT)
#define CTS_BASE 400 /* the firmware sums ~40 counts in 16 bits */
/* Tomomix (Dec 2026): 20 before. The firmware smooths the pads, so a strong
   touch lingers after the finger lifts and a tap turns into a hold; below 8 it
   sees nothing. */
#define CTS_TOUCH 10

typedef struct { uint64_t t; double ph; uint32_t per; uint8_t on; } sm_tone_t;

typedef struct {
  uint16_t ram[RAMW];
  uint16_t io[0x1000];
  uint16_t pal[0x400], spr[0x800];
  uint16_t bank;
  /* timers A..H */
  uint16_t tctl[8], tpre[8];
  uint32_t tcnt[8];
  uint64_t tacc[8], tlast;
  /* timebase */
  uint16_t tbctl[3];
  uint64_t tbnext[3];
  /* system DMA */
  uint16_t dmap[2][8];
  uint8_t tft_kick;
  uint8_t dlat[2];
  uint16_t dstat;
  /* SPI flash controller */
  uint8_t fifo[64];
  int nfifo, ftx, fwel;
  uint16_t rxlatch;
  uint32_t faddr;
  uint8_t fcmd, fstat, fcr;
  /* RTC block (serial registers behind 0x79F0) */
  uint8_t rtc[256];
  int64_t rtc_off;        /* 32768 Hz counter = host seconds * 32768 + rtc_off */
  uint32_t rtc_init;
  uint64_t rtc_half;
  uint16_t rtc_rd;
  /* video */
  uint16_t vstat;
  uint64_t next_vb;
  /* touch */
  uint16_t cts_flag;
  uint64_t cts_done;
  /* misc */
  uint64_t lcd_read; /* reads since the panel's memory read command (lcd_out) */
  uint32_t halted;
  uint32_t touch, home;
  uint32_t off; /* powered down: waiting for the home button, a touch or the RTC */
  /* sound */
  gpl_spu_t spu;
  uint64_t spu_n; /* SPU ticks done: tick k happens at cycle k * 2048 / 3 */
  uint8_t dirty[NSECT / 8];
} sm_state_t;

/* Tomomix (Dec 2026): the TamaSma Card in the slot (see the card section).
   Not in sm_state_t, whose layout old sessions depend on. */
typedef struct {
  uint8_t cmd, wel;
  uint8_t step;     /* bytes taken after the command, up to 4 */
  uint8_t nrx;
  uint16_t npage;
  uint32_t addr;
  uint8_t rx[8];    /* the controller's receive queue */
  uint8_t page[256];
} sm_cardbus_t;

typedef struct {
  sm_state_t s;
  unsp_t cpu;
  ppu_t ppu;
  uint8_t *flash, *rom;
  size_t flen;
  uint16_t fb[SM_LCD_W * SM_LCD_H];
  uint32_t line[320 * 240];
  int64_t wall_base;
  uint64_t wall_cyc;
  int save_dirty;
  /* SPU output at 70312.5 Hz, waiting for sm_audio */
  int16_t snd[8192];
  unsigned snd_w, snd_r;
  uint32_t snd_pos;
  /* microphone (the audio ADC at 0x79B0-0x79BB): one sample per IRQ 1 */
  uint64_t mic_next;
  uint16_t mic_flag;
  /* the link tone: timer 1's PWM output drives the speaker at 17-26 kHz.
     Each change of its period is logged with the phase reached so far, so a
     linked partner's microphone can hear the waveform at any moment. */
  sm_tone_t tone[1024];
  uint32_t tone_n;
  /* the link's clock: frames run since linking, and where this one began */
  uint64_t lframe, fstart, frame_end;
  uint64_t adc_t; /* link time of the ADC's last conversion */
  /* timer H as it stood at the last timebase C tick (see tb_run) */
  uint32_t th_snap;
  int th_ok;
  /* Tomomix (Dec 2026): the motion sensor and what the host feeds it (see
     acc_read). Not in snapshots: the game drains the sensor's queue each time. */
  struct {
    uint8_t reg[0x40], ptr, inc, phase;
    int16_t fifo[32][3], cur[3];
    uint32_t fw, fr, fsub;
    uint8_t pin;              /* INT1 pin level */
  } acc;
  int16_t motion[3]; /* mg, the toy's axes; all 0 = lying still, face up */
  int16_t mic_amp;   /* noise heard by the microphone, 0 = silence */
  struct {
    uint8_t *data;   /* our own copy, NULL = empty slot */
    uint32_t len;    /* a power of 2 */
    int on, sel;     /* supply and chip select, from port C */
    sm_cardbus_t bus;
  } card;
} sm_machine_t;

/* two consoles when linked: everything works on the selected one */
static sm_machine_t sm_[2];
static int sm_cur, sm_linked;
/* Tomomix: linked to a Smart on another phone. This console is 0; of the other
   one only the speaker's log (tone, tone_n) is here, filled by the host. */
static int sm_hosted;
static uint32_t host_sent; /* tone_n up to which the host has taken ours */
#define M (sm_[sm_cur])
#define S M.s

static const uint16_t T_CTL[8] = { 0x7A00, 0x7A08, 0x7A10, 0x7A18, 0x7A20, 0x7A21, 0x78E0, 0x78E8 };
static const uint16_t T_PRE[8] = { 0x7A02, 0x7A0A, 0x7A12, 0x7A1A, 0x7A24, 0x7A25, 0x78E2, 0x78EA };
static const uint16_t T_CNT[8] = { 0x7A04, 0x7A0C, 0x7A14, 0x7A1C, 0x7A2A, 0x7A2B, 0x78E4, 0x78EC };

static uint16_t rd(void *u, uint32_t a);
static void wr(void *u, uint32_t a, uint16_t v);

static uint16_t flashw(uint32_t woff)
{
  size_t b = ((size_t)woff * 2) % M.flen;
  return (uint16_t)(M.flash[b] | M.flash[(b + 1) % M.flen] << 8);
}

static void flash_touch(uint32_t a)
{
  S.dirty[a / SECT / 8] |= (uint8_t)(1u << (a / SECT % 8));
  M.save_dirty = 1;
}

/* ------------------------------------------------------------------------- */
/* timers: srcA 0 sysclk, 1 sysclk/256, 2 32768 Hz, 3 8192 Hz, 4 4096 Hz;  */
/* count up from the preload, flag bit 15 on overflow                        */

/* time on the link's clock: both consoles run one frame each per frame, so
   this stays the same for both whatever their own cycle counters say */
static uint64_t link_now(void) { return M.lframe * FRAME_CYC + (M.cpu.cycles - M.fstart); }

static uint64_t tdiv(int n)
{
  switch (S.tctl[n] & 0xf) {
  /* source 0 is sysclk (the firmware times it against timebase C); timers
     E and F (0x7A20/0x7A21) run at twice that: the link sets F for 48 kHz
     ADC samples with the same divider that gives timer B its 17 kHz tone */
  case 0: return n >= 4 && n <= 5 ? 128 : 256;
  case 1: return 256 * 256;
  case 2: return CLK * 256 / 32768;
  case 3: return CLK * 256 / 8192;
  case 4: return CLK * 256 / 4096;
  default: return 0;
  }
}

/* Every timer counts the ticks of a shared prescaler, so timers on the same
   source tick together (the link's tone pacing relies on timers C and D,
   both at 4096 Hz, landing in the same interrupt).  dv is the source period
   in 1/256 cycles; tick k happens at cycle ceil(k * dv / 256). */
static void timers_to(uint64_t now)
{
  uint64_t last = S.tlast;
  int n;
  if (now <= last) return;
  S.tlast = now;
  for (n = 0; n < 8; n++) {
    uint64_t dv, ticks, to_of, k;
    uint32_t per;
    if (!(S.tctl[n] & 0x2000) || !(dv = tdiv(n))) continue;
    k = now * 256 / dv;
    ticks = k - last * 256 / dv;
    if (!ticks) continue;
    per = 0x10000 - S.tpre[n];
    to_of = 0x10000 - S.tcnt[n];
    if (ticks >= to_of) {
      uint64_t r = (ticks - to_of) % per;
      S.tctl[n] |= 0x8000;
      S.tcnt[n] = S.tpre[n] + (uint32_t)r;
      /* timer F starts the ADC: remember when it last overflowed */
      if (n == 5) M.adc_t = link_now() - (now - ((k - r) * dv + 255) / 256);
    } else
      S.tcnt[n] += (uint32_t)ticks;
  }
}

static void timers_run(void) { timers_to(M.cpu.cycles); }

/* the next overflow that raises an interrupt */
static uint64_t timer_next(void)
{
  uint64_t best = ~0ull;
  int n;
  for (n = 0; n < 8; n++) {
    uint64_t dv, t;
    if ((S.tctl[n] & 0xE000) != 0x6000 || !(dv = tdiv(n))) continue;
    t = ((S.tlast * 256 / dv + (0x10000 - S.tcnt[n])) * dv + 255) / 256;
    if (t < best) best = t;
  }
  return best;
}

static int tfind(const uint16_t *t, uint32_t a)
{
  int n;
  for (n = 0; n < 8; n++)
    if (t[n] == a) return n;
  return -1;
}

/* timebase A 1/2/4 Hz, B 16/32/64 Hz, C 256/512/1024 Hz */
static uint64_t tb_period(int n)
{
  int which = (n << 2) | (S.tbctl[n] & 3);
  return which ? CLK / (1u << (which - 1)) : 0;
}

static void tb_run(void)
{
  int n;
  for (n = 0; n < 3; n++) {
    uint64_t p;
    if (!(S.tbctl[n] & 0x2000) || !(p = tb_period(n))) continue;
    if (!S.tbnext[n]) S.tbnext[n] = M.cpu.cycles + p;
    while (M.cpu.cycles >= S.tbnext[n]) {
      S.tbctl[n] |= 0x8000;
      if (n == 2 && (S.tctl[7] & 0x2000) && tdiv(7)) {
        /* The firmware's timebase C handler reads timer H to measure the
           clock (and from it the link's tone and sample rates).  On the toy
           it gets there promptly; here the link's DSP, running long in a
           higher priority interrupt, can hold it off by thousands of cycles
           and skew the measurement.  So it reads timer H as of the tick. */
        uint64_t back = (M.cpu.cycles - S.tbnext[n]) * 256 / tdiv(7);
        uint32_t per = 0x10000 - S.tpre[7], v;
        timers_run();
        v = (uint32_t)((S.tcnt[7] - S.tpre[7] + per - back % per) % per) + S.tpre[7];
        M.th_snap = v;
        M.th_ok = 1;
      }
      S.tbnext[n] += p;
    }
  }
}

/* ------------------------------------------------------------------------- */
/* RTC: 0x10-0x15 load the 32768 Hz counter, 0x20-0x25 alarm, 0x30-0x35 read */
/* it, 0x40 flags (0 seconds, 1 alarm, 3 half seconds), 0x50 enables, RAM    */
/* from 0x90.  Its interrupt arrives on IRQ 7 (INT_Status2 bit 1).           */

#ifdef SM_DEBUG
static int64_t host_shift(void) { static int64_t v = -1; if (v < 0) v = getenv("SM_SHIFT") ? atoll(getenv("SM_SHIFT")) : 0; return v; }
#else
#define host_shift() 0
#endif
/* Tomomix: the clock chip can run rtc_mult times faster than the CPU, to
   replay time away (see sm_set_rtc_mult). Host setting, not machine state. */
static uint32_t rtc_mult = 1;
/* Tomomix: see sm_hold_rtc. Never set between two calls from the host. */
static int rtc_held;
static uint64_t rtc_held_at;
static uint64_t rtc_cycles(void) { return (rtc_held ? rtc_held_at : M.cpu.cycles) - M.wall_cyc; }
static int64_t host_secs(void) { return M.wall_base + host_shift() + (int64_t)(rtc_cycles() * rtc_mult / CLK); }

static uint64_t rtc_count(void)
{
  uint64_t sub = (rtc_cycles() * rtc_mult % CLK) * 32768 / CLK;
  return (uint64_t)(host_secs() * 32768 + S.rtc_off) + sub;
}

static uint64_t rtc_reg48(int base)
{
  uint64_t t = 0;
  int k;
  for (k = 5; k >= 0; k--) t = (t << 8) | S.rtc[base + k];
  return t;
}

static uint8_t rtc_r(uint8_t r)
{
  if (r == 0) return 0;
  if (r == 1) return 1;
  if (r >= 0x30 && r <= 0x35) return (uint8_t)(rtc_count() >> (8 * (r - 0x30)));
  return S.rtc[r];
}

static void rtc_w(uint8_t r, uint8_t v)
{
  if (r == 0x40) { S.rtc[0x40] &= v; return; }
  S.rtc[r] = v;
  if (r == 0x15) {
    S.rtc_off = (int64_t)rtc_reg48(0x10) - host_secs() * 32768;
    S.rtc_init = 1;
  }
  if (r >= 0x90) M.save_dirty = 1;
}

static uint64_t rtc_next(void) { return rtc_held ? UINT64_MAX : M.wall_cyc + ((S.rtc_half + 1) * (CLK / 2) + rtc_mult - 1) / rtc_mult; }

static void rtc_run(void)
{
  while (M.cpu.cycles >= rtc_next()) {
    S.rtc_half++;
    S.rtc[0x40] |= 8;
    if (!(S.rtc_half & 1)) S.rtc[0x40] |= 1;
  }
  {
    uint64_t al = rtc_reg48(0x20);
    if (al && rtc_count() >= al) S.rtc[0x40] |= 2;
  }
}

void sm_set_rtc_mult(uint32_t mult)
{
  if (mult < 1) mult = 1;
  if (mult == rtc_mult) return;
  M.wall_base = host_secs(); /* restart the count from here at the new pace */
  M.wall_cyc = M.cpu.cycles;
  S.rtc_half = 0;
  rtc_mult = mult;
}

/* Tomomix: the toy can run frames that don't count as time (the app hurries it
   through its screen going off and on), so its clock doesn't get ahead. */
void sm_hold_rtc(int on)
{
  if (!on == !rtc_held) return;
  if (on) rtc_held_at = M.cpu.cycles;
  else M.wall_cyc += M.cpu.cycles - rtc_held_at;
  rtc_held = on != 0;
}

/* Tomomix: Set clock. The game counts seconds since 2010 on the chip and keeps
   the date and hour it last saw in RAM (year | month << 12, day | hour << 6; same
   place in every firmware that boots here). Its clock menu sets both: with
   only the chip set, another date counts as a day gone by and the room gets
   dusty. */
#define RTC_EPOCH 1262304000 /* 2010-01-01 */
#define RAM_DATE 0x5C4
void sm_set_clock(int64_t local_epoch)
{
  time_t t = (time_t)local_epoch;
  struct tm d;
  S.rtc_off = (local_epoch - RTC_EPOCH - host_secs()) * 32768;
  S.rtc_init = 1;
  if (S.ram[RAM_DATE] && gmtime_r(&t, &d)) { /* 0: not started yet */
    S.ram[RAM_DATE] = (uint16_t)((d.tm_mon + 1) << 12 | (d.tm_year + 1900));
    S.ram[RAM_DATE + 1] = (uint16_t)(d.tm_hour << 6 | d.tm_mday);
  }
  M.save_dirty = 1;
}

void sm_set_wall(int64_t local_epoch)
{
  M.wall_base = local_epoch;
  M.wall_cyc = M.cpu.cycles;
  S.rtc_half = 0;
  if (!S.rtc_init) {
    S.rtc_off = -local_epoch * 32768; /* fresh battery: the game asks for the time */
    S.rtc_init = 1;
  }
}

/* ------------------------------------------------------------------------- */
/* interrupts (IRQ lines as the firmware's handlers expect them)              */

/* The audio ADC hands the firmware one microphone sample at a time: IRQ 1
   (INT_Status2 bit 0), cleared through 0x79B3 bit 15, at 8 kHz while 0x79B1
   bit 0 is set.  0x79B4 holds the sample in offset binary.  The link code
   also reads 0x79B4 straight from its 24 kHz FIQ, so the value is taken at
   the moment of the read. */
#define MIC_RATE 8000u
static int16_t mic_input(void);

static void mic_run(void)
{
  if (!(S.io[0x9B1] & 1)) { M.mic_next = 0; return; }
  if (!M.mic_next) M.mic_next = M.cpu.cycles + CLK / MIC_RATE;
  while (M.cpu.cycles >= M.mic_next) {
    M.mic_flag = 1;
    M.mic_next += CLK / MIC_RATE;
  }
}

/* Tomomix (Dec 2026): the motion sensor. The firmware talks to an ST
   LIS3DH-style accelerometer at I2C address 0x18 through the controller at
   0x78C0-0x78C3: 0x78C1 0xF0 starts a write (first byte the register, bit 7
   auto-increment), 0xB0 starts a read, and each read of 0x78C3 is one byte.
   It sets 50 samples a second into the chip's 32-sample queue (FIFO_CTRL
   0x2E = 0x59, watermark 25) and drains 25 samples at a time from OUT_X_L
   (0x28), so samples are queued here at the chip's own rate from what the
   host last reported (sm_set_motion). Traced on Raw EN: a pet left lying
   still reads the same as before; a 2-5 Hz shake changes the game's motion
   counters. */
static const uint16_t acc_odr[8] = { 50, 1, 10, 25, 50, 100, 200, 400 };

/* The INT1 pin goes to the GPL951's interrupt 2 (flag 0x78A0 bit 0, enable
   0x78A6 bit 0); the handler at 0x906F sets a flag the games wait for.  The
   shake games (Pet Salon, the dance job) read one sample per data-ready
   signal. */
static void acc_pin(void)
{
  uint8_t sel = M.acc.reg[0x22];
  uint32_t n = M.acc.fw - M.acc.fr;
  int fifo = (M.acc.reg[0x24] & 0x40) && (M.acc.reg[0x2E] & 0xC0);
  uint8_t pin = (uint8_t)(((sel & 0x10) && n) ||                                      /* I1_ZYXDA */
                          ((sel & 0x04) && fifo && n >= (M.acc.reg[0x2E] & 31u)) ||   /* I1_WTM */
                          ((sel & 0x02) && fifo && n >= 32));                          /* I1_OVERRUN */
  if (pin && !M.acc.pin) S.io[0x8A0] |= 1;
  M.acc.pin = pin;
}

static void acc_tick(void)
{
  uint16_t odr = acc_odr[(M.acc.reg[0x20] >> 4) & 7];
  int k;
  M.acc.fsub += odr;
  while (M.acc.fsub >= 60) {
    int16_t *s = M.acc.fifo[M.acc.fw & 31];
    M.acc.fsub -= 60;
    for (k = 0; k < 3; k++) {
      int v = M.motion[0] || M.motion[1] || M.motion[2] ? M.motion[k] : (k == 2 ? 1000 : 0);
      if (v > 2000) v = 2000;
      if (v < -2000) v = -2000;
      s[k] = (int16_t)(v * 16); /* 1 mg a step, left-justified */
    }
    M.acc.fw++;
    if (M.acc.fw - M.acc.fr > 32) M.acc.fr = M.acc.fw - 32;
    acc_pin();
  }
}

static uint8_t acc_read(void)
{
  uint8_t r = M.acc.ptr & 0x3f, v;
  uint32_t n = M.acc.fw - M.acc.fr;
  if (r >= 0x28 && r <= 0x2D) {
    if (r == 0x28) {
      if (!(M.acc.reg[0x24] & 0x40) || !(M.acc.reg[0x2E] & 0xC0)) {
        /* queue off (bypass): the newest sample */
        if (M.acc.fw) memcpy(M.acc.cur, M.acc.fifo[(M.acc.fw - 1) & 31], sizeof M.acc.cur);
        M.acc.fr = M.acc.fw;
      } else if (n) {
        memcpy(M.acc.cur, M.acc.fifo[M.acc.fr & 31], sizeof M.acc.cur);
        M.acc.fr++;
      }
    }
    v = (r & 1) ? (uint8_t)((uint16_t)M.acc.cur[(r - 0x28) >> 1] >> 8) : (uint8_t)M.acc.cur[(r - 0x28) >> 1];
  } else if (r == 0x0F) {
    v = 0x33; /* WHO_AM_I */
  } else if (r == 0x27) {
    v = n ? 0x0F : 0; /* STATUS: new data */
  } else if (r == 0x2F) {
    v = (uint8_t)((n >= (M.acc.reg[0x2E] & 31u) ? 0x80 : 0) | (n >= 32 ? 0x40 : 0) | (n == 0 ? 0x20 : 0) | (n > 31 ? 31 : n));
  } else {
    v = M.acc.reg[r];
  }
  if (M.acc.inc) M.acc.ptr = (uint8_t)(r == 0x2D ? 0x28 : M.acc.ptr + 1);
  acc_pin(); /* reading the data drops the pin */
  return v;
}

static void acc_write(uint32_t a, uint16_t v)
{
  if (a == 0x78C1) {
    if ((v & 0xF0) == 0xF0) M.acc.phase = 1;      /* write: register next */
    else if ((v & 0xF0) == 0xB0) M.acc.phase = 3; /* read */
    else if (M.acc.phase != 1) M.acc.phase = 0;   /* stop */
  } else if (M.acc.phase == 1) {
    M.acc.ptr = (uint8_t)(v & 0x7f);
    M.acc.inc = (uint8_t)(v >> 7);
    M.acc.phase = 2;
  } else if (M.acc.phase == 2) {
    M.acc.reg[M.acc.ptr & 0x3f] = (uint8_t)v;
    if (M.acc.inc) M.acc.ptr++;
    acc_pin();
  }
}

/* timer 1 with its compare output on (0x7A09) is the link tone */
static void tone_update(void)
{
  uint32_t per = (0x10000 - S.tpre[1]) * (uint32_t)(tdiv(1) / 256);
  uint8_t on = (S.tctl[1] & 0x2000) && (S.io[0xA09] & 0xC000) && per >= 2;
  uint64_t t = link_now();
  double ph = 0;
  if (M.tone_n) {
    const sm_tone_t *l = &M.tone[(M.tone_n - 1) & 1023];
    if (l->on == on && l->per == per) return;
    ph = l->ph + (l->per ? (double)(t - l->t) / l->per : 0);
    ph -= (double)(uint64_t)ph;
  }
#ifdef SM_DEBUG
  { static FILE *f; static int tried; if (!tried) { tried = 1; if (getenv("SM_TONELOG")) f = fopen(getenv("SM_TONELOG"), "w"); }
    if (f) fprintf(f, "%d %llu %u %d\n", sm_cur, (unsigned long long)t, per, on); }
#endif
  M.tone[M.tone_n & 1023].t = t;
  M.tone[M.tone_n & 1023].ph = ph;
  M.tone[M.tone_n & 1023].per = per;
  M.tone[M.tone_n & 1023].on = on;
  M.tone_n++;
}

/* what machine o's speaker puts out at its own cycle t */
static int16_t tone_at(const sm_machine_t *o, uint64_t t)
{
  uint32_t i = o->tone_n, k;
  for (k = 0; k < 1024 && i; k++, i--) {
    const sm_tone_t *e = &o->tone[(i - 1) & 1023];
    if (e->t <= t) {
      double ph;
      if (!e->on) return 0;
      ph = e->ph + (double)(t - e->t) / e->per;
#ifdef SM_DEBUG
      if (getenv("SM_TONESQ")) return (int16_t)((ph - (double)(uint64_t)ph) < 0.5 ? atoi(getenv("SM_TONESQ")) : -atoi(getenv("SM_TONESQ")));
      if (getenv("SM_TONEAMP")) return (int16_t)(sin(ph * 6.283185307179586) * atof(getenv("SM_TONEAMP")));
#endif
      return (int16_t)(sin(ph * 6.283185307179586) * 2500.0);
    }
  }
  return 0;
}

#ifdef SM_DEBUG
static void sm_trace(void *u, uint32_t pc)
{
  static long lo = -1, hi, left;
  (void)u;
  if (lo < 0) { sscanf(getenv("SMTR"), "%lx:%lx:%ld", &lo, &hi, &left); }
  if (getenv("SMTRCPU") && atoi(getenv("SMTRCPU")) != sm_cur) return;
  if (lo == 0xffff) { /* ring mode: dump the last 300 instructions when pc leaves the ROM */
    static char ring[3000][120]; static int rp, done;
    if (done) return;
    snprintf(ring[rp], 120, "R %06X %04X r1=%04X r2=%04X r3=%04X r4=%04X bp=%04X sr=%04X sp=%04X", (unsigned)pc, rd(0, pc),
             M.cpu.m_r[1], M.cpu.m_r[2], M.cpu.m_r[3], M.cpu.m_r[4], M.cpu.m_r[5], M.cpu.m_r[6], M.cpu.m_r[0]);
    rp = (rp + 1) % 3000;
    static int hits;
    if (pc > 0xA0000 || (getenv("SMTRPC") && pc == strtoul(getenv("SMTRPC"), NULL, 16) && ++hits >= (getenv("SMTRN") ? atoi(getenv("SMTRN")) : 1))) { int k; done = 1; for (k = 0; k < 3000; k++) fprintf(stderr, "%s\n", ring[(rp + k) % 3000]); }
    return;
  }
  if ((long)pc >= lo && (long)pc <= hi && left > 0) {
    left--;
    fprintf(stderr, "T%d %06X %04X r1=%04X r2=%04X r3=%04X r4=%04X bp=%04X sr=%04X sp=%04X fe=%d f=%d ie=%d c=%llu adc=%llu now=%llu t5=%04X/%04X\n", sm_cur, (unsigned)pc, rd(0, pc),
            M.cpu.m_r[1], M.cpu.m_r[2], M.cpu.m_r[3], M.cpu.m_r[4], M.cpu.m_r[5], M.cpu.m_r[6], M.cpu.m_r[0], (int)M.cpu.m_enable_fiq, (int)M.cpu.m_fiq, (int)M.cpu.m_enable_irq, (unsigned long long)M.cpu.cycles, (unsigned long long)M.adc_t, (unsigned long long)link_now(), S.tctl[5], S.tcnt[5]);
  }
}
#endif

static void irq_update(void)
{
  int tb01 = ((S.tbctl[0] & 0xC000) == 0xC000) || ((S.tbctl[1] & 0xC000) == 0xC000);
  int tb2 = (S.tbctl[2] & 0xC000) == 0xC000, tm = 0, n;
  if (S.cts_done && M.cpu.cycles >= S.cts_done) { S.cts_done = 0; S.cts_flag = 1; }
  for (n = 0; n < 8; n++)
    if (n != 5 && (S.tctl[n] & 0xC000) == 0xC000) tm = 1;
  /* timer 5 (0x7A21) is the FIQ: the sound modem's sample clock */
  unsp_set_irq(&M.cpu, UNSP_FIQ_LINE, (S.tctl[5] & 0xC000) == 0xC000);
  unsp_set_irq(&M.cpu, UNSP_IRQ1_LINE, M.mic_flag);
  unsp_set_irq(&M.cpu, UNSP_IRQ2_LINE, (S.io[0x8A0] & S.io[0x8A6] & 1) != 0); /* motion sensor INT1 */
  unsp_set_irq(&M.cpu, UNSP_IRQ4_LINE, tm || S.spu.beat_irq);
  unsp_set_irq(&M.cpu, UNSP_IRQ5_LINE, (S.vstat & S.io[0x062]) != 0);
  unsp_set_irq(&M.cpu, UNSP_IRQ6_LINE, tb2 || S.cts_flag);
  unsp_set_irq(&M.cpu, UNSP_IRQ7_LINE, tb01 || (S.rtc[0x40] & S.rtc[0x50]));
}

/* ------------------------------------------------------------------------- */
/* system DMA (2 channels at 0x7A80 / 0x7A88, status 0x7ABF)                   */

/* DMA uses 28-bit addresses: beyond the CPU's 4M words it sees the flash linearly */
static uint16_t dma_rd(uint32_t a) { return a >= 0x400000 ? flashw(a - 0x9000) : rd(0, a); }

static void dma_go(int ch)
{
  uint16_t mode = S.dmap[ch][0];
  uint32_t src = S.dmap[ch][1] | ((uint32_t)S.dmap[ch][4] << 16), dst = S.dmap[ch][2] | ((uint32_t)S.dmap[ch][5] << 16);
  uint32_t len = (S.dmap[ch][3] | ((uint32_t)S.dmap[ch][6] << 16)) & 0x0fffffff, i;
  int sd = 0, dd = 0, k;
  if ((mode & 0xa0) == 0) sd = 1; else if ((mode & 0xa0) == 0x20) sd = -1;
  if ((mode & 0x50) == 0) dd = 1; else if ((mode & 0x50) == 0x10) dd = -1;
  src &= 0x0fffffff;
  for (i = 0; i < len; i++) {
    uint16_t v;
    if (mode & 0x1000) { v = (uint16_t)((dma_rd(src) & 0xff) | (dma_rd(src) << 8)); i++; }
    else v = dma_rd(src);
    src += (uint32_t)sd;
    if (mode & 0x2000) { wr(0, dst, v & 0xff); dst += (uint32_t)dd; wr(0, dst, v >> 8); }
    else wr(0, dst, v);
    dst += (uint32_t)dd;
  }
  S.dmap[ch][0] &= 0xf7;
  for (k = 1; k < 7; k++) S.dmap[ch][k] = 0;
  S.dlat[ch] = 0;
  S.dstat |= (uint16_t)(1u << ch);
}

/* ------------------------------------------------------------------------- */
/* SPI flash controller (0x7B40-0x7B4B) and the flash behind it                */

static uint8_t flash_out(void)
{
  switch (S.fcmd) {
  case 0x03: case 0x0B: { uint8_t v = S.faddr < M.flen ? M.flash[S.faddr] : 0xff; S.faddr++; return v; }
  case 0x9F: { static const uint8_t id[3] = { 0xC2, 0x20, 0x18 }; return id[(S.faddr++) % 3]; }
  case 0x05: return (uint8_t)((S.fstat & ~3) | (S.fwel ? 2 : 0));
  case 0x15: return S.fcr;
  default: return 0xff;
  }
}

static void spifc_cmd(uint16_t v)
{
  uint16_t para = S.io[0xB42];
  int rxbc = S.io[0xB48] & 0x1ff, i;
  S.fcmd = (uint8_t)v;
  S.nfifo = 0;
  S.ftx = 0;
  S.faddr = (para & 0x1000) ? 0 : ((((uint32_t)S.io[0xB44] << 16) | S.io[0xB43]) & 0xffffff);
  if (S.fcmd == 0x06) S.fwel = 1;
  if (S.fcmd == 0x04) S.fwel = 0;
  if ((S.fcmd == 0x20 || S.fcmd == 0xD8 || S.fcmd == 0x52) && S.fwel) {
    uint32_t sz = S.fcmd == 0x20 ? 4096 : S.fcmd == 0x52 ? 32768 : 65536, b = S.faddr & ~(sz - 1), k;
    for (k = b; k < b + sz && k + SECT <= M.flen; k += SECT) {
      memset(M.flash + k, 0xff, SECT);
      flash_touch(k);
    }
    S.fwel = 0;
  }
  for (i = 0; i < rxbc && S.nfifo < 64; i++) S.fifo[S.nfifo++] = flash_out();
}

static void spifc_tx(uint16_t v)
{
  if (S.fcmd == 0x01) {
    if (S.ftx == 0) S.fstat = v & 0xfc;
    else if (S.ftx == 1) S.fcr = (uint8_t)v;
    S.ftx++;
    S.fwel = 0;
    return;
  }
  if (S.fcmd == 0x02 && S.fwel) {
    if (S.faddr < M.flen) {
      M.flash[S.faddr] &= (uint8_t)v;
      flash_touch(S.faddr);
    }
    S.faddr = (S.faddr & ~0xffu) | ((S.faddr + 1) & 0xff);
  }
}

static uint8_t fifo_pop(void)
{
  uint8_t r = S.fifo[0];
  if (S.nfifo > 0) {
    memmove(S.fifo, S.fifo + 1, 63);
    S.nfifo--;
  }
  return r;
}

/* ------------------------------------------------------------------------- */
/* Tomomix (Dec 2026): the TamaSma Card slot.  A card is an SPI NOR flash of  */
/* its own on SPI0 (0x7940 control, 0x7941 transmit status, 0x7942 transmit,  */
/* 0x7943 bytes received, 0x7944 receive, 0x7945 bit 3 = 8 bytes waiting).    */
/* Port C (0x7870 pins, 0x7871 latch, 0x7872 direction) has the rest: bit 9   */
/* tells a card is in, bit 10 switches its supply on (low), bit 12 selects    */
/* the chip (low).  Traced on Raw EN; the game does the rest by itself.       */

#define CARD M.card
#define CARD_SIG1 "BANDAINTPD_0_0_0"
#define CARD_SIG2 "TAMASUMA_TIM0000"

static int portc_low(int b) { return (S.io[0x872] >> b & 1) && !(S.io[0x871] >> b & 1); }

/* the end of a command: what was programmed or erased takes effect */
static void card_commit(void)
{
  sm_cardbus_t *b = &CARD.bus;
  uint32_t mask = CARD.len - 1, k;
  if (b->wel) {
    uint32_t size = b->cmd == 0x20 ? 0x1000 : b->cmd == 0x52 ? 0x8000 : b->cmd == 0xD8 ? 0x10000 : 0;
    if (b->cmd == 0x02 && b->npage) {
      for (k = 0; k < b->npage; k++) CARD.data[((b->addr & ~0xffu) | ((b->addr + k) & 0xff)) & mask] &= b->page[k];
      b->wel = 0;
    } else if (size && b->step >= 3) {
      memset(CARD.data + (b->addr & mask & ~(size - 1)), 0xff, size);
      b->wel = 0;
    } else if (b->cmd == 0x60 || b->cmd == 0xC7) {
      memset(CARD.data, 0xff, CARD.len);
      b->wel = 0;
    } else if (b->cmd == 0x01)
      b->wel = 0;
  }
  if (b->cmd == 0x06) b->wel = 1;
  if (b->cmd == 0x04) b->wel = 0;
}

/* port C was written */
static void card_pins(void)
{
  int on = portc_low(10), sel = on && portc_low(12);
  if (sel != CARD.sel) {
    if (!sel && CARD.data) card_commit();
    CARD.bus.cmd = CARD.bus.step = 0;
    CARD.bus.npage = 0;
  }
  if (!on) CARD.bus.wel = 0;
  CARD.on = on;
  CARD.sel = sel;
}

/* one byte each way */
static uint8_t card_xfer(uint8_t v)
{
  sm_cardbus_t *b = &CARD.bus;
  uint8_t cap = 0;
  if (!CARD.data || !CARD.sel) return 0xff;
  if (!b->cmd) { b->cmd = v; return 0xff; }
  switch (b->cmd) {
  case 0x05: return b->wel ? 2 : 0;
  case 0x9F:
    while (cap < 31 && (1u << cap) < CARD.len) cap++;
    if (b->step < 4) b->step++;
    return b->step == 1 ? 0xC2 : b->step == 2 ? 0x20 : b->step == 3 ? cap : 0xff;
  case 0x02: case 0x03: case 0x0B: case 0x20: case 0x52: case 0xD8:
    if (b->step < 3) { b->addr = (b->addr << 8 | v) & 0xffffff; b->step++; return 0xff; }
    if (b->cmd == 0x0B && b->step == 3) { b->step = 4; return 0xff; } /* its dummy byte */
    if (b->cmd == 0x03 || b->cmd == 0x0B) return CARD.data[b->addr++ & (CARD.len - 1)];
    if (b->cmd == 0x02 && b->npage < sizeof b->page) b->page[b->npage++] = v;
    return 0xff;
  }
  return 0xff;
}

static uint16_t card_pop(void)
{
  uint8_t v = CARD.bus.rx[0];
  if (!CARD.bus.nrx) return 0xff;
  memmove(CARD.bus.rx, CARD.bus.rx + 1, sizeof CARD.bus.rx - 1);
  CARD.bus.nrx--;
  return v;
}

/* 0 = not a card, -1 = a damaged one, else its size.  Header: word 0 is the
   last 4 KB sector's number, word 1 the sum of every word after the header's
   sector, then the signatures, the type (0, or 1 for the Pop Up Store) and
   the card's number, never 0. */
long sm_card_size(const uint8_t *d, size_t len)
{
  size_t n, k;
  uint16_t sum = 0;
  if (len < 0x20000 || memcmp(d + 16, CARD_SIG1, 16) || memcmp(d + 32, CARD_SIG2, 16)) return 0;
  if ((d[48] | d[49] << 8) > 1) return 0;
  n = ((size_t)(d[0] | d[1] << 8) + 1) * SECT;
  if (n > len || n < 0x20000 || n > 0x400000 || (n & (n - 1)) || !(d[50] | d[51])) return -1;
  for (k = SECT; k < n; k += 2) sum = (uint16_t)(sum + (d[k] | d[k + 1] << 8));
  return sum == (d[2] | d[3] << 8) ? (long)n : -1;
}

/* NULL empties the slot */
int sm_card_insert(const uint8_t *d, size_t len)
{
  uint8_t *copy = NULL;
  long n = 0;
  if (d) {
    n = sm_card_size(d, len);
    if (n <= 0 || !(copy = (uint8_t *)malloc((size_t)n))) return 0;
    memcpy(copy, d, (size_t)n);
  }
  free(CARD.data);
  CARD.data = copy;
  CARD.len = (uint32_t)n;
  memset(&CARD.bus, 0, sizeof CARD.bus);
  card_pins();
  return 1;
}

/* For sessions: the card's size and number, the bus and the card's first
   sector, the only one the game writes (it notes which toys used the card). */
size_t sm_card_state_size(void) { return CARD.data ? 8 + sizeof(sm_cardbus_t) + SECT : 0; }

void sm_card_state_save(uint8_t *o)
{
  if (!CARD.data) return;
  memcpy(o, &CARD.len, 4);
  memcpy(o + 4, CARD.data + 48, 4);
  memcpy(o + 8, &CARD.bus, sizeof CARD.bus);
  memcpy(o + 8 + sizeof CARD.bus, CARD.data, SECT);
}

/* Call after sm_state_load.  Another card in the slot (or none) starts afresh. */
void sm_card_state_load(const uint8_t *in, size_t len)
{
  sm_cardbus_t bus;
  memset(&CARD.bus, 0, sizeof CARD.bus);
  CARD.on = portc_low(10);
  CARD.sel = CARD.on && portc_low(12);
  if (!CARD.data || len != sm_card_state_size() || memcmp(in, &CARD.len, 4) || memcmp(in + 4, CARD.data + 48, 4)) return;
  memcpy(&bus, in + 8, sizeof bus);
  if (bus.nrx > sizeof bus.rx || bus.npage > sizeof bus.page || bus.step > 4) return;
  CARD.bus = bus;
  memcpy(CARD.data, in + 8 + sizeof bus, SECT);
}

/* ------------------------------------------------------------------------- */
/* Tomomix (Dec 2026): sm_run_frame looks at the chips every 256 cycles.  Most
   of those times nothing is due, so it works out the next cycle at which
   something can happen (chips_next) and lets the CPU run until then; an I/O
   write asks for a fresh look.  The timers and an SPU with nothing playing are
   caught up late, when the CPU touches them or when something is due.  The
   game sees the same machine either way. */
static uint64_t chips_due; /* nothing is due before this cycle; 0 = look now */
static uint64_t timer_at, spu_at; /* the same for the timers and the SPU, 0 after a write to them */
static uint64_t slice_at;  /* the last cycle the chips were (or would have been) looked at */

static uint16_t spu_rd(uint32_t a) { return a < 0x9000 ? rd(0, a) : flashw(a - 0x9000); }
static uint64_t spu_next(void) { return (S.spu_n + 1) * 2048 / 3; }
static void spu_run(uint64_t to)
{
  while (to >= spu_next()) {
    uint64_t n = (to * 3 + 2) / 2048 - S.spu_n; /* the ticks due by then */
    int16_t v;
    uint32_t k = spu_skip(&S.spu, n > 4096 ? 4096 : (uint32_t)n, &v, spu_rd);
    S.spu_n += k;
    while (k--) {
#ifdef SM_DEBUG
      {
        static FILE *f;
        static int tried;
        if (!tried) { tried = 1; if (getenv("SM_SPKRAW")) f = fopen(getenv("SM_SPKRAW"), "wb"); }
        if (f) fwrite(&v, 2, 1, f);
      }
#endif
      if (((M.snd_w + 1) & 8191) != M.snd_r) {
        M.snd[M.snd_w] = v;
        M.snd_w = (M.snd_w + 1) & 8191;
      }
    }
  }
}
/* the cycle of the next tick that can't wait (~0: none in sight) */
static uint64_t spu_due(void)
{
  uint32_t n = spu_wait(&S.spu);
  return n ? (S.spu_n + n) * 2048 / 3 : ~0ull;
}

static uint64_t chips_next(void)
{
  uint64_t t = timer_at < spu_at ? timer_at : spu_at;
  int n;
  for (n = 0; n < 3; n++)
    if ((S.tbctl[n] & 0x2000) && tb_period(n) && S.tbnext[n] < t) t = S.tbnext[n];
  if (S.cts_done && S.cts_done < t) t = S.cts_done;
  if (M.mic_next && M.mic_next < t) t = M.mic_next;
  if (rtc_next() < t) t = rtc_next();
  if (S.next_vb < t) t = S.next_vb;
  return t;
}

/* ------------------------------------------------------------------------- */
/* memory                                                                     */

static uint16_t io_read_(uint32_t a);
static uint16_t io_read(uint32_t a)
{
  uint16_t v = io_read_(a);
#ifdef SM_DEBUG
  if (getenv("SMIO")) fprintf(stderr, "R %04X -> %04X pc=%06X\n", a, v, (unsigned)unsp_pc(&M.cpu));
#endif
  return v;
}

static uint16_t io_read_(uint32_t a)
{
  if (a >= 0x7B80 && a < 0x7F00) spu_run(slice_at);
  if (a >= 0x7B80 && a < 0x7BC0) return spu_ctrl_r(&S.spu, a - 0x7B80);
  if (a >= 0x7C00 && a < 0x7D00) return spu_ch_r(&S.spu, a - 0x7C00);
  if (a >= 0x7E00 && a < 0x7F00) return spu_ph_r(&S.spu, a - 0x7E00);
  uint16_t v = S.io[a - 0x7000];
  int n;
  switch (a) {
  case 0x79A1: return (v & 0x40) ? v | 0x8080 : v;          /* ADC ready */
  case 0x79A2: return 0x6000;                               /* battery: ~4.5 V on the firmware's scale (3.2 V is empty) */
  case 0x780F: return 2;                                    /* power state */
  case 0x7819: return v & ~2;                               /* cache ready */
  case 0x7B40: return (uint16_t)(v | 0x8000 | (S.nfifo == 0 ? 0x4000 : 0) | 1);
  case 0x7B46: return S.rxlatch;
  case 0x79F4: return 1;
  case 0x79F5: return S.rtc_rd;
  case 0x7063: return S.vstat;
  case 0x7072: return 0;
  case 0x707C: return 0x8000;
  case 0x7AC5: return S.cts_flag;
  case 0x7AC9: {
    /* channels 8-11 sense the lower right, upper right, upper left and lower
       left pads (S.touch: bit0 upper left, 1 upper right, 2 lower right,
       3 lower left) */
    static const int pad[4] = { 2, 1, 0, 3 };
    int ch = (S.io[0xAC1] & 0xf) - 8;
    return (uint16_t)(CTS_BASE + ((ch >= 0 && ch < 4 && (S.touch >> pad[ch] & 1)) ? CTS_TOUCH : 0));
  }
  case 0x7880: return v & ~1u;                              /* port A0 held low: the firmware counts pulses here */
  case 0x7868:                                              /* home button, active low */
  case 0x786E: return S.home ? (v & ~4) : (v | 4);
  case 0x7870:                                              /* card slot: an empty one leaves bit 9 to its pull resistor */
    v &= (uint16_t)~0x1200;
    if (CARD.data ? CARD.on : S.io[0x871] >> 9 & 1) v |= 0x200;
    if (CARD.on && !CARD.sel) v |= 0x1000;
    return v;
  case 0x7941: return 0;
  case 0x7943: return CARD.bus.nrx > 7 ? 7 : CARD.bus.nrx;
  case 0x7944: return card_pop();
  case 0x7945: return (uint16_t)(v | (CARD.bus.nrx == 8 ? 8 : 0));
  case 0x79B4: {
    int16_t mv = mic_input();
#ifdef SM_DEBUG
    { static FILE *f; static int tried; if (!tried) { tried = 1; if (getenv("SM_MICLOG")) f = fopen(getenv("SM_MICLOG"), "wb"); }
      if (f && sm_cur == 1) { uint64_t c = M.cpu.cycles; uint32_t pc = unsp_pc(&M.cpu); fwrite(&c, 8, 1, f); fwrite(&mv, 2, 1, f); fwrite(&pc, 4, 1, f); } }
#endif
    return (uint16_t)(mv ^ 0x8000);
  }
  case 0x79B3: return (uint16_t)(v | (M.mic_flag ? 0x8000 : 0));
  case 0x78C3: return M.acc.phase == 3 ? acc_read() : v; /* Tomomix: motion sensor */
  case 0x78A1: {
    uint16_t r = M.mic_flag ? 1 : 0;
    for (n = 0; n < 3; n++) if (S.tbctl[n] & 0x8000) r |= (uint16_t)(0x100 << n);
    if (S.cts_flag) r |= 0x80;
    if (S.rtc[0x40] & S.rtc[0x50]) r |= 2;
    return r;
  }
  case 0x78A2: {
    uint16_t r = 0;
    timers_run();
    for (n = 0; n < 8; n++) if (S.tctl[n] & 0x8000) r |= (uint16_t)(0x100 << n);
    return r;
  }
  case 0x7ABF: return S.dstat;
  case 0x7AF0: return (uint16_t)((v >> 8) | (v << 8));
  case 0x7AF1: return (uint16_t)(((v >> 4) & 0x0f0f) | ((v << 4) & 0xf0f0));
  case 0x7AF3: { uint16_t r = 0; int k; for (k = 0; k < 16; k++) if (v >> k & 1) r |= (uint16_t)(0x8000 >> k); return r; }
  }
  if (a >= 0x78B0 && a <= 0x78B2) return S.tbctl[a - 0x78B0];
  if (a >= 0x7A80 && a < 0x7A90) return S.dmap[(a >> 3) & 1][a & 7];
  if ((n = tfind(T_CTL, a)) >= 0) { timers_run(); return S.tctl[n]; }
  if ((n = tfind(T_PRE, a)) >= 0) return S.tpre[n];
  if ((n = tfind(T_CNT, a)) >= 0) {
    timers_run();
    if (n == 7 && M.th_ok) { M.th_ok = 0; return (uint16_t)M.th_snap; }
#ifdef SM_DEBUG
    if (n == 7 && getenv("SMTH")) fprintf(stderr, "TH %llu %04X\n", (unsigned long long)M.cpu.cycles, (unsigned)S.tcnt[n]);
#endif
    return (uint16_t)S.tcnt[n];
  }
  return v;
}

/* Tomomix (Dec 2026): the Camera app takes its photo by reading the picture
   back from the LCD: command 0x2E to 0x705B, then one transfer per byte
   through 0x705C. The first is a dummy, then red, green and blue for each
   pixel, 6 bits each at the top of the byte. */
static uint8_t lcd_out(void)
{
  uint64_t n = S.lcd_read++;
  uint16_t c;
  if (!n || --n >= SM_LCD_W * SM_LCD_H * 3) return 0;
  c = sm_frame()[n / 3];
  return (uint8_t)(n % 3 == 0 ? (c >> 8) & 0xf8 : n % 3 == 1 ? (c >> 3) & 0xfc : (c << 3) & 0xf8);
}

static void io_write(uint32_t a, uint16_t v)
{
  int n;
#ifdef SM_DEBUG
  if (getenv("SMIO")) fprintf(stderr, "W %04X <- %04X pc=%06X\n", a, v, (unsigned)unsp_pc(&M.cpu));
#endif
  uint16_t old = S.io[a - 0x7000];
  S.io[a - 0x7000] = v;
  chips_due = 0;
  if (a >= 0x7B80 && a < 0x7F00) { spu_run(slice_at); spu_at = 0; }
  if (a >= 0x7B80 && a < 0x7BC0) { spu_ctrl_w(&S.spu, a - 0x7B80, v); return; }
  if (a >= 0x7C00 && a < 0x7D00) { spu_ch_w(&S.spu, a - 0x7C00, v); return; }
  if (a >= 0x7E00 && a < 0x7F00) { spu_ph_w(&S.spu, a - 0x7E00, v); return; }
  switch (a) {
  case 0x7803:
      if ((old & 0x8000) && !(v & 0x8000)) { S.off = 1; M.cpu.m_icount = -1; }
    return;
  case 0x7050:
    if ((v & 3) == 3) S.io[0x05C] = lcd_out(); /* LCD read */
    else if (v & 1) { /* LCD transfer started */
      S.tft_kick = 1;
      if (!(v & 0x20) && S.io[0x05B] == 0x2E) S.lcd_read = 0;
    }
    return;
  case 0x78C1: case 0x78C3: acc_write(a, v); return; /* Tomomix: motion sensor */
  case 0x78A0: S.io[0x8A0] = (uint16_t)(old & ~v); return; /* INT status: write 1 to clear */
  case 0x79B3: if (v & 0x8000) M.mic_flag = 0; S.io[0x9B3] = (uint16_t)(v & 0x7fff); return;
  case 0x78AB: S.io[0x8AB] = (uint16_t)(old & ~v); return; /* key-change wake flags */
  case 0x7810: S.bank = v; return;
  case 0x7B41: spifc_cmd(v); return;
  case 0x7B45: spifc_tx(v); return;
  case 0x7B46: { uint16_t w = fifo_pop(); w |= (uint16_t)(fifo_pop() << 8); S.rxlatch = w; return; }
  case 0x780C: S.halted = 1; M.cpu.m_icount = -1; return; /* WAIT: sleep until an interrupt */
  case 0x7063: S.vstat &= (uint16_t)~v; return;
  case 0x7AC5: S.cts_flag = 0; return;
  case 0x7AC0: if ((v & 0x8000) && (v & 1)) S.cts_done = M.cpu.cycles + 2000; return;
  case 0x7ABF: S.dstat &= (uint16_t)~v; return;
  case 0x79F3:
    if (v & 1) rtc_w((uint8_t)S.io[0x9F1], (uint8_t)S.io[0x9F2]);
    if (v & 2) S.rtc_rd = rtc_r((uint8_t)S.io[0x9F1]);
    return;
  case 0x7072: {
    int dst = S.io[0x071] & 0x3ff, sz = v & 0x3ff, k;
    for (k = 0; k <= sz; k++) {
      uint16_t d = rd(0, S.io[0x070] + (uint32_t)k);
      if (dst + k < 0x400) wr(0, 0x7400 + (uint32_t)(dst + k), d);
    }
    S.io[0x072] = 0;
    if (S.io[0x062] & 4) S.vstat |= 4;
    return;
  }
  }
  if (a >= 0x7870 && a <= 0x7872) {
    if (a == 0x7870) S.io[0x871] = v;
    card_pins();
    return;
  }
  if (a == 0x7940) { CARD.bus.nrx = 0; return; }
  if (a == 0x7942) {
    uint8_t in = card_xfer((uint8_t)v);
    if (CARD.bus.nrx < sizeof CARD.bus.rx) CARD.bus.rx[CARD.bus.nrx++] = in;
    return;
  }
  if (a >= 0x78B0 && a <= 0x78B2) {
    n = (int)(a - 0x78B0);
    if (v & 0x8000) S.tbctl[n] = v & 0x7fff;
    else S.tbctl[n] = (uint16_t)((S.tbctl[n] & 0x8000) | v);
    if (v & 0x2000) { uint64_t p = tb_period(n); S.tbnext[n] = p ? M.cpu.cycles + p : 0; }
    return;
  }
  if (a >= 0x7A80 && a < 0x7A90) {
    int ch = (a >> 3) & 1, o = a & 7;
    S.dmap[ch][o] = v;
    if (o == 3) { S.dlat[ch] = 1; if (S.dmap[ch][0] & 1) dma_go(ch); }
    if (o == 0 && (v & 1) && S.dlat[ch]) dma_go(ch);
    return;
  }
  if ((n = tfind(T_CTL, a)) >= 0) {
    uint16_t o;
    timers_run();
    timer_at = 0;
    o = S.tctl[n];
    if (v & 0x8000) o &= 0x7fff;
    if ((v & 0x2000) && !(o & 0x2000)) { S.tcnt[n] = S.tpre[n]; S.tacc[n] = 0; }
    S.tctl[n] = (uint16_t)((o & 0x8000) | (v & 0x7fff));
    if (n == 1) tone_update();
#ifdef SM_DEBUG
    if (getenv("SMTC")) fprintf(stderr, "TC %d %04X pc=%06X\n", n, v, (unsigned)unsp_pc(&M.cpu));
#endif
    return;
  }
  if ((n = tfind(T_PRE, a)) >= 0) { timers_to(slice_at); timer_at = 0; S.tpre[n] = v; if (n == 1) tone_update(); }
  if (a == 0x7A09) tone_update();
}

static uint16_t rd(void *u, uint32_t a)
{
  (void)u;
  a &= 0x3fffff;
#ifdef SM_DEBUG
  { static long ra = -2, rb; if (ra == -2) { char *e = getenv("SMRWATCH"), *q; ra = e ? strtol(e, &q, 16) : -1; rb = (e && *q == '-') ? strtol(q + 1, NULL, 16) : ra; }
    if ((long)a >= ra && (long)a <= rb && u == NULL && M.cpu.trace != (void *)1) fprintf(stderr, "RD %d %04X pc=%06X t=%.3f\n", sm_cur, (unsigned)a, (unsigned)unsp_pc(&M.cpu), link_now() / 48e6); }
#endif
  if (a < RAMW) return S.ram[a];
  if (a >= 0x7300 && a < 0x7400) return S.pal[((a - 0x7300) | ((S.io[0x03A] & 0xc) << 6)) & 0x3ff];
  if (a >= 0x7400 && a < 0x7800) return S.io[0x07E] == 1 ? S.spr[(a - 0x7400 + 0x400) & 0x7ff] : S.spr[a - 0x7400];
  if (a >= 0x7000 && a < 0x8000) return io_read(a);
  if (a < 0x9000) return 0; /* internal ROM: not needed */
  if (a < 0x200000) return flashw(a - 0x9000);
  return flashw(a - 0x200000 + 0x1f7000 + (S.bank & 0x3f) * 0x200000u);
}

static void wr(void *u, uint32_t a, uint16_t v)
{
  (void)u;
  a &= 0x3fffff;
#ifdef SM_DEBUG
  { static long wa = -2, wb; if (wa == -2) { char *e = getenv("SMWATCH"), *q; wa = e ? strtol(e, &q, 16) : -1; wb = (e && *q == '-') ? strtol(q + 1, NULL, 16) : wa; }
    if ((long)a >= wa && (long)a <= wb) fprintf(stderr, "WATCH %d %04X <- %04X pc=%06X t=%llu\n", sm_cur, (unsigned)a, v, (unsigned)unsp_pc(&M.cpu), (unsigned long long)link_now()); }
#endif
  if (a < RAMW) { S.ram[a] = v; return; }
  if (a >= 0x7300 && a < 0x7400) { S.pal[((a - 0x7300) | ((S.io[0x03A] & 0xc) << 6)) & 0x3ff] = v; return; }
  if (a >= 0x7400 && a < 0x7800) {
    if (S.io[0x07E] == 1) S.spr[(a - 0x7400 + 0x400) & 0x7ff] = v;
    else if (S.io[0x07E] == 0) S.spr[a - 0x7400] = v;
    return;
  }
#ifdef SM_DEBUG
  if (a >= 0x7800 && a < 0x8000 && getenv("SMIOW")) fprintf(stderr, "IOW %04X %04X pc=%06X %d %.3f\n", (unsigned)a, v, (unsigned)unsp_pc(&M.cpu), sm_cur, link_now() / 48e6);
#endif
  if (a >= 0x7000 && a < 0x8000) {
    io_write(a, v);
    /* an acknowledge drops its interrupt at once: otherwise the handler's
       RETI would see the stale line and run again for the same event */
    irq_update();
  }
}

/* Tomomix (Dec 2026): while time away is replayed nobody sees most pictures,
   so vblank only keeps what one is drawn from, and draw_shot draws the last
   one when it is asked for. */
static int video_later, shot_waiting;
static uint16_t shot_ram[RAMW], shot_io[0x1000];

/* the PPU reads graphics from the flash linearly */
static uint16_t shot_rd(void *u, uint32_t a)
{
  if (a < RAMW) return shot_ram[a];
  if (a < 0x9000) return rd(u, a);
  return flashw(a - 0x9000);
}
static uint16_t ppu_rd(void *u, uint32_t a)
{
  if (a < 0x9000) return rd(u, a);
  return flashw(a - 0x9000);
}

/* ------------------------------------------------------------------------- */

/* Where the flash image starts: at 0, or after the 1 KB block that some
 * dumps (the "SmacardVer" one) carry in front of it. */
static size_t image_start(const uint8_t *d, size_t len)
{
  if (len >= 0x400000 && !memcmp(d, "GP-SPIF-HEADER--", 16)) return 0;
  if (len >= 0x400400 && !memcmp(d + 0x400, "GP-SPIF-HEADER--", 16)) return 0x400;
  return (size_t)-1;
}

/* The GPL951 vector table.  Some firmware (the English one) keeps a copy at
 * 0xFFF5 in the flash; others (the Japanese Mint / Niziu ones) have code
 * there, and use the same fixed entry points, with the reset address in the
 * SPI flash header. */
static uint16_t vector(void *u, unsigned n)
{
  static const uint16_t fixed[11] = { 0x9049, 0x904A, 0, 0x905F, 0x9060, 0x906F, 0x907C, 0x9095, 0x90DA, 0x9110, 0x9151 };
  (void)u;
  if (n < 5 || n > 15) return 0;
  if (n == 7) return (uint16_t)(M.flash[0x7C] | M.flash[0x7D] << 8);
  return fixed[n - 5];
}

/* The boot loader sums the bytes 0x80-0xDFFF and compares the sum with the
 * header; a dump that fails this won't boot on the toy either. */
int sm_boot_ok(void)
{
  uint32_t sum = 0, hdr, i;
  if (!M.flash) return 0;
  for (i = 0x80; i < 0xE000; i++) sum += M.flash[i];
  hdr = (uint32_t)M.flash[0x20] | (uint32_t)M.flash[0x21] << 8 | (uint32_t)M.flash[0x22] << 16 | (uint32_t)M.flash[0x23] << 24;
  return sum == hdr;
}

int sm_probe(const uint8_t *d, size_t len)
{
  return len <= (16u << 20) && image_start(d, len) != (size_t)-1;
}

void sm_reset(void)
{
  uint8_t dirty[NSECT / 8], rtcsave[256];
  int64_t off = S.rtc_off;
  uint32_t init = S.rtc_init;
  uint64_t cyc = M.cpu.cycles;
  uint32_t touch = S.touch, home = S.home;
  memcpy(dirty, S.dirty, sizeof(dirty));
  memcpy(rtcsave, S.rtc, sizeof(rtcsave));
  memset(&S, 0, sizeof(S));
  memcpy(S.dirty, dirty, sizeof(dirty));
  memcpy(S.rtc, rtcsave, sizeof(rtcsave));
  S.rtc_off = off;
  S.rtc_init = init;
  memset(&M.cpu, 0, sizeof(M.cpu));
  M.cpu.rd = rd;
  M.cpu.wr = wr;
  M.cpu.numregs = 16;
  M.cpu.iso = 20;
  M.cpu.vectorbase = 0xfff0;
  M.cpu.vec = vector;
  unsp_reset(&M.cpu);
  M.cpu.cycles = cyc;
  S.tlast = cyc;
  S.touch = touch;
  S.home = home;
  S.next_vb = cyc + VB_CYC;
  spu_reset(&S.spu);
  S.spu_n = cyc * 3 / 2048;
  memset(&M.ppu, 0, sizeof(M.ppu));
  memset(&CARD.bus, 0, sizeof CARD.bus); /* a card stays in the slot */
  CARD.on = CARD.sel = 0;
  memset(M.fb, 0, sizeof(M.fb)); shot_waiting = 0;
}

static void power_on(void)
{
  uint64_t vb = S.next_vb;
  sm_reset();
  S.next_vb = vb;
  M.wall_cyc = M.wall_cyc; /* the clocks keep running */
}

int sm_init(const uint8_t *data, size_t len)
{
  size_t start = image_start(data, len);
  sm_deinit();
  /* Tomomix: no stale audio or timing data when switching pets. */
  memset(&M, 0, sizeof M);
  if (start == (size_t)-1) return 0;
  M.flash = (uint8_t *)malloc(len);
  M.rom = (uint8_t *)malloc(len);
  if (!M.flash || !M.rom) { sm_deinit(); return 0; }
  memset(M.flash, 0xFF, len); /* the shifted image leaves its last 1 KB blank */
  memcpy(M.flash, data + start, len - start);
  memcpy(M.rom, M.flash, len);
  M.flen = len;
  memset(&S, 0, sizeof(S));
  /* Tomomix: the motion sensor as the firmware sets it up at boot, for a
     session restored without it (snapshots don't hold the sensor) */
  M.acc.reg[0x20] = 0x4F; M.acc.reg[0x22] = 0x04; M.acc.reg[0x23] = 0x88;
  M.acc.reg[0x24] = 0x40; M.acc.reg[0x2E] = 0x59;
  M.cpu.cycles = 0;
  M.wall_cyc = 0;
  sm_reset();
  return 1;
}

void sm_deinit(void)
{
  free(CARD.data);
  CARD.data = NULL;
  free(M.flash);
  free(M.rom);
  M.flash = M.rom = NULL;
  if (sm_cur == 0) {
    /* the main console going away takes the partner with it */
    sm_cur = 1;
    free(M.flash);
    free(M.rom);
    M.flash = M.rom = NULL;
    sm_cur = 0;
    sm_linked = sm_hosted = 0;
  }
}

void sm_select(int which) { sm_cur = which ? 1 : 0; }

int sm_partner_init(const uint8_t *data, size_t len)
{
  int ok;
  sm_cur = 1;
  free(M.flash);
  free(M.rom);
  memset(&sm_[1], 0, sizeof(sm_[1]));
  {
    size_t start = image_start(data, len);
    ok = start != (size_t)-1;
    if (ok) {
      M.flash = (uint8_t *)malloc(len);
      M.rom = (uint8_t *)malloc(len);
      ok = M.flash && M.rom;
    }
    if (ok) {
      memset(M.flash, 0xFF, len);
      memcpy(M.flash, data + start, len - start);
      memcpy(M.rom, M.flash, len);
      M.flen = len;
      M.wall_base = sm_[0].wall_base;
      sm_reset();
    }
  }
  sm_cur = 0;
  return ok;
}

void sm_link_start(void)
{
  sm_linked = sm_[0].flash && sm_[1].flash;
  sm_[0].lframe = sm_[1].lframe = 0;
  sm_[0].tone_n = sm_[1].tone_n = 0;
}

void sm_link_stop(void) { sm_linked = 0; }
int sm_is_linked(void) { return sm_linked; }

/* Tomomix: the partner is on another phone. Before each frame the host gives
   what the other's speaker did during one of its frames, and after it takes
   what this one's did. Each change of the tone is 8 bytes: when in the frame
   (cycles, 3 bytes, low first), on or off, the period (2) and the phase (2,
   1/65536 of a period). A frame that begins with the tone on starts with one,
   so the frame isn't mistaken for silence. */
#define HOST_TONE 8u

void sm_host_link(int on)
{
  on = on && sm_[0].flash;
  if (on == sm_hosted) return;
  sm_hosted = sm_linked = on;
  sm_[0].lframe = 0;
  sm_[0].tone_n = sm_[1].tone_n = 0;
  host_sent = 0;
}

void sm_host_give(const uint8_t *ev, size_t n)
{
  uint64_t start = (sm_[0].lframe + 1) * FRAME_CYC; /* where the next frame begins */
  size_t i;
  if (!sm_hosted) return;
  for (i = 0; i + HOST_TONE <= n; i += HOST_TONE, ev += HOST_TONE) {
    sm_tone_t *e = &sm_[1].tone[sm_[1].tone_n++ & 1023];
    e->t = start + (ev[0] | (uint32_t)ev[1] << 8 | (uint32_t)ev[2] << 16);
    e->per = (uint32_t)(ev[4] | ev[5] << 8);
    e->on = ev[3] && e->per;
    e->ph = (ev[6] | ev[7] << 8) / 65536.0;
  }
}

static uint8_t *put_tone(uint8_t *p, const sm_tone_t *e, uint64_t at, double ph)
{
  uint16_t w = (uint16_t)((ph - (double)(uint64_t)ph) * 65536.0);
  p[0] = (uint8_t)at; p[1] = (uint8_t)(at >> 8); p[2] = (uint8_t)(at >> 16);
  p[3] = e->on && e->per < 65536;
  p[4] = (uint8_t)e->per; p[5] = (uint8_t)(e->per >> 8);
  p[6] = (uint8_t)w; p[7] = (uint8_t)(w >> 8);
  return p + HOST_TONE;
}

size_t sm_host_take(uint8_t *out, size_t max)
{
  const sm_machine_t *m = &sm_[0];
  uint64_t start = m->lframe * FRAME_CYC;
  uint8_t *p = out;
  if (!sm_hosted || max < HOST_TONE) return 0;
  if (host_sent) {
    const sm_tone_t *e = &m->tone[(host_sent - 1) & 1023];
    if (e->on) p = put_tone(p, e, 0, e->ph + (e->t < start ? (double)(start - e->t) / e->per : 0));
  }
  while (host_sent != m->tone_n && (size_t)(p - out) + HOST_TONE <= max) {
    const sm_tone_t *e = &m->tone[host_sent++ & 1023];
    p = put_tone(p, e, e->t > start ? e->t - start : 0, e->ph);
  }
  return (size_t)(p - out);
}

/* Tomomix: motion in mg on the toy's axes (all 0 = lying still, face up),
   and how loud the room is, 0 (silent) to 32767. */
void sm_set_motion(int x, int y, int z)
{
  M.motion[0] = (int16_t)x;
  M.motion[1] = (int16_t)y;
  M.motion[2] = (int16_t)z;
}

void sm_set_mic(int amp)
{
  M.mic_amp = (int16_t)(amp < 0 ? 0 : amp > 32767 ? 32767 : amp);
}

void sm_set_input(unsigned touch, int home)
{
  /* the pads sit on the CTS channels as UL=0, UR=1, LR=2, LL=3 */
  S.touch = (touch & 3) | ((touch & 4) << 1) | ((touch & 8) >> 1);
  if (home && !S.home && (S.io[0x86F] & 4))
    S.io[0x8AB] |= 0x400; /* port B bit 2 changed: wakes the toy from its sleep loop */
  S.home = home ? 1 : 0;
}


static void draw(void)
{
  int x, y;
  /* Tomomix: the panel shows PPU lines 1-128 (line 0 is always blank, a
     black line along the top) */
  ppu_render(&M.ppu, M.line, 320, SM_LCD_H + 1);
  for (y = 0; y < SM_LCD_H; y++)
    for (x = 0; x < SM_LCD_W; x++) {
      uint32_t c = M.line[(y + 1) * 320 + 96 + x];
      M.fb[y * SM_LCD_W + x] = (uint16_t)(((c >> 8) & 0xf800) | ((c >> 5) & 0x07e0) | ((c >> 3) & 0x1f));
    }
}

static void draw_shot(void)
{
  if (!shot_waiting) return;
  shot_waiting = 0;
  M.ppu.rd = shot_rd;
  M.ppu.io = shot_io;
  draw();
}

void sm_video_later(int on) { video_later = on; }

static void vblank(void)
{
  S.vstat |= 1;
  /* the LCD keeps its own picture: it only changes when the PPU is on and a
     transfer to the panel was started this frame */
  if (!(S.io[0x07F] & 1) || !(S.tft_kick || (S.io[0x050] & 1)))
    return;
  S.tft_kick = 0;
  M.ppu.rd = ppu_rd;
  M.ppu.io = S.io;
  memcpy(M.ppu.pal, S.pal, sizeof(S.pal));
  memcpy(M.ppu.spr, S.spr, sizeof(S.spr));
  shot_waiting = video_later;
  if (video_later) {
    memcpy(shot_ram, S.ram, sizeof shot_ram);
    memcpy(shot_io, S.io, sizeof shot_io);
  } else
    draw();
}

static void power_on(void);

/* Tomomix: how fast the CPU runs, in percent. The sound link counts passes of
   its main loop to decide how long to wait for a word, so its luck depends on
   this. Measured with two toys on two phones: at 84 (the pace for everything
   else) one visit in four failed. A toy still waiting for its first call hears
   it best at 77, and the messages that follow get through best at 87. */
#define LINK_QUIET (20ull * CLK) /* silent for this long: the next visit is a new one */
static int host_pace(void)
{
  if (!sm_hosted || !(S.tctl[5] & 0x2000)) return 84;
  if (!M.tone_n || link_now() - M.tone[(M.tone_n - 1) & 1023].t > LINK_QUIET) return 77;
  return 87;
}

void sm_run_frame(void)
{
  uint64_t end;
  /* frames end on a fixed grid, so the overshoot of the last instructions
     doesn't add up */
  if (M.frame_end + FRAME_CYC <= M.cpu.cycles || M.frame_end > M.cpu.cycles + FRAME_CYC) M.frame_end = M.cpu.cycles;
  end = M.frame_end += FRAME_CYC;
  M.lframe++;
  M.fstart = M.cpu.cycles;
  if (S.off) {
    /* asleep: screen dark, CPU stopped until something wakes it */
    M.cpu.cycles = end;
    while (S.next_vb <= end) S.next_vb += VB_CYC;
    if (M.cpu.cycles >= rtc_next()) rtc_run();
    memset(M.fb, 0, sizeof(M.fb)); shot_waiting = 0;
    if (S.home || S.touch || (S.rtc[0x40] & S.rtc[0x50] & 6))
      power_on();
    return;
  }
  /* MAME's u'nSP timings run this firmware a little fast (the toy fetches
     its code through a flash cache). */
  unsp_set_speed(host_pace());
  unsp_set_loop_boost(sm_hosted ? 1 : 4); /* Tomomix: see unsp.c; the link's loops count time */
  /* Tomomix: 0x9000-0x1FFFFF is the start of the flash, see rd */
  unsp_set_memory(S.ram, RAMW, M.flash, 0x9000, M.flen >= (0x200000 - 0x9000) * 2 ? 0x200000 - 0x9000 : 0);
  acc_tick(); /* Tomomix: motion sensor */
#ifdef SM_DEBUG
  if (getenv("SMTR")) M.cpu.trace = sm_trace;
  if (getenv("SM_SPEED")) unsp_set_speed(atoi(getenv("SM_SPEED")));
#endif
  chips_due = timer_at = spu_at = 0;
  while (M.cpu.cycles < end) {
    slice_at = M.cpu.cycles;
    if (slice_at < chips_due && !S.halted) { unsp_run(&M.cpu, 256); continue; } /* Tomomix: see chips_next */
    if (slice_at >= spu_at) { spu_run(slice_at); spu_at = spu_due(); }
    if (slice_at >= timer_at) { timers_run(); timer_at = timer_next(); }
    tb_run();
    mic_run();
#ifdef SM_DEBUG
    {
      static uint64_t nx;
      static int on = -1;
      if (on < 0) on = getenv("SMPC") != NULL;
      if (on && M.cpu.cycles >= nx) { nx = M.cpu.cycles + 20000; { int q; fprintf(stderr, "TCS"); for (q = 0; q < 8; q++) fprintf(stderr, " %04X", S.tctl[q]); fprintf(stderr, " tb=%04X %04X %04X vs=%04X/%04X\n", S.tbctl[0], S.tbctl[1], S.tbctl[2], S.vstat, S.io[0x062]); } fprintf(stderr, "PC %06X t1=%04X t3=%04X t6=%04X t7=%04X beat=%d mic=%d sirq=%X irq=%d fiqen=%d fiq=%d\n", (unsigned)unsp_pc(&M.cpu), S.tctl[1], S.tctl[3], S.tctl[6], S.tctl[7], S.spu.beat_irq, M.mic_flag, (unsigned)M.cpu.m_sirq, (int)M.cpu.m_irq, (int)M.cpu.m_enable_fiq, (int)M.cpu.m_fiq); }
    }
#endif
    if (M.cpu.cycles >= rtc_next()) rtc_run();
    if (M.cpu.cycles >= S.next_vb) { S.next_vb += VB_CYC; vblank(); }
    irq_update();
#ifdef SM_DEBUG
    if (getenv("SMLAT")) {
      static uint64_t since;
      if (M.cpu.m_sirq & (1u << UNSP_IRQ6_LINE)) {
        if (!since) since = M.cpu.cycles;
        else if (M.cpu.cycles - since > 1500) fprintf(stderr, "LAT %06X irq=%d pri=%d ine=%d ie=%d fiq=%d\n", (unsigned)unsp_pc(&M.cpu), (int)M.cpu.m_irq, (int)M.cpu.m_pri, (int)M.cpu.m_ine, (int)M.cpu.m_enable_irq, (int)M.cpu.m_fiq);
      } else since = 0;
    }
#endif
    if (S.halted) {
      uint64_t t;
      if (M.cpu.m_sirq) { S.halted = 0; continue; }
      t = timer_at;
      if (S.tbnext[0] && (S.tbctl[0] & 0x6000) == 0x6000 && S.tbnext[0] < t) t = S.tbnext[0];
      if (S.tbnext[1] && (S.tbctl[1] & 0x6000) == 0x6000 && S.tbnext[1] < t) t = S.tbnext[1];
      if (S.tbnext[2] && (S.tbctl[2] & 0x6000) == 0x6000 && S.tbnext[2] < t) t = S.tbnext[2];
      if (S.cts_done && S.cts_done < t) t = S.cts_done;
      if (M.mic_next && M.mic_next < t) t = M.mic_next;
      if (rtc_next() < t) t = rtc_next();
      if (spu_at < t) t = spu_at;
      if (S.next_vb < t) t = S.next_vb;
      if (t > end) t = end;
      if (t <= M.cpu.cycles) t = M.cpu.cycles + 64;
      M.cpu.cycles = t;
      slice_at = t - 1; /* asleep until then: the sound goes on */
      continue;
    }
    chips_due = chips_next();
    unsp_run(&M.cpu, 256);
#ifdef SM_DEBUG
    { static uint64_t busy, tot0, f; static int on = -1; if (on < 0) on = getenv("SMBUSY") != NULL;
      if (on) { busy += 256; if (!tot0) tot0 = M.cpu.cycles; if (M.cpu.cycles - tot0 > (uint64_t)CLK) { fprintf(stderr, "BUSY%d %.0f%%\n", sm_cur, 100.0 * busy / (M.cpu.cycles - tot0)); busy = 0; tot0 = M.cpu.cycles; (void)f; } } }
#endif
  }
  spu_run(slice_at);
  timers_to(slice_at);
#ifdef SM_DEBUG
  if (getenv("SMLINK")) {
    static uint32_t fr[2];
    if (++fr[sm_cur] % 60 == 0)
      fprintf(stderr, "SM%d f=%u tone_n=%u mic_on=%d\n", sm_cur, fr[sm_cur], M.tone_n, S.io[0x9B1] & 1);
  }
#endif
}

/* what the microphone hears: the partner's speaker when linked, otherwise
   noise as loud as the host says (Tomomix: sm_set_mic), or silence; a debug
   build can play a raw 8 kHz s16 file into it.  Tomomix (Dec 2026): unlinked,
   0x79B4 reads as signed samples around 0 (the caller flips bit 15 back),
   traced on Raw EN's CALL/TALK screen: 0 is a quiet room and only noise
   louder than about +-20000 counts as talking.  The old silence (mid-scale
   0x8000) read as constant loud noise, so that screen never ended. */
static int16_t mic_input(void)
{
#ifdef SM_DEBUG
  static FILE *f;
  static int tried;
  int16_t v;
  if (!tried) { tried = 1; if (getenv("SM_MICRAW")) f = fopen(getenv("SM_MICRAW"), "rb"); }
  if (f && fread(&v, 2, 1, f) == 1) return v;
  if (getenv("SM_MICNOISE")) return (int16_t)((rand() & 0x3ff) - 0x200 + atoi(getenv("SM_MICNOISE")));
#endif
  /* Tomomix: connected to another phone, the toy hears the other one only
     while its link code listens (timer F paces it); elsewhere, the room */
  if (!sm_linked || (sm_hosted && !(S.tctl[5] & 0x2000))) {
    static uint32_t seed = 1;
    int32_t n = 0;
    if (M.mic_amp) {
      seed = seed * 1103515245u + 12345u;
      n = (int32_t)((seed >> 8) % (uint32_t)(2 * M.mic_amp + 1)) - M.mic_amp;
    }
    return (int16_t)(uint16_t)((uint16_t)n ^ 0x8000u);
  }
  if (sm_linked) {
    /* the partner's tone two frames back, so it has always been produced:
       both consoles run the same cycles per frame from the link's start */
    const sm_machine_t *o = &sm_[sm_cur ^ 1];
    uint64_t t = link_now();
    int32_t r;
    /* sampled when timer F last started a conversion, if it is running */
    if ((S.tctl[5] & 0x2000) && M.adc_t <= t && t - M.adc_t < 0x10000) t = M.adc_t;
    uint64_t delay = 2 * FRAME_CYC;
#ifdef SM_DEBUG
    if (getenv(sm_cur ? "SM_DELAY1" : "SM_DELAY0")) delay = (uint64_t)atoll(getenv(sm_cur ? "SM_DELAY1" : "SM_DELAY0"));
#endif
    if (sm_hosted) return tone_at(o, t); /* Tomomix: this frame's sound is all here; the way between the phones is the delay */
    if (t < 3 * FRAME_CYC) return 0;
    r = tone_at(o, t - delay);
#ifdef SM_DEBUG
    { static FILE *f; static int tried; if (!tried) { tried = 1; if (getenv("SM_TLOG")) f = fopen(getenv("SM_TLOG"), "wb"); }
      if (f && sm_cur == 1) { uint64_t tt = t; int16_t rv = (int16_t)r; uint32_t pc = unsp_pc(&M.cpu); fwrite(&tt, 8, 1, f); fwrite(&rv, 2, 1, f); fwrite(&pc, 4, 1, f); }
      if (getenv("SM_FIQDBG") && sm_cur == 1 && unsp_pc(&M.cpu) == 0x91787) { static uint64_t last; static int n; if (t == last && n++ < 20) fprintf(stderr, "DUP now=%llu adc=%llu cnt=%04X ctl=%04X pre=%04X cyc=%llu\n", (unsigned long long)link_now(), (unsigned long long)M.adc_t, S.tcnt[5], S.tctl[5], S.tpre[5], (unsigned long long)M.cpu.cycles); last = t; } }
#endif
#ifdef SM_DEBUG
    if (getenv("SM_NOISE")) r += (rand() % (2 * atoi(getenv("SM_NOISE")) + 1)) - atoi(getenv("SM_NOISE"));
    { static unsigned k; if (getenv("SM_MICDBG") && ++k % 20000 == 0) fprintf(stderr, "MIC%d t=%llu now=%llu adc=%llu on=%d o.n=%u o.last=%llu/%u/%d r=%d\n", sm_cur, (unsigned long long)t, (unsigned long long)link_now(), (unsigned long long)M.adc_t, (S.tctl[5] & 0x2000) != 0, o->tone_n, o->tone_n ? (unsigned long long)o->tone[(o->tone_n - 1) & 1023].t : 0ull, o->tone_n ? o->tone[(o->tone_n - 1) & 1023].per : 0, o->tone_n ? o->tone[(o->tone_n - 1) & 1023].on : 0, r); }
#endif
    return (int16_t)r;
  }
  return 0;
}

const uint16_t *sm_frame(void) { draw_shot(); return M.fb; }

void sm_audio(int16_t *out, int n, int rate)
{
  /* 70312.5 Hz -> rate: average the SPU samples that fall in each output one */
  uint32_t step = (uint32_t)(70312.5 * 65536.0 / rate);
  int i;
  for (i = 0; i < n; i++) {
    int32_t acc = 0, cnt = 0;
    M.snd_pos += step;
    while (M.snd_pos >= 65536) {
      M.snd_pos -= 65536;
      if (M.snd_r != M.snd_w) {
        acc += M.snd[M.snd_r];
        M.snd_r = (M.snd_r + 1) & 8191;
      }
      cnt++;
    }
    out[i] = cnt ? (int16_t)(acc / cnt) : 0;
  }
  /* don't let the buffer drift behind */
  while (((M.snd_w - M.snd_r) & 8191) > 4096) M.snd_r = (M.snd_r + 1) & 8191;
}

/* ------------------------------------------------------------------------- */
/* saves: "SMSAVE01", u32 count, i64 rtc offset, RTC registers (256 bytes),   */
/* then count x (u32 sector [bit31: all 0xFF], 4096 bytes unless blank)       */

static int sect_blank(uint32_t i)
{
  const uint8_t *p = M.flash + (size_t)i * SECT;
  uint32_t k;
  for (k = 0; k < SECT; k++)
    if (p[k] != 0xFF) return 0;
  return 1;
}

static int sect_used(uint32_t i) { return (S.dirty[i / 8] >> (i % 8) & 1) && (size_t)(i + 1) * SECT <= M.flen; }

size_t sm_save_size(void)
{
  uint32_t i;
  size_t n = 20 + 256;
  for (i = 0; i < NSECT; i++)
    if (sect_used(i)) n += 4 + (sect_blank(i) ? 0 : SECT);
  return n;
}

void sm_save(uint8_t *o)
{
  uint32_t i, n = 0;
  for (i = 0; i < NSECT; i++)
    if (sect_used(i)) n++;
  memcpy(o, "SMSAVE01", 8);
  memcpy(o + 8, &n, 4);
  int64_t frozen = (int64_t)rtc_count(); /* Tomomix: same origin as the session. */
  memcpy(o + 12, &frozen, 8);
  memcpy(o + 20, S.rtc, 256);
  o[20 + 0x40] = 0;
  o += 20 + 256;
  for (i = 0; i < NSECT; i++) {
    if (!sect_used(i)) continue;
    if (sect_blank(i)) { uint32_t t = i | 0x80000000u; memcpy(o, &t, 4); o += 4; continue; }
    memcpy(o, &i, 4);
    memcpy(o + 4, M.flash + (size_t)i * SECT, SECT);
    o += 4 + SECT;
  }
  M.save_dirty = 0;
}

int sm_load_save(const uint8_t *in, size_t len)
{
  const uint8_t *end = in + len;
  uint32_t n, i;
  if (len < 20 + 256 || memcmp(in, "SMSAVE01", 8)) return 0;
  memcpy(&n, in + 8, 4);
  memcpy(&S.rtc_off, in + 12, 8);
  memcpy(S.rtc, in + 20, 256);
  S.rtc_init = 1;
  in += 20 + 256;
  for (i = 0; i < n; i++) {
    uint32_t sec, blank;
    if (in + 4 > end) return 0;
    memcpy(&sec, in, 4);
    in += 4;
    blank = sec & 0x80000000u;
    sec &= 0x7fffffffu;
    if (!blank && in + SECT > end) return 0;
    if ((size_t)(sec + 1) * SECT <= M.flen) {
      if (blank) memset(M.flash + (size_t)sec * SECT, 0xff, SECT);
      else memcpy(M.flash + (size_t)sec * SECT, in, SECT);
      S.dirty[sec / 8] |= (uint8_t)(1u << (sec % 8));
    }
    if (!blank) in += SECT;
  }
  M.save_dirty = 0;
  return 1;
}

int sm_save_dirty(void) { return M.save_dirty; }

/* ------------------------------------------------------------------------- */
/* save states: state, CPU registers, and the flash sectors written so far    */

/* Tomomix: a snapshot has room for so many sectors.  SM_STATE_SECTORS (512 KB)
   holds the game's own save area; a downloaded TamaSma Card needs more. */
size_t sm_state_size(uint32_t sectors) { return sizeof(sm_state_t) + sizeof(unsp_t) + 4 + (size_t)sectors * SECT; }

uint32_t sm_state_sectors(void)
{
  uint32_t i, n = 0;
  for (i = 0; i < NSECT; i++) if (sect_used(i)) n++;
  return n;
}

void sm_state_save(uint8_t *o, uint32_t room)
{
  uint32_t i, used = 0;
  memset(o, 0, sm_state_size(room));
  /* Tomomix: freeze the counter and never export host function pointers. */
  sm_state_t saved = S;
  saved.rtc_off = (int64_t)rtc_count();
  saved.rtc_half = 0;
  saved.touch = saved.home = 0;
  unsp_t cpu = M.cpu;
  cpu.vec = NULL; cpu.user = NULL; cpu.rd = NULL; cpu.wr = NULL;
  cpu.irq_vector = NULL; cpu.trace = NULL;
  memcpy(o, &saved, sizeof saved); o += sizeof saved;
  memcpy(o, &cpu, sizeof cpu); o += sizeof cpu;
  /* the written sectors, in order, as many as fit */
  {
    uint8_t *cnt = o;
    o += 4;
    for (i = 0; i < NSECT && used < room; i++) {
      if (!sect_used(i)) continue;
      memcpy(o + (size_t)used * SECT, M.flash + (size_t)i * SECT, SECT);
      used++;
    }
    memcpy(cnt, &used, 4);
  }
}

int sm_state_load(const uint8_t *in, size_t len)
{
  unsp_t c;
  uint32_t used, i, k = 0;
  if (len < sm_state_size(0)) return 0;
  memcpy(&S, in, sizeof(S)); in += sizeof(S);
  memcpy(&c, in, sizeof(c)); in += sizeof(c);
  memcpy(&used, in, 4); in += 4;
  /* Tomomix: validate snapshot limits before reading sectors or running it. */
  if (used > (len - sm_state_size(0)) / SECT || c.iso != 20 || c.numregs != 16 ||
      S.next_vb <= c.cycles || S.next_vb - c.cycles > VB_CYC ||
      S.nfifo < 0 || S.nfifo > (int)sizeof S.fifo) return 0;
  c.rd = rd; c.wr = wr; c.vec = vector; c.trace = NULL; c.user = NULL; c.irq_vector = NULL;
  M.cpu = c;
  memcpy(M.flash, M.rom, M.flen);
  for (i = 0; i < NSECT && k < used; i++) {
    if (!sect_used(i)) continue;
    memcpy(M.flash + (size_t)i * SECT, in + (size_t)k * SECT, SECT);
    k++;
  }
  M.wall_cyc = M.cpu.cycles;
  M.wall_base = 0; /* Tomomix: restored RTC is relative to zero. */
  M.save_dirty = 1;
  return 1;
}

/* test hook: a RAM word */
uint16_t sm_test_peek(uint32_t a) { return a < RAMW ? S.ram[a] : 0; }
/* Tomomix: Fill Hearts, points and owner name (ios_smart_compat.c). */
void sm_poke(uint32_t a, uint16_t v) { if (a < RAMW) { S.ram[a] = v; M.save_dirty = 1; } }

/* Tomomix: the panel retains its pixels between transfers and across pauses. */
void sm_restore_lcd(const uint8_t *pixels) { shot_waiting = 0; memcpy(M.fb, pixels, sizeof M.fb); }
