# Tamagotchi Smart

The board, CPU, graphics and sound sources in `Sources/CSmartEmu` are from
[TryTheSauceBoss/tamagotchi-libretro](https://github.com/TryTheSauceBoss/tamagotchi-libretro/tree/7a671916f75a1a53a15cecf4a206d863b8da0545/src)
at revision 7a67191, GPLv3. Thanks to TryTheSauceBoss and the other contributors.

- smart.c/h — GeneralPlus GPL951 board by the tamagotchi-libretro authors.
- unsp.c/h — MAME u'nSP CPU by Segher Boessenkool, Ryan Holtz and David Haywood (GPL-2.0-or-later, used under GPLv3).
- gpl_ppu.c/h and gpl_spu.c/h — MAME graphics and sound by David Haywood and Ryan Holtz (BSD-3-Clause, see BSD-3-Clause.txt).

Tomomix adds ios_smart_compat.c, include/ios_smart.h and the marked changes
in smart.c to isolate sessions, persist the LCD and clock across pauses and
show PPU lines 1-128 (line 0 is blank, a black line along the top),
and a marked loop speed-up in unsp.c (a long busy-wait runs at the speed of
the toy's code cache, so menu fades don't stall).
Catch-up (Dec 2026): smart.c lets the clock chip run faster than the CPU
(sm_set_rtc_mult) so time away is replayed on reopening.
Screen refresh (Dec 2026): smart.c refreshes the screen (and raises its
interrupt) 34.4 times a second instead of 60, while the app still runs it in
1/60 s steps. Timed on a real Smart: idle poses, eating and a Tama Work
delivery round all took ~1.7x as long as at 60 Hz.
The upstream libretro frontend and firmware are not included.

Sound level (Dec 2026): ios_smart_compat.c removes the SPU output's DC offset
and raises it 36 dB (the MAME mix leaves it about 40 dB under the other devices).
