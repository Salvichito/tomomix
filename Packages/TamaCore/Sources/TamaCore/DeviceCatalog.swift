import Foundation
import CTama

/// Which emulator core plays a device. Everything in this catalog used to
/// be `.ctama` implicitly; `.v1` (TamaLib, via TamaLibCore) is the first
/// device family that doesn't speak CTama's `DeviceProfile` C struct at
/// all, so it needs its own, non-`fileprivate` way to build a `TamaDevice`.
public enum TamaDeviceFamily: Hashable, Sendable {
    case ctama
    case v1
    case t7
    /// Tamagotchi Meets / On (T18Emu, via T18EmuCore).
    case t18
    /// Tamagotchi Connection V3 and Uratama (V3EmuCore).
    case v3
    /// Tamagotchi m!x (TryTheSauceBoss's tamagotchi-libretro colour core,
    /// via MixEmuCore).
    case mix
    case smart
    case pix
    /// Old-phone Java games (.jar), played by the J2ME core
    /// (Packages/J2MECore). The player supplies the .jar.
    case j2me
    /// Tomomix, the built-in original pet: no ROM, no emulator core. Its
    /// rules live in the app (TamaEmu/Tomomix), not in this package.
    case tomomix

    /// The color devices (the app's LCDView draws their screen): Sharp
    /// pixels and LCD Screen Effect apply to them, in the app and on the
    /// widget. A new color family belongs here.
    public var usesLCDView: Bool {
        switch self {
        case .ctama, .t18, .mix, .smart, .pix: true
        case .v1, .t7, .v3, .j2me, .tomomix: false
        }
    }

    /// The black-and-white dot screens. Their saved picture has hairline
    /// gaps between dots, so small copies (widget, drawer, Settings) must
    /// be shrunk smoothly: nearest-neighbour drops some lines and not others.
    public var hasDotGrid: Bool {
        switch self {
        case .v1, .t7, .v3: true
        default: false
        }
    }
}

public struct TamaDevice: Identifiable, Hashable, Sendable {
    /// This one Tama's own name on disk: its ROM, saves, backups and
    /// settings are all filed under it. The first Tama of a model uses the
    /// model's id; a second copy of the same model is "<model>~2", and so
    /// on (see `DeviceCatalog.copy(of:number:)`). Never use it to ask
    /// "which toy is this?" -- that's `modelID`.
    public let id: String
    /// Which toy this is ("angel", "tamagotchi-friends", …): what every
    /// per-model rule (icons, link pairs, owner name, downloads) keys on.
    /// The same for every copy of a model.
    public let modelID: String
    /// The name shown for this Tama: the player's own name for it if they
    /// gave one, else the model's name (plus a number on later copies).
    public let title: String
    /// The toy's own name, the same for every copy.
    public let modelTitle: String
    /// 1 for the first Tama of a model, 2 for the second copy, and so on.
    public let copyNumber: Int
    /// Expected size, in bytes, of this device's ROM dump — the only thing
    /// about a `.bin` file we can check before the user tells us what it is.
    /// Several devices share the same size, so it narrows candidates rather
    /// than uniquely identifying one.
    public let romSize: Int
    public let family: TamaDeviceFamily
    /// Tamagotchi Some, the Korean Meets: Korean text, and no phone app
    /// (so no app marriages or Mixing Meets).
    public var isSome: Bool { modelID.hasPrefix("some-") }
    /// One of the stations that stood in Japanese shops (CTama's station.c).
    /// No pet lives in it: nothing to look after, catch up on or be told about.
    public var isStation: Bool { modelID.hasPrefix("station-") }
    /// The P's Pocket Designer: a station inside, but the player's own toy,
    /// with a touch screen, one button (the heart, our A) and a clock.
    public var isDesigner: Bool { modelID == "station-designer" }
    /// Its clock is the player's to set, and goes on while the app is closed.
    /// A shop's station has none.
    public var keepsClock: Bool { !isStation || isDesigner }
    /// The picture CTama draws, in its own pixels. A station's is wide.
    public var lcdWidth: Int { isStation ? Int(PANEL_MAX_W) : Int(PANEL_W) }
    public var lcdHeight: Int { isStation ? Int(PANEL_MAX_H) : Int(PANEL_H) }

    fileprivate init(profile: UnsafePointer<DeviceProfile>) {
        self.init(id: String(cString: profile.pointee.name),
                  title: String(cString: profile.pointee.title),
                  romSize: Int(profile.pointee.rom_size),
                  family: .ctama)
    }

    fileprivate init(id: String, title: String, romSize: Int, family: TamaDeviceFamily) {
        self.id = id
        self.modelID = id
        self.title = title
        self.modelTitle = title
        self.copyNumber = 1
        self.romSize = romSize
        self.family = family
    }

    private init(model: TamaDevice, id: String, title: String, copyNumber: Int) {
        self.id = id
        self.modelID = model.modelID
        self.title = title
        self.modelTitle = model.modelTitle
        self.copyNumber = copyNumber
        self.romSize = model.romSize
        self.family = model.family
    }

    /// The name shown when the player hasn't named this Tama: the model's
    /// name, with a number from the second copy on ("Tamagotchi iD L 2").
    public var defaultTitle: String {
        copyNumber > 1 ? "\(modelTitle) \(copyNumber)" : modelTitle
    }

    /// This Tama as copy `number` of its model, under its default name.
    fileprivate func asCopy(_ number: Int) -> TamaDevice {
        let id = number > 1 ? modelID + DeviceCatalog.copySeparator + String(number) : modelID
        let copy = TamaDevice(model: self, id: id, title: "", copyNumber: number)
        return copy.withTitle(nil)
    }

    /// The same Tama shown under `name` (nil or blank: its default name).
    public func withTitle(_ name: String?) -> TamaDevice {
        let trimmed = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return TamaDevice(model: self, id: id, title: trimmed.isEmpty ? defaultTitle : trimmed, copyNumber: copyNumber)
    }
}

/// The names players give their Tamas, kept in the App Group so the widget
/// shows them too. Keyed by `TamaDevice.id`, so each copy has its own.
public enum TamaNames {
    private static let defaults = UserDefaults(suiteName: "group.com.fluorescente.TamaEmu")

    /// "mary" is saved as "Mary", for anything a player names. The toys that
    /// are written small, "iD" and "m!x", stay as they are. Not while typing:
    /// that breaks keyboards that compose letters, like the Japanese one.
    public static func capitalized(_ name: String) -> String {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let first = name.prefix(1).uppercased()
        guard first.count == 1, !name.hasPrefix("iD"), !name.hasPrefix("m!x") else { return name }
        return first + name.dropFirst()
    }

    private static func key(_ id: String) -> String { "tamaName." + id }

    public static func name(for id: String) -> String? {
        defaults?.string(forKey: key(id))
    }

    public static func setName(_ name: String?, for id: String) {
        let trimmed = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if trimmed.isEmpty {
            defaults?.removeObject(forKey: key(id))
        } else {
            defaults?.set(trimmed, forKey: key(id))
        }
    }
}

/// Devices with no CTama `DeviceProfile` to read from, listed by hand. Kept
/// tiny and separate from device.c's table on purpose — these aren't
/// CTama devices at all, just entries this catalog also hands out.
private let v1Devices: [TamaDevice] = [
    // id stays "p1" -- it's the on-disk save-path key, not shown to the
    // user. The title is what needed fixing: this core plays both P1 and
    // P2 ROMs (same chip generation, same romSize), so "(P1)" overclaimed.
    TamaDevice(id: "p1", title: "Tamagotchi (Original)", romSize: 12288, family: .v1),
    // The same core's bigger chip (E0C6S48): 16 KB ROMs. They all share one
    // size, so the import tells them apart by content -- see
    // `v1DeviceID(forROM:)` below.
    TamaDevice(id: "angel", title: "Tamagotchi Angel", romSize: 16384, family: .v1),
    TamaDevice(id: "morino", title: "Tamagotchi Morino", romSize: 16384, family: .v1),
    TamaDevice(id: "umino", title: "Tamagotchi Umino", romSize: 16384, family: .v1),
    TamaDevice(id: "genjintch", title: "Genjintch", romSize: 16384, family: .v1),
    TamaDevice(id: "tamaotch", title: "Tamaotch", romSize: 16384, family: .v1),
    TamaDevice(id: "mothra", title: "Mothra Tamagotchi", romSize: 16384, family: .v1),
    TamaDevice(id: "yasashii", title: "Yasashii Tamagotchi", romSize: 16384, family: .v1),
    TamaDevice(id: "digimon-v1", title: "Digital Monster Ver. 1", romSize: 16384, family: .v1),
    TamaDevice(id: "digimon-v2", title: "Digital Monster Ver. 2", romSize: 16384, family: .v1),
    TamaDevice(id: "digimon-v3", title: "Digital Monster Ver. 3", romSize: 16384, family: .v1),
    // Rurounik's own 128 KB program for the same chip, not a dump of the 1998
    // toy (see IOS_HAL_MODEL_SANTACLAUTCH). The only .v1 ROM of this size.
    TamaDevice(id: "santaclautchi", title: "Santaclautchi", romSize: 131072, family: .v1),
]

/// Known `.v1` ROM dumps by content fingerprint (`DeviceCatalog.romFingerprint`)
/// -> the device id that plays them. The fingerprints for every ROM but
/// Mothra's are the ones Paramix Studio's own ROM detection uses
/// (mameise/Paramix-Studio, `V1_NAMES` in src/emu.js), so a dump it
/// recognises is recognised here too.
private let v1ROMFingerprints: [UInt32: String] = [
    0x1A03E02A: "p1",        // P1 (Japanese)
    0xEF932FA1: "p1",        // P1 (English)
    0xF0A58E57: "p1",        // P2
    0xD1BF093B: "angel",
    0x4E0B9922: "morino",
    0x0809B7FA: "umino",
    0x02E0C792: "genjintch",
    0x5E1091E3: "tamaotch",
    0x9EBAAAF8: "mothra",
    0xDFEA1952: "yasashii",
    0x58200E73: "digimon-v1",
    0x55DF2A89: "digimon-v2",
    0xD32D442C: "digimon-v3",
    0x9F36140C: "santaclautchi", // R53
    // Fan translations into English that go around online.
    0x93602DF4: "angel",
    0xB77A4634: "morino",
    0x98AF5FBD: "umino",
    0x0557F5CD: "genjintch",
    0xB1D75AA1: "tamaotch",
    0x7F9045CB: "mothra",
]

/// Same reasoning as `v1Devices` -- T7Emu (via T7EmuCore) speaks neither
/// CTama's `DeviceProfile` nor TamaLib's HAL. The two sizes are distinct
/// (640 KB vs. 768 KB), so romSize alone tells them apart during import,
/// same as every other device in this catalog.
private let t7Devices: [TamaDevice] = [
    TamaDevice(id: "tamago", title: "Tama-Go", romSize: 640 * 1024, family: .t7),
    TamaDevice(id: "tamagotchi-friends", title: "Tamagotchi Friends", romSize: 768 * 1024, family: .t7),
]

/// On since 2026-11-23, after a play-test pass fixed saving/resuming,
/// timing and catch-up speed (see Packages/T7EmuCore/CREDITS.md). Kept
/// as a switch: setting it to `false` hides Tama-Go/Friends from import
/// again (`DeviceDetector` only matches against `all()`), while
/// `find(name:)` still resolves `.t7` ids, so the rest of the T7 code
/// stays intact and compiling.
private let t7Enabled = true

/// Tamagotchi Meets / On (T18Emu, via T18EmuCore): one device per
/// edition, since each is its own firmware and save. All are 8 MB, like
/// the P's and 4U, so the import tells them apart by content: the "SPII"
/// header marks the family, and a fingerprint of the program code names the
/// edition (`t18DeviceID(forROM:)`).
private let t18Devices: [TamaDevice] = [
    TamaDevice(id: "on-fairy", title: "Tamagotchi On (Fairy)", romSize: 0x800000, family: .t18),
    TamaDevice(id: "on-magic", title: "Tamagotchi On (Magic)", romSize: 0x800000, family: .t18),
    TamaDevice(id: "on-wonder-garden", title: "Tamagotchi On (Wonder Garden)", romSize: 0x800000, family: .t18),
    TamaDevice(id: "meets-fairy", title: "Tamagotchi Meets (Fairy)", romSize: 0x800000, family: .t18),
    TamaDevice(id: "meets-magical", title: "Tamagotchi Meets (Magical)", romSize: 0x800000, family: .t18),
    TamaDevice(id: "meets-magical-v61", title: "Tamagotchi Meets (Magical v61)", romSize: 0x800000, family: .t18),
    TamaDevice(id: "meets-pastel", title: "Tamagotchi Meets (Pastel)", romSize: 0x800000, family: .t18),
    TamaDevice(id: "meets-sanrio", title: "Tamagotchi Meets (Sanrio)", romSize: 0x800000, family: .t18),
    TamaDevice(id: "meets-sweets", title: "Tamagotchi Meets (Sweets)", romSize: 0x800000, family: .t18),
    TamaDevice(id: "meets-fantasy", title: "Tamagotchi Meets (Fantasy)", romSize: 0x800000, family: .t18),
    // The Korean edition. Same hardware and game, its own letters, and no
    // APP entry in its connection menu (no phone app marriages).
    TamaDevice(id: "some-fairy", title: "Tamagotchi Some (Fairy)", romSize: 0x800000, family: .t18),
    TamaDevice(id: "some-magical", title: "Tamagotchi Some (Magical)", romSize: 0x800000, family: .t18),
]

/// FNV-1a 64 over the first 0x1E0000 bytes (the program code, which a
/// dump's own save data never touches) -> edition. The same fingerprint
/// nijiiro-egg (oreo-fox, MIT) uses to name these dumps; all ten checked
/// against real dumps 2026-11-27. The v61 Magical build isn't in that
/// project's list (its file is dated 2018-05-18).
private let t18CodeFingerprints: [UInt64: String] = [
    0xD780_5452_8833_EB90: "on-fairy",          // EN v057
    0x8313_24F3_B2FA_6768: "on-magic",          // EN v058
    0xA38D_22B6_76C5_3108: "on-wonder-garden",  // EN v063
    0x7056_A91C_C05E_227F: "meets-fairy",       // JP v030
    0x4089_9249_C2E4_6D53: "meets-magical",     // JP v031
    0x6EC1_D7DD_380F_3378: "meets-magical-v61", // JP v061
    0xA6FF_6D03_28E7_0278: "meets-pastel",      // JP v055
    0x3A68_A53E_2DB1_64B2: "meets-sanrio",      // JP v056
    0x28AD_63C3_4FA9_E369: "meets-sweets",      // JP v062
    0xEA18_7BF0_CBFA_04F3: "meets-fantasy",     // JP v047
    0x7E55_38CD_5BFC_A4B6: "some-fairy",        // KO
    0x4618_0DCB_FEBF_4D27: "some-magical",      // KO
    // Fan translations into English that go around online.
    0x7C17_D59A_2D00_1BF7: "meets-fairy",
    0xEE14_938B_C89A_315E: "meets-magical",
    0xF2A9_34C0_D124_DC69: "meets-pastel",
    0xCE42_4CA1_5AD9_B377: "meets-sanrio",
    0x60BC_F33C_1E6D_841A: "meets-sweets",
    0xA25E_1637_47F3_D418: "meets-fantasy",
]

/// Phone games (.jar), told apart by their manifest's MIDlet-Name, not by
/// size (a .jar's size says nothing); see `j2meDevice(forMIDletName:)`.
private let j2meDevices: [TamaDevice] = [
    TamaDevice(id: "tamagotchi-monster", title: "Tamagotchi Monster", romSize: 0, family: .j2me),
]
private let j2meNames: [String: String] = ["Tamagotchi Monster": "tamagotchi-monster"]

/// Both use the SPLB32 core. The importer checks the Uratama v16 fingerprint.
private let v3Devices: [TamaDevice] = [
    TamaDevice(id: "connection-v3", title: "Tamagotchi Connection V3", romSize: 0x80000, family: .v3),
    TamaDevice(id: "uratama", title: "Tamagotchi Uratama", romSize: 0x80000, family: .v3),
]

/// Tamagotchi m!x (via MixEmuCore). 8 MB like the color Tamas and the
/// Meets/On, so the import tells it apart by content (`isMixFirmware`).
private let mixDevices: [TamaDevice] = [
    TamaDevice(id: "mix", title: "Tamagotchi m!x", romSize: 0x800000, family: .mix),
]

private let smartDevice = TamaDevice(id: "smart", title: "Tamagotchi Smart", romSize: 0x1000000, family: .smart)
private let pixDevices = [
    TamaDevice(id: "pix", title: "Tamagotchi Pix", romSize: 0x800000, family: .pix),
    TamaDevice(id: "pix-party", title: "Tamagotchi Pix Party", romSize: 0x800000, family: .pix),
]

public enum DeviceCatalog {
    /// Smart SPI boot header, sometimes preceded by a 1 KiB prefix.
    public static func isSmartFirmware(_ rom: Data) -> Bool {
        guard rom.count == smartDevice.romSize else { return false }
        let header = "GP-SPIF-HEADER--".utf8
        guard let offset = [0, 1024].first(where: { rom.dropFirst($0).starts(with: header) }) else { return false }
        let start = rom.startIndex + offset
        let expected = rom[(start + 32)..<(start + 36)].reversed().reduce(0) { ($0 << 8) | Int($1) }
        return expected == rom[(start + 0x80)..<(start + 0xe000)].reduce(0) { $0 + Int($1) }
    }

    /// The built-in pet. Not part of `all()`, which lists devices a ROM
    /// can be imported for.
    public static let tomomix = TamaDevice(id: "tomomix", title: "Tomomix Original", romSize: 0, family: .tomomix)

    public static func all() -> [TamaDevice] {
        var result: [TamaDevice] = []
        var i: Int = 0
        while let p = device_at(i) {
            result.append(TamaDevice(profile: p))
            i += 1
        }
        result.append(contentsOf: v1Devices)
        if t7Enabled {
            result.append(contentsOf: t7Devices)
        }
        result.append(contentsOf: t18Devices)
        result.append(contentsOf: v3Devices)
        result.append(contentsOf: mixDevices)
        result.append(smartDevice)
        result.append(contentsOf: pixDevices)
        result.append(contentsOf: j2meDevices)
        return result
    }

    /// Between a model's id and the copy number in a later copy's id
    /// ("idl~2"). No model id contains it.
    public static let copySeparator = "~"

    /// A Tama's id split into its model's id and its copy number.
    public static func parse(_ id: String) -> (modelID: String, copyNumber: Int) {
        guard let range = id.range(of: copySeparator, options: .backwards),
              let number = Int(id[range.upperBound...]), number > 1 else { return (id, 1) }
        return (String(id[..<range.lowerBound]), number)
    }

    /// Copy `number` of a model (1 is the model's own first Tama), under
    /// the name the player gave it, if any.
    public static func copy(of model: TamaDevice, number: Int) -> TamaDevice {
        let device = model.asCopy(max(1, number))
        return device.withTitle(TamaNames.name(for: device.id))
    }

    /// The Tama with this id -- a model's first Tama or a later copy --
    /// under the name the player gave it, if any.
    public static func find(name: String) -> TamaDevice? {
        let (modelID, number) = parse(name)
        guard let model = findModel(modelID), model.family != .tomomix || number == 1 else { return nil }
        return copy(of: model, number: number)
    }

    /// The model itself, by its own id.
    public static func findModel(_ name: String) -> TamaDevice? {
        if name == tomomix.id {
            return tomomix
        }
        if let v1 = v1Devices.first(where: { $0.id == name }) {
            return v1
        }
        if let t7 = t7Devices.first(where: { $0.id == name }) {
            return t7
        }
        if let t18 = t18Devices.first(where: { $0.id == name }) {
            return t18
        }
        if let v3 = v3Devices.first(where: { $0.id == name }) {
            return v3
        }
        if name == smartDevice.id { return smartDevice }
        if let pix = pixDevices.first(where: { $0.id == name }) { return pix }
        if let mix = mixDevices.first(where: { $0.id == name }) {
            return mix
        }
        if let game = j2meDevices.first(where: { $0.id == name }) {
            return game
        }
        guard let p = device_find(name) else { return nil }
        return TamaDevice(profile: p)
    }

    /// 32-bit FNV-1a over the raw ROM bytes -- cheap, and the same
    /// fingerprint Paramix Studio uses for these ROMs.
    public static func romFingerprint<Bytes: Sequence>(_ bytes: Bytes) -> UInt32 where Bytes.Element == UInt8 {
        var hash: UInt32 = 2166136261
        for byte in bytes {
            hash = (hash ^ UInt32(byte)) &* 16777619
        }
        return hash
    }

    /// The `.v1` device a ROM dump is known to be, or nil for a dump this
    /// catalog has no fingerprint for (the user then picks by hand, same
    /// as any other ambiguous size).
    public static func v1DeviceID(forROM bytes: some Sequence<UInt8>) -> String? {
        v1ROMFingerprints[romFingerprint(bytes)]
    }

    /// The English first-generation ROMs, by fingerprint: the official P1 and
    /// fan translations that go around online. Same as Android RomText.
    private static let englishV1Fingerprints: Set<UInt32> = [
        0xEF932FA1, // P1
        0xD17D9D11, // P1, card game
        0xAE122F8F, // P1, card game and grave
        0xEAE01F6D, // P1, Oyajitchi
        0x841D8FEB, // P1, Bill
        0x29DFF96C, // P2 (US)
        0x175ECCDB, // P2, first eggs
        0xBE55D4D1, // P2, second eggs
        0xC6161BF3, // P2, first eggs, slots game
        0xD3A3786A, // P2, second eggs, slots game
        0x93602DF4, // Angel
        0xB77A4634, // Morino
        0x98AF5FBD, // Umino
        0x0557F5CD, // Genjintch
        0xB1D75AA1, // Tamaotch
        0x7F9045CB, // Mothra
    ]

    public static func isEnglishV1(_ rom: some Sequence<UInt8>) -> Bool {
        englishV1Fingerprints.contains(romFingerprint(rom))
    }

    /// A Tamagotchi Paradise dump. No core plays it, but it's as big as a
    /// Smart's, so the import says what it is instead of calling it damaged.
    public static func isParadiseFirmware(_ rom: Data) -> Bool {
        rom.starts(with: "SONIXDEV".utf8)
    }

    /// An 8 MB Meets/On firmware: "SPII" header, entry 0x2000000C (the
    /// same test Paramix Studio's t18Detect makes).
    public static func isT18Firmware(_ rom: Data) -> Bool {
        guard rom.count == 0x800000 else { return false }
        let b = [UInt8](rom.prefix(8))
        return b[0] == 0x53 && b[1] == 0x50 && b[2] == 0x49 && b[3] == 0x49
            && b[4] == 0x0C && b[5] == 0x00 && b[6] == 0x00 && b[7] == 0x20
    }

    /// The Meets/On edition a firmware dump is, or nil for a build this
    /// catalog doesn't know (the user then picks the edition).
    public static func t18DeviceID(forROM rom: Data) -> String? {
        guard isT18Firmware(rom) else { return nil }
        var hash: UInt64 = 0xCBF2_9CE4_8422_2325
        rom.withUnsafeBytes { raw in
            for byte in raw.prefix(0x1E_0000) {
                hash = (hash ^ UInt64(byte)) &* 0x0000_0100_0000_01B3
            }
        }
        return t18CodeFingerprints[hash]
    }

    /// A 512 KB V3-family dump: the reset vector (last bytes of the
    /// fixed bank, ROM 0x7FFC) points into that bank, 0xC000-0xFFF9. Same
    /// test as ios_v3_is_firmware.
    public static func isV3Firmware(_ rom: Data) -> Bool {
        guard rom.count == 0x80000 else { return false }
        let at = rom.startIndex + 0x7FFC
        let reset = Int(rom[at]) | Int(rom[at + 1]) << 8
        return reset >= 0xC000 && reset < 0xFFFA
    }

    /// An 8 MB Tamagotchi m!x flash dump (mx29lv640et.u4): its vectors sit
    /// at the start of the flash (CPU 0x2000000), not at 0x400000 as on the
    /// iD / P's / 4U. Same test as ios_mix_is_firmware.
    public static func isMixFirmware(_ rom: Data) -> Bool {
        guard rom.count == 0x800000 else { return false }
        func le32(_ o: Int) -> UInt32 {
            let i = rom.startIndex + o
            return UInt32(rom[i]) | UInt32(rom[i + 1]) << 8 | UInt32(rom[i + 2]) << 16 | UInt32(rom[i + 3]) << 24
        }
        let idReset = le32(0x400000), idDefault = le32(0x400004)
        if (0x2400000..<0x2800000).contains(idReset), idReset & 1 == 0, (0x2400000..<0x2800000).contains(idDefault) {
            return false
        }
        let reset = le32(0), fallback = le32(4)
        let flash: Range<UInt32> = 0x2000000..<0x2800000
        return flash.contains(reset) && reset & 1 == 0 && flash.contains(fallback)
    }

    /// Whether the power-up addresses at `at` point into `flash`.
    private static func boots(_ rom: Data, _ at: Int, _ flash: Range<UInt32>) -> Bool {
        func le32(_ o: Int) -> UInt32 {
            let i = rom.startIndex + o
            return UInt32(rom[i]) | UInt32(rom[i + 1]) << 8 | UInt32(rom[i + 2]) << 16 | UInt32(rom[i + 3]) << 24
        }
        return flash.contains(le32(at)) && le32(at) & 1 == 0 && flash.contains(le32(at + 4))
    }

    /// An 8 MB in-store station: it starts halfway into the chip like the
    /// iD L and the P's, but at the address the 4 MB toys use. One of those
    /// stored twice looks the same there, and in the first half too.
    public static func isStationFirmware(_ rom: Data) -> Bool {
        let flash: Range<UInt32> = 0xC00000..<0x1000000
        return rom.count == 0x800000 && boots(rom, 0x400000, flash) && !boots(rom, 0, flash)
    }

    /// The P's Pocket Designer starts where the iD L and the P's do, so it's
    /// told by the exact address.
    public static func isDesignerFirmware(_ rom: Data) -> Bool {
        rom.count == 0x800000 && rom.dropFirst(0x400000).prefix(4).elementsEqual([0x94, 0x9F, 0x40, 0x02] as [UInt8])
    }

    /// Whether the file is exactly one chip of a toy that can be told by its
    /// contents: a 4 MB or 8 MB color toy (where its power-up addresses
    /// point), a station, m!x, Meets/On, Smart.
    private static func isWholeChip(_ rom: Data) -> Bool {
        switch rom.count {
        case 0x400000: return boots(rom, 0, 0xC00000..<0x1000000)
        case 0x800000: return boots(rom, 0x400000, 0x2400000..<0x2800000) || isStationFirmware(rom) || isMixFirmware(rom) || isT18Firmware(rom)
        case 0x1000000: return isSmartFirmware(rom)
        default: return false
        }
    }

    /// The chip's own contents out of a dump that holds more. Modded and
    /// older dumps come as the ROM repeated to fill a bigger chip (a 4 MB
    /// Plus Color twice in 8 MB), with blank filler after it, or with a few
    /// extra bytes at either end. Only when what's left is clearly a known
    /// toy; anything else comes back unchanged. Same as Android
    /// Catalog.wholeDump.
    public static func wholeDump(_ rom: Data) -> Data {
        if rom.starts(with: "SNC7320A".utf8) || rom.starts(with: "PGpssiipps".utf8)
            || rom.starts(with: "PK".utf8) || isWholeChip(rom) { return rom }
        for size in [0x400000, 0x800000, 0x1000000] {
            let extra = rom.count - size
            guard extra > 0 else { break }
            let filler = extra <= 0x1000 || rom.withUnsafeBytes { (bytes: UnsafeRawBufferPointer) -> Bool in
                // Each byte equal to the next through the end: all one value.
                let blank = (bytes[size] == 0 || bytes[size] == 0xFF)
                    && memcmp(bytes.baseAddress! + size, bytes.baseAddress! + size + 1, extra - 1) == 0
                // Each byte equal to the one a chip earlier: the ROM again.
                return blank || memcmp(bytes.baseAddress!, bytes.baseAddress! + size, extra) == 0
            }
            if filler {
                let first = Data(rom.prefix(size))
                if isWholeChip(first) { return first }
            }
            if extra <= 0x1000 {
                let last = Data(rom.suffix(size))
                if isWholeChip(last) { return last }
            }
        }
        return rom
    }

    /// The phone game a .jar's MIDlet-Name belongs to, or nil if unknown.
    public static func j2meDevice(forMIDletName name: String) -> TamaDevice? {
        j2meNames[name].flatMap { id in j2meDevices.first { $0.id == id } }
    }

    public static func defaultDevice() -> TamaDevice {
        TamaDevice(profile: device_default())
    }
}
