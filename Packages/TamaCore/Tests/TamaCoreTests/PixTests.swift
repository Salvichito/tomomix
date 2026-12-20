import Testing
@testable import TamaCore

@Test func pixCatalogAndCopies() {
    let model = DeviceCatalog.find(name: "pix")
    #expect(model?.family == .pix)
    #expect(model?.romSize == 0x800000)
    #expect(DeviceCatalog.find(name: "pix~2")?.modelID == "pix")
    #expect(DeviceCatalog.find(name: "pix-party~2")?.modelID == "pix-party")
    #expect(DeviceCatalog.find(name: "pix-party")?.family == .pix)
    #expect(DeviceCatalog.all().filter { $0.family == .pix }.map(\.id) == ["pix", "pix-party"])
}
