# Tomomix for Android

The Android version of Tomomix. It plays the same five emulator cores as the
iOS app, compiled unchanged from `../Packages`, plus Tomomix itself. The
app around them is a new, native Android app: Kotlin, Jetpack Compose and
Material 3 Expressive.

## Building

Needs Android Studio (Rabbit or newer). Open this `Android` folder in Android
Studio, or run from a terminal:

```
./gradlew :app:assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`. The first build downloads
the NDK and CMake by itself.

- App ID: `com.fluorescente.tomomix`
- Android 10 (API 29) and newer, 64-bit (arm64, x86_64) and 32-bit ARM (armeabi-v7a)
- The C cores are always built optimised, debug builds included, so a slow
  phone never misses its 60 Hz deadline.

## How it is put together

| Part | Where | Notes |
|---|---|---|
| Emulator cores | `../Packages/*` | Shared with iOS, not copied. |
| Native host | `app/src/main/cpp` | The whole live loop runs in C: input timing, stepping, sound (AAudio), pacing (one sleep per frame), screen hand-off, and the nearby-link lockstep. Kotlin only starts/stops it and draws frames it is told about. |
| Engine control | `core/TamaController.kt` | Start, catch-up, pause, save, backups (the iOS PlayViewModels in one class). |
| Tomomix | `tomomix/` | Rules, brain, controller, scene renderer: line-by-line ports of the Swift. Art converted from the iOS SVGs by `tools/svg2vd.py`. |
| UI | `ui/` | Gallery pager, glass-rimmed screens, ⋯ menu, Settings, import, sheets. |

Save files use the same names and formats as iOS (same `buildID` for the
colour core), so a `.sav`/`.state` pair means the same thing on both.

## Checked on the Android emulator (Pixel 10, Android 17)

- Welcome screen; adding Tomomix; adding a Tama from a firmware file goes
  through the system file picker (the picker itself not exercised: test
  firmware was copied in directly).
- All five families boot and draw: Plus Color, P1, Tama-Go, Tamagotchi On,
  Connection V3. Buttons reach the core (A presses moved the Plus Color's
  clock-setup month 1 → 4).
- Saving and resuming: a change survived force-closing the app.
- Pausing the app: no emulator thread, no audio stream, ~0% CPU.
- Tomomix: shooting star, catching it, your-name and baby-name prompts,
  hatching into the room, food menu, eating animation.
- Video recording: MP4 with picture and sound tracks of matching length.
- Settings, dark mode, landscape.
- Added 2026-11-30 (parity with iOS):
  - Rearrange Tamas (⋯ menu and Settings): order saved, the Tama on screen stays put.
  - Check-in reminders: scheduled when the app leaves the screen, cancelled on return.
  - Gotchi Figures (Tama-Go): import from Files, plug in/out, stays plugged across launches.
    No arrival scene seen on the test Tama-Go (a baby), but the core shows none for that save headless either.
  - Downloads (4U+): list, add 2 genuine records sliced from the firmware, refusal message, remove,
    backup before each change; also in a release build.
  - Screen Style (P1): background and icon sheet from the photo picker, reset.
  - Retro Screen, Paper Cut (Tomomix) and LCD Screen Effect (colour Tamas, on by default like iOS); Screen Glare (every Tama; Tomomix in Retro Screen).
- Save export/import now uses the iOS file formats (.sav, .v1save, .t7save,
  .t18save, .v3save, .j2me), so saves move between iPhone and Android.
  Checked: Tama-Go export matches the iOS layout byte for byte; iOS-format
  Tama-Go (with and without CPU state) and P1 files import; a Plus Color .sav
  round trip boots; a save from another model is refused. Meets/On, V3 and
  phone-game files use the same code but weren't tried.
- Tomomix export/import (Settings): files in the iOS layout (tomomix/TomomixTransfer.kt
  converts dates: iOS seconds since 2001 vs Android ms). Checked: an Android export
  decodes with the iOS Swift model code (TomomixRules/Brain.swift compiled with a
  small test); a file encoded by that Swift code imports on Android with every pet
  field identical except the clock (moved to now on import, like iOS) and album
  dates exact to the millisecond.
- Fixed the same day:
  - Leaving the app during "Catching up…" left the Tama blank on return.
  - Settings switches didn't move until you left the screen.
  - Adding a Tama could select the page you were on instead of the new one.

## Not checked yet (needs a real phone)

- **Sound.** The emulator has no speaker I can hear. The audio path is
  built (AAudio, same square-wave synth and PCM pull as iOS) but nobody has
  listened to it.
- **Battery and heat** on a real phone. Measured on the emulator: the core
  thread ~11% of one core on the Plus Color; drawing cost there is the
  emulator's software GPU, not representative.
- **Connect Nearby.** Two phones are needed; emulators have no Bluetooth.
  The lockstep protocol is a straight port of the iOS LinkPort, the
  transport is Google Nearby Connections. Nothing has crossed it yet.
- **Background catch-up and calls.** A WorkManager job every ~4 h (only when
  the battery isn't low) catches up closed Tamas and posts "is calling"
  notifications. Not seen firing.
- **Home-screen widget.** Builds and updates; never placed on a home screen.
- **Your Name, Set Points, Restart, Sync Clock, backups restore, save
  export/import**: built, not exercised in a game.
- The icon tap-to-menu shortcut on first-gen, Tama-Go and V3 screens.
- **Shake / tap the shell** (Angel, Morino, Umino): built (linear-acceleration
  sensor, 1.3 g, only while the page is live), no such Tama on the emulator.
- The reminder notification actually arriving hours later.
- The LCD effect and custom P1 art are on screen only, not in the widget or pictures.
- **App Icon** (Settings → Display): 8 launcher aliases of MainActivity, one on at a time
  (`core/AppIcons.kt`, art from `tools/make-alt-icons.py`). Switching away from the
  icon the app was opened from waits until Home/Recents, because Android closes the
  task otherwise. Checked on the Pixel launcher only, not Samsung One UI.

## Google Play Premium

Premium uses the one-time product `tomomix_premium` in Google Play Console.
Configure an active Buy option and test with a Google Play license tester.
Users can buy or restore Premium in Settings → Tomomix Premium. Debug builds
also have a separate feature preview switch in Settings → Test build.

## Not ported yet

- Wear OS (iOS: Apple Watch remote), internet play (Game Center).
- Live Translation's on-device engine: Android has Gemini (the player's own
  free key) only; iOS also offers Apple's on-device model.
- Release signing: release builds are signed with the debug key for now.
