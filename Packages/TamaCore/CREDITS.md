# Credits and core changes

The emulator core in `Sources/CTama/` (`cpu.c`, `mem.c`, `lcd.c`, `periph.c`, `device.c`,
`state.c`, `savepath.c`, `link.c`, `pn512.c`, `nfcpeer.c`, `disasm.c`, `tamasave.c`, `dlc.c`,
`dlc_names_4u.c`, and the
headers in `Sources/CTama/include/`) was written by
**[maragotchi](https://github.com/maragotchi/tamaemu)** and is used here under the same
licence, GNU GPL-3.0 (see `LICENSE`).

As required by the licence, every change made to the core for this iOS port is listed here
and marked with a `// iOS port:` comment at the change site.

## `link.c`

1. **Added `#include <stdlib.h>` and `#include <time.h>`.** `clock_gettime` and `atoi` need
   them under strict C99/C11 (implicit function declarations are now a hard error). The
   upstream desktop build gets these declared implicitly via some other transitively
   included header; this port makes the dependency explicit instead. This is the same fix
   already documented by the Android port
   ([TamaEmu_Android/CORE-CHANGES.md](https://github.com/mameise/TamaEmu_Android/blob/main/CORE-CHANGES.md)),
   applied here independently after hitting the identical build error.

## `device.c`, `periph.c` and `include/emu.h`

1. **`periph_set_crystal()` (Dec 2026).** Upstream's front ends set `cmu.osc3_hz` from the
   device profile before running; both apps never did, so the core ignored every clock change
   the firmware asked for. The Plus Color and Hexagontchi switch between 20 and 10 MHz all the
   time, so their pace was wrong, and from October 2026 that was papered over by lowering their
   `osc3_hz` to 12 and then 14 MHz. Both are back at upstream's 20 MHz. Checked headless next
   to tamaemu-web: the first set-up screen appears after 3.8 s and the cursor changes every
   0.50 s in both. The function also repairs snapshots saved before it existed.

2. **`tone_hz` in `DeviceProfile`** held the pitch still while `osc3_hz` was lowered. No device
   sets it any more; the field stays so that saved snapshots keep their size.

## Download installer (`dlc.c`, `dlc_names_4u.c`, `include/dlc.h`)

These three files are upstream's download ("DLC") installer, taken from its `tools/`
directory **unmodified**. Upstream's `tools/dlc_scan.c` (scanning a folder on disk into a
library, for the desktop launcher) is not included.

`dlc_ios.c` and `include/dlc_ios.h` are **new files written for this port**, not upstream's.
They add an in-memory install path built only from `dlc.h`'s public functions: upstream's
own `dlc_inject()` edits a save file while the emulator is closed, which makes the Tama
restart afterwards; the iOS app instead writes into the stopped engine's flash buffer (see
`EmulatorEngine.editFlash`), so the Tama carries on where it was. Their functions take the
device by name because Swift can't import `DlcDevice`.

`tone_pcm.c` and `include/tone_pcm.h` are also **new files written for this port**: the piezo
as audio samples, each note at the moment and for the length the firmware played it.

`care.c` and `include/care.h` ("Fill Hearts") are new files too. Where each firmware keeps its
hunger and happiness comes from the FULL CARE tables in
[mameise/Paramix-Studio](https://github.com/mameise/Paramix-Studio) (GPL-3.0-or-later).
Where they count care mistakes ("Pet Stats") comes from
[TamaNest](https://github.com/WavieGotchi/TamaNest) by WavieGotchi (GPL-3.0).

`random_tap.c` ("Random Tap" on the 4U and 4U+) is a new file too. It holds the store NFC point
that upstream's `pn512.c` already has against the toy for four seconds.

`cpu.c`/`include/emu.h` also gain (Dec 2026):

- `cpu_run_frame_awake()`, for Stay awake and Settings → Speed. It does what upstream's front
  ends do (`hold_awake` in tamaemu-web): clear the firmware's idle-sleep flag before every
  instruction, with `rtc_mult` as the speed. A P's at 600x goes from egg to adult in 341 s of
  real time, the same as tamaemu-web.
- The flag's address for each firmware build, checked on each one; a build not in the list is
  left alone. Two iD L ones are upstream's front end's; the 15th Anniversary and Plus Color v040
  ones are ours (upstream's Plus Color address holds something else in v040).
- `cpu_run_frame()` also returns when the piezo changes pitch.

Nothing else in the core is modified. `main.c` and `panel.c` from the upstream project are
not part of this port at all — they are the SDL desktop front end, replaced here by Swift
code in the main app target.
