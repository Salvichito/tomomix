import Foundation
import TamaCore

/// Which devices currently have imported firmware — shared between the
/// gallery (foreground) and the BGAppRefreshTask handler (background), so
/// both agree on which save data to catch up and publish.
enum ActiveDeviceLookup {
    static func hasImportedROM(_ device: TamaDevice) -> Bool {
        FileManager.default.fileExists(atPath: SavePaths(device: device).importedROMPath.path)
    }

    /// Every device the player currently owns (has imported firmware for) —
    /// the gallery's page list, and the set the background refresh pass and
    /// the widget's device picker both draw from.
    static func allImported() -> [TamaDevice] {
        var devices: [TamaDevice] = []
        for model in DeviceCatalog.all() {
            devices.append(contentsOf: owned(of: model))
        }
        // The built-in pet has no ROM: it's owned while its save exists.
        if TomomixStore.exists {
            devices.append(DeviceCatalog.tomomix)
        }
        return devices
    }

    /// Every Tama of this model the player owns: its first one and any
    /// later copies, in copy order. Each one is a ROM file of its own.
    static func owned(of model: TamaDevice) -> [TamaDevice] {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: SavePaths.romsDirectory.path)) ?? []
        let numbers = names.compactMap { name -> Int? in
            guard name.hasSuffix(".bin") else { return nil }
            let parsed = DeviceCatalog.parse(String(name.dropLast(4)))
            return parsed.modelID == model.modelID ? parsed.copyNumber : nil
        }
        return Set(numbers).sorted().map { DeviceCatalog.copy(of: model, number: $0) }
    }

    /// The Tama that "Add Another" would create for this model: the lowest
    /// copy number nobody uses (1 again if the first one was removed).
    static func nextCopy(of model: TamaDevice) -> TamaDevice {
        let used = Set(owned(of: model).map(\.copyNumber))
        var number = 1
        while used.contains(number) { number += 1 }
        return DeviceCatalog.copy(of: model, number: number)
    }
}
