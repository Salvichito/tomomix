// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "J2MECore",
    platforms: [.iOS(.v17), .macOS(.v13)],
    products: [
        .library(name: "J2MECore", targets: ["CJ2ME"])
    ],
    targets: [
        .target(
            name: "CJ2ME",
            cSettings: [
                .unsafeFlags(["-O3", "-fno-strict-aliasing"])
            ],
            linkerSettings: [.linkedLibrary("z")]
        )
    ],
    cLanguageStandard: .c11
)
