// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "SmartEmuCore",
    platforms: [.iOS(.v17), .macOS(.v13)],
    products: [
        .library(name: "SmartEmuCore", targets: ["CSmartEmu"])
    ],
    targets: [
        .target(
            name: "CSmartEmu",
            cSettings: [
                .unsafeFlags(["-O3", "-fno-strict-aliasing"])
            ]
        )
    ],
    cLanguageStandard: .c11
)
