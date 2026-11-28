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
}
