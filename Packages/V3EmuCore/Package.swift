// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "V3EmuCore",
    platforms: [.iOS(.v17), .macOS(.v13)],
    products: [
        .library(name: "V3EmuCore", targets: ["CV3Emu"])
    ],
    targets: [
        .target(
            name: "CV3Emu",
            cSettings: [
                // V3_TMFAST: upstream's faster timers (closed form, checked equal
                // to the plain core by upstream). V3_BATCH stays at its default 1:
                // while the CPU is stopped, time is skipped to the next event, so
                // time away and a sleeping toy cost almost nothing.
                .define("V3_TMFAST"),
                .unsafeFlags(["-O3", "-fno-strict-aliasing", "-Wno-bitwise-op-parentheses"])
            ]
        ),
        .testTarget(
            name: "CV3EmuTests",
            dependencies: ["CV3Emu"]
        )
    ],
    cLanguageStandard: .c11
)
