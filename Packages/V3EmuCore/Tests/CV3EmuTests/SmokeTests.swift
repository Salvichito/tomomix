import XCTest
import CV3Emu

/// No real V3 dump in the repo: a tiny made-up program checks the bridge
/// (start, running time, points in RAM, screen, saves) end to end.
final class SmokeTests: XCTestCase {
    /// INC $0154 in a loop (the Gotchi Points byte), reset vector -> $C000.
    private func makeROM() -> [UInt8] {
        var rom = [UInt8](repeating: 0, count: 0x80000)
        let program: [UInt8] = [
            0xA9, 0x00,             // LDA #0
            0x8D, 0x54, 0x01,       // STA $0154
            0xEE, 0x54, 0x01,       // loop: INC $0154
            0x4C, 0x05, 0xC0,       // JMP loop
        ]
        // $C000-$FFFF is the fixed bank: ROM offset 0x4000 onward.
        rom.replaceSubrange(0x4000..<(0x4000 + program.count), with: program)
        rom[0x7FFC] = 0x00; rom[0x7FFD] = 0xC0
        return rom
    }

    func testRunsAndSaves() {
        let rom = makeROM()
        XCTAssertTrue(ios_v3_is_firmware(rom, UInt32(rom.count)))
        XCTAssertFalse(ios_v3_is_firmware(rom, 1000))
        XCTAssertTrue(ios_v3_start(rom, UInt32(rom.count)))
        defer { ios_v3_stop() }

        ios_v3_run_us(1_000)
        let afterOneMs = ios_v3_get_points()
        XCTAssertGreaterThan(afterOneMs, 0, "the program ran")
        // Still in the loop (INC/JMP at $C005-$C00A), not crashed to a BRK.
        XCTAssertTrue((0xC005...0xC00A).contains(v3_pc()))

        // Save, run on, load: back to the saved byte.
        let size = ios_v3_save_state(nil, 0)
        XCTAssertGreaterThan(size, 0)
        var state = [UInt8](repeating: 0, count: Int(size))
        XCTAssertEqual(ios_v3_save_state(&state, size), size)
        let saved = ios_v3_get_points()
        ios_v3_run_us(3_000)
        XCTAssertTrue(ios_v3_load_state(state, size))
        XCTAssertEqual(ios_v3_get_points(), saved)

        // 2 s of the toy's time in one call (the 1 s pieces) must not hang.
        ios_v3_run_us(2_000_000)

        // Screen: the LCD was never switched on, so no dots and no icons.
        var dots = [UInt8](repeating: 9, count: 32 * 30)
        var icons = [UInt8](repeating: 9, count: 10)
        let seq = ios_v3_get_frame(&dots, &icons)
        XCTAssertGreaterThan(seq, 0)
        XCTAssertTrue(dots.allSatisfy { $0 == 0 })
        XCTAssertTrue(icons.allSatisfy { $0 == 0 })
        XCTAssertEqual(ios_v3_get_frame(nil, nil), seq, "unchanged picture keeps its counter")

        // EEPROM: 1 KB round trip.
        var ee = [UInt8](repeating: 0xA5, count: 1024)
        XCTAssertTrue(ios_v3_eeprom_load(ee, 1024))
        ee = [UInt8](repeating: 0, count: 1024)
        XCTAssertEqual(ios_v3_eeprom_save(&ee, 1024), 1024)
        XCTAssertTrue(ee.allSatisfy { $0 == 0xA5 })

        // Clock never set in this "game": not written.
        XCTAssertFalse(ios_v3_set_time(11, 28, 14, 30, 0))
    }

    func testLegacyV3Layout() {
        let rom = makeROM()
        XCTAssertFalse(ios_v3_is_uratama(rom, UInt32(rom.count)))
        XCTAssertTrue(ios_v3_start(rom, UInt32(rom.count)))
        defer { ios_v3_stop() }
        XCTAssertEqual(ios_v3_eeprom_save(nil, 0), 1024)
        XCTAssertEqual(ios_v3_save_state(nil, 0), 3088)
        var state = [UInt8](repeating: 0, count: 3088)
        XCTAssertEqual(ios_v3_save_state(&state, 3088), 3088)
        XCTAssertEqual(Array(state.prefix(4)), Array("3VS1".utf8))
        state[0] = 0
        XCTAssertFalse(ios_v3_load_state(state, 3088))
    }

    /// Optional local v16.0 fixture. Never bundle a player's firmware or save.
    func testUratamaIfGiven() throws {
        guard let path = ProcessInfo.processInfo.environment["URATAMA_ROM"] else {
            throw XCTSkip("set URATAMA_ROM to a v16.0 dump")
        }
        let rom = [UInt8](try Data(contentsOf: URL(fileURLWithPath: path)))
        let size = UInt32(rom.count)
        func press(_ keys: String) {
            for key in keys {
                ios_v3_set_buttons(key == "A" ? 1 : key == "B" ? 2 : 4)
                ios_v3_run_us(120_000)
                ios_v3_set_buttons(0)
                ios_v3_run_us(400_000)
            }
        }
        func screen() -> UInt32 {
            var dots = [UInt8](repeating: 0, count: 960)
            _ = ios_v3_get_frame(&dots, nil)
            return dots.reduce(UInt32(2166136261)) { ($0 ^ UInt32($1)) &* 16777619 }
        }
        func snapshot() -> [UInt8] {
            let n = ios_v3_save_state(nil, 0)
            var data = [UInt8](repeating: 0, count: Int(n))
            XCTAssertEqual(ios_v3_save_state(&data, n), n)
            return data
        }
        XCTAssertTrue(ios_v3_is_uratama(rom, size))
        XCTAssertTrue(ios_v3_start(rom, size))
        defer { ios_v3_stop() }
        ios_v3_run_us(7_220_000)
        XCTAssertEqual(screen(), 0x9C683AB3) // clock setup
        XCTAssertFalse(ios_v3_set_time(11, 28, 16, 59, 57))
        ios_v3_run_us(380_000)
        press("BBBBB")
        ios_v3_run_us(1_000_000)
        press("BBBBBB")
        ios_v3_run_us(12_000_000)
        XCTAssertEqual(screen(), 0x9CFC8AE4) // egg
        ios_v3_run_us(62_000_000)
        press("ABBBBB")
        ios_v3_run_us(10_000_000)
        XCTAssertTrue(ios_v3_attention())
        let home = snapshot()
        let codes: [UInt8] = [81,82,83,84,85]
        ios_v3_set_owner_name(codes)
        ios_v3_set_pet_name(codes)
        ios_v3_set_points(1234)
        XCTAssertEqual(snapshot(), home)
        for i in 0..<9 {
            press("A")
            var icons = [UInt8](repeating: 0, count: 10)
            _ = ios_v3_get_frame(nil, &icons)
            XCTAssertEqual(icons[..<9].indices.filter { icons[$0] != 0 }, [i])
        }
        XCTAssertTrue(ios_v3_load_state(home, UInt32(home.count)))
        press("AB")
        ios_v3_run_us(1_000_000)
        XCTAssertEqual(screen(), 0x2F65FEF6) // status
        press("BBB")
        ios_v3_run_us(1_000_000)
        XCTAssertEqual(screen(), 0x13B34F2D) // name
        press("C")
        ios_v3_run_us(5_000_000)
        var ee = [UInt8](repeating: 0, count: 2048)
        XCTAssertEqual(ios_v3_eeprom_save(nil, 0), 2048)
        XCTAssertEqual(ios_v3_eeprom_save(&ee, 1024), 0)
        XCTAssertEqual(ios_v3_eeprom_save(&ee, 2048), 2048)
        XCTAssertTrue(ee[1024...].contains { $0 != 0 })
        let legacy = makeROM()
        XCTAssertTrue(ios_v3_start(legacy, UInt32(legacy.count)))
        XCTAssertFalse(ios_v3_load_state(home, UInt32(home.count)))
        XCTAssertFalse(ios_v3_eeprom_load(ee, 2048))
        let old = snapshot()
        XCTAssertTrue(ios_v3_start(rom, size))
        XCTAssertFalse(ios_v3_load_state(old, UInt32(old.count)))
        XCTAssertFalse(ios_v3_eeprom_load(ee, 1024))
        XCTAssertTrue(ios_v3_eeprom_load(ee, 2048))
        ios_v3_run_us(6_150_000)
        XCTAssertEqual(screen(), 0x42F66DBB) // Load / Reset
        press("B")
        ios_v3_run_us(6_150_000)
        press("AB")
        ios_v3_run_us(1_000_000)
        XCTAssertEqual(screen(), 0x2F65FEF6)
        press("BBB")
        ios_v3_run_us(1_000_000)
        XCTAssertEqual(screen(), 0x13B34F2D)
        press("C")
        ios_v3_run_us(5_000_000)
        XCTAssertTrue(ios_v3_set_time(11, 28, 16, 59, 57))
        ios_v3_run_us(4_000_000)
        var time = [Int32](repeating: -1, count: 5)
        ios_v3_get_time(&time)
        XCTAssertEqual(time, [11, 28, 17, 0, 1])
    }

    /// With a real dump (V3_ROM=/path/to/dump.bin swift test): boots to the
    /// egg, two presses reach the clock screen, and the clock stands until
    /// the game's own setup sets it (measured 2026-11-28 on the US/EU dump).
    func testRealROMIfGiven() throws {
        guard let path = ProcessInfo.processInfo.environment["V3_ROM"] else {
            throw XCTSkip("set V3_ROM to a 512 KB Connection V3 dump")
        }
        let rom = [UInt8](try Data(contentsOf: URL(fileURLWithPath: path)))
        XCTAssertTrue(ios_v3_start(rom, UInt32(rom.count)))
        defer { ios_v3_stop() }
        func press(_ mask: Int32) {
            ios_v3_set_buttons(mask); ios_v3_run_us(120_000)
            ios_v3_set_buttons(0); ios_v3_run_us(400_000)
        }
        func litDots() -> Int {
            var dots = [UInt8](repeating: 0, count: 32 * 30)
            _ = ios_v3_get_frame(&dots, nil)
            return dots.reduce(0) { $0 + Int($1) }
        }
        ios_v3_run_us(3_000_000)
        XCTAssertTrue(ios_v3_screen_on())
        XCTAssertGreaterThan(litDots(), 20, "the egg")
        XCTAssertFalse(ios_v3_clock_running())
        press(2); press(1) // B, A: the clock screen (inverted panel)
        XCTAssertGreaterThan(litDots(), 300, "the clock screen's dark panel")
        XCTAssertFalse(ios_v3_set_time(11, 28, 19, 5, 30), "a standing clock isn't written")
    }
}
