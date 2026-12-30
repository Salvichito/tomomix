import CoreGraphics
import Foundation

/// What kind of screen a translator is given.
enum ScreenPicture {
    /// Text in the middle, stat icons above and below.
    case colorText
    /// A whole color screen (Meets/On, m!x, Smart).
    case colorWhole
    /// The same, in Korean (Some).
    case colorWholeKorean
    /// A black-and-white dot screen, already drawn by `dotPicture`.
    case dots

    /// What the prompts call the text on the toy's screen.
    var language: String { self == .colorWholeKorean ? "Korean" : "Japanese" }
}

/// Shared screen-image prep for anything that asks a model to read the
/// LCD's text. The color models from Plus Color to 4U+ (`.colorText`) share
/// the same layout: a strip of stat icons along the top and bottom, with
/// the actual readable text centered in a box in the middle — those icon strips cost a model's visual budget without giving it
/// anything to read. Fixed fractions, not pixel constants, so this holds
/// regardless of source resolution. The other models have no such strips
/// and are sent whole.
enum ScreenImagePrep {
    /// A dot screen as black squares on white with a white edge, large
    /// enough for a model to read letters only 7 dots tall.
    static func dotPicture(columns: Int, rows: Int, isOn: (_ x: Int, _ y: Int) -> Bool) -> CGImage? {
        let cell = 16, edge = 2
        let width = (columns + edge * 2) * cell, height = (rows + edge * 2) * cell
        guard let context = CGContext(
            data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue
        ) else { return nil }
        context.setFillColor(gray: 1, alpha: 1)
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        context.setFillColor(gray: 0, alpha: 1)
        for y in 0..<rows {
            for x in 0..<columns where isOn(x, y) {
                // Core Graphics counts rows from the bottom.
                context.fill(CGRect(x: (x + edge) * cell, y: (rows - 1 - y + edge) * cell, width: cell, height: cell))
            }
        }
        return context.makeImage()
    }

    static func croppedToTextArea(_ cgImage: CGImage) -> CGImage? {
        let height = CGFloat(cgImage.height)
        let margin = (height * 0.15).rounded()
        let cropRect = CGRect(x: 0, y: margin, width: CGFloat(cgImage.width), height: height - margin * 2)
        return cgImage.cropping(to: cropRect)
    }

    /// Nearest-neighbor (no blur) upscale of the cropped text area — the
    /// raw framebuffer has no scanline/glass effect baked in (that's a
    /// separate Canvas overlay LCDView draws at display time only), so
    /// this keeps the glyphs as clean as possible for a model to read,
    /// independent of the user's own display-effect settings.
    static func textAreaUpscaled(_ cgImage: CGImage, scale: Int = 4, picture: ScreenPicture = .colorText) -> CGImage? {
        if picture == .dots { return cgImage }
        guard let cropped = picture == .colorWhole || picture == .colorWholeKorean ? cgImage : croppedToTextArea(cgImage) else { return nil }
        let width = cropped.width * scale
        let height = cropped.height * scale
        guard let context = CGContext(
            data: nil,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
        ) else { return nil }
        context.interpolationQuality = .none
        context.draw(cropped, in: CGRect(x: 0, y: 0, width: width, height: height))
        return context.makeImage()
    }
}

extension ScreenPicture {
    /// How both translators describe a dot screen (same text on Android).
    /// No example words: models repeat them as if they were on screen.
    static let dotsOpening = "This is the whole screen of a black-and-white virtual pet toy "
        + "(Tamagotchi or Digimon), enlarged so that each LCD dot is one black "
        + "square. Its characters are hiragana, katakana or simple kanji only "
        + "about 7 dots tall, so their strokes are simplified. Ignore the "
        + "pictures, hearts, arrows and clock."
}
