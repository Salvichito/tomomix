// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "PixEmuCore",
    platforms: [.iOS(.v17), .macOS(.v13)],
    products: [
        .library(name: "PixEmuCore", targets: ["CPixEmu"])
    ],
    targets: [
        .target(
            name: "CPixEmu",
            cSettings: [
                .unsafeFlags(["-O3", "-fno-strict-aliasing"])
            ],
            linkerSettings: [.linkedLibrary("z")]
        ),
        .testTarget(name: "PixEmuCoreTests", dependencies: ["CPixEmu"])
    ],
    cLanguageStandard: .c11
)
