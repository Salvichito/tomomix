import SwiftUI

/// The Connection V3 and Uratama screens, laid out like the real toy's LCD:
/// the 32x30 dot matrix in the middle and the 10 icons printed on the same
/// glass, five above and five below. Same structure as T7ScreenView.
struct V3ScreenView: View {
    let state: V3ScreenState
    /// Tap-an-icon shortcut (see V3EmulatorEngine.openMenuIcon): called
    /// with the icon's index when a tappable one is tapped. nil draws
    /// them inert.
    var onIconTap: ((Int) -> Void)?
    /// False for screenshots and video, which can't carry transparent
    /// corners -- see renderV3Snapshot.
    var rounded = true

    var widgetIconsOnly = false
    @Environment(\.displayScale) private var displayScale

    static let cornerRadius: CGFloat = 16
    private static let onColor = Color(red: 0.169, green: 0.165, blue: 0.157)

    /// The V3's icons, in the core's order (0-4 top row, 5-9 bottom row).
    /// Each spot checked headless 2026-11-28 by selecting it and reading
    /// the menu the game showed. The app's shared icon art.
    private static let iconAssets = [
        "P1IconStatus", // 0 status (HUNGRY / HAPPY meters)
        "P1IconFood", // 1 food (MEAL / SNACK)
        "P1IconBathroom", // 2 toilet
        "P1IconGame", // 3 game (GAME / ITEM)
        "T7IconConnect", // 4 connection (PLAY / VISIT / PRESENT)
        "T7IconTalk", // 5 discipline (TIME OUT / PRAISE): the talk bubble, as on Tama-Go/Friends
        "P1IconMedicine", // 6 medicine
        "P1IconLight", // 7 light (ON / OFF)
        "T7IconMemory", // 8 friends / diary
        "P1IconAttention" // 9 attention
    ]

    // Uratama's own row, checked by opening each icon on v16.0: 5 news
    // (NEWS / DELIVERY), 6 medicine (the pet shakes its head when healthy),
    // 7 a menu of extras (JOB / ...UP / MEDICINE), 8 friends (FRIENDS /
    // FAMILY / GRAVE).
    private static let uraAssets = [
        "P1IconStatus", "P1IconFood", "P1IconBathroom", "P1IconGame", "T7IconConnect",
        "T7IconText", "P1IconMedicine", "T7IconJewelry", "T7IconMemory", "P1IconAttention"
    ]
    private static let blue = Color(red: 0.125, green: 0.224, blue: 0.455)

    /// A steps through icons 0-8; attention (9) only lights by itself.
    static func isTappable(_ icon: Int) -> Bool {
        icon < V3EmulatorEngine.menuIconCount
    }

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            screenContent(side: side)
                .frame(width: side, height: side)
                .position(x: geo.size.width / 2, y: geo.size.height / 2)
        }
        .aspectRatio(1, contentMode: .fit)
    }

    /// The dots take three quarters of the width (as Paramix draws this
    /// toy: 96 x 90 of 128), which leaves room for the icon rows.
    private func screenContent(side: CGFloat) -> some View {
        let gridWidth = side * 0.78
        let gridHeight = gridWidth * CGFloat(V3ScreenState.height) / CGFloat(V3ScreenState.width)
        let band = (side - gridHeight) / 2
        let iconSize = band * 0.6
        return ZStack {
            LinearGradient(
                colors: state.uratama
                    ? [Color(red: 0.86, green: 0.90, blue: 0.93), Color(red: 0.72, green: 0.79, blue: 0.85)]
                    : [Color(red: 0.80, green: 0.80, blue: 0.78), Color(red: 0.69, green: 0.69, blue: 0.67)],
                startPoint: .top,
                endPoint: .bottom
            )

            pixelGrid
                .frame(width: gridWidth, height: gridHeight)

            if widgetIconsOnly {
                WidgetRingIndicators(levels: state.icons, assets: state.uratama ? Self.uraAssets : Self.iconAssets,
                                     ink: state.uratama ? Self.blue : Self.onColor, side: side, iconSize: iconSize)
            } else {
                ForEach(0..<V3ScreenState.iconCount, id: \.self) { i in
                    let column = CGFloat(i % 5)
                    let x = side * (0.1 + column * 0.2)
                    let y = i < 5 ? band / 2 : side - band / 2
                    TappableIcon(
                        enabled: onIconTap != nil && Self.isTappable(i),
                        onTap: { onIconTap?(i) }
                    ) {
                        Image((state.uratama ? Self.uraAssets : Self.iconAssets)[i])
                            .renderingMode(.template)
                            .resizable()
                            .scaledToFit()
                            .frame(width: iconSize, height: iconSize)
                            .foregroundStyle(state.uratama ? Self.blue : Self.onColor)
                            .opacity(state.icons[i] != 0 ? 1 : 0.12)
                    }
                    .position(x: x, y: y)
                }
            }
        }
        .frame(width: side, height: side)
        .clipShape(RoundedRectangle(cornerRadius: rounded ? Self.cornerRadius : 0, style: .continuous))
    }

    private var pixelGrid: some View {
        GeometryReader { geo in
            if let image = makeBitmapImage(size: geo.size) {
                Image(decorative: image, scale: displayScale, orientation: .up)
                    .resizable()
                    .interpolation(.none)
                    .frame(width: geo.size.width, height: geo.size.height)
            }
        }
    }

    /// The gap line between dots, as a share of one dot (same as T7).
    private static let gapFraction: CGFloat = 1.0 / 16.0
    /// "Off" dots are transparent so the glass shows through; "on" ones
    /// are the same ink as T7's darkest level (premultiplied alpha).
    private static let ink: PixelGridBitmap.RGBA = {
        let alpha = 0.92
        let c = UInt8((34.0 * alpha).rounded())
        return PixelGridBitmap.RGBA(r: c, g: c, b: c, a: UInt8((alpha * 255).rounded()))
    }()

    private func makeBitmapImage(size: CGSize) -> CGImage? {
        let ink = state.uratama ? PixelGridBitmap.RGBA(r: 29, g: 52, b: 107, a: 235) : Self.ink
        return PixelGridBitmap.make(
            cols: V3ScreenState.width, rows: V3ScreenState.height,
            size: size, scale: displayScale,
            gapFraction: Self.gapFraction
        ) { px, py in
            state.dot(px, py) ? ink : nil
        }
    }
}

#Preview {
    V3ScreenView(state: .blank)
        .padding()
}
