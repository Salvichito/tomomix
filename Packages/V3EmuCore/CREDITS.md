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
