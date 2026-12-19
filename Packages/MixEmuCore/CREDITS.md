# Credits

The emulator core in `Sources/CMixEmu/` (`colour.c`, `colour.h`, `s1c33.c`, `s1c33.h`, `pn512.c`,
`pn512.h`) comes from **tamagotchi-libretro** by **TryTheSauceBoss** and the tamagotchi-libretro
authors, vendored unchanged from
[TryTheSauceBoss/tamagotchi-libretro](https://github.com/TryTheSauceBoss/tamagotchi-libretro)'s
`src/` (commit 7a67191), under that repository's license, GNU GPL-3.0 (see `LICENSE`). Its Epson
S1C33 CPU and the board models were written for that core from Epson's public core manuals and by
tracing the firmware. Tomomix uses it for the Tamagotchi m!x (its S1C33L27 board model).

Thank you to TryTheSauceBoss for working out the m!x and sharing it as free software.

No firmware is part of this repository: the user imports their own 8 MB m!x flash dump
(`mx29lv640et.u4`).

Not vendored: the libretro frontend (`src/core.c`) and the other models' backends.

Added for this port (not upstream source): `ios_mix_compat.c`, `include/ios_mix.h`.

Changed from upstream: two fixes in `colour.c` (marked "Tomomix"). First, the panel's visible
128x128 starts at column 2, row 1 of the LCD controller's memory (the firmware draws to x 2-129,
y 1-128), so the picture is now placed from there; before, it left black bars along the left and
top. Second, loading a saved state copied the
whole ~700 KB machine state into a temporary on the stack, twice (`co_state_load` and `get_one`).
Tomomix loads saves on Swift background threads, whose stacks are 512 KB, so opening an m!x with a
save crashed the app. The magic check now reads only the magic number, and the copy in `get_one`
uses a static buffer (the core is global and used by one thread at a time). The other upstream
files are unchanged, so later upstream fixes can be copied in as they are.
