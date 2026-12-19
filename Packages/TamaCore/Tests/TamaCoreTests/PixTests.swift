import Testing
@testable import TamaCore

@Test func pixCatalogAndCopies() {
    let model = DeviceCatalog.find(name: "pix")
    #expect(model?.family == .pix)
    #expect(model?.romSize == 0x800000)
    #expect(DeviceCatalog.find(name: "pix~2")?.modelID == "pix")
}
