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

@Test func uratamaUsesV3CoreWithSeparateIdentity() {
    let model = DeviceCatalog.find(name: "uratama~2")
    #expect(model?.modelID == "uratama")
    #expect(model?.family == .v3)
    #expect(model?.romSize == 0x80000)
    #expect(DeviceCatalog.all().filter { $0.family == .v3 }.map(\.id) == ["connection-v3", "uratama"])
}
