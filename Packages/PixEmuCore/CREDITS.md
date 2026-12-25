# Tamagotchi Pix

The ARM interpreter and Sonix SNC7320 board, graphics, audio, camera and snapshot
code come from [maragotchi/tamacube](https://github.com/maragotchi/tamacube/tree/2dca16f022318be0e059b04836bfd6ee5e9f7d5c/tools/pix/pc_core)
under GPLv3. See the upstream [credits](https://github.com/maragotchi/tamacube/blob/2dca16f022318be0e059b04836bfd6ee5e9f7d5c/NOTICE.md).
The interpreter is included as arm_core.inc by pix_cpu.c. The snapshot writer
clears host pointers and the renderer has a Pix-specific symbol to avoid a name collision. Tomomix supplies its own mobile host, audio, input,
import and persistence bridges. No firmware or download catalogue is bundled.

Sound (Dec 2026): pix_audio.c plays the speaker pin as an even square at the
note's pitch, its level set by the firmware's pulse width, instead of the narrow
pulse itself (which sounded thin and nasal, and much quieter than the other devices).

The samples are made at the phone's own rate (`snd_set_rate`), and notes always keep their
pitch: before, ios_pix.c slowed them a little whenever few samples were waiting.

Speed and call alerts (Dec 2026): ios_pix.c can run the clock chip faster than the
toy (Settings > Speed) and hears the call tune (call_melody.h).

Set clock (Dec 2026): ios_pix.c sets the clock chip and the game's own copies of the
time, as the toy's own clock menu does.

Fill Hearts, Gotchi Points and Your Name (Dec 2026): ios_pix.c writes the pet's data
between frames, waiting while the toy's screen is off and its memory empty.

Connecting (Dec 2026): ios_pix.c notices a code on the toy's screen and hands it to the
app; the other phone's toy sees it through its camera.

Layers (Dec 2026): pix_ppu.c (marked "Tomomix") draws the bitmap in front of sprites of a lower
layer. Without it, a Tama Code came up covered by a white screen right after the photo.

No black screen (Dec 2026): ios_pix.c keeps the last picture while the toy switches off and is
woken, and hurries through it with its clock standing still.
