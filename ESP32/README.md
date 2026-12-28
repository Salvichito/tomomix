# Tomomix for two little boards

The Tomomix pet on its own little device, with three buttons and a touch screen. It is the same pet as in
the app: the same rules, characters, sounds and Follow Me game. It doesn't emulate anything and doesn't
talk to the phone app.

| Board | Screen | Tried on a real one |
|---|---|---|
| Waveshare ESP32-S3-Touch-LCD-1.54 | 240 x 240 | yes |
| Waveshare ESP32-S3-Touch-AMOLED-2.16 | 480 x 480 | yes |

## Install

If there is a memory card in the board, copy its files somewhere safe first. Tomomix doesn't use the card.
Plug the board in with a USB data cable and press a button to wake it. Then use one of these.

**From a web page.** `./try-page.sh` opens the install page from this computer, in Chrome or Edge. It asks
which board it is, can save a full copy of the board first, and can put such a copy back.

**From Terminal.** `./install.sh 1.54` or `./install.sh 2.16`. The first time, it copies everything on the
board to `Documents/Tomomix board copies` before it changes anything. That can take a while. Keep that
file: it is the way back. `./install.sh 1.54 restore` puts it back, with its saves.

Installing again updates Tomomix and keeps the pet. If the board isn't found: unplug it, hold the right
button, plug it in, let go, and try again. Tamacube's and TamaNest's own web installers work too, to go
back to those.

## Playing

The buttons, from left to right, are **A**, **B** and **C**. Touching works as in the app.

| | |
|---|---|
| A | next icon, or left in Follow Me |
| B | choose, or right in Follow Me; with no icon picked, go outside or back in |
| C | back |
| Hold C | settings: sound, brightness, dark mode, clock, hints, difficulty, no deaths, screen, name, pause, turn off |
| A and C together | sound on or off |

The screen turns off by itself; any button turns it on. The pet lives on meanwhile, and the board wakes
up and beeps when it calls (Settings, "Wake to call"). The board has no clock that survives an empty
battery or being turned off, so it asks for the time after that. The pet then carries on from there.

## Working on it

- `core/` is the game: rules (`brain`), buttons and menus (`game`), drawing (`scene`, `panels`, `gfx`).
- `main/` is the hardware: `lcd154/` and `amoled216/` have what differs (screen, touch, power), the rest is
  shared. The game always thinks in 240 x 240; the 2.16" draws it at twice that, with its own sharper art.
- `web/` is the install page. It needs `firmware/` next to it, which is what `try-page.sh` arranges.
- `tools/make_site.py` puts that page together for the website, with the boards you don't name as coming soon.
- `host/run.sh "script" [folder] [board]` plays the game on a computer and saves pictures of the screen.
- `tools/compare_rules.sh` checks that `core/brain` still does exactly what the app does.
- `tools/make_art.py` redraws `firmware/*/art.bin` and `core/art_ids.h` from the app's drawings.
- `tools/build.sh` builds the firmware for both boards (ESP-IDF 5.5) and `tools/emulate.sh` starts one in QEMU.

The firmware is four parts that go to their own places. Never join them into one file or clear the whole
chip first: the pet's save and other projects' saves are in between.

When the app's rules or drawings change, change them here too.
See [NOTICE.md](NOTICE.md) for what this builds on.
