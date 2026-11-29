# J2MECore

Plays an old-phone Java game (`.jar`, CLDC 1.0 / MIDP 2.0) that the player
supplies: a small Java virtual machine written in C, plus just enough of the
phone platform. Shared by the iOS and Android apps like the other cores.
Not wired into either app yet.

| Piece | Where |
|---|---|
| Interpreter, class loader, heap (mark & sweep), green threads | `Sources/CJ2ME/vm.c` |
| Native methods (java.lang, Calendar, MIDlet, Display, Canvas, RecordStore) | `natives.c` |
| Drawing (shapes, images with flips/rotations, clip, text) | `gfx.c` |
| MIDI player + square-wave synth | `midi.c` |
| PNG, zip/jar | `png.c`, `zip.c` |
| Java side of the platform: own minimal java.lang/util/io + MIDP classes | `JavaLib/src` → compiled and embedded as `boot_data.c` by `Tools/build_boot.sh` |
| Text | Nunito (SIL OFL) pre-rendered at the 3 phone sizes: `Tools/make_font.py` → `font_data.c` |
| Public API | `Sources/CJ2ME/include/j2me.h` |

Headless check (macOS): `Tools/build_check.sh`, then
`Tools/j2mecheck game.jar <seconds> <outdir> "2:fire,5:soft1,…"` dumps frames.

## Tamagotchi Monster (Namco/Bandai 2008, 240×320)

Checked headless 2026-11-29: language menu → sound prompt → Bandai logo →
title → loading → the virtual device; the egg hatches into the baby; the
in-game Menu and Help screens work. 40 s of game time ≈ 0.3 s of Mac CPU.

- **Controls**, from the game's own Help screen: change selection = `1` (or
  arrows), confirm = `2` (or centre), cancel = `3` (or left soft key), `*`
  sound, `#` vibration. So the app's A/B/C map straight to keys 1/2/3.
- **The device's inner screen** is at x 60–182, y 91–214 of the 240×320
  frame (≈123×124): a square crop works for the pet view. Menus, help and
  the title screen use the full frame.
- The first start shows a language menu and a "Sound ON/OFF" prompt
  (answered with the left soft key / FIRE).

Not checked yet: what the menu icons look like when chosen (no icon was seen
lighting up in the pink bars headless), saving across restarts (the record
store is kept, but not yet re-loaded in a test), sound (never listened to),
long play.
