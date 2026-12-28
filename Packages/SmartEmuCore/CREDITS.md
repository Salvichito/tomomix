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

Motion sensor and microphone (Dec 2026): smart.c models the toy's I2C
accelerometer (an ST LIS3DH-style chip at 0x18 behind 0x78C0-0x78C3, its
32-sample queue filled at the chip's own rate from sm_set_motion, its INT1 pin
on interrupt 2, which the shake games wait for) and lets the
microphone hear noise as loud as sm_set_mic says when not linked. Worked out by
tracing the Raw EN firmware; marked "Tomomix" in smart.c.

Touch (Dec 2026): smart.c senses a touch half as strongly (CTS_TOUCH 10, was
20), so the firmware's smoothing no longer stretches a tap into a hold.

Speed and call alerts (Dec 2026): gpl_spu.c counts how often one sample starts
(`spu_watch`, marked "Tomomix"), so ios_smart_compat.c hears the pet's call sound.
Speed runs the clock chip faster, and beyond 15x the whole toy.

Set clock (Dec 2026): `sm_set_clock` in smart.c sets the clock chip and the date the
game keeps in RAM, as the toy's own clock menu does.

Faster catch-up (Dec 2026), about 4x with the same results: unsp.c reads RAM and
flash directly and runs the common instructions in its own loop, smart.c looks at
the chips only when something is due and draws no pictures nobody sees, and
gpl_spu.c steps silent channels many ticks at a time.

Fill Hearts, Gotchi Points and Your Name (Dec 2026): `sm_poke` in smart.c writes one
word of memory between frames; ios_smart_compat.c uses it on the pet's data.

Connecting (Dec 2026): smart.c (marked "Tomomix") can hand the tones its speaker plays to
the app and let its microphone hear another phone's, besides upstream's two consoles in one
process.

TamaSma Cards (Dec 2026): smart.c models the card slot (a flash chip on SPI0, detect, supply
and select on port C), worked out by tracing the Raw EN firmware with keroism's MAME
card device (BSD-3-Clause) as a reference; no code was copied. No card content is included.

No black screen (Dec 2026): when the toy fades out and starts over by itself, ios_smart_compat.c
keeps the last picture and hurries through it; `sm_hold_rtc` in smart.c holds the clock chip meanwhile.

Photo album (Dec 2026): the Camera app reads its photo back from the LCD (`lcd_out` in smart.c)
and the album shows it as a plain picture (`photo` in gpl_ppu.c); worked out from the Raw EN firmware.
