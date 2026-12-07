# Tomomix logo, approved look (Salvador, 2026-12-07)

Snapshot of the logo finish Salvador approved as the one to go back to:
glowing white outline that reacts to tilt, light holographic foil with one
soft rainbow sweep, random fine glitter that flashes, no emboss or shadows.
Body (T stem to X) is 80% of the 3-button row, centered, T arm overhangs left.

Files are copies with .txt added so neither Xcode nor Gradle builds them.
To restore, copy each back to its place and drop the .txt:
- TomomixLogoFinish.metal -> TamaEmu/Play/
- TomomixLogo.swift       -> TamaEmu/Play/
- CaptureFrame.swift      -> TamaEmu/Play/            (only if the logo part changed)
- TomomixLogo.kt          -> Android/app/src/main/java/com/fluorescente/tomomix/ui/
- CaptureFrame.kt         -> same Android ui/ folder   (only if the logo part changed)
- TomomixLogo.svg         -> TamaEmu/Resources/Assets.xcassets/TomomixLogo.imageset/
- tomomix_logo.xml        -> Android/app/src/main/res/drawable/
CaptureFrame files also hold other threads' work; restore only their logo
code if they've changed since.
