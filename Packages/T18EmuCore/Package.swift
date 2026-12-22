// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "T18EmuCore",
    platforms: [.iOS(.v17)],
    products: [
        .library(name: "T18EmuCore", targets: ["CT18Emu"])
    ],
    targets: [
        .target(
            name: "CT18Emu",
            cSettings: [
                // Core switches from upstream's own build (t18/src/app/build.sh),
                // limited to ones about the emulated hardware, not the Paradise:
                // - T18_RADIO: the Bluetooth module answers like the real one
                //   with no phone attached. Without it the camera (item box,
                //   Special) stays at READY? and takes no key.
                // - T18_IDLE_MEMO: skips repeated idle rounds of the main loop
                //   it has already seen (same results, instruction by instruction).
                // - T18_BL_STRICT: the screen light only comes from the timer's
                //   PWM output, so the minute wake-ups don't flash the screen.
                // - T18_LINK: the toy's infrared port (visits between two
                //   Meets/On) goes through ios_t18_link_give/_take, for
                //   Connect Nearby / Game Center. Off-link it drops the light.
                // - T18_LINK_IRSEQ: a side that has fallen behind in a visit takes
                //   the waiting infrared bytes at once instead of at line rate.
                // - T18_HLE_FILL: the game's own picture routine done natively
                //   (same picture, same game time), found by its code in memory.
                // - T18_HLE_KEYFAST: for 0.4 s after a button, at most two full
                //   pictures cost 1/16 of the game time, so menus answer at once.
                // The Android build (CMakeLists.txt) has the same switches.
                .define("T18_RADIO"),
                .define("T18_LINK"),
                .define("T18_LINK_IRSEQ"),
                .define("T18_IDLE_MEMO"),
                .define("T18_BL_STRICT"),
                .define("T18_HLE_FILL"),
                .define("T18_HLE_KEYFAST"),
                .unsafeFlags(["-O3", "-fno-strict-aliasing", "-Wno-macro-redefined"])
            ]
        ),
        .testTarget(
            name: "CT18EmuTests",
            dependencies: ["CT18Emu"]
        )
    ],
    cLanguageStandard: .c11
)
