import Foundation
import CPixEmu
import CV3Emu
import TamaCore

/// Works out which device a `.bin` file belongs to.
///
/// ROM size alone can't do it (see the comment at the top of device.c):
/// the P's, iD L, 4U and 4U+ are all 8 MB, and the iD, iD Melody, Plus
/// Color and Hexagontchi are all 4 MB. So after the size check this also
/// looks inside the file, two ways:
///
/// 1. **Family tags.** The 8 MB ROMs name their own resources with a
///    model prefix (`t4u_` for the 4U/4U+, `idn_` for the P's, `id2_` for
///    the iD L), and the 4 MB iD-family ROMs contain the UTF-16 string
///    "ODL_MDP" that the Plus Color/Hexagontchi never do. Fan translations
///    keep these, so they survive patched ROMs.
/// 2. **Reset vector.** The first entry of the ROM's interrupt table (the
///    address the CPU jumps to on power-up) is different for every known
///    firmware build, and translations don't move it.
///
/// Checked against every real dump on hand (12 retail builds, plus 5 fan
/// translations); all identified correctly.
enum DeviceDetector {
    enum PixIssue { case generalPlus, unsupported }
    struct Result {
        /// Every device this file could be, the best match first.
        let candidates: [TamaDevice]
        /// True when the contents positively identified one device, so the
        /// user doesn't need to be asked.
        let isCertain: Bool
        var pixIssue: PixIssue? = nil
        var best: TamaDevice? { candidates.first }
    }

    static func candidates(forFileSize size: Int, in devices: [TamaDevice]) -> [TamaDevice] {
        devices.filter { $0.romSize == size }
    }

    // MARK: - Short dumps

    /// How far short of the chip size a color-Tama dump may be. Some dumps
    /// in circulation stop a little before the end of the flash chip (the
    /// "IDLE" iD L EN v53 is 2 KB short of 8 MB). The missing tail is erased
    /// flash (0xFF) on every full dump, and original TamaEmu just loads what
    /// the file has, so such a file is the same ROM once padded.
    static let shortDumpSlack = 0x10000

    /// The chip size a slightly short color-Tama dump belongs to, or nil
    /// when the file already matches a size exactly (or is too far off).
    static func paddedSize(forFileSize size: Int, in devices: [TamaDevice]) -> Int? {
        guard candidates(forFileSize: size, in: devices).isEmpty else { return nil }
        return devices
            .filter { $0.family == .ctama && $0.romSize > size && $0.romSize - size <= shortDumpSlack }
            .map(\.romSize).min()
    }

    /// `rom` filled out to `size` with erased flash (0xFF).
    static func padded(_ rom: Data, to size: Int) -> Data {
        guard rom.count < size else { return rom }
        var full = rom
        full.append(Data(repeating: 0xFF, count: size - rom.count))
        return full
    }

    /// What the chip holds, out of a picked file: extra copies or filler
    /// taken off (see DeviceCatalog.wholeDump), a short dump filled out.
    static func normalized(_ file: Data, in devices: [TamaDevice]) -> Data {
        let rom = DeviceCatalog.wholeDump(file)
        guard !rom.starts(with: "SNC7320A".utf8), !rom.starts(with: "PGpssiipps".utf8),
              let size = paddedSize(forFileSize: rom.count, in: devices) else { return rom }
        return padded(rom, to: size)
    }

    /// Stores an imported dump the way it was identified, so everything
    /// that later reads the ROM sees exactly one chip.
    static func normalizeDump(at url: URL, for device: TamaDevice) throws {
        guard device.romSize > 0, device.family != .pix,
              let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              size != device.romSize else { return }
        // Not mapped: the file is replaced below.
        var rom = DeviceCatalog.wholeDump(try Data(contentsOf: url))
        if device.romSize - rom.count <= shortDumpSlack { rom = padded(rom, to: device.romSize) }
        guard rom.count == device.romSize else { return }
        try rom.write(to: url, options: .atomic)
    }

    static func detect(size: Int, rom: Data?, in devices: [TamaDevice]) -> Result {
        // A phone game (.jar): named by its manifest, never by size.
        if let rom, rom.prefix(2) == Data("PK".utf8), let name = J2MEEngine.midletName(rom) {
            if let game = DeviceCatalog.j2meDevice(forMIDletName: name), devices.contains(game) {
                return Result(candidates: [game], isCertain: true)
            }
            return Result(candidates: [], isCertain: false)
        }
        var bySize = candidates(forFileSize: size, in: devices)
        if bySize.contains(where: { $0.family == .smart }) {
            guard let rom, DeviceCatalog.isSmartFirmware(rom) else { return Result(candidates: [], isCertain: false) }
            return Result(candidates: bySize.filter { $0.family == .smart }, isCertain: true)
        }
        // Several unrelated boards also have 8 MiB of flash. Check the
        // Pix boot block before the size-based fallbacks, including on
        // the single-device reimport screen.
        if let rom, rom.starts(with: "SNC7320A".utf8) || rom.starts(with: "PGpssiipps".utf8) {
            let kind = rom.withUnsafeBytes {
                ios_pix_firmware($0.bindMemory(to: UInt8.self).baseAddress, UInt32(clamping: $0.count))
            }
            let id: String
            switch kind {
            case IOS_PIX_WAVE2: id = "pix"
            case IOS_PIX_PARTY: id = "pix-party"
            case IOS_PIX_GENERALPLUS:
                return Result(candidates: [], isCertain: false, pixIssue: .generalPlus)
            default:
                return Result(candidates: [], isCertain: false, pixIssue: .unsupported)
            }
            let matches = bySize.filter { $0.modelID == id }
            return Result(candidates: matches, isCertain: matches.count == 1,
                          pixIssue: matches.isEmpty ? .unsupported : nil)
        }
        bySize.removeAll { $0.family == .pix }
        // Tamagotchi m!x: 8 MB too, told apart by where its vectors sit.
        if let rom, bySize.contains(where: { $0.family == .mix }) {
            if DeviceCatalog.isMixFirmware(rom) {
                return Result(candidates: bySize.filter { $0.family == .mix }, isCertain: true)
            }
            bySize.removeAll { $0.family == .mix }
        }
        // Meets/On firmwares are 8 MB too, but carry their own header, so
        // they're told apart from the color Tamas before anything else.
        if let rom, bySize.contains(where: { $0.family == .t18 }) {
            if DeviceCatalog.isT18Firmware(rom) {
                let editions = bySize.filter { $0.family == .t18 }
                if let id = DeviceCatalog.t18DeviceID(forROM: rom),
                   let match = editions.first(where: { $0.id == id }) {
                    return Result(candidates: [match], isCertain: true)
                }
                // An edition this app hasn't seen: the user picks which.
                return Result(candidates: editions, isCertain: editions.count == 1)
            }
            bySize.removeAll { $0.family == .t18 }
        }
        // The in-store stations start at an address no 8 MB toy does. Checked
        // for reimports too, so a station never replaces a pet's ROM.
        if let rom, rom.count == 0x800000 {
            if DeviceCatalog.isDesignerFirmware(rom) {
                let matches = bySize.filter(\.isDesigner)
                return Result(candidates: matches, isCertain: matches.count == 1)
            }
            bySize.removeAll(where: \.isDesigner)
            let isStation = DeviceCatalog.isStationFirmware(rom)
            bySize.removeAll { $0.isStation != isStation }
            if isStation {
                let known = resetVector(rom).flatMap { knownStations[$0] }
                let matches = known == nil ? bySize : bySize.filter { $0.modelID == known }
                return Result(candidates: matches, isCertain: matches.count == 1)
            }
        }
        // Check the contents even for single-model reimports. A v16 ROM
        // must never be offered as a replacement for a Connection V3.
        if bySize.contains(where: { $0.family == .v3 }) {
            guard let rom, DeviceCatalog.isV3Firmware(rom) else { return Result(candidates: [], isCertain: false) }
            let ura = rom.withUnsafeBytes {
                ios_v3_is_uratama($0.bindMemory(to: UInt8.self).baseAddress, UInt32($0.count))
            }
            let matches = bySize.filter { $0.modelID == (ura ? "uratama" : "connection-v3") }
            return Result(candidates: matches, isCertain: matches.count == 1)
        }
        guard bySize.count > 1, let rom else {
            return Result(candidates: bySize, isCertain: bySize.count == 1)
        }

        // First-generation toys: known dumps have a whole-file fingerprint.
        if bySize.allSatisfy({ $0.family == .v1 }) {
            if let id = DeviceCatalog.v1DeviceID(forROM: rom),
               let match = bySize.first(where: { $0.id == id }) {
                return Result(candidates: [match], isCertain: true)
            }
            return Result(candidates: bySize, isCertain: false)
        }

        guard let vector = resetVector(rom) else {
            return Result(candidates: bySize, isCertain: false)
        }
        let ids = Set(bySize.map(\.id))

        // Narrow by family tag, keeping only devices that could actually
        // be picked at this size.
        var narrowed = ids
        if let family = familyIDs(rom), !family.isDisjoint(with: ids) {
            narrowed = family.intersection(ids)
        }

        let known = knownResetVectors[vector].flatMap { narrowed.contains($0) ? $0 : nil }
        let bestID: String?
        let certain: Bool
        if let known {
            bestID = known
            certain = true
        } else if narrowed.count == 1 {
            bestID = narrowed.first
            certain = true
        } else {
            // Unknown build: guess the device whose known builds start
            // closest to this one. Usually right (code layout barely moves
            // between versions of one model), but the user confirms.
            bestID = narrowed.min { distance(vector, to: $0) < distance(vector, to: $1) }
            certain = false
        }

        // Keep every size match in the list so a wrong guess can still be
        // corrected, but put the best one first and the other likely ones
        // right after it.
        let ordered = bySize.enumerated().sorted { a, b in
            let ra = rank(a.element.id, best: bestID, narrowed: narrowed)
            let rb = rank(b.element.id, best: bestID, narrowed: narrowed)
            return ra != rb ? ra < rb : a.offset < b.offset
        }.map(\.element)
        return Result(candidates: certain ? [ordered[0]] : ordered, isCertain: certain)
    }

    // MARK: - ROM inspection

    /// The power-up jump address: the interrupt table sits at the start of
    /// a 4 MB ROM, and halfway into an 8 MB one (the CPU boots from
    /// 0x02400000 on those, see `ttbr_reset` in device.c).
    private static func resetVector(_ rom: Data) -> UInt32? {
        let offset: Int
        switch rom.count {
        case 0x400000: offset = 0
        case 0x800000: offset = 0x400000
        default: return nil
        }
        let start = rom.startIndex + offset
        return rom[start..<start + 4].enumerated().reduce(UInt32(0)) { acc, pair in
            acc | UInt32(pair.element) << (8 * UInt32(pair.offset))
        }
    }

    private static func familyIDs(_ rom: Data) -> Set<String>? {
        switch rom.count {
        case 0x800000:
            if rom.range(of: Data("t4u_".utf8)) != nil { return ["4u", "4u-plain"] }
            if rom.range(of: Data("idn_".utf8)) != nil { return ["ps"] }
            if rom.range(of: Data("id2_".utf8)) != nil { return ["idl"] }
            return nil
        case 0x400000:
            let tag = Data("ODL_MDP".utf16.flatMap { [UInt8($0 & 0xFF), UInt8($0 >> 8)] })
            return rom.range(of: tag) != nil ? ["id", "id-melody"] : ["plus-color", "plus-color-hexa"]
        default:
            return nil
        }
    }

    /// Reset vectors of the firmware builds this app has been checked
    /// against, and the device each one plays as.
    private static let knownResetVectors: [UInt32: String] = [
        0x024F_6256: "4u",               // 4U+ (Japanese, and the English patch)
        0x024C_680A: "4u-plain",         // 4U
        0x024F_DFE6: "ps",               // P's v56
        0x024B_D18A: "idl",              // iD L 15th Anniversary v54
        0x024C_14F6: "idl",              // iD L Princess Spacey
        0x024C_AA72: "idl",              // iD L English v53 ("IDLE")
        0x00C9_07FA: "id",               // iD v43
        0x00C9_39EA: "id-melody",        // iD Lovely Melody v48
        0x00C2_F0EC: "plus-color",       // Plus Color v040 (and English patches)
        0x00C4_215E: "plus-color-hexa",  // Hexagontchi
    ]

    private static let knownStations: [UInt32: String] = [
        0x00D4_0692: "station-idl",      // Kyushu & Okinawa, Chugoku & Shikoku
        0x00CE_A40A: "station-ps",       // Kanto
    ]

    private static func distance(_ vector: UInt32, to id: String) -> UInt32 {
        knownResetVectors.filter { $0.value == id }.keys
            .map { $0 > vector ? $0 - vector : vector - $0 }
            .min() ?? .max
    }

    private static func rank(_ id: String, best: String?, narrowed: Set<String>) -> Int {
        if id == best { return 0 }
        return narrowed.contains(id) ? 1 : 2
    }
}
