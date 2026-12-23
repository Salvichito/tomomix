# Credits

The emulator core in `Sources/CV3Emu/` (`v3cpu.c`, `v3ops.inc`, `v3lcd.inc`, `include/v3cpu.h`) is
**V3Emu** by **mameise**, vendored from
[mameise/Paramix-Studio](https://github.com/mameise/Paramix-Studio)'s `v3/src/core/` (commit b114ca4),
under that repository's license, GNU GPL-3.0-or-later (see `LICENSE`). It emulates the Tamagotchi
Connection V3 (Sunplus SPLB32, a 6502, with the HT24LC08 EEPROM) and is itself ported from
BrickEmuPy by azya52 (CC0).

No firmware is part of this repository: the user imports their own 512 KB dump.

Not vendored: `v3/src/app` (the Paradise program), `v3/host`, `v3/gen`, `v3/test`. The clock and
points addresses in `ios_v3_compat.c` come from comments in upstream's `v3/src/app/main.c`.

Added for this port (not upstream source): `ios_v3_compat.c`, `include/ios_v3.h`.

Changed from upstream (marked `iOS port:` in the source): `v3cpu.c` inlines the step into
`v3_run` and memory reads into each instruction, with the register and interrupt paths kept out of
line, for speed (2026-11-28). The emulation is unchanged: runs end byte-identical to upstream's.

Tomomix changes (2026-12-19): Uratama v16.0 support in the shared core and
bridge. LCD segments, clock offsets and EEPROM pins were measured with a
locally supplied dump. Uratama uses a separate 2 KB EEPROM and URS1 state.
Connection V3 retains the 1 KB EEPROM and 3VS1 layout. Infrared and
owner name edits are Connection V3 only (the Uratama has no owner name). To run the optional local test,
set URATAMA_ROM to the dump path when running swift test in this package.

Taken over from upstream 1.7.8 (2026-12-21): interrupts end decimal mode on entry
(`V3_IRQ_CLD`, `irq_enter`/`nmi_enter` in `v3cpu.c`), always on here. Without it an interrupt
taken in the middle of a decimal sum could start the wrong melody.

The addresses in `ios_v3_fill_hearts()` ("Fill Hearts") come from upstream's automatic care.
