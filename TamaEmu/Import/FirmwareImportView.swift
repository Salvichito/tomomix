import SwiftUI
import TamaCore
import UniformTypeIdentifiers

/// Lets the user pick their own ROM dump. Never bundles firmware, and never
/// uploads it anywhere — it's copied straight into the app's own sandbox.
///
/// Device identity is asked for AFTER the file is picked, not before: ROM
/// size narrows the real device down to a short list (several devices share
/// the same size, so it can't fully identify one — see the comment at the
/// top of device.c), then DeviceDetector looks inside the file to pick the
/// exact one. Only when that isn't certain is the user asked, with the best
/// guess pre-selected.
struct FirmwareImportView: View {
    let devices: [TamaDevice]
    var onImported: (TamaDevice, URL) -> Void
    /// Called right before an owned Tama's firmware is replaced: its engine
    /// must be stopped first, or its next save would write the old game
    /// back over the new one.
    var beforeReplace: (TamaDevice) -> Void = { _ in }
    /// A synced Tama of this model that isn't on this device yet: a new ROM
    /// becomes it (same id, so its synced save follows) instead of a fresh one.
    var syncedCopy: (TamaDevice) -> TamaDevice? = { _ in nil }
    /// Imported from that synced pet's own page: no Add Another/Replace question.
    var target: TamaDevice?

    @State private var showingPicker = false
    @State private var errorMessage: String?
    @State private var pendingImport: PendingImport?
    @State private var pendingOverwrite: PendingOverwrite?

    private struct PendingImport {
        let url: URL
        let candidates: [TamaDevice]
        var selected: TamaDevice
        /// The first candidate is a real best guess from the file's
        /// contents, not just the first device of that size.
        let hasGuess: Bool
    }

    private struct PendingOverwrite {
        let url: URL
        /// The model picked for the file.
        let model: TamaDevice
        /// The Tamas of that model already owned, any of which the file
        /// could replace.
        let owned: [TamaDevice]
    }

    var body: some View {
        VStack(spacing: 12) {
            Text("Import a ROM dump (.bin) from a Tamagotchi device you own. Firmware is never bundled with this app and never leaves your device.")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)

            if let pending = pendingImport {
                Text(pending.hasGuess
                     ? String(localized: "This looks like a \(pending.candidates[0].title), but this version isn't one the app knows for sure. Please check it's right.")
                     : String(localized: "This file's size matches more than one device. Which one is it?"))
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                Picker("Device", selection: Binding(
                    get: { pendingImport?.selected ?? pending.selected },
                    set: { pendingImport?.selected = $0 }
                )) {
                    ForEach(pending.candidates) { device in
                        Text(device.title).tag(device)
                    }
                }
                .pickerStyle(.menu)
                Button("Use this device") { confirmImport() }
                    .buttonStyle(.borderedProminent)
                Button("Cancel") { cancelImport() }
                    .font(.footnote)
            } else {
                Button("Import firmware (.bin)") { showingPicker = true }
                    .buttonStyle(.borderedProminent)
            }

            if let errorMessage {
                Text(errorMessage)
                    .font(.footnote)
                    .foregroundStyle(.red)
                    .multilineTextAlignment(.center)
            }
        }
        .padding()
        .fileImporter(isPresented: $showingPicker, allowedContentTypes: [.data]) { result in
            switch result {
            case .success(let url):
                handlePicked(url)
            case .failure(let error):
                errorMessage = error.localizedDescription
            }
        }
        .confirmationDialog(
            "You already have a \(pendingOverwrite?.model.modelTitle ?? "")",
            isPresented: Binding(get: { pendingOverwrite != nil }, set: { if !$0 { cancelOverwrite() } }),
            titleVisibility: .visible
        ) {
            Button("Add Another") { confirmAddAnother() }
            if let owned = pendingOverwrite?.owned {
                ForEach(owned) { device in
                    Button(owned.count == 1 ? String(localized: "Replace It") : String(localized: "Replace \(device.title)"), role: .destructive) {
                        confirmOverwrite(device)
                    }
                }
            }
            Button("Cancel", role: .cancel) { cancelOverwrite() }
        } message: {
            Text("Add another one to raise side by side, or replace the one you have. Replacing erases its current save data and can't be undone.")
        }
    }

    private func handlePicked(_ url: URL) {
        guard url.pathExtension.lowercased() != "zip" else {
            errorMessage = String(localized: "Extract the firmware first, then select the .bin file.")
            return
        }
        guard url.startAccessingSecurityScopedResource() else {
            errorMessage = String(localized: "Could not access the selected file.")
            return
        }
        guard let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize else {
            url.stopAccessingSecurityScopedResource()
            errorMessage = String(localized: "Could not read the selected file.")
            return
        }
        // Size narrows it down; the file's contents usually settle it (see
        // DeviceDetector). Only read the file when size alone isn't enough:
        // several sizes match, or none does (a phone game's .jar has no
        // fixed size and is told by its manifest).
        // A dump a little short of the chip size, or holding more than the
        // chip (the ROM twice, filler), is identified and later stored as
        // exactly one chip; see DeviceDetector.normalized.
        var detectSize = size
        var sizeMatches = DeviceDetector.candidates(forFileSize: size, in: devices)
        let needsContents = size == 0x800000 || sizeMatches.count != 1 || sizeMatches.contains {
            $0.family == .smart || $0.family == .pix || $0.family == .v3
        }
        var rom = needsContents ? try? Data(contentsOf: url, options: .mappedIfSafe) : nil
        if needsContents && rom == nil {
            url.stopAccessingSecurityScopedResource()
            errorMessage = String(localized: "Could not read the selected file.")
            return
        }
        if let file = rom {
            let whole = DeviceDetector.normalized(file, in: devices)
            if whole.count != size {
                rom = whole
                detectSize = whole.count
                sizeMatches = DeviceDetector.candidates(forFileSize: detectSize, in: devices)
            }
        }
        let detection = DeviceDetector.detect(size: detectSize, rom: rom, in: devices)
        let candidates = detection.candidates
        errorMessage = nil
        switch candidates.count {
        case 0:
            url.stopAccessingSecurityScopedResource()
            if let rom, DeviceCatalog.isParadiseFirmware(rom) {
                errorMessage = String(localized: "This is a Tamagotchi Paradise ROM. Tomomix doesn’t support Paradise.")
                return
            }
            if let issue = detection.pixIssue {
                errorMessage = issue == .generalPlus
                    ? String(localized: "This Pix uses a GeneralPlus chip that Tomomix can’t emulate yet. Pix Wave 2 (v3) and Pix Party are supported.")
                    : String(localized: "Unsupported firmware. Choose a complete 8 MB Pix Wave 2 (v3) or Pix Party dump.")
                return
            }
            if sizeMatches.first?.family == .v3 {
                errorMessage = String(localized: "This firmware doesn't match this device. Check the ROM and try again.")
                return
            }
            if sizeMatches.first?.family == .smart {
                errorMessage = String(localized: "Invalid Tamagotchi Smart firmware. Check that the file is a complete, undamaged 16 MB dump.")
                return
            }
            let supportedSizes = Set(devices.map(\.romSize)).sorted()
                .map { String(localized: "\($0 / (1024 * 1024)) MB") }
                .joined(separator: ", ")
            errorMessage = String(localized: "This file is \(size) bytes, which doesn't match any supported device (expected one of: \(supportedSizes.map(String.init).joined(separator: ", "))). Make sure this is the right ROM dump.")
        case 1:
            // Access stays open — importFile(url:device:) closes it.
            importFile(url: url, device: candidates[0])
        default:
            // Ambiguous: several devices share this ROM size. Access stays
            // open until the user confirms or cancels.
            // The list is ordered best guess first.
            pendingImport = PendingImport(url: url, candidates: candidates, selected: candidates[0],
                                          hasGuess: rom != nil && candidates[0].family == .ctama)
        }
    }

    private func confirmImport() {
        guard let pending = pendingImport else { return }
        importFile(url: pending.url, device: pending.selected)
    }

    private func cancelImport() {
        pendingImport?.url.stopAccessingSecurityScopedResource()
        pendingImport = nil
    }

    private func importFile(url: URL, device: TamaDevice) {
        // Several real Tamas can be owned at once now, each keyed by
        // device.id — don't silently clobber an existing one's save data
        // just because the ambiguous-size picker (or a re-import) landed
        // on an already-owned model. Access stays open until confirmed or
        // cancelled, same as the ambiguous-device picker above.
        // The player then chooses: add another of the same model as a
        // Tama of its own, or replace one they have.
        let owned = ActiveDeviceLookup.owned(of: device)
        if let target, target.modelID == device.modelID, !owned.contains(where: { $0.id == target.id }) {
            performImport(url: url, device: target)
            return
        }
        if owned.isEmpty, let synced = syncedCopy(device) {
            performImport(url: url, device: synced)
            return
        }
        if !owned.isEmpty {
            pendingOverwrite = PendingOverwrite(url: url, model: device, owned: owned)
            errorMessage = nil
            return
        }
        performImport(url: url, device: DeviceCatalog.copy(of: device, number: 1))
    }

    private func confirmOverwrite(_ device: TamaDevice) {
        guard let pending = pendingOverwrite else { return }
        pendingOverwrite = nil
        beforeReplace(device)
        performImport(url: pending.url, device: device, replacing: true)
    }

    private func confirmAddAnother() {
        guard let pending = pendingOverwrite else { return }
        pendingOverwrite = nil
        let synced = syncedCopy(pending.model).flatMap { copy in pending.owned.contains { $0.id == copy.id } ? nil : copy }
        performImport(url: pending.url, device: synced ?? ActiveDeviceLookup.nextCopy(of: pending.model))
    }

    private func cancelOverwrite() {
        pendingOverwrite?.url.stopAccessingSecurityScopedResource()
        pendingOverwrite = nil
    }

    private func performImport(url: URL, device: TamaDevice, replacing: Bool = false) {
        defer { url.stopAccessingSecurityScopedResource() }
        do {
            let paths = SavePaths(device: device)
            try paths.ensureDirectoriesExist()
            if replacing {
                // Nothing else (a background catch-up) may be writing this
                // Tama's files while they're swapped.
                let gate = EngineGate.gate(for: device)
                // Not without it: a load of the old one that waits for this
                // very thread would save it over the new firmware afterwards.
                guard gate.acquire(timeout: 10) else {
                    errorMessage = String(localized: "Something went wrong. Try again in a moment.")
                    return
                }
                defer { gate.release() }
                // The old save stays in Backups, then goes: the new
                // firmware starts fresh, like a new toy.
                paths.makeBackup(reason: .beforeImport)
                paths.deleteSaveFiles()
                // A new toy starts running, even if the old one was paused.
                DevicePauseState.setPaused(false, for: device)
            }
            let destination = paths.importedROMPath
            if FileManager.default.fileExists(atPath: destination.path) {
                try FileManager.default.removeItem(at: destination)
            }
            try FileManager.default.copyItem(at: url, to: destination)
            try DeviceDetector.normalizeDump(at: destination, for: device)
            errorMessage = nil
            pendingImport = nil
            onImported(device, destination)
        } catch {
            errorMessage = error.localizedDescription
        }
    }
}
