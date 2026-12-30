import Foundation
import Testing
@testable import TamaCore

@Test func allListsKnownDevices() {
    let devices = DeviceCatalog.all()
    #expect(!devices.isEmpty)
    #expect(devices.contains { $0.id == "ps" })
}

@Test func defaultDeviceIsFindable() {
    let def = DeviceCatalog.defaultDevice()
    let found = DeviceCatalog.find(name: def.id)
    #expect(found?.id == def.id)
}

@Test func unknownDeviceIsNil() {
    #expect(DeviceCatalog.find(name: "not-a-real-device") == nil)
}

@Test func stationsAreWideAndToldFromADoubledToy() {
    #expect(DeviceCatalog.all().filter(\.isStation).map(\.id) == ["station-idl", "station-ps", "station-designer"])
    #expect(DeviceCatalog.find(name: "station-ps~2")?.lcdWidth == 220)
    #expect(DeviceCatalog.find(name: "ps")?.lcdWidth == 128)
    // The P's Station's two power-up addresses.
    let start = Data([0x0A, 0xA4, 0xCE, 0x00, 0xEE, 0xCD, 0xCE, 0x00])
    let half = start + Data(repeating: 0xFF, count: 0x400000 - start.count)
    #expect(DeviceCatalog.isStationFirmware(Data(repeating: 0xFF, count: 0x400000) + half))
    #expect(!DeviceCatalog.isStationFirmware(half + half))
}

@Test func pocketDesignerIsToldFromStationsAndPets() {
    let blank = Data(repeating: 0xFF, count: 0x400000)
    let start = Data([0x94, 0x9F, 0x40, 0x02, 0xD8, 0xA3, 0x40, 0x02])
    let rom = blank + start + Data(repeating: 0xFF, count: 0x400000 - start.count)
    #expect(DeviceCatalog.isDesignerFirmware(rom))
    #expect(!DeviceCatalog.isStationFirmware(rom))
    #expect(!DeviceCatalog.isDesignerFirmware(blank + blank))
    let designer = DeviceCatalog.find(name: "station-designer")
    #expect(designer?.isDesigner == true && designer?.keepsClock == true)
    #expect(DeviceCatalog.find(name: "station-ps")?.keepsClock == false)
}

@Test func uratamaUsesV3CoreWithSeparateIdentity() {
    let model = DeviceCatalog.find(name: "uratama~2")
    #expect(model?.modelID == "uratama")
    #expect(model?.family == .v3)
    #expect(model?.romSize == 0x80000)
    #expect(DeviceCatalog.all().filter { $0.family == .v3 }.map(\.id) == ["connection-v3", "uratama"])
}
