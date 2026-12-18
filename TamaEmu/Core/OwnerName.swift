import Foundation
import TamaCore

/// Settings → "Your Name": writes the owner's name straight into a Tama's
/// memory, so it can be changed without the toy's letter-by-letter entry.
///
/// Found headless 2026-11-26 (same tools as the points hack): fresh setups
/// with names differing by one letter, compared byte by byte; each spot
/// confirmed by writing a name and seeing the toy use it (the color Tamas
/// greet their owner by name in a speech bubble; 4U/4U+ show it on
/// PROFILE; Tama-Go on Info → USER NAME), still there a minute later.
/// Meets/On (2026-11-28): same method; PROFILE showed "SALVI 01" on the
/// English On and "さるびサA0" on Meets.
/// Letter tables were read off the toy's own screen, one code at a time.
///
/// Not supported: first-gen models (no owner name), Tamagotchi Friends
/// (its name never shows anywhere the app can reach; it's only sent in a
/// bump, which isn't emulated), Tomomix (has its own name fields).
enum OwnerName {
    enum Format {
        /// iD family, P's, Plus Color, Hexagontchi: 5 bytes, hiragana
        /// table, unused letters filled with 108 (blank).
        case kana5(offset: Int)
        /// iD L English ("IDLE", v53): the same 5-byte spot style, but its
        /// letters are A–Z and symbols (the 4U's codes), not hiragana.
        case latin5(offset: Int)
        /// 4U and 4U+: up to 8 letters, each stored as the pair (4, code),
        /// then (0, 0). Hiragana, katakana, A–Z, 0–9.
        case pairs8(offset: Int)
        /// Tama-Go: up to 8 bytes in work RAM, A–Z, 0–9, . ! ?, then 0.
        case tamaGo
        /// Meets/On: the 4U's layout and letter codes, in the game's Param
        /// block (+0x7A). The first byte of each pair is 4 on Meets and 8
        /// on the English On (as each toy writes it at setup). The English
        /// On only has A–Z and 0–9 (its letter strips have no kana).
        case t18(page: UInt8, latinOnly: Bool)
        /// Connection V3: 5 letters, A–Z ! ?, its own codes (ios_v3.h).
        case v3
    }

    static func format(for deviceID: String) -> Format? {
        switch deviceID {
        case "plus-color": .kana5(offset: 45841)
        case "plus-color-hexa": .kana5(offset: 45845)
        case "id", "id-melody": .kana5(offset: 45986)
        case "idl": .kana5(offset: 46085)  // also Princess Spacey
        // The English iD L is its own firmware build, and its memory sits
        // 32 bytes further on (found headless 2026-12-06: the toy greeted
        // "SALVI", ".!?♥★", "♪~…," and "0129" after a write here).
        case RomLayout.idlEnglish: .latin5(offset: 46117)
        case "ps": .kana5(offset: 5295)  // A0 RAM 0x1307; see ps_repair_month in periph.c
        case "4u": .pairs8(offset: 5044)   // 4U+ (Japanese and English patch)
        case "4u-plain": .pairs8(offset: 5308)
        case "tamago": .tamaGo
        case "connection-v3": .v3
        case "on-fairy", "on-magic", "on-wonder-garden": .t18(page: 8, latinOnly: true)
        case "meets-fairy", "meets-magical", "meets-magical-v61", "meets-pastel",
             "meets-sanrio", "meets-sweets", "meets-fantasy": .t18(page: 4, latinOnly: false)
        default: nil
        }
    }

    static func supports(_ deviceID: String) -> Bool { format(for: deviceID) != nil }

    static func maxLength(for deviceID: String) -> Int {
        switch format(for: deviceID) {
        case .kana5, .latin5: 5
        case .v3: 5
        default: 8
        }
    }

    /// What the user can type, for the prompt.
    static func hint(for deviceID: String) -> String {
        switch format(for: deviceID) {
        case .kana5:
            String(localized: "Up to 5 letters. This device only has hiragana: type in Japanese, or in English letters (\"sarubi\" becomes さるび).")
        case .latin5:
            String(localized: "Up to 5 letters: A–Z, numbers, and . , ! ? ~ ♥ ★ ♪")
        case .pairs8, .t18(_, false):
            String(localized: "Up to 8 letters: A–Z, numbers, hiragana or katakana.")
        case .t18(_, true):
            String(localized: "Up to 8 letters: A–Z and numbers.")
        case .tamaGo:
            String(localized: "Up to 8 letters: A–Z, numbers, and . ! ?")
        case .v3:
            String(localized: "Up to 5 letters: A–Z, ! and ?")
        case nil:
            ""
        }
    }

    enum EncodeError: Error {
        case empty
        case tooLong(max: Int)
        case unsupported(String)

        var message: String {
            switch self {
            case .empty: String(localized: "Type a name first.")
            case .tooLong(let max): String(localized: "That's too long: this device allows \(max) letters.")
            case .unsupported(let chars):
                String(localized: "This device can't show: ") + chars.map { $0 == " " ? String(localized: "spaces") : String($0) }.joined(separator: " ")
            }
        }
    }

    /// The bytes to write at the model's spot (the whole field, padding
    /// included).
    static func encode(_ text: String, deviceID: String) -> Result<[UInt8], EncodeError> {
        guard let format = format(for: deviceID) else { return .failure(.unsupported(text)) }
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return .failure(.empty) }

        switch format {
        case .kana5:
            // Romaji and katakana both become hiragana (the only kana here).
            // No ヴ here: "v" is read as "b" (Salvi → さるび), and the old
            // kana ゐ/ゑ the transform can produce become い/え.
            let romaji = trimmed.lowercased().replacingOccurrences(of: "v", with: "b")
            var kana = romaji.applyingTransform(.latinToHiragana, reverse: false) ?? romaji
            kana = kana.replacingOccurrences(of: "ゐ", with: "い").replacingOccurrences(of: "ゑ", with: "え")
            kana = kana.applyingTransform(.hiraganaToKatakana, reverse: true) ?? kana
            return codes(for: kana, table: kanaTable, max: 5).map { codes in
                codes.map(UInt8.init) + Array(repeating: 108, count: 5 - codes.count)
            }
        case .latin5:
            return codes(for: trimmed.uppercased(), table: idlEnglishTable, max: 5).map { codes in
                codes.map(UInt8.init) + Array(repeating: 108, count: 5 - codes.count)
            }
        case .pairs8:
            return codes(for: trimmed.uppercased(), table: fourUTable, max: 8).map { codes in
                var bytes: [UInt8] = []
                for code in codes { bytes += [4, UInt8(code)] }
                bytes += Array(repeating: 0, count: 18 - bytes.count)
                return bytes
            }
        case .t18(let page, let latinOnly):
            return codes(for: trimmed.uppercased(), table: latinOnly ? onTable : fourUTable, max: 8).map { codes in
                var bytes: [UInt8] = []
                for code in codes { bytes += [page, UInt8(code)] }
                bytes += Array(repeating: 0, count: 18 - bytes.count)
                return bytes
            }
        case .tamaGo:
            return codes(for: trimmed.uppercased(), table: tamaGoTable, max: 8).map { codes in
                codes.map(UInt8.init) + Array(repeating: 0, count: 8 - codes.count)
            }
        case .v3:
            return encodeV3(trimmed, max: 5)
        }
    }

    private static func codes(for text: String, table: [Character: Int], max: Int) -> Result<[Int], EncodeError> {
        var result: [Int] = []
        var missing: [Character] = []
        for ch in text {
            if let code = table[ch] { result.append(code) } else if !missing.contains(ch) { missing.append(ch) }
        }
        if !missing.isEmpty { return .failure(.unsupported(String(missing))) }
        if result.count > max { return .failure(.tooLong(max: max)) }
        return .success(result)
    }

    /// Connection V3 pet's name (Settings → Pet's Name): 5 letters, same
    /// codes as its owner name. Shown on Status → NAME and sent in links.
    static let v3PetNameHint = String(localized: "Up to 5 letters: A–Z, ! and ?")

    static func encodeV3PetName(_ text: String) -> Result<[UInt8], EncodeError> {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return .failure(.empty) }
        return encodeV3(trimmed, max: 5)
    }

    private static func encodeV3(_ text: String, max: Int) -> Result<[UInt8], EncodeError> {
        codes(for: text.uppercased(), table: v3Table, max: max).map { codes in
            codes.map(UInt8.init) + Array(repeating: 0, count: max - codes.count)
        }
    }

    // MARK: - Letter tables

    private static func table(_ runs: [(start: Int, chars: String)]) -> [Character: Int] {
        var t: [Character: Int] = [:]
        for run in runs {
            for (i, ch) in run.chars.enumerated() where t[ch] == nil { t[ch] = run.start + i }
        }
        return t
    }

    /// Shared by every color model, codes 1–107 (also the 4U's first 107).
    private static let kanaRuns: [(start: Int, chars: String)] = [
        (1, "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん"),
        (47, "ぁぃぅぇぉっゃゅょ"),
        (56, "がぎぐげござじずぜぞだぢづでどばびぶべぼぱぴぷぺぽ"),
        (81, "ー〜…、。()「」.・!?&○×♥"),
        (99, "★"),
        (101, "♪"),
        // Common look-alikes typed on iPhone keyboards.
        (81, "-"), (82, "~"), (86, "（）"), (90, "．"), (92, "！？"), (94, "＆"), (97, "❤"),
    ]

    /// Connection V3, in the toy's own letter order (A–J, !, ?, K–Z): read
    /// off its Status pages one code at a time (2026-11-28).
    private static let v3Table: [Character: Int] = table([
        (0x51, "ABCDEFGHIJ!?KLM"), (0x60, "NOPQRSTUVWXYZ"), (0x5B, "！"), (0x5C, "？"),
    ])

    private static let kanaTable: [Character: Int] = table(kanaRuns + [(108, " 　")])

    private static let fourUTable: [Character: Int] = table(kanaRuns + [
        (108, " 　"),
        (109, "0123456789"),
        (119, "アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワヲン"),
        (165, "ァィゥェォッャュョ"),
        (174, "ガギグゲゴザジズゼゾダヂヅデドバビブベボパピプペポヴ"),
        (224, "ABCDEFGHIJKLMNOPQRSTUVWXYZ"),
        (250, "%"), (252, "+"),
    ])

    /// English On: the 4U codes for the letters its strips offer
    /// (checked on PROFILE: "SALVI 01'S").
    private static let onTable: [Character: Int] = table([
        (108, " 　"),
        (109, "0123456789"),
        (224, "ABCDEFGHIJKLMNOPQRSTUVWXYZ"),
    ])

    /// English iD L: the 4U's A–Z and 0–9 codes, and the symbols from the
    /// shared color table (its letter strip runs A–Z, then ~ … , ( ) . ! ?
    /// ○ × ♥ ★ ♪). Checked by the toy greeting its owner with each.
    private static let idlEnglishTable: [Character: Int] = table([
        (108, " 　"),
        (109, "0123456789"),
        (224, "ABCDEFGHIJKLMNOPQRSTUVWXYZ"),
        (81, "ー〜…、。()「」.・!?&○×♥"), (99, "★"), (101, "♪"),
        (81, "-"), (82, "~"), (84, ","), (86, "（）"), (90, "．"), (92, "！？"), (94, "＆"), (97, "❤♡"),
    ])

    private static let tamaGoTable: [Character: Int] = table([
        (1, "ABCDEFGHIJKLMNOPQRSTUVWXYZ"),
        (27, "0123456789"),
        (37, ".!?"),
    ])
}

/// Some models came out as more than one firmware build, and each build
/// keeps its owner name and points in its own spots. `layoutID` names the
/// build a Tama runs: its model ID, or a more specific ID where a build
/// is laid out differently. Told apart by the ROM's power-up jump address
/// (as DeviceDetector does at import).
enum RomLayout {
    /// iD L English v53 ("IDLE"): plays as "idl", memory 32+ bytes on.
    static let idlEnglish = "idl-en"

    private static let idlEnglishResetVector: UInt32 = 0x024C_AA72

    /// From a ROM already in memory (the running engine's).
    static func layoutID(modelID: String, rom: UnsafeBufferPointer<UInt8>) -> String {
        guard modelID == "idl", rom.count >= 0x400004 else { return modelID }
        return layoutID(modelID: modelID, vector: Array(rom[0x400000..<0x400004]))
    }

    /// From the Tama's imported ROM file (for screens with no engine at
    /// hand). Reads 4 bytes, and only for models with more than one layout.
    static func layoutID(for device: TamaDevice) -> String {
        guard device.modelID == "idl",
              let handle = try? FileHandle(forReadingFrom: SavePaths(device: device).importedROMPath)
        else { return device.modelID }
        defer { try? handle.close() }
        guard (try? handle.seek(toOffset: 0x400000)) != nil,
              let bytes = try? handle.read(upToCount: 4) else { return device.modelID }
        return layoutID(modelID: device.modelID, vector: Array(bytes))
    }

    private static func layoutID(modelID: String, vector bytes: [UInt8]) -> String {
        guard bytes.count == 4 else { return modelID }
        let v = UInt32(bytes[0]) | UInt32(bytes[1]) << 8 | UInt32(bytes[2]) << 16 | UInt32(bytes[3]) << 24
        return v == idlEnglishResetVector ? idlEnglish : modelID
    }
}
