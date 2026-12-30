import Foundation
import Testing
@testable import TamaCore

/// The start of a 4 MB color toy: power-up addresses inside its flash.
private func colorROM() -> Data {
    var rom = Data((0..<0x400000).map { UInt8(truncatingIfNeeded: $0 * 31 >> 3) })
    rom.replaceSubrange(0..<8, with: [0x10, 0, 0xC2, 0, 0x16, 0, 0xC3, 0])
    return rom
}

@Test func takesOneCopyOutOfBiggerFiles() {
    let rom = colorROM()
    #expect(DeviceCatalog.wholeDump(rom + rom) == rom)
    #expect(DeviceCatalog.wholeDump(rom + Data(count: 0x400000)) == rom)
    #expect(DeviceCatalog.wholeDump(rom + Data(repeating: 0xFF, count: 0x400000)) == rom)
    #expect(DeviceCatalog.wholeDump(Data(count: 512) + rom) == rom)
    #expect(DeviceCatalog.wholeDump(rom + Data(repeating: 7, count: 15)) == rom)
}

@Test func leavesOtherFilesAlone() {
    var other = colorROM()
    other[0x1000] = 1
    other[0x1001] = 2
    let two = colorROM() + other
    #expect(DeviceCatalog.wholeDump(two) == two)
}
