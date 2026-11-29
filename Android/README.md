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
- Android 10 (API 29) and newer, 64-bit (arm64, x86_64)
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

## Not ported yet

- Wear OS (iOS: Apple Watch remote), internet play (Game Center), live
  translation, Google Play purchases. Premium is a switch in Settings → Test
  build, present only in debug builds.
- Tama-Go Gotchi Figures, DLC/Downloads, P1 custom art, tap-the-shell
  (shake), check-in reminders, alternate app icons, the Tomomix retro
  screen option.
- Release signing: release builds are signed with the debug key for now.
