import CoreGraphics
import CT18Emu
import Foundation

/// The player's MyMeets character parts (MyMeets by Bolter, a Windows
/// program for the Meets/On): the files in its `assets/characters` folder,
/// copied into the app once so the Meets/On marriage designer can use them.
/// Nothing of MyMeets ships with the app; the player imports their own copy,
/// the same way they import their own ROMs.
///
/// The parts are read and drawn by the core (ios_t18_marry.c); this keeps
/// the files, loads them into the core when needed and caches pictures.
@MainActor
final class MyMeetsParts {
    static let shared = MyMeetsParts()

    /// Body, face, head, back: the core's part letters in its order.
    enum Part: Int, CaseIterable, Identifiable {
        case body = 0, face, head, back
        var id: Int { rawValue }
        var letter: CChar { CChar(UInt8(ascii: ["B", "M", "A", "K"][rawValue])) }
        var title: String { [String(localized: "Body"), String(localized: "Face"), String(localized: "Head"), String(localized: "Back")][rawValue] }
    }

    private(set) var ids: [Int] = []
    private var loadedFrom: URL?
    private var partCache: [String: CGImage] = [:]

    var folder: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("MyMeets", isDirectory: true)
            .appendingPathComponent("characters", isDirectory: true)
    }

    var isInstalled: Bool {
        ((try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []).contains { Self.isPartFile($0) }
    }

    /// MyMeets' file names: NNcIIII_Type_P.txt (Type Offset / Tbl / Char, P one of B M A K), Tbl_B_en for English.
    nonisolated static func isPartFile(_ name: String) -> Bool {
        name.range(of: #"^\d+c\d+_(Offset|Tbl|TBL|Char)_[BMAK](_en)?\.txt$"#, options: .regularExpression) != nil
    }

    enum ImportError: LocalizedError {
        case nothingFound
        var errorDescription: String? {
            String(localized: "No MyMeets character files were found. Choose the MyMeets folder (or its assets/characters folder), or the MyMeets .zip.")
        }
    }

    /// Copies the part files out of a picked MyMeets folder (any level of it) or .zip. Returns how many files.
    @discardableResult
    func importParts(from url: URL) throws -> Int {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let fm = FileManager.default
        let staging = folder.deletingLastPathComponent().appendingPathComponent("incoming", isDirectory: true)
        try? fm.removeItem(at: staging)
        try fm.createDirectory(at: staging, withIntermediateDirectories: true)
        var count = 0
        var isDir: ObjCBool = false
        if fm.fileExists(atPath: url.path, isDirectory: &isDir), isDir.boolValue {
            let walker = fm.enumerator(at: url, includingPropertiesForKeys: nil)
            while let file = walker?.nextObject() as? URL {
                guard Self.isPartFile(file.lastPathComponent) else { continue }
                try? fm.copyItem(at: file, to: staging.appendingPathComponent(file.lastPathComponent))
                count += 1
            }
        } else {
            let data = try Data(contentsOf: url)
            if ZipReader.isZip(data) {
                for (name, bytes) in ZipReader.files(in: data) where Self.isPartFile(name) {
                    try bytes.write(to: staging.appendingPathComponent(name))
                    count += 1
                }
            }
        }
        guard count > 0 else {
            try? fm.removeItem(at: staging)
            throw ImportError.nothingFound
        }
        try? fm.removeItem(at: folder)
        try fm.moveItem(at: staging, to: folder)
        loadedFrom = nil
        partCache.removeAll()
        return count
    }

    func removeParts() {
        for copy in CoreCopy.both { CoreCopy.run(copy) { ios_t18_mm_unload() } }
        try? FileManager.default.removeItem(at: folder)
        ids = []
        loadedFrom = nil
        partCache.removeAll()
    }

    /// Loads the parts into the core (once). False if none are there.
    @discardableResult
    func load() -> Bool {
        if loadedFrom == folder, !ids.isEmpty { return true }
        guard isInstalled else { return false }
        // Both copies need them: the marriage runs on the toy's.
        let n = CoreCopy.both.map { copy in CoreCopy.run(copy) { Int(ios_t18_mm_load(folder.path)) } }[0]
        ids = (0..<n).map { Int(ios_t18_mm_id(Int32($0))) }
        loadedFrom = folder
        partCache.removeAll()
        return !ids.isEmpty
    }

    func usable(_ id: Int, _ part: Part) -> Bool { ios_t18_mm_usable(Int32(id), part.letter) }
    func colorable(_ id: Int, _ part: Part) -> Bool { ios_t18_mm_colorable(Int32(id), part.letter) }
    func choices(for part: Part) -> [Int] { ids.filter { usable($0, part) } }

    static let paletteCount = Int(ios_t18_mm_palette_count())
    static func swatch(_ i: Int) -> CGColor {
        var rgb: [UInt8] = [0, 0, 0]
        ios_t18_mm_palette_swatch(Int32(i), &rgb)
        return CGColor(srgbRed: CGFloat(rgb[0]) / 255, green: CGFloat(rgb[1]) / 255, blue: CGFloat(rgb[2]) / 255, alpha: 1)
    }

    func partImage(_ id: Int, _ part: Part, palette: Int) -> CGImage? {
        let key = "\(id)-\(part.rawValue)-\(palette)"
        if let cached = partCache[key] { return cached }
        var px = [UInt8](repeating: 0, count: 64 * 64 * 4)
        guard ios_t18_mm_render_part(Int32(id), part.letter, Int32(palette), &px), let image = Self.image(px) else { return nil }
        partCache[key] = image
        return image
    }

    /// The partner as MyMeets draws it. ids/palettes in Part order.
    func partnerImage(ids: [Int], palettes: [Int]) -> CGImage? {
        var i = ids.map { Int32($0) }, p = palettes.map { Int32($0) }
        var px = [UInt8](repeating: 0, count: 64 * 64 * 4)
        guard ios_t18_mm_render(&i, &p, &px) else { return nil }
        return Self.image(px)
    }

    private static func image(_ rgba: [UInt8]) -> CGImage? {
        guard let provider = CGDataProvider(data: Data(rgba) as CFData) else { return nil }
        return CGImage(
            width: 64, height: 64, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: 64 * 4,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.last.rawValue),
            provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent
        )
    }
}
