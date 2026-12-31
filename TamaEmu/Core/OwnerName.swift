import Foundation
import Observation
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
        /// Plus Color, Hexagontchi: 5 bytes, hiragana table, unused letters
        /// filled with 108 (blank). Their name font has no A–Z.
        case kana5(offset: Int)
        /// iD family and P's: the same 5 bytes, but their name font also has
        /// katakana, A–Z and 0–9, though a Japanese toy's own name screen
        /// only offers hiragana. An English patch (the P's EN Patches) draws
        /// the same letters, so patched or not makes no difference here.
        case color5(offset: Int)
        /// Plus Color with the English patch: A–Z drawn over the first 26
        /// kana, so hiragana codes would come out as other letters.
        case patched5(offset: Int)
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
        /// Some: the same spot, but each letter is two bytes of KS X 1001
        /// (Hangul), or 0xB0 and a code of its own for A–Z, 0–9 and
        /// symbols. Read off the speech bubble one code at a time
        /// (2026-12-29). Not named `some`: on an optional, `case .some`
        /// matches every device.
        case hangul
        /// Connection V3: 5 letters, A–Z ! ?, its own codes (ios_v3.h).
        case v3
        /// m!x: the 4U's pairs and letter codes; the core finds the spot.
        case mix
        /// Smart: 8 bytes in its own codes (kana, A–Z, 0–9), then 0.
        case smart
        /// Pix: 8 codes of its own (A–Z, accents, 0–9; no kana), then 0.
        case pix
    }

    static func format(for deviceID: String) -> Format? {
        switch deviceID {
        case "plus-color": .kana5(offset: 45841)
        case RomLayout.plusColorEnglish: .patched5(offset: 45841)
        case "plus-color-hexa": .kana5(offset: 45845)
        case "id", "id-melody": .color5(offset: 45986)
        case "idl": .color5(offset: 46085)  // also Princess Spacey
        // The English iD L is its own firmware build, and its memory sits
        // 32 bytes further on (found headless 2026-12-06: the toy greeted
        // "SALVI", ".!?♥★", "♪~…," and "0129" after a write here).
        case RomLayout.idlEnglish: .latin5(offset: 46117)
        case "ps": .color5(offset: 5295)  // A0 RAM 0x1307; see ps_repair_month in periph.c
        case "4u": .pairs8(offset: 5044)   // 4U+ (Japanese and English patch)
        case "4u-plain": .pairs8(offset: 5308)
        case "tamago": .tamaGo
        case "connection-v3": .v3
        case "mix": .mix
        case "smart": .smart
        case "pix": .pix
        case "on-fairy", "on-magic", "on-wonder-garden": .t18(page: 8, latinOnly: true)
        case "meets-fairy", "meets-magical", "meets-magical-v61", "meets-pastel",
             "meets-sanrio", "meets-sweets", "meets-fantasy": .t18(page: 4, latinOnly: false)
        case "some-fairy", "some-magical": .hangul
        default: nil
        }
    }

    static func supports(_ deviceID: String) -> Bool { format(for: deviceID) != nil }

    static func maxLength(for deviceID: String) -> Int {
        switch format(for: deviceID) {
        case .kana5, .color5, .patched5, .latin5: 5
        case .v3: 5
        default: 8
        }
    }

    /// What the user can type, for the prompt.
    static func hint(for deviceID: String) -> String {
        switch format(for: deviceID) {
        case .kana5:
            String(localized: "Up to 5 letters. This device only has hiragana: type in Japanese, or in English letters (\"sarubi\" becomes さるび).")
        case .color5:
            String(localized: "Up to 5 letters: A–Z, numbers, hiragana or katakana.")
        case .latin5, .patched5:
            String(localized: "Up to 5 letters: A–Z, numbers, and . , ! ? ~ ♥ ★ ♪")
        case .pairs8, .t18(_, false), .mix, .smart:
            String(localized: "Up to 8 letters: A–Z, numbers, hiragana or katakana.")
        case .hangul:
            String(localized: "Up to 8 letters: Hangul, A–Z or numbers.")
        case .t18(_, true), .pix:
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
            return codes(for: hiragana(trimmed), table: kanaTable, max: 5).map { codes in
                codes.map(UInt8.init) + Array(repeating: 108, count: 5 - codes.count)
            }
        case .color5:
            return fiveLetters(trimmed, table: colorTable)
        case .patched5:
            return fiveLetters(trimmed, table: plusColorEnglishTable)
        case .latin5:
            return fiveLetters(trimmed, table: idlEnglishTable)
        case .pairs8, .mix:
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
        case .hangul:
            return encodeSome(trimmed, max: 8)
        case .tamaGo:
            return codes(for: trimmed.uppercased(), table: tamaGoTable, max: 8).map { codes in
                codes.map(UInt8.init) + Array(repeating: 0, count: 8 - codes.count)
            }
        case .v3:
            return encodeV3(trimmed, max: 5)
        case .smart:
            return codes(for: trimmed.uppercased(), table: smartTable, max: 8).map { codes in
                codes.map(UInt8.init) + Array(repeating: 0, count: 8 - codes.count)
            }
        case .pix:
            return codes(for: trimmed.uppercased(), table: pixTable, max: 8).map { codes in
                codes.map(UInt8.init) + Array(repeating: 0, count: 9 - codes.count)
            }
        }
    }

    private static func fiveLetters(_ text: String, table: [Character: Int]) -> Result<[UInt8], EncodeError> {
        codes(for: text.uppercased(), table: table, max: 5).map { codes in
            codes.map(UInt8.init) + Array(repeating: 108, count: 5 - codes.count)
        }
    }

    /// Romaji and katakana both become hiragana (the only kana on some toys).
    /// No ヴ here: "v" is read as "b" (Salvi → さるび), and the old kana ゐ/ゑ
    /// the transform can produce become い/え.
    private static func hiragana(_ text: String) -> String {
        let romaji = text.lowercased().replacingOccurrences(of: "v", with: "b")
        var kana = romaji.applyingTransform(.latinToHiragana, reverse: false) ?? romaji
        kana = kana.replacingOccurrences(of: "ゐ", with: "い").replacingOccurrences(of: "ゑ", with: "え")
        return kana.applyingTransform(.hiraganaToKatakana, reverse: true) ?? kana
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

    /// Settings → Pet's Name, 5 letters. Connection V3: same codes as its
    /// owner name, shown on Status → NAME and sent in links. Uratama:
    /// hiragana, or A–Z with the English patch, shown on its Status page
    /// (it has no owner name). Takes `RomLayout.nameID`.
    static func petNameHint(for deviceID: String) -> String {
        switch deviceID {
        case "uratama": hint(for: "plus-color")
        case RomLayout.uratamaEnglish: hint(for: RomLayout.plusColorEnglish)
        default: hint(for: "connection-v3")
        }
    }

    static func encodePetName(_ text: String, deviceID: String) -> Result<[UInt8], EncodeError> {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return .failure(.empty) }
        if deviceID == "uratama" {
            return codes(for: hiragana(trimmed), table: uratamaTable, max: 5).map { codes in
                codes.map(UInt8.init) + Array(repeating: 0, count: 5 - codes.count)
            }
        }
        if deviceID == RomLayout.uratamaEnglish {
            return codes(for: trimmed, table: uratamaEnglishTable, max: 5).map { codes in
                codes.map(UInt8.init) + Array(repeating: 0, count: 5 - codes.count)
            }
        }
        return encodeV3(trimmed, max: 5)
    }

    private static func encodeV3(_ text: String, max: Int) -> Result<[UInt8], EncodeError> {
        codes(for: text.uppercased(), table: v3Table, max: max).map { codes in
            codes.map(UInt8.init) + Array(repeating: 0, count: max - codes.count)
        }
    }

    /// Hangul as the toy stores it (KS X 1001, its font's 2,350 syllables);
    /// everything else from `someTable`, behind the byte 0xB0.
    private static func encodeSome(_ text: String, max: Int) -> Result<[UInt8], EncodeError> {
        let korean = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(
            CFStringEncoding(CFStringEncodings.EUC_KR.rawValue)))
        var bytes: [UInt8] = []
        var missing: [Character] = []
        for ch in text.precomposedStringWithCanonicalMapping.uppercased() {
            if let code = someTable[ch] {
                bytes += [0xB0, UInt8(code)]
            } else if let pair = String(ch).data(using: korean), pair.count == 2,
                      (0xB0...0xC8).contains(pair[0]), pair[1] >= 0xA1 {
                bytes += pair
            } else if !missing.contains(ch) {
                missing.append(ch)
            }
        }
        if !missing.isEmpty { return .failure(.unsupported(String(missing))) }
        if bytes.count > max * 2 { return .failure(.tooLong(max: max)) }
        return .success(bytes + Array(repeating: 0, count: 18 - bytes.count))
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

    /// Uratama, read off its naming screen one code at a time (2026-12-23):
    /// the color kana, but no ・, so the symbols after it sit one lower.
    private static let uratamaTable: [Character: Int] = table([
        (0, " "), (0, "　"),
        (1, "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん"),
        (47, "ぁぃぅぇぉっゃゅょ"),
        (56, "がぎぐげござじずぜぞだぢづでどばびぶべぼぱぴぷぺぽ"),
        (81, "ー〜…、。()「」.!?&○×♥"),
        (98, "★@♪"), (104, "→←"),
        (81, "-"), (82, "~"), (86, "（）"), (90, "．！？＆"), (96, "❤"),
    ])

    /// Uratama with the English patch, which draws these over the kana.
    /// Capitals and small letters are different codes.
    private static let uratamaEnglishTable: [Character: Int] = table([
        (0, " "), (0, "　"),
        (1, "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"),
        (63, "áéíóúüñç¿¡'+/:\"$,="),
        (81, "ー〜…、。()「」.!?&○×♥"),
        (98, "★@♪"), (104, "→←"),
        (81, "-"), (82, "~"), (86, "（）"), (90, "．！？＆"), (96, "❤"),
        (63, "ÁÉÍÓÚÜÑÇ"), (73, "’"), (77, "”"), (77, "“"),
    ])

    private static let kanaTable: [Character: Int] = table(kanaRuns + [(108, " 　")])

    /// iD, iD L (Japanese) and P's: the 4U's codes, without ヴ, % and +.
    /// Read off the speech bubble one code at a time (2026-12-23), on the
    /// P's with and without its English patch.
    private static let colorTable: [Character: Int] = table(kanaRuns + [
        (97, "♡"),
        (108, " 　"),
        (109, "0123456789"),
        (119, "アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワヲン"),
        (165, "ァィゥェォッャュョ"),
        (174, "ガギグゲゴザジズゼゾダヂヅデドバビブベボパピプペポ"),
        (224, "ABCDEFGHIJKLMNOPQRSTUVWXYZ"),
    ])

    /// Plus Color with the English patch, read the same way (2026-12-23).
    private static let plusColorEnglishTable: [Character: Int] = table([
        (1, "ABCDEFGHIJKLMNOPQRSTUVWXYZ"),
        (108, " 　"),
        (109, "0123456789"),
        (81, "ー〜…、。()'」.・!?&○×♥"), (99, "★"), (101, "♪"),
        (81, "-"), (82, "~"), (84, ","), (86, "（）’"), (90, "．"), (92, "！？"), (94, "＆"), (97, "❤♡"),
    ])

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

    /// Some: the codes behind 0xB0 (see `Format.hangul`).
    private static let someTable: [Character: Int] = table([
        (0x40, "ABCDEFGHIJKLMNOPQRSTUVWXYZ%"), (0x5C, "+"),
        (0x60, "0123456789"),
        (0x70, "ー〜…,.()「」。・!?&○×♡☀★@♪"),
        (0x8B, " 　"),
        (0x70, "-"), (0x71, "~"), (0x75, "（）"), (0x7B, "！？＆"), (0x80, "♥❤"),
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

    /// Smart: read off its own screen (2026-12-22). The kana are in the
    /// color toys' order, with codes of their own.
    private static let smartTable: [Character: Int] = table([
        (1, " 　"),
        (2, "0123456789+-"),
        (15, "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん"),
        (61, "ぁぃぅぇぉっゃゅょ"),
        (70, "がぎぐげござじずぜぞだぢづでどばびぶべぼぱぴぷぺぽ"),
        (95, "アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワヲン"),
        (141, "ァィゥェォッャュョ"),
        (150, "ガギグゲゴザジズゼゾダヂヅデドバビブベボパピプペポヴー〜…、。()「」.・!?&○×♡"),
        (194, "★"),
        (196, "♪"),
        (204, "ABCDEFGHIJKLMNOPQRSTUVWXYZ"),
        (177, "~"),
        (181, "（）"),
        (185, "．"),
        (187, "！？＆"),
        (192, "♥❤"),
    ])

    /// Pix, same on both kinds of firmware (2026-12-22).
    private static let pixTable: [Character: Int] = table([
        (1, " 　"),
        (2, "0123456789+-ABCDEFGHIJKLMNOPQRSTUVWXYZÀÁÂÃÄÆÇÉÈÊËÎÏÓÔÕÖŒÙÚÛÜŸÍÑ"),
        (66, "~…,:()"),
        (74, ".'!?&○×♥"),
        (83, "★"),
        (85, "♪"),
        (75, "’"),
        (81, "❤♡"),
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

    /// Plus Color with the English patch. Its memory is laid out as on the
    /// Japanese one; only the letters differ, so just `nameID` tells it apart.
    static let plusColorEnglish = "plus-color-en"

    /// Uratama with the English patch: same memory and other letters, like
    /// the Plus Color's. The patch leaves a mark in the ROM's unused end.
    static let uratamaEnglish = "uratama-en"
    private nonisolated static let uratamaMarkAt = 0x7FFE0
    /// The second one is from the first patches (until Patch 2).
    private nonisolated static let uratamaMarks = ["URATAMA EN VERSION", "TOMOMIX URATAMA EN"].map { Array($0.utf8) }

    nonisolated static func isUratamaEnglish(_ rom: UnsafeBufferPointer<UInt8>) -> Bool {
        rom.count == 0x80000 && uratamaMarks.contains { rom[uratamaMarkAt..<(uratamaMarkAt + $0.count)].elementsEqual($0) }
    }

    private static let idlEnglishResetVector: UInt32 = 0x024C_AA72

    /// `layoutID`, or a more specific ID where a patch changed the letters
    /// (for OwnerName). The Plus Color patches are known by the W–Z they draw
    /// over four kana, by hash; any other patch counts as unpatched. The
    /// Uratama patch carries a mark.
    static func nameID(for device: TamaDevice) -> String {
        let id = layoutID(for: device)
        if id == "uratama" {
            guard let rom = try? Data(contentsOf: SavePaths(device: device).importedROMPath, options: .mappedIfSafe)
            else { return id }
            return rom.withUnsafeBytes { isUratamaEnglish($0.bindMemory(to: UInt8.self)) } ? uratamaEnglish : id
        }
        guard id == "plus-color",
              let handle = try? FileHandle(forReadingFrom: SavePaths(device: device).importedROMPath)
        else { return id }
        defer { try? handle.close() }
        guard (try? handle.seek(toOffset: 0x29C37C)) != nil,
              let glyphs = try? handle.read(upToCount: 336), glyphs.count == 336 else { return id }
        var hash: UInt64 = 0
        for byte in glyphs { hash = hash &* 0x0000_0100_0000_01B3 &+ UInt64(byte) &+ 1 }
        // EN Final and our patches up to 4; our Patch 5 on
        return hash == 0x36F6_7E83_FA2F_E142 || hash == 0xE854_99BE_A63A_4378 ? plusColorEnglish : id
    }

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

/// Whether a Tama's ROM can put Japanese on its screen, so Live Translation
/// is only offered where it helps. Read from the ROM's own contents: file
/// names say nothing, and English patches keep the Japanese ROM's jump
/// address. Anything not positively recognized as English counts as
/// Japanese, so the button never goes missing where it's needed. Same rules
/// as Android RomLanguage. Each ROM is read once, off the main thread, and
/// the answer kept until the file changes.
@MainActor @Observable
final class RomLanguage {
    static let shared = RomLanguage()

    /// Bumped when an answer comes in, so views asking again redraw.
    private var revision = 0
    @ObservationIgnored private var reading: Set<String> = []

    /// Part of the stored answer; raise it when the rules below change.
    private static let rulesVersion = 6

    func mayBeJapanese(_ device: TamaDevice) -> Bool {
        let family = device.family
        switch family {
        // Never released with Japanese text, or not a ROM at all.
        case .t7, .pix, .j2me, .tomomix: return false
        case .ctama, .v1, .t18, .v3, .mix, .smart: break
        }
        _ = revision
        let url = SavePaths(device: device).importedROMPath
        guard let info = try? FileManager.default.attributesOfItem(atPath: url.path),
              let size = info[.size] as? Int, let modified = info[.modificationDate] as? Date else { return true }
        let key = "romLanguage." + device.id
        let stamp = "\(Self.rulesVersion)-\(size)-\(Int(modified.timeIntervalSince1970)):"
        if let known = UserDefaults.standard.string(forKey: key), known.hasPrefix(stamp) {
            return known != stamp + "en"
        }
        if reading.insert(key + stamp).inserted {
            Task {
                let english = await Task.detached(priority: .utility) { () -> Bool? in
                    guard let rom = try? Data(contentsOf: url, options: .mappedIfSafe) else { return nil }
                    return rom.withUnsafeBytes { Self.isEnglish($0.bindMemory(to: UInt8.self), family: family) }
                }.value
                self.reading.remove(key + stamp)
                guard let english else { return }
                UserDefaults.standard.set(stamp + (english ? "en" : "ja"), forKey: key)
                self.revision += 1
            }
        }
        return true
    }

    /// Checked 2026-12-22 on 54 dumps (Japanese, English, Spanish and
    /// fan-translated). Where A-Z words are counted, the English ROMs have
    /// 229 or more and the Japanese ones 18 or fewer.
    nonisolated static func isEnglish(_ rom: UnsafeBufferPointer<UInt8>, family: TamaDeviceFamily) -> Bool {
        switch family {
        case .v1:
            return rom.count == 0x20000 // Santaclautchi, written in English
                || DeviceCatalog.isEnglishV1(rom) // P1 (English) and fan translations
                || hasEnglishMark(rom)
        case .v3:
            return DeviceCatalog.romFingerprint(rom) == 0x01E1_CFB3 // Connection V3 (US/EU)
                || RomLayout.isUratamaEnglish(rom)
        case .smart: return hasWords(rom, letters: 0xCC...0xE5, pages: [0x00], length: 4, count: 100)
        case .t18, .mix: return hasWords(rom, letters: 0xE0...0xF9, pages: [0x04, 0x08], length: 5, count: 100)
        case .ctama:
            return hasWords(rom, letters: 0xE0...0xF9, pages: [0x04, 0x08], length: 5, count: 100) // 4U, 4U+
                || hasWords(rom, letters: 0xE0...0xF9, pages: [], length: 6, count: 60) // iD L
                || !hasKanaFont(rom) // Plus Color: the patch draws A-Z over the kana
        case .t7, .pix, .j2me, .tomomix: return true
        }
    }

    /// The mark our English patches of first-gen toys carry in unused program
    /// space, one letter per 16-bit word. They keep the Japanese ROM's
    /// fingerprint, so that can't tell them apart. The second mark is from
    /// the first patches.
    nonisolated private static func hasEnglishMark(_ rom: UnsafeBufferPointer<UInt8>) -> Bool {
        ["EN VERSION", "TOMOMIX EN"].contains { text in
            let mark: [UInt8] = text.utf8.flatMap { [0, $0] }
            guard rom.count >= mark.count else { return false }
            return stride(from: 0, through: rom.count - mark.count, by: 2).contains { at in
                rom[at..<(at + mark.count)].elementsEqual(mark)
            }
        }
    }

    /// Whether the ROM holds at least `count` different runs of `length` or
    /// more A-Z codes, not counting runs of four or fewer different letters
    /// (picture data). `pages`: the byte after each letter; empty when text
    /// is one byte per letter.
    nonisolated private static func hasWords(
        _ rom: UnsafeBufferPointer<UInt8>, letters: ClosedRange<UInt8>, pages: [UInt8], length: Int, count: Int
    ) -> Bool {
        let step = pages.isEmpty ? 1 : 2
        let first = letters.lowerBound, last = letters.upperBound
        let page1 = pages.first ?? 0, page2 = pages.last ?? 0
        var words = Set<UInt64>()
        var i = 0
        while i + step <= rom.count {
            var at = i, found = 0
            var hash: UInt64 = 0
            var seen: UInt32 = 0
            while at + step <= rom.count, rom[at] >= first, rom[at] <= last,
                  step == 1 || rom[at + 1] == page1 || rom[at + 1] == page2 {
                hash = (hash ^ UInt64(rom[at])) &* 0x0000_0100_0000_01B3 &+ 1
                seen |= 1 << UInt32(rom[at] - first)
                found += 1
                at += step
            }
            if found >= length, seen.nonzeroBitCount > 4, words.insert(hash).inserted, words.count >= count { return true }
            i = max(at, i + 1)
        }
        return false
    }

    /// Four letters of the font every untouched color ROM shares, found by
    /// hash (the font itself is never stored in the app).
    nonisolated private static func hasKanaFont(_ rom: UnsafeBufferPointer<UInt8>) -> Bool {
        let size = 336, target: UInt64 = 0xF21A_E38D_0353_9E65, prime: UInt64 = 0x0000_0100_0000_01B3
        guard rom.count >= size else { return false }
        var out: UInt64 = 1
        for _ in 0..<size { out = out &* prime }
        var hash: UInt64 = 0
        for i in 0..<rom.count {
            hash = hash &* prime &+ UInt64(rom[i]) &+ 1
            if i >= size { hash = hash &- (UInt64(rom[i - size]) &+ 1) &* out }
            if i >= size - 1, hash == target { return true }
        }
        return false
    }
}
