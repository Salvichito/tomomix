#include "two_copies.h" /* first: two of these toys can run at once */
/*
 * t7_draw.c - the toy's own drawing loops, done natively. iOS port (Dec 2026, both apps), not upstream.
 *
 * With the idle wait skipped (T7_IDLE), over 90% of what is left of a Friends catch-up is its sprite routine and the
 * few loops around it (clear, mirror, copy to the screen), one pixel pair at a time and several hundred thousand
 * instructions per second lived. They only touch work RAM, so they are done here a whole pass at a time.
 *
 * Nothing is left out: every pass leaves the same memory (stack leftovers included), registers, flags and cycle
 * count as the instructions would, and only runs when it ends before the next event (the end of the run, or a sound
 * event), so interrupts land on the same instruction. A pass that doesn't fit, or whose pointers are anywhere
 * unexpected, is left to the interpreter. Checked against it with the whole save compared.
 *
 * The loops are recognized by a checksum of their bytes, so another ROM build just runs as before. The Tama-Go has
 * the same routines at other addresses, with two differences: loading a sprite row also asks whether it is a figure's
 * (bit 7 of $80; those rows are left to the interpreter), and the mirror works each byte out instead of looking it up.
 */
#include "t7_internal.h"
#include "t7_draw.h"

#ifdef T7_IDLE
/* checksum() of the two ROMs these addresses come from */
#define T7_DRAW_SUM_FRIENDS 0xD4AB69D7u
#define T7_DRAW_SUM_TAMAGO  0x0E069748u

typedef struct {
  uint16_t start, pix, row, end; /* sprite: its first instruction; next pixel pair; next row; its RTS */
  uint16_t load, add;           /* loads a row of the sprite; adds A to the sprite's address */
  uint16_t load_len, load_ret;  /* its length; what its call of `add` leaves on the stack, from its start */
  uint16_t load_cyc;            /* cycles more than Friends', for each part of a row: the question about figures */
  uint16_t down_src;            /* the sprite's address += $38 x X: down X rows of the sprite (0: none) */
  uint16_t turn;                /* mirrors the pixels of a byte (0: it's in flip_tab) */
  uint16_t inc;                 /* INC $32, INC $33 on carry */
  uint16_t mask;                /* C0 C0 30 30 0C 0C 03 03 */
  uint16_t clear, flip, flipped, flip_tab, swap, swapped, copy, copied, rows, dst, delay;
  uint16_t down;                /* $32 += 12 x X: down X rows of the picture */
  uint16_t main;                /* the main loop's first instruction */
  uint16_t seeds;               /* five routines of 8 bytes, each stirring one random byte */
} t7_draw_map;

static const t7_draw_map FRIENDS = {
  .start = 0xE477, .pix = 0xE4AA, .row = 0xE47B, .end = 0xE592, .load = 0xE606, .load_len = 65, .load_ret = 0x2D, .add = 0xE432, .inc = 0xD29F, .mask = 0xE593,
  .clear = 0xE6EE, .flip = 0xE7CD, .flipped = 0xE7F3, .flip_tab = 0xE83B, .swap = 0xE812, .swapped = 0xE83A,
  .copy = 0xEA72, .copied = 0xEA9E, .rows = 0xEB20, .dst = 0xEB5E, .delay = 0xD41B,
  .down = 0xE3E9, .main = 0xCDEA, .seeds = 0xD2A6 };
static const t7_draw_map TAMAGO = {
  .start = 0xE4CD, .pix = 0xE500, .row = 0xE4D1, .end = 0xE5E8, .load = 0xE5F1, .load_len = 117, .load_ret = 0x61, .load_cyc = 10,
  .add = 0xE461, .inc = 0xD2E6, .mask = 0xE5E9, .down = 0xE442, .down_src = 0xE419,
  .clear = 0xE7FC, .flip = 0xE8DB, .flipped = 0xE900, .turn = 0xE948, .swap = 0xE91F, .swapped = 0xE947,
  .copy = 0xF062, .copied = 0xF08E, .rows = 0xF0FE, .dst = 0xF13C, .delay = 0xD462,
  .main = 0xCE3C, .seeds = 0xD2ED };

uint8_t g_t7_draw_at[0x4000];   /* which loop starts at $C000 + i; 0: none */
static t7_draw_map M;
enum { AT_START = 1, AT_PIX, AT_ROW, AT_CLEAR, AT_FLIP, AT_SWAP, AT_COPY, AT_DELAY, AT_DOWN, AT_SEEDS, AT_MAIN, AT_DOWN_SRC };

static uint32_t sum(uint32_t h, uint16_t from, uint32_t n)
{
  if (from) for (uint32_t i = 0; i < n; i++) h = (h ^ g_static_rom[from - 0xC000u + i]) * 16777619u;
  return h;
}
static uint32_t checksum(const t7_draw_map *m)
{
  uint32_t h = 2166136261u;
  h = sum(h, m->start, (uint32_t)(m->mask + 8 - m->start));
  h = sum(h, m->load, m->load_len); h = sum(h, m->add, 18); h = sum(h, m->inc, 7);
  h = sum(h, m->clear, 27); h = sum(h, m->flip, 38); h = sum(h, m->flip_tab, 256);
  h = sum(h, m->swap, 41); h = sum(h, m->copy, 44); h = sum(h, m->rows, 62); h = sum(h, m->dst, 62);
  h = sum(h, m->down_src, 14); h = sum(h, m->turn, 43);
  h = sum(h, m->down, 21); h = sum(h, m->seeds, 40);
  return sum(h, m->delay, 4);
}

void t7_draw_check(void)
{
  memset(g_t7_draw_at, 0, sizeof g_t7_draw_at);
  if (!g_static_rom) return;
  if (checksum(&FRIENDS) == T7_DRAW_SUM_FRIENDS) M = FRIENDS;
  else if (checksum(&TAMAGO) == T7_DRAW_SUM_TAMAGO) M = TAMAGO;
  else return;
#define AT(a, k) do { if (a) g_t7_draw_at[(a) - 0xC000u] = (k); } while (0)
  AT(M.main, AT_MAIN); AT(M.start, AT_START); AT(M.pix, AT_PIX); AT(M.row, AT_ROW); AT(M.clear, AT_CLEAR); AT(M.flip, AT_FLIP); AT(M.swap, AT_SWAP);
  AT(M.copy, AT_COPY); AT(M.delay, AT_DELAY); AT(M.down, AT_DOWN); AT(M.down_src, AT_DOWN_SRC);
  for (int i = 0; i < 5; i++) AT(M.seeds + 8 * i, AT_SEEDS);
#undef AT
}

#define Z(a) g_wram[a]
#define ROM(a) g_static_rom[(uint16_t)(a) - 0xC000u]
/* a pointer in page 0, only into the picture buffer's RAM ($0200-$05FF): never page 0, the stack or I/O */
#define PTR(z) ((uint32_t)(Z(z) | Z((z) + 1) << 8))
#define IN_BUF(p) ((p) >= 0x200u && (p) < 0x5F0u)

/* V of A + D = O */
static inline uint32_t vadd(uint32_t a, uint32_t d, uint32_t o) { return (~(a ^ d) & (a ^ o)) & 0x80u; }
/* what a JSR at sp leaves on the stack: the address of its last byte */
static inline void jsr_left(uint32_t sp, uint32_t ret)
{
  g_wram[0x100u | (sp & 0xFFu)] = (uint8_t)(ret >> 8); g_wram[0x100u | ((sp - 1u) & 0xFFu)] = (uint8_t)ret;
}

/* The sprite routine, from the top of a pixel pair (`row` false) or of a row. */
static uint32_t sprite(t7_draw_regs *r, uint32_t room, bool row)
{
  const uint32_t sp = r->s;
  uint32_t cyc = 0, c;
  if (row) goto next_row;

pixel:
  {
    const uint32_t mode = Z(0x80), rx = Z(0x8A), px = Z(0x87), to = PTR(0x32);
    if (room - cyc < 400u || rx > 6u || px > 6u || !IN_BUF(to)) { r->pc = M.pix; return cyc; }
    uint32_t v = Z((0xD0u + Z(0x34)) & 0xFFu);
    c = 9;
    if (mode & 4u) { v ^= 0xFFu; c += 9; }
    else { c += 7; if (mode & 2u) { v ^= 0xFFu; c += 9; } else c += 10; }
    v &= ROM(M.mask + rx);
    c += 18;
    uint32_t x = rx;
    if (!v) {
      c += 7;
      if (!(mode & 2u)) { c += 7; if (mode & 1u) { c += 3; goto drawn; } }
      g_wram[to] &= (uint8_t)~ROM(M.mask + px);
      x = 0; c += 26;
    } else {
      uint32_t n = (6u - rx) >> 1;
      c += 3 + 13 + 17 * n; v >>= 2 * n; x = 0;
      c += 7;
      if (mode & 8u) {
        uint32_t skip = (mode >> 4) & 3u;
        Z(0x8B) = (uint8_t)skip; c += 26;
        if ((v & 3u) == skip) goto drawn;
      }
      n = (6u - px) >> 1;
      c += 13 + 17 * n; v = (v << (2 * n)) & 0xFFu;
      c += 7;
      if (!(mode & 2u)) { g_wram[to] = (uint8_t)((g_wram[to] & ~ROM(M.mask + px)) | v); c += 26; }
    }
  drawn:
    Z(0x86) = (uint8_t)v;
    c += 14;
    if (px + 2u == 8u) {
      jsr_left(sp, (uint32_t)M.pix + 0xA4u);
      c += 6 + 5 + 2 + 6 + 5;
      if (++Z(0x32) == 0) { Z(0x33)++; c += 5; }
      Z(0x87) = 0;
    } else Z(0x87) = (uint8_t)(px + 2u);
    c += 14;
    r->fc = rx + 2u >= 8u; r->fv = 0;
    if (rx + 2u == 8u) { Z(0x34)++; Z(0x8A) = 0; c += 10; } else Z(0x8A) = (uint8_t)(rx + 2u);
    r->a = Z(0x8A); r->x = x;
    c += 7;
    if (--Z(0x89)) { r->nz = Z(0x89); cyc += c + 3; goto pixel; }
    c += 7;
    cyc += c;
    r->nz = --Z(0x88);
    if (!Z(0x88)) { r->pc = M.end; return cyc; }
    uint32_t t = Z(0x79) + Z(0x38); Z(0x6D) = (uint8_t)t;
    t = Z(0x7A) + (t >> 8); Z(0x6E) = (uint8_t)t;
    Z(0x6F) = (uint8_t)(Z(0x7B) + (t >> 8));
    t = Z(0x30) + 0x0Cu; Z(0x32) = (uint8_t)t;
    uint32_t h = Z(0x31), o = h + (t >> 8);
    Z(0x33) = (uint8_t)o;
    r->a = o & 0xFFu; r->nz = r->a; r->fc = o >> 8; r->fv = vadd(h, 0, o);
    cyc += 48;
  }

next_row:
  {
    const uint32_t width = (Z(0x8C) + 3u) & 0xFFu, left = width >> 2, parts = left ? (left + 7u) >> 3 : 1u;
    const uint32_t from = PTR(0x6D);
    if ((M.load_cyc && (Z(0x80) & 0x80u)) || left > 48u || !left || from < 0x4000u || from > 0xFF00u || room - cyc < 120u + 260u * parts) { r->pc = M.row; return cyc; }
    Z(0x79) = Z(0x6D); Z(0x7A) = Z(0x6E); Z(0x7B) = Z(0x6F);
    cyc += 18 + 6 + 5 + 14;
    jsr_left(sp, (uint32_t)M.row + 14u);
    uint32_t rest = left, n = 0, x = 0, o = 0, d = 0;
    for (uint32_t k = 0; k < parts; k++) {
      n = rest >= 8u ? 8u : rest;
      cyc += rest >= 8u ? 9 : 7;
      cyc += 3 + 11 + 2 + 18 * n + 3 + 6 + 30 + 5 + 9 + M.load_cyc;
      const uint32_t p = PTR(0x6D);
      x = k * 8u;
      for (uint32_t i = 0; i < n; i++, x++) Z(0xD0u + x) = t7_read_page[(p + i) >> 8][(p + i) & 0xFFu];
      jsr_left(sp - 2u, (uint32_t)M.load + M.load_ret);
      uint32_t t = Z(0x6D) + n; Z(0x6D) = (uint8_t)t;
      t = Z(0x6E) + (t >> 8); Z(0x6E) = (uint8_t)t;
      d = Z(0x6F); o = d + (t >> 8); Z(0x6F) = (uint8_t)o;
      if (rest > 8u) { rest -= 8u; cyc += 8; }         /* another part */
      else if (rest < 8u) cyc += 2;                    /* the BCC */
    }
    /* V: from the last SBC #8, of a value under $80 */
    r->fv = 0;
    Z(0x89) = Z(0x83); Z(0x87) = (uint8_t)((Z(0x81) & 3u) << 1);
    Z(0x8A) = Z(0x85);
    Z(0x34) = 0; Z(0x30) = Z(0x32); Z(0x31) = Z(0x33);
    cyc += 8 + 2 + 5 + 6 + 6 + 10 + 6 + 6;
    r->a = Z(0x85); r->nz = r->a; r->x = x; r->y = n; r->fc = 0;
    goto pixel;
  }
}

/* Over the whole picture buffer ($0400-$057F): clear it, mirror its bytes, swap two of its columns. */
static uint32_t clear(t7_draw_regs *r, uint32_t room)
{
  uint32_t cyc = 0;
  const uint8_t v = Z(0x86);
  while (room - cyc >= 40u && r->x == 0) {
    uint32_t p = PTR(0x34);
    if (p < 0x200u || p >= 0x57Fu) break;              /* its last byte, and the RTS, are the interpreter's */
    g_wram[p] = v; p++;
    cyc += 16 + ((p & 0xFFu) ? 0 : 5) + 7;
    Z(0x34) = (uint8_t)p; Z(0x35) = (uint8_t)(p >> 8);
    if ((p >> 8) < 5u) { r->a = p >> 8; r->nz = (r->a - 5u) & 0xFFu; }
    else { cyc += 9; r->a = p & 0xFFu; r->nz = (r->a - 0x7Fu) & 0xFFu;
      if (r->a == 0x7Fu) { cyc += 2; r->fc = 1; continue; } }
    r->fc = 0;
  }
  r->pc = M.clear;
  return cyc;
}

static uint32_t flip(t7_draw_regs *r, uint32_t room)
{
  uint32_t cyc = 0;
  r->pc = M.flip;
  while (room - cyc >= 60u) {
    uint32_t p = PTR(0x34);
    if (!IN_BUF(p)) break;
    uint32_t x = g_wram[p];
    g_wram[p] = ROM(M.flip_tab + x);
    r->x = x; r->y = 0;
    cyc += 26;
    if ((p >> 8) >= 5u) {
      cyc += 7;
      if ((p & 0xFFu) >= 0x7Fu) { r->a = p & 0xFFu; r->nz = r->a - 0x7Fu; r->fc = 1; r->pc = M.flipped; break; }
    }
    uint32_t h = p >> 8;
    p++;
    Z(0x34) = (uint8_t)p; Z(0x35) = (uint8_t)(p >> 8);
    r->a = p >> 8; r->nz = r->a; r->fc = 0; r->fv = vadd(h, 0, r->a);
    cyc += 21;
  }
  return cyc;
}

/* The Tama-Go's: each byte goes through a routine that takes its four pixels out at one end and in at the other. */
static uint32_t flip_turn(t7_draw_regs *r, uint32_t room)
{
  uint32_t cyc = 0;
  r->pc = M.flip;
  while (room - cyc >= 270u) {
    const uint32_t p = PTR(0x34);
    if (!IN_BUF(p)) break;
    const uint32_t v = g_wram[p], t = (v & 3u) << 6 | (v & 0x0Cu) << 2 | (v & 0x30u) >> 2 | v >> 6;
    jsr_left(r->s, (uint32_t)M.flip + 6u);
    Z(0x48) = r->fc ? 1 : 0; Z(0x49) = (uint8_t)t; Z(0x4A) = 0;
    g_wram[p] = (uint8_t)t;
    r->x = (v >> 7) | ((v >> 6) & 1u) << 1; r->y = 0;
    cyc += 232;
    if ((p >> 8) >= 5u) {
      cyc += 7;
      if ((p & 0xFFu) >= 0x7Fu) { r->a = p & 0xFFu; r->nz = r->a - 0x7Fu; r->fc = 1; r->pc = M.flipped; break; }
    }
    const uint32_t h = p >> 8, o = p + 1u;
    Z(0x34) = (uint8_t)o; Z(0x35) = (uint8_t)(o >> 8);
    r->a = o >> 8; r->nz = r->a; r->fc = 0; r->fv = vadd(h, 0, r->a);
    cyc += 21;
  }
  return cyc;
}

static uint32_t swap(t7_draw_regs *r, uint32_t room)
{
  uint32_t cyc = 0;
  r->pc = M.swap;
  while (room - cyc >= 70u) {
    const uint32_t p = PTR(0x34), i = Z(0x4A), j = Z(0x4B);
    if (!IN_BUF(p) || !IN_BUF(p + i) || !IN_BUF(p + j)) break;
    const uint8_t v = g_wram[p + i];
    Z(0x49) = v; g_wram[p + i] = g_wram[p + j]; g_wram[p + j] = v;
    r->y = j; r->a = v;
    cyc += 47;
    r->nz = --Z(0x48);
    if (!Z(0x48)) { r->pc = M.swapped; break; }
    const uint32_t o = p + 0x0Cu;
    Z(0x34) = (uint8_t)o; Z(0x35) = (uint8_t)(o >> 8);
    r->a = o >> 8; r->nz = r->a; r->fc = 0; r->fv = 0;
    cyc += 21;
  }
  return cyc;
}

/* The finished picture to the screen's RAM, a row at a time. */
static uint32_t copy(t7_draw_regs *r, uint32_t room)
{
  uint32_t cyc = 0;
  r->pc = M.copy;
  while (room - cyc >= 260u) {
    const uint32_t row = Z(0x48);
    if (row >= 31u) break;
    const uint32_t hi = ROM(M.rows + 2u * row), lo = ROM(M.rows + 2u * row + 1u);
    const uint32_t dh = ROM(M.dst + 2u * row), dl = ROM(M.dst + 2u * row + 1u);
    const uint32_t from = hi << 8 | lo, to = dh << 8 | dl;
    if (!IN_BUF(from) || to < 0x1000u || to >= 0x2FF0u) break;
    Z(0x35) = (uint8_t)hi; Z(0x33) = (uint8_t)dh; Z(0x34) = (uint8_t)lo; Z(0x32) = (uint8_t)dl;
    for (uint32_t i = 0; i < 12u; i++) g_dram[(to + i) & 0x1FFu] = g_wram[from + i];
    cyc += 39 + 12 * 17 + 12;
    Z(0x48) = (uint8_t)(row + 1u);
    r->a = row + 1u; r->y = 12; r->fc = row + 1u >= 0x1Fu; r->nz = (row + 1u - 0x1Fu) & 0xFFu;
    if (r->fc) { r->pc = M.copied; break; }
  }
  return cyc;
}

/* LDX #n, INX, BNE: a pause. */
static uint32_t pause_loop(t7_draw_regs *r, uint32_t room)
{
  uint32_t n = 256u - r->x, fit = room / 4u;
  if (n > fit) n = fit;
  if (!n) { r->pc = M.delay; return 0; }
  r->x = (r->x + n) & 0xFFu; r->nz = r->x;
  r->pc = r->x ? M.delay : (uint32_t)M.delay + 3u;
  return n * 4u;
}

static uint32_t down(t7_draw_regs *r, uint32_t room)
{
  uint32_t cyc = 0;
  while (r->x && room - cyc >= 27u) {
    const uint32_t t = Z(0x32) + 0x0Cu, h = Z(0x33), o = h + (t >> 8);
    Z(0x32) = (uint8_t)t; Z(0x33) = (uint8_t)o;
    r->a = o & 0xFFu; r->fc = o >> 8; r->fv = vadd(h, 0, o);
    r->nz = --r->x;
    cyc += 27;
  }
  return cyc;
}

static uint32_t down_src(t7_draw_regs *r, uint32_t room)
{
  uint32_t cyc = 0;
  while (r->x && room - cyc >= 50u) {
    jsr_left(r->s, (uint32_t)M.down_src + 9u);
    uint32_t t = Z(0x6D) + Z(0x38); Z(0x6D) = (uint8_t)t;
    t = Z(0x6E) + (t >> 8); Z(0x6E) = (uint8_t)t;
    const uint32_t d = Z(0x6F), o = d + (t >> 8);
    Z(0x6F) = (uint8_t)o;
    r->a = o & 0xFFu; r->fc = o >> 8; r->fv = vadd(d, 0, o);
    r->nz = --r->x;
    cyc += 50;
  }
  return cyc;
}

/* LDA zp, CLC, ADC #k, STA zp, RTS */
static uint32_t seed(t7_draw_regs *r, uint32_t room)
{
  if (room < 16u) return 0;
  const uint32_t z = ROM(r->pc + 1u), k = ROM(r->pc + 4u), v = Z(z), o = v + k;
  Z(z) = (uint8_t)o;
  r->a = o & 0xFFu; r->nz = r->a; r->fc = o >> 8; r->fv = vadd(v, k, o);
  const uint32_t lo = g_wram[0x100u | ((r->s + 1u) & 0xFFu)], hi = g_wram[0x100u | ((r->s + 2u) & 0xFFu)];
  r->s = (r->s + 2u) & 0xFFu;
  r->pc = ((lo | hi << 8) + 1u) & 0xFFFFu;
  return 16;
}

/* The main loop with nothing to do. About a minute after the last button, a toy that wants nothing puts itself to
 * sleep at the end of every pass (7 to $3001: the chip stops until a button or the clock). The core doesn't stop
 * there, on purpose, so the pet stays on screen; but the loop then runs flat out, thousands of passes a second that
 * change nothing, and a catch-up spent nearly all its time in them (~100x real time instead of thousands).
 *
 * So: when a pass begins in exactly the state the one before it began in (all the RAM, screen, chip registers and CPU
 * registers), with no interrupt in between, the ones after it will be the same too until something happens, and as
 * many as fit are passed over at once. Only the five random bytes differ, each going up by the same amount every
 * pass; they get what those passes would have added. */
uint8_t g_t7_main_seen;
static struct { uint8_t ram[T7_WRAM_SIZE], dram[T7_DRAM_SIZE], reg[T7_CPUREG_SIZE], bank; uint32_t cyc; t7_draw_regs r; } s_main;

static uint32_t main_loop(t7_draw_regs *r, uint32_t room, uint32_t cyc)
{
  const uint32_t z = g_t7_idle_zp;
  uint8_t seeds[5], add[5];
  if (!g_t7_idle_ok || g_irq_pending_any) return 0;
  for (int i = 0; i < 5; i++) { seeds[i] = Z(z + i); add[i] = (uint8_t)(seeds[i] - s_main.ram[z + i]); }
  if (g_t7_main_seen && s_main.bank == g_rom_bank_id && r->x == s_main.r.x && r->y == s_main.r.y && r->a == s_main.r.a
      && r->s == s_main.r.s && r->nz == s_main.r.nz && r->fc == s_main.r.fc && !r->fv == !s_main.r.fv
      && !memcmp(g_cpureg, s_main.reg, sizeof s_main.reg) && !memcmp(g_dram, s_main.dram, sizeof s_main.dram)
      && !memcmp(g_wram, s_main.ram, z) && !memcmp(g_wram + z + 5, s_main.ram + z + 5, sizeof s_main.ram - z - 5)) {
    const uint32_t pass = cyc - s_main.cyc;
    uint32_t n = pass ? room / pass : 0;
    /* V is left by the last ADC of the pass, which can be the fifth random byte's. When that would leave another V
     * than now, the last pass is lived after all. */
    const uint32_t k = g_t7_idle_k[4], o = (uint8_t)(seeds[4] + n * add[4]);
    if (n && !vadd((o - k) & 0xFFu, k, o) != !r->fv) n--;
    for (int i = 0; i < 5; i++) Z(z + i) = (uint8_t)(seeds[i] + n * add[i]);
    g_t7_main_seen = 0;                                 /* what's left of the run is under a pass */
    return n * pass;
  }
  memcpy(s_main.ram, g_wram, sizeof s_main.ram); memcpy(s_main.dram, g_dram, sizeof s_main.dram);
  memcpy(s_main.reg, g_cpureg, sizeof s_main.reg);
  s_main.bank = g_rom_bank_id; s_main.cyc = cyc; s_main.r = *r;
  g_t7_main_seen = 1;
  return 0;
}

uint32_t t7_draw_run(t7_draw_regs *r, uint32_t room, uint32_t cyc, bool quiet)
{
  switch (g_t7_draw_at[r->pc - 0xC000u]) {
  case AT_START:                                       /* LDA $84, STA $88: the rows to draw */
    if (room < 6u) return 0;
    Z(0x88) = Z(0x84); r->a = Z(0x84); r->nz = r->a;
    return 6u + sprite(r, room - 6u, true);
  case AT_PIX:   return sprite(r, room, false);
  case AT_ROW:   return sprite(r, room, true);
  case AT_CLEAR: return clear(r, room);
  case AT_FLIP:  return M.turn ? flip_turn(r, room) : flip(r, room);
  case AT_SWAP:  return swap(r, room);
  case AT_COPY:  return copy(r, room);
  case AT_DELAY: return pause_loop(r, room);
  case AT_DOWN:  return down(r, room);
  case AT_DOWN_SRC: return down_src(r, room);
  case AT_SEEDS: return seed(r, room);
  case AT_MAIN:  return quiet ? main_loop(r, room, cyc) : 0;
  default:       return 0;
  }
}
#else
void t7_draw_check(void) {}
#endif
