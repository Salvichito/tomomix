# Credits and core changes

The emulator core in `Sources/CT7Emu/` (`t7.c`, `t7_cpu.c`, `t7_memory.c`, `t7_eeprom.c`,
`t7_sound.c`, `t7_run.inc`, and the headers `t7.h`, `t7_internal.h`, `t7_eeprom.h`,
`t7_sound.h`, `pebble_compat.h` in `Sources/CT7Emu/include/`) is **T7Emu** by
**mameise**, vendored unmodified from
[mameise/Paramix-Studio](https://github.com/mameise/Paramix-Studio)'s `t7/src/core/`,
under that repository's license, GNU GPL-3.0-or-later (see `LICENSE`). T7Emu's own
header comments identify it as a C port of **[tamago](https://github.com/asterick/tamago)**
by **asterick** (a JavaScript Tama-Go/Tamagotchi Friends emulator, BSD-licensed per that
repo's `package.json`); T7Emu's copyright and license are the applicable ones for the
code vendored here, since nothing from the JS original was copied directly.

Not vendored, and not needed by this port:

- `t7_jit.c`/`t7_jit.h` — a Thumb-2 JIT translator specific to the Paradise's own ARM
  Cortex-M3 (not portable, and unnecessary on an iPhone's CPU for a 4 MHz 6502-class
  core). `t7.c`'s plain interpreter path (`t7_cpu_step`, used when `T7_FASTRUN` is
  undefined) is what this port uses; `t7_run.inc` is vendored only because `t7_cpu.c`
  textually includes it, but its entire contents are themselves behind
  `#ifdef T7_FASTRUN`, which this port never defines, so none of it is actually compiled.
- `figure_data.c` and the `t7/src/app` Paradise host layer — figure-accessory ROM blobs
  and Paradise-hardware-specific code (screen/menu/UART), out of scope for this port.
  `t7_memory.c` declares two externs for figure-ROM access
  (`figure_rom_ptr`/`figure_rom_length`); this port stubs both to report "no figure
  plugged in" (see `ios_t7_compat.c`) rather than vendoring that file.

As required by the license, every change made to the vendored core files for this port
is listed here and marked with an `// iOS port:` comment at the change site:

- `t7_cpu.c`: added `t7_cpu_set_p()`, which restores the CPU flags from a status byte.
  Upstream keeps the live flags in file-private variables and never writes them to
  `g_cpu.p` except at reset, so a saved-and-restored state came back with interrupts
  masked and the game frozen. `ios_t7_save_state`/`ios_t7_load_state` use it.
- `t7.c`: added `t7_get_timer_acc()`/`t7_set_timer_acc()` (in the `T7_VIDEO_CYCLES`
  branch), exposing the video and 2 Hz timer accumulators, which are emulated state but
  not part of `t7_serialize_state`. `ios_t7_save_state` stores them in a small trailer
  after the core's own bytes so a resume in a fresh process keeps exact timing.

- `t7_sound.c` / `t7_sound.h`: added `t7_snd_speed()` (2026-11-28): in fast-forward each synth
  sample covers k times the game time at the same pitch.
- `t7_sound.c` / `t7_sound.h`: added `t7_snd_get_timers()`/`t7_snd_set_timers()` (the
  two sound timers' phase, which is emulated state -- timer 1 drives the melody
  sequencer IRQ -- but not part of `t7_serialize_state`; `ios_t7_save_state` stores it
  in its trailer, version "iOS2") and `t7_snd_skip_to()` (audio-thread side: drops
  stale buffered samples when the audio engine wakes). Appended at the end of the file.

- `t7_cpu.c`, `t7_run.inc`, `include/t7_internal.h`: `T7_IDLE`'s wait-loop skip also
  recognises Tamagotchi Friends. Upstream checked one fixed signature (Tama-Go's loop
  at `$CE66`, random bytes `$C4-$C8`, adds 07/03/0D/17/13); Friends has the same loop at
  `$CE11` on `$C0-$C4` with a last add of 0D, so it never qualified. `t7_idle_check`
  now matches the loop's shape at either address and records the loop address,
  zero-page base and adds, which the skip uses instead of the constants. Checked
  headless against the plain interpreter: same screen, WRAM and CPU registers every
  emulated minute over 24 h with random presses, both ROMs. Friends catch-up went from
  about 240x to about 1,800-2,000x real time on a Mac.

- `t7_run.inc` (2026-12-20, `T7_IDLE`): a second idle skip for Friends. In play its main
  loop waits at "LDA zp / AND #m / BNE back" ($820C, bank 0) for an IRQ to clear the bit,
  not at the $CE11 loop, so catch-up ran every pass (~180x real time). The passes up to the
  next event are now added at once (same CPU state; checked bit-identical over 2 h of random
  play): ~90,000x when idle.

- `t7.c` (2026-12-23): Tamagotchi Friends' tick (IRQ 3, every 122nd) now comes 33.6 times a second (4096 Hz / 122)
  on its own accumulator, not with the 60 Hz video IRQ. At 60 Hz everything the game times by ticks (animations, the
  minigames) ran 1.8x too fast. The rate is inferred from the ROM: its minigame clocks count 32 ticks plus the redraw
  per second shown; SELECT GET now takes 0.98 s per second (0.58 s before). Upstream slows the whole core to 3.03 MHz
  instead (45 ticks a second, "set by ear"). `t7_get_friends_acc()`/`t7_set_friends_acc()` let `ios_t7_save_state`
  keep its phase.
- `t7.c` (2026-12-23, separate from the entry above): the Tama-Go's video IRQ (IRQ 10 and NMI 6), which is its game
  tick, comes at the same 33.6 Hz (`TAMAGO_VIDEO_CYCLES`). Its minigame clocks count 32 ticks per second too; LONG
  JUMPER showed a second every 0.60 s and now takes 1.07 s. To undo, set `TAMAGO_VIDEO_CYCLES` to `VIDEO_PERIOD_CYCLES`.

- `t7.c`, `t7_memory.c` (2026-12-25): Tamagotchi Friends' bump. While a message goes out, IRQ 10 comes at timer 1's
  own 8 kHz instead of 60 Hz; port A bit 7 (the radio receiver) reads 1 when no carrier is heard; `t7_bump_take()` /
  `t7_bump_give()` carry whole messages between two toys, like the Tama-Go's infrared packets. The driver was read
  from the ROM ($A4E2-$A939); the message format agrees with Natalie Silvanovich's, Mr Blinky's and Adam Laurie's
  published captures of real toys.

- `t7_draw.c`, `t7_draw.h` (new, this port's own), `t7_run.inc`, `t7.c`, `t7_memory.c` (2026-12-25, `T7_IDLE`): faster
  catch-up, mostly for Friends, with the same result bit by bit. (1) The toy's drawing loops are done natively, whole
  passes at a time. (2) About a minute after the last button a content toy writes 7 to `$3001` (stop) at the end of every
  main loop pass; the core doesn't stop there, so it ran thousands of empty passes a second. Passes that begin in the
  state the last one began in are now passed over (the random bytes get what they would have added). (3) Runs aren't cut
  at the 60 Hz video event while the game doesn't let it in, and `ios_t7_step_frames()` runs many frames at once.
  Checked headless against the version before, whole saves compared: random presses, sound on and off, both ROMs, and an
  8-hour Friends night (73 s before, 3.6 s after, on a Mac).
  2026-12-29: the Tama-Go's sprite rows (not a figure's), mirror and row offsets too. An hour of its day is caught up
  about 2.6 times faster; whole saves identical to before over random presses, sound on and off, and 6 hours.

- `ios_t7_call_reasons()` (2026-12-29): what the pet is calling for, so a second call under a lit bell is noticed.

- `t7_tap.c` (new, this port's own, 2026-12-26): "Random Tap" on Friends. Presses its way to a BFF BUMP or VISIT BUMP
  and sends what a second toy would. Message contents taken from two emulated toys bumping each other.

Build switches (Package.swift, not code changes): `T7_VIDEO_CYCLES`, `T7_FASTRUN`,
`T7_IDLE`, the timing/speed subset of upstream's own Paradise build flags.

Every other file under `Sources/CT7Emu/` (and every other line of the files above) other than `ios_t7_compat.c` and the new
header `include/ios_t7.h` is byte-for-byte what was vendored, including
`include/pebble_compat.h`, which turned out to already be a pure declarations-only
header (no Pebble-specific code in it) describing exactly the small logging/resource/
persist surface the core needs from its host -- the same seam T7Emu's own upstream
already swaps per target (a Pebble variant, an ESP32-C6 variant, and the Paradise's own
ARM variant all exist upstream). `ios_t7_compat.c` is this port's own implementation of
that surface, backed by ordinary POSIX files instead of Pebble's `APP_LOG`/resource/
persist APIs, plus the public `ios_t7_*` entry points this port adds on top of t7.h,
declared in `include/ios_t7.h` -- both new code written for this port, not upstream
source, carrying no GPL obligation beyond the GPLv3 the rest of this repository is
already under.

The hunger and happiness addresses in `ios_t7_fill_hearts()` ("Fill Hearts") come from Paramix
Studio's FULL CARE table.
