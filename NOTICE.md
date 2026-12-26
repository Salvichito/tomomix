# License and attribution

TamaEmu is licensed under the **GNU General Public License v3.0** (see
[`LICENSE`](LICENSE)), for the whole repository — the iOS app (Swift/SwiftUI
code, Xcode project, widget extension) as well as the emulator core.

## Why the whole app is GPLv3, not just the core

The emulator core in [`Packages/TamaCore/Sources/CTama/`](Packages/TamaCore/Sources/CTama/)
was written by [maragotchi](https://github.com/maragotchi/tamaemu) and is used
here under its original license, GPLv3. That core is compiled as a static
library and linked directly into the TamaEmu app binary. Under GPLv3, a
binary that statically links GPL-licensed code is a combined/derivative work,
and the license requires the *entire* work to be conveyed under GPLv3 when
distributed as object code (§5c, §6). That's why this repository — not just
the `TamaCore` package — carries the GPLv3 `LICENSE` at its root: anyone who
receives a compiled `.ipa` of this app is entitled to the Corresponding
Source for all of it, under the same terms.

See [`Packages/TamaCore/CREDITS.md`](Packages/TamaCore/CREDITS.md) for the
itemized list of changes made to the upstream core for this iOS port (each
marked `// iOS port:` at the change site), as required by GPLv3 §5(a).

Three further device families are emulated the same way, each its own
statically-linked package under the same GPLv3 terms:

- [`Packages/TamaLibCore/`](Packages/TamaLibCore/) vendors
  [TamaLib](https://github.com/jcrona/tamalib) by Jean-Christophe Rona (P1,
  P2, Angel, Morino, Digimon V1/V2), under its own license, GPL-2.0-or-later.
  With per-model fixes ported from V1Emu by mameise
  ([mameise/Paramix-Studio](https://github.com/mameise/Paramix-Studio), GPL-3.0-or-later).
  The Santaclautchi support (a 128 KB program written by Rurounik, not included)
  follows [TamaNest](https://github.com/WavieGotchi/TamaNest) by WavieGotchi and
  Rurounik, GPL-3.0, whose chip code builds on BrickEmuPy by azya52 (CC0).
  See [`Packages/TamaLibCore/CREDITS.md`](Packages/TamaLibCore/CREDITS.md).
- [`Packages/T7EmuCore/`](Packages/T7EmuCore/) vendors T7Emu by mameise, from
  [mameise/Paramix-Studio](https://github.com/mameise/Paramix-Studio) (Tama-Go,
  Tamagotchi Friends), under that repository's license, GPL-3.0-or-later —
  itself a C port of [tamago](https://github.com/asterick/tamago) by asterick
  (BSD). See [`Packages/T7EmuCore/CREDITS.md`](Packages/T7EmuCore/CREDITS.md).
- [`Packages/T18EmuCore/`](Packages/T18EmuCore/) vendors T18Emu by mameise, from
  [mameise/Paramix-Studio](https://github.com/mameise/Paramix-Studio) (Tamagotchi
  Meets / Tamagotchi On), under that repository's license, GPL-3.0-or-later. See
  [`Packages/T18EmuCore/CREDITS.md`](Packages/T18EmuCore/CREDITS.md).
- [`Packages/V3EmuCore/`](Packages/V3EmuCore/) vendors V3Emu by mameise, from
  [mameise/Paramix-Studio](https://github.com/mameise/Paramix-Studio) (Tamagotchi
  Connection V3, itself ported from BrickEmuPy by azya52, CC0), under that
  repository's license, GPL-3.0-or-later. See
  [`Packages/V3EmuCore/CREDITS.md`](Packages/V3EmuCore/CREDITS.md).
- Tamagotchi Smart emulator from [TryTheSauceBoss/tamagotchi-libretro](https://github.com/TryTheSauceBoss/tamagotchi-libretro),
  GPLv3, with MAME CPU, graphics and sound code. See
  [SmartEmuCore credits](Packages/SmartEmuCore/CREDITS.md) for authors, changes and licenses.

- [`Packages/MixEmuCore/`](Packages/MixEmuCore/) vendors the colour Tamagotchi core
  (Epson S1C33 CPU and the m!x S1C33L27 board model) from
  [TryTheSauceBoss/tamagotchi-libretro](https://github.com/TryTheSauceBoss/tamagotchi-libretro)
  by TryTheSauceBoss and the tamagotchi-libretro authors (Tamagotchi m!x), under that
  repository's license, GPL-3.0. See
  [`Packages/MixEmuCore/CREDITS.md`](Packages/MixEmuCore/CREDITS.md).

## Bundled artwork

The eight main menu icons on the P1-era screen (food, light, game, medicine,
bathroom, status, training, attention) are original drawings made for TamaEmu.
The other menu icons used by other first-gen models
([`P1IconAffection`, `P1IconBattle`, `P1IconCall`, `P1IconChristmasTree`, `P1IconGift`, `P1IconHappiness`, `P1IconPraise`,
`P1IconPredator`, `P1IconRehearsal`, `P1IconTV`](TamaEmu/Resources/Assets.xcassets/))
are from [Tabler Icons](https://github.com/tabler/tabler-icons) (filled set),
Copyright (c) 2020-2024 Paweł Kuna, used under the MIT License:

> Permission is hereby granted, free of charge, to any person obtaining a copy
> of this software and associated documentation files (the "Software"), to deal
> in the Software without restriction, including without limitation the rights
> to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
> copies of the Software, and to permit persons to whom the Software is
> furnished to do so, subject to the following conditions:
>
> The above copyright notice and this permission notice shall be included in all
> copies or substantial portions of the Software.
>
> THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
> IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
> FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
> AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
> LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
> OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
> SOFTWARE.

No device artwork ships with the app. The P1-era screen's background and
icons can be replaced with the user's own images from the Screen Style menu.

## What this repository does not grant rights to

- **Game firmware/ROM images** are not included, linked, or distributed by
  this project in any form, and nothing here grants any right to them. They
  remain the copyrighted property of their respective rights holders. Users
  must supply their own, obtained legally.
- **Trademarks** such as the names and likenesses of the physical devices
  this emulates are the property of their respective owners; this project
  is not affiliated with or endorsed by them.

## Getting the source

The Corresponding Source for any released build is this repository, at the
commit tagged with that release's version. Build instructions are in the
Xcode project (`TamaEmu.xcodeproj`) / `project.yml` (via `xcodegen`).

## Installing and updating

Releases are distributed as sideloaded `.ipa` files (not through the App
Store — see below) via an AltStore/SideStore-compatible source. Add the
source URL once in [AltStore](https://altstore.io) or
[SideStore](https://sidestore.io) and new versions will show up there as
updates; see those projects' own documentation for how sideloading and
source URLs work on your device.

### Maintaining the source on each release

[`apps.json`](apps.json) at the repo root is an AltStore/SideStore source,
served from https://github.com/Salvichito/tamaemu-ios. On every release:

1. Bump `CFBundleShortVersionString`/`CFBundleVersion` in `TamaEmu/Info.plist`.
2. Build and sign the `.ipa`, attach it to a new GitHub Release (tag it
   `vX.Y`).
3. In `apps.json`, append a new entry to `versions` (newest first) with the
   matching `version`, `date`, `downloadURL` (the Release asset URL), and
   `size` (the `.ipa`'s byte size), then commit.

Anyone who has already added the `apps.json` raw URL as a source in
AltStore/SideStore will see the new version as an update automatically —
no need to re-share anything.

Why not the App Store: Apple's Store terms impose additional restrictions on
recipients (e.g. limits on redistribution and modification) that conflict
with GPLv3 §10, which forbids imposing further restrictions on a covered
work. That conflict alone rules out App Store distribution for a GPLv3 app
like this one, regardless of Apple's current review policy on emulators.
Sideloading is therefore the license-compliant distribution path for this
project.

## Tamagotchi Pix

The Pix emulator in [PixEmuCore](Packages/PixEmuCore/CREDITS.md) uses
[maragotchi's Tamacube](https://github.com/maragotchi/tamacube) under GPLv3.
