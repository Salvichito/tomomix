/* Epson S1C33 (C33 STD / PE) CPU interpreter, written for this core (GPLv3). */
#ifndef TAMA_S1C33_H
#define TAMA_S1C33_H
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

#define S33_N 0x01
#define S33_Z 0x02
#define S33_V 0x04
#define S33_C 0x08
#define S33_IE 0x10

typedef struct s33 {
  uint32_t r[16];
  uint32_t pc, psr, sp, alr, ahr, ttbr;
  int halted;     /* after slp/halt, until an interrupt */
  uint64_t cycles;
  HOST8(1, void *user;)
  HOST8(1, uint8_t (*rd8)(void *u, uint32_t a);)
  HOST8(1, uint16_t (*rd16)(void *u, uint32_t a);)
  HOST8(1, uint32_t (*rd32)(void *u, uint32_t a);)
  HOST8(1, void (*wr8)(void *u, uint32_t a, uint8_t v);)
  HOST8(1, void (*wr16)(void *u, uint32_t a, uint16_t v);)
  HOST8(1, void (*wr32)(void *u, uint32_t a, uint32_t v);)
  /* step division state */
  uint32_t div_steps;
  int64_t div_q, div_r;
  uint32_t last_bad; /* last undefined opcode, for debugging */
} s33_t;

void s33_reset(s33_t *c, uint32_t ttbr);
/* Executes one instruction (with its ext prefixes and delay slot). Returns cycles. */
int s33_step(s33_t *c);
/* Raises a maskable interrupt: vector number (0x40/4 + n style index into the
 * trap table, i.e. byte offset / 4) at priority `level`. Returns 1 if taken. */
int s33_interrupt(s33_t *c, unsigned vector, unsigned level);
void s33_trap(s33_t *c, unsigned vector);

#endif
