/* SunPlus / GeneralPlus u'nSP (ISA 2.0) interpreter.
 *
 * Converted to C for tamagotchi-libretro from MAME's u'nSP core
 * (src/devices/cpu/unsp, license GPL-2.0-or-later; copyright Segher
 * Boessenkool, Ryan Holtz, David Haywood).  Used here under GPLv3. */
#ifndef TAMA_UNSP_H
#define TAMA_UNSP_H
#include <stdint.h>

/* Tomomix: saves hold this struct as it lies in memory. 32-bit Android gives
 * each of its n host-sized members (pointers) the 8 bytes it has on a 64-bit
 * phone, so a save opens on either. Everywhere else this changes nothing. */
#if defined(__ANDROID__) && !defined(__LP64__)
#define HOST8_CAT(a, b) a##b
#define HOST8_PAD(line) HOST8_CAT(host8_pad_, line)
#define HOST8(n, ...) union { __VA_ARGS__ uint64_t HOST8_PAD(__LINE__)[n]; };
#else
#define HOST8(n, ...) __VA_ARGS__
#endif

enum { UNSP_FIQ_LINE = 0, UNSP_IRQ0_LINE, UNSP_IRQ1_LINE, UNSP_IRQ2_LINE, UNSP_IRQ3_LINE,
       UNSP_IRQ4_LINE, UNSP_IRQ5_LINE, UNSP_IRQ6_LINE, UNSP_IRQ7_LINE };

typedef struct unsp {
  uint32_t m_r[16];
  uint32_t m_secbank[4];
  uint32_t m_enable_irq, m_enable_fiq, m_fir_move, m_fiq, m_irq, m_sirq;
  uint32_t m_sb, m_aq, m_fra, m_bnk, m_ine, m_pri;
  uint32_t m_divq_bit, m_divq_dividend, m_divq_divisor, m_divq_a;
  int m_icount;
  int iso, numregs;
  uint32_t bad_op;
  uint16_t vectorbase;
  /* optional: supplies the vector at vectorbase + n (n = 5..15) instead of a memory read */
  HOST8(1, uint16_t (*vec)(void *user, unsigned n);)
  uint64_t cycles;
  /* memory: 16-bit words, 22-bit word address (not saved) */
  HOST8(1, void *user;)
  HOST8(1, uint16_t (*rd)(void *user, uint32_t addr);)
  HOST8(1, void (*wr)(void *user, uint32_t addr, uint16_t v);)
  HOST8(1, uint16_t (*irq_vector)(void *user, int line);) /* optional: returns vector offset */
  HOST8(1, void (*trace)(void *user, uint32_t pc);) /* optional, called before each instruction */
} unsp_t;
#if defined(__ANDROID__) && !defined(__LP64__)
_Static_assert(sizeof(unsp_t) == 224, "32-bit Android: unsp_t must be laid out as on 64-bit (HOST8)");
#endif

void unsp_reset(unsp_t *c);
void unsp_set_irq(unsp_t *c, int line, int state);
/* run until icount cycles are spent; returns cycles used */
int unsp_run(unsp_t *c, int cycles);
uint32_t unsp_pc(const unsp_t *c);
/* instruction cycles run per 100 clock cycles, for every core (default 100) */
void unsp_set_speed(int percent);
/* Tomomix: memory the CPU reaches without rd/wr; set before unsp_run */
void unsp_set_memory(uint16_t *ram, uint32_t ram_words, const uint8_t *flash, uint32_t flash_base, uint32_t flash_words);
void unsp_set_loop_boost(int factor); /* Tomomix */
#endif
