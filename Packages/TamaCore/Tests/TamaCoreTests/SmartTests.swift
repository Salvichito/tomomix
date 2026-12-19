import Foundation
import Testing
@testable import TamaCore

@Test func smartCatalogAndCopies() {
    let model = DeviceCatalog.find(name: "smart")
    #expect(model?.family == .smart)
    #expect(model?.romSize == 0x1000000)
    #expect(DeviceCatalog.find(name: "smart~2")?.modelID == "smart")
}

@Test func smartBootHeaderAndChecksum() {
    for offset in [0, 1024] {
        var rom = Data(count: 0x1000000)
        #expect(!DeviceCatalog.isSmartFirmware(rom))
        rom.replaceSubrange(offset..<(offset + 16), with: "GP-SPIF-HEADER--".utf8)
        rom[offset + 0x80] = 255
        rom[offset + 0xdfff] = 2
        rom[offset + 0x20] = 1
        rom[offset + 0x21] = 1
        #expect(DeviceCatalog.isSmartFirmware(rom))
        #expect(!DeviceCatalog.isSmartFirmware(rom.dropLast()))
        rom[offset + 0x100] = 1
        #expect(!DeviceCatalog.isSmartFirmware(rom))
    }
}
