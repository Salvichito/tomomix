import Foundation
import XCTest
import CPixEmu

final class PixEmuCoreTests: XCTestCase {
    func testRejectsWrongBoardAndTruncatedFlash() {
        var image = [UInt8](repeating: 0, count: Int(IOS_PIX_ROM_SIZE))
        XCTAssertFalse(ios_pix_is_v3(image, UInt32(image.count)))
        image.replaceSubrange(0..<8, with: "SNC7320A".utf8)
        XCTAssertFalse(ios_pix_is_v3(image, UInt32(image.count)))
        XCTAssertFalse(ios_pix_is_v3(image, UInt32(image.count - 1)))
        XCTAssertFalse(ios_pix_is_v3(nil, 0))
    }

    // Optional integration test. Point PIX_FIRMWARE at a local, uncompressed
    // dump. The test never writes it and no game data belongs in this package.
    func testLocalFirmwareRoundTrip() throws {
        guard let path = ProcessInfo.processInfo.environment["PIX_FIRMWARE"] else {
            throw XCTSkip("Set PIX_FIRMWARE to exercise a local Pix V3 dump.")
        }
        let rom = [UInt8](try Data(contentsOf: URL(fileURLWithPath: path)))
        let size = UInt32(rom.count)
        guard ios_pix_start(rom, size) else { return XCTFail("Pix V3 required") }
        defer { ios_pix_stop() }

        func frame() -> [UInt8] {
            var pixels = [UInt8](repeating: 0, count: 128 * 128 * 4)
            ios_pix_get_frame_rgba(&pixels)
            return pixels
        }
        XCTAssertEqual(ios_pix_run_frames(520, 0), 520)
        let before = frame()
        XCTAssertTrue(Set(before).count > 2)
        ios_pix_gesture(1)
        XCTAssertEqual(ios_pix_run_frames(48, 0), 48)
        let expected = frame()
        XCTAssertTrue(expected != before)

        let gn = ios_pix_save_game(nil, 0)
        let sn = ios_pix_save_state(nil, 0)
        XCTAssertGreaterThan(gn, 0)
        XCTAssertGreaterThan(sn, gn)
        var game = [UInt8](repeating: 0, count: Int(gn))
        var session = [UInt8](repeating: 0, count: Int(sn))
        XCTAssertEqual(ios_pix_save_game(&game, gn), gn)
        XCTAssertEqual(ios_pix_save_state(&session, sn), sn)
        XCTAssertTrue(ios_pix_validate_save(rom, size, game, gn, session, sn))
        XCTAssertFalse(ios_pix_validate_save(rom, size, game, gn, session, sn - 1))
        session[session.count - 1] ^= 1
        XCTAssertFalse(ios_pix_validate_save(rom, size, game, gn, session, sn))
        session[session.count - 1] ^= 1

        ios_pix_stop()
        guard ios_pix_start(rom, size) else { return XCTFail("Restart failed") }
        XCTAssertTrue(ios_pix_load_state(session, sn))
        XCTAssertTrue(frame() == expected)
        XCTAssertEqual(ios_pix_advance(150), 150)
        ios_pix_stop()
        guard ios_pix_start(rom, size) else { return XCTFail("Restart failed") }
        XCTAssertTrue(ios_pix_load_game(game, gn))
        XCTAssertEqual(ios_pix_run_frames(30, 0), 30)
    }
}
