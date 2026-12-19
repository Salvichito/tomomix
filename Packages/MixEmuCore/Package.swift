// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "MixEmuCore",
    platforms: [.iOS(.v17), .macOS(.v13)],
    products: [
        .library(name: "MixEmuCore", targets: ["CMixEmu"])
    ],
    targets: [
        .target(
            name: "CMixEmu",
            cSettings: [
                .unsafeFlags(["-O3", "-fno-strict-aliasing"])
            ]
        )
    ],
    cLanguageStandard: .c11
)
