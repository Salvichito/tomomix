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

Changed from upstream: fixes in `colour.c` (marked "Tomomix"). First, the panel's visible
128x128 starts at column 2, row 1 of the LCD controller's memory (the firmware draws to x 2-129,
y 1-128), so the picture is now placed from there; before, it left black bars along the left and
top. Second, loading a saved state copied the
whole ~700 KB machine state into a temporary on the stack, twice (`co_state_load` and `get_one`).
Tomomix loads saves on Swift background threads, whose stacks are 512 KB, so opening an m!x with a
save crashed the app. The magic check now reads only the magic number, and the copy in `get_one`
uses a static buffer (the core is global and used by one thread at a time). Third, in `colour.h`, the clock (`CO_FCLK`) is 30 MHz instead of the iD L's
18.432 MHz: at 30 MHz the m!x's note periods are exactly the tempered scale's, and its call
tune is the same as the Pix's. Fourth, the interrupt check that runs after every instruction (`l27_irq_check`) first checks
in one step whether anything is requesting an interrupt; same result, but the m!x now runs about
twice as fast on the phone. Fifth, `co_owed()` reports the time away not yet replayed, so the
app finishes the replay before play starts. Sixth, port P3 bit 3 (the factory test pad) reads
high, as on the board; read low, each C press moved the clock ahead. Seventh, each second of
time away that the core replays also moves the RTC on, because the m!x shows the RTC's time;
before, it resumed at the time it was saved. Eighth, while the toy is awake those seconds come at
most 100 a second (`owed_ready`); all at once, they filled the game's queue during a call's tune
and the firmware stopped for good. Ninth, `co_tone_hz()` reports the note sounding now, for call
alerts (call_melody.h). Tenth, `co_set_clock()` sets the clock chip (Set clock). The other upstream
files are unchanged, so later upstream fixes can be copied in as they are.

Sound (Dec 2026): colour.c makes the samples at the phone's own rate and at exact times
(`co_audio_rate`, `co_audio_take`), and smooths the edges of the piezo's square wave (PolyBLEP,
`snd_edge`); before, plain 44100 Hz samples added a faint rough sound under the melodies.

Fill Hearts, Gotchi Points and Your Name (Dec 2026): ios_mix_compat.c finds the pet's data in
the firmware by its own code and writes it as the game does; colour.c isn't changed for this.

Connecting (Dec 2026): colour.c (marked "Tomomix") can hand its infrared port's bytes to the app
and take another phone's, with their time within the frame, besides upstream's two consoles in one
process.
