import Foundation
import Observation
import TamaCore
import UIKit
import os

/// Tomomix Sync on this device: turning it on, pairing, and moving each
/// pet between the player's devices. Premium only.
///
/// Each synced pet has one holder, the device that plays it. Here:
///   - opening a pet held elsewhere brings it here first (silently when
///     the other device isn't playing it, otherwise by asking it);
///   - a pet this device holds is uploaded every time it stops (leaving
///     its page, the app going to the background, a background refresh);
///   - while it's on screen, a heartbeat tells other devices it's in use,
///     and hands it over when one of them asks.
/// Only the holder catches a pet up in the background, so a call never
/// shows on two phones.
@MainActor
@Observable
final class SyncManager {
    static let shared = SyncManager()

    /// What a page shows instead of the pet while it isn't here.
    enum PageStatus: Equatable {
        /// A quick look at the server before playing this device's own copy.
        case confirming
        case checking
        case busy(String)
        case asking(String)
        case noAnswer(String, Date?)
        case elsewhere(String)
        case offline(String?)
        case failed(String)
    }

    private(set) var secret: SyncSecret? = SyncKeychain.secret
    private(set) var state: SyncState?
    private(set) var pageStatus: [String: PageStatus] = [:] {
        didSet {
            // A page that was waiting on Sync can play now: start it if
            // it's on screen. Whatever path cleared the status, the pet
            // never stays frozen on a page with nothing on it.
            for id in oldValue.keys where pageStatus[id] == nil {
                if let device = gallery?.device(withID: id) { restartIfOnScreen(device) }
            }
        }
    }
    private(set) var isWorking = false
    /// The long steps of turning sync on, joining or restoring, shown as a
    /// card with a step and a bar. nil: no card.
    enum SetupStep: Equatable {
        case connecting
        case settingUp
        case uploading(done: Int, total: Int)
        case almostDone
        case done
    }
    private(set) var setupStep: SetupStep?
    func closeSetupProgress() { setupStep = nil }

    /// A pet on its way here: who from, and how much has arrived (when known).
    /// A pet on its way here: what's happening, with real numbers (never a bare spinner).
    /// askUntil: when asking stops waiting for the other device; done/total: bytes downloaded;
    /// placing: downloaded, now being put in place. Android: same.
    struct Bringing: Equatable {
        var from: String?
        var fraction: Double?
        var done: Int?
        var total: Int?
        var placing = false
        var askUntil: Date?
    }
    private(set) var bringing: [String: Bringing] = [:]
    /// Waiting for the other device to hand over the group (Join).
    private(set) var isJoining = false
    private var joinTask: Task<SyncSecret, Error>?
    var lastError: String?
    /// A one-time message for the gallery ("Brought Tomo over from …").
    var banner: String?

    weak var gallery: GalleryViewModel?
    private var beatTask: Task<Void, Never>?

    // MARK: Stored on this device

    nonisolated private static var defaults: UserDefaults { .standard }
    private enum Key {
        static let deviceID = "sync.deviceID"
        static let name = "sync.deviceName"
        static let versions = "sync.versions"
        static let holders = "sync.holders"
        static let excluded = "sync.excluded"
        static let forced = "sync.forced"
        static let playedOffline = "sync.playedOffline"
        static let leftGroup = "sync.leftGroup"
        static let leftPets = "sync.leftPets"
        static let on = "sync.on"
    }

    /// This device's own random id in the group.
    nonisolated static var deviceID: String {
        if let id = defaults.string(forKey: Key.deviceID) { return id }
        let id = UUID().uuidString
        defaults.set(id, forKey: Key.deviceID)
        return id
    }

    /// What the other devices call this one until it's renamed in Settings > Sync: iOS no longer
    /// shares the phone's own name ("Salvador's iPhone"), so "your iPhone" / "your iPad" / "your Mac".
    static var defaultDeviceName: String {
        if ProcessInfo.processInfo.isiOSAppOnMac || ProcessInfo.processInfo.isMacCatalystApp { return String(localized: "your Mac") }
        return UIDevice.current.userInterfaceIdiom == .pad ? String(localized: "your iPad") : String(localized: "your iPhone")
    }

    var deviceName: String {
        get { Self.defaults.string(forKey: Key.name) ?? Self.defaultDeviceName }
        set {
            let trimmed = newValue.trimmingCharacters(in: .whitespacesAndNewlines)
            Self.defaults.set(trimmed.isEmpty ? nil : String(trimmed.prefix(40)), forKey: Key.name)
        }
    }

    /// The version of each pet this device last uploaded or downloaded.
    private var versions: [String: Int] {
        get { Self.defaults.dictionary(forKey: Key.versions) as? [String: Int] ?? [:] }
        set { Self.defaults.set(newValue, forKey: Key.versions) }
    }

    /// Who held each synced pet when this device last looked ("" = no one).
    private var holders: [String: String] {
        get { Self.defaults.dictionary(forKey: Key.holders) as? [String: String] ?? [:] }
        set { Self.defaults.set(newValue, forKey: Key.holders) }
    }

    /// Pets this device keeps to itself (taken out of sync elsewhere).
    private var excluded: Set<String> {
        get { Set(Self.defaults.stringArray(forKey: Key.excluded) ?? []) }
        set { Self.defaults.set(Array(newValue), forKey: Key.excluded) }
    }

    /// Pets played here while sync couldn't be reached: taken over for
    /// good at the next upload.
    private var forced: Set<String> {
        get { Set(Self.defaults.stringArray(forKey: Key.forced) ?? []) }
        set { Self.defaults.set(Array(newValue), forKey: Key.forced) }
    }

    /// Pets played here with "Play This Copy" whose play never made it to
    /// sync. If newer progress from another device wins, the player is told.
    private var playedOffline: Set<String> {
        get { Set(Self.defaults.stringArray(forKey: Key.playedOffline) ?? []) }
        set { Self.defaults.set(Array(newValue), forKey: Key.playedOffline) }
    }

    /// Joining asks "Which Tomomix do you want to keep?" when both this
    /// device and the group have one. True while it's asked.
    private(set) var askingTomomix = false
    private var tomomixAnswer: CheckedContinuation<Bool, Never>?
    /// The answer: true keeps this device's Tomomix, false the synced one.
    func answerTomomix(keepThisDevices: Bool) {
        askingTomomix = false
        tomomixAnswer?.resume(returning: keepThisDevices)
        tomomixAnswer = nil
    }
    /// The last join kept some of this device's pets as extra copies.
    private(set) var keptCopies = false

    /// Sync's log lines: in Console.app, filter on the "TomoSync" category.
    nonisolated static let log = Logger(subsystem: "com.fluorescente.TamaEmu", category: "TomoSync")

    /// When each pet was last confirmed with the server as this device's,
    /// so swiping back and forth doesn't ask every time.
    private var confirmedAt: [String: Date] = [:]

    /// Sync is on and Premium is unlocked.
    var isActive: Bool { secret != nil && WidgetSharedState.isPremium }

    /// For the background refresh and notifications, from any thread: may
    /// this device run this pet while the app is closed? Not when another
    /// device holds it.
    nonisolated static func mayRunInBackground(_ id: String) -> Bool {
        guard defaults.bool(forKey: Key.on), WidgetSharedState.isPremium else { return true }
        let holders = defaults.dictionary(forKey: Key.holders) as? [String: String] ?? [:]
        guard let holder = holders[id], !holder.isEmpty else { return true }
        return holder == deviceID
    }

    private var client: SyncClient? {
        secret.map { SyncClient(secret: $0, deviceID: Self.deviceID) }
    }

    private init() {
        Self.defaults.set(secret != nil, forKey: Key.on)
        NotificationCenter.default.addObserver(forName: SyncClient.goneNotification, object: nil, queue: .main) { note in
            let group = note.userInfo?["group"] as? String
            let removed = note.userInfo?["removed"] as? Bool ?? false
            Task { @MainActor in SyncManager.shared.groupGone(group: group, removed: removed) }
        }
    }

    /// Shown once when sync was turned off on another device (or this one
    /// was removed there). nil: nothing to say.
    var goneNotice: String?

    /// The server says this device's group is gone: sync turns off here
    /// just like leaving (every pet stays and plays here), and says why.
    private func groupGone(group: String?, removed: Bool) {
        guard let secret, group == secret.groupID else { return }
        Self.log.info("group gone (\(removed ? "this device removed" : "deleted", privacy: .public)): turning sync off")
        forget()
        goneNotice = (removed ? SyncError.removed : SyncError.deleted).localizedDescription
    }

    func name(ofDevice id: String?) -> String {
        guard let id else { return String(localized: "another device") }
        if id == Self.deviceID { return deviceName }
        return state?.devices.first { $0.id == id }?.name ?? String(localized: "another device")
    }

    // MARK: Turning it on and off

    /// Makes a new group with this device in it, and uploads every pet.
    func turnOn() async {
        await start(with: .random(), joining: false)
    }

    /// Joins the group of the device showing `code`. Returns true once this
    /// device is in that group. If this device was syncing on its own (a
    /// group with only itself in it), that group is deleted after the switch.
    /// Cancelling (`cancelJoin`) leaves everything as it was.
    @discardableResult
    func join(code: String) async -> Bool {
        guard !isJoining else { return false }
        isJoining = true
        lastError = nil
        defer { isJoining = false; joinTask = nil }
        let task = Task { try await SyncClient.joinWithCode(code) }
        joinTask = task
        let newSecret: SyncSecret
        do {
            newSecret = try await task.value
        } catch {
            if !task.isCancelled { lastError = error.localizedDescription }
            return false
        }
        let previous = client
        await start(with: newSecret, joining: true)
        guard lastError == nil, secret?.groupID == newSecret.groupID else { return false }
        if let previous, previous.secret.groupID != newSecret.groupID {
            try? await previous.deleteEverything()
        }
        return true
    }

    /// Stops waiting for the other device. Nothing on this device changes.
    func cancelJoin() {
        joinTask?.cancel()
    }

    /// This device is in a group with no other device: it may join another
    /// group without leaving first.
    var isAlone: Bool {
        guard let state else { return false }
        return state.devices.allSatisfy { $0.id == Self.deviceID }
    }

    /// Comes back to a group with its recovery code (every device lost).
    func recover(code: String) async {
        guard let secret = SyncSecret(recoveryCode: code) else {
            lastError = String(localized: "That isn't a recovery code. It has 32 letters and numbers.")
            return
        }
        await start(with: secret, joining: true, restoring: true)
    }

    private func start(with secret: SyncSecret, joining: Bool, restoring: Bool = false) async {
        isWorking = true
        lastError = nil
        setupStep = joining && !restoring ? .connecting : .settingUp
        defer { isWorking = false }
        // Every pet here joins, archived ones too: they come back to the
        // pages first (still paused), so join's copy numbering sees them.
        gallery?.restoreAllArchived()
        let client = SyncClient(secret: secret, deviceID: Self.deviceID)
        do {
            let state = try await client.createOrJoinGroup(name: deviceName)
            SyncKeychain.secret = secret
            self.secret = secret
            Self.defaults.set(true, forKey: Key.on)
            versions = [:]
            excluded = []
            forced = []
            playedOffline = []
            keptCopies = false
            if joining {
                // Every pet here joins too. One the group already has an
                // id for becomes another copy here, so both are kept --
                // before anything can be brought over it. Pets this device
                // synced in this same group before leaving are the same
                // pets, not clashes.
                let sameGroup = Self.defaults.string(forKey: Key.leftGroup) == secret.groupID
                let samePets = sameGroup ? Set(Self.defaults.stringArray(forKey: Key.leftPets) ?? []) : []
                keptCopies = keepBoth(with: state, samePets: samePets)
            }
            Self.defaults.removeObject(forKey: Key.leftGroup)
            Self.defaults.removeObject(forKey: Key.leftPets)
            apply(state)
            var keepOwnTomomix = false
            if joining {
                if gallery?.device(withID: DeviceCatalog.tomomix.id) != nil,
                   state.pets.contains(where: { $0.id == DeviceCatalog.tomomix.id }) {
                    keepOwnTomomix = await withCheckedContinuation { answer in
                        tomomixAnswer = answer
                        askingTomomix = true
                    }
                }
                addMissingTomomix()
            }
            await uploadLocalOnlyPets()
            if keepOwnTomomix, let tomomix = gallery?.device(withID: DeviceCatalog.tomomix.id) {
                await keepThisDevicesCopy(tomomix)
            }
            setupStep = .almostDone
            await refresh()
            startBeats()
            // The pet on screen may be one the group has a newer copy of.
            if joining, let gallery, let id = gallery.selectedPage, let device = gallery.device(withID: id) {
                gallery.pageDidDisappear(device)
                gallery.pageDidAppear(device)
            }
            setupStep = lastError == nil ? .done : nil
        } catch {
            setupStep = nil
            lastError = error.localizedDescription
        }
    }

    /// Joining: each pet here that has the same id as one in the group
    /// (same model and copy number) moves to the next free copy number, so
    /// it's uploaded as a pet of its own instead of being replaced. Tomomix
    /// isn't moved (there's only one). True if any moved.
    private func keepBoth(with state: SyncState, samePets: Set<String>) -> Bool {
        guard let gallery else { return false }
        let onServer = Set(state.pets.map(\.id))
        var taken = onServer.union(gallery.ownedDevices.map(\.id))
        var moved = false
        for device in gallery.ownedDevices
        where device.family != .tomomix && onServer.contains(device.id) && !samePets.contains(device.id) {
            Self.log.info("join: \(device.id, privacy: .public) is in the group too, keeping both")
            var number = 2
            while taken.contains(DeviceCatalog.copy(of: device, number: number).id) { number += 1 }
            taken.insert(DeviceCatalog.copy(of: device, number: number).id)
            gallery.renumber(device, toCopy: number)
            moved = true
        }
        return moved
    }

    /// "This Device's" Tomomix: it replaces the synced one (which the other
    /// devices keep in Backups when it reaches them).
    private func keepThisDevicesCopy(_ device: TamaDevice) async {
        guard let client else { return }
        gallery?.flushForSync(device)
        do {
            _ = try await client.take(device.id, mode: .force)
            holders[device.id] = Self.deviceID
            if let version = state?.pets.first(where: { $0.id == device.id })?.version { versions[device.id] = version }
            await upload(device)
        } catch {
            lastError = error.localizedDescription
        }
    }

    /// Takes a pet out of Sync for every device: its synced save is deleted
    /// from the server. Devices that have it keep their own copy, unsynced
    /// (`apply` moves it to `excluded`); faded "Needs ROM" pages for it go.
    func removeFromSync(_ id: String) async {
        guard let client else { return }
        do {
            try await client.forget(id)
            Self.log.info("removed \(id, privacy: .public) from sync")
            await refresh()
        } catch {
            lastError = error.localizedDescription
        }
    }

    /// Leaving: how many of this device's pets are saved to Sync so far
    /// (shown as "Saving your pets to Sync…"). nil: not saving.
    private(set) var leaveProgress: (done: Int, total: Int)?
    /// Leaving couldn't save the latest progress: asks Leave Anyway / Try Again.
    var leaveFailed = false

    /// This device leaves; the others keep syncing. Its pets stay here.
    /// First it saves every pet it holds to Sync, so the other devices get
    /// the latest progress; if that fails, it asks (`leaveFailed`) unless
    /// `anyway`.
    func leave(anyway: Bool = false) async {
        isWorking = true
        defer { isWorking = false; leaveProgress = nil }
        if !anyway, let gallery {
            let held = gallery.allDevices.filter { isSynced($0.id) && holders[$0.id] == Self.deviceID }
            if let id = gallery.selectedPage, let device = held.first(where: { $0.id == id }) {
                gallery.flushForSync(device)
            }
            leaveProgress = (0, held.count)
            var failed = 0
            for device in held {
                if await !upload(device) { failed += 1 }
                leaveProgress = (min((leaveProgress?.done ?? 0) + 1, held.count), held.count)
            }
            Self.log.info("leave: saved \(held.count - failed) of \(held.count) pets")
            if failed > 0 {
                leaveFailed = true
                return
            }
        }
        try? await client?.leave()
        // Rejoining this group later: these are the same pets, not clashes.
        if let secret {
            Self.defaults.set(secret.groupID, forKey: Key.leftGroup)
            Self.defaults.set(Array(versions.keys), forKey: Key.leftPets)
        }
        forget()
    }

    /// Deletes the group and every save in it from the server, for every
    /// device. Pets stay on the devices.
    func deleteEverything() async {
        isWorking = true
        lastError = nil
        defer { isWorking = false }
        do {
            try await client?.deleteEverything()
            forget()
        } catch {
            lastError = error.localizedDescription
        }
    }

    private func forget() {
        beatTask?.cancel()
        SyncKeychain.secret = nil
        secret = nil
        state = nil
        Self.defaults.set(false, forKey: Key.on)
        versions = [:]
        holders = [:]
        excluded = []
        forced = []
        playedOffline = []
        confirmedAt = [:]
        let waiting = pageStatus.keys
        pageStatus = [:]
        // Pages that were waiting for a pet can play it now.
        for id in waiting { if let device = gallery?.device(withID: id) { restartIfOnScreen(device) } }
    }

    func markLost(_ device: SyncDeviceInfo) async {
        do {
            try await client?.markLost(device.id)
            await refresh()
        } catch {
            lastError = error.localizedDescription
        }
    }

    /// The group device's side of adding a device: shows `code` until the
    /// new device has typed it, then hands it the secret.
    func pairingCode() async throws -> String {
        guard let client else { throw SyncError.removed }
        return try await client.newPairingCode()
    }

    func waitForPairing(code: String, shouldStop: @escaping () -> Bool) async throws {
        guard let client else { throw SyncError.removed }
        let deadline = Date().addingTimeInterval(10 * 60)
        var triedSeal = false
        while Date() < deadline {
            if shouldStop() { throw CancellationError() }
            let key: String?
            do {
                key = try await client.joinerKey(code: code)
            } catch SyncError.server(404, _) {
                // Gone right after a seal whose answer got lost: the new
                // device collected it.
                if triedSeal { await refresh(); return }
                throw SyncError.expired
            } catch SyncError.offline {
                // The app was in the background or the network blinked: keep
                // waiting until the code runs out.
                try await Task.sleep(for: .seconds(2))
                continue
            }
            if let key {
                do {
                    triedSeal = true
                    try await client.seal(code: code, joinerKey: key)
                } catch SyncError.offline {
                    try await Task.sleep(for: .seconds(2))
                    continue
                }
                // Give the new device a moment to say hello, then show it.
                try? await Task.sleep(for: .seconds(4))
                await refresh()
                return
            }
            try await Task.sleep(for: .seconds(2))
        }
        throw SyncError.expired
    }

    // MARK: Keeping up with the group

    func refresh() async {
        guard isActive, let client else { return }
        do {
            let state = try await client.state()
            apply(state)
            lastError = nil
            // The group still has an old name for this device (renamed here, or from before the
            // friendlier default): tell it. Android: same.
            if let me = state.devices.first(where: { $0.id == Self.deviceID }), me.name != deviceName,
               let updated = try? await client.hello(name: deviceName) {
                apply(updated)
            }
        } catch SyncError.removed, SyncError.deleted {
            // groupGone has turned sync off and says so.
        } catch SyncError.server(401, _) {
            // This device isn't in the group's list (left elsewhere): join again.
            if let state = try? await client.hello(name: deviceName) { apply(state) }
        } catch {
            lastError = error.localizedDescription
        }
    }

    private func apply(_ state: SyncState) {
        self.state = state
        var holders = self.holders
        var versions = self.versions
        var excluded = self.excluded
        let onServer = Set(state.pets.map(\.id))
        for pet in state.pets { holders[pet.id] = pet.holder ?? "" }
        // Pets taken out of sync on another device stay here, unsynced.
        for id in Array(holders.keys) where !onServer.contains(id) {
            holders[id] = nil
            if versions.removeValue(forKey: id) != nil { excluded.insert(id) }
        }
        self.holders = holders
        self.versions = versions
        self.excluded = excluded
    }

    /// A synced pet whose ROM isn't on this device: the gallery shows it as
    /// a faded page until the ROM is added. Firmware is never synced.
    struct MissingPet: Identifiable, Equatable {
        static let pagePrefix = "sync-missing:"
        /// The Tama it becomes once its ROM is imported (same id as in sync).
        let device: TamaDevice
        let title: String
        var id: String { Self.pagePrefix + device.id }
        /// This device already has a ROM of the same model (another copy
        /// of it), so it can be added here without picking a file.
        var hasROMHere: Bool { !ActiveDeviceLookup.owned(of: device).isEmpty }
    }

    var missingPets: [MissingPet] {
        guard isActive else { return [] }
        return missingHere.compactMap { entry in
            let id = entry.info.id
            guard id != DeviceCatalog.tomomix.id, !excluded.contains(id),
                  let device = DeviceCatalog.find(name: id), device.family != .tomomix else { return nil }
            return MissingPet(device: device, title: entry.meta?.title ?? device.title)
        }
    }

    /// Pets in the group that this device doesn't have.
    var missingHere: [(info: SyncPetInfo, meta: SyncPetMeta?)] {
        guard let state, let gallery else { return [] }
        return state.pets.filter { gallery.anyDevice(withID: $0.id) == nil }.map { ($0, decodeMeta($0.meta)) }
    }

    func decodeMeta(_ text: String?) -> SyncPetMeta? {
        guard let secret, let text, let data = Data(base64Encoded: text),
              let plain = try? SyncCrypto.open(data, key: secret.key) else { return nil }
        return try? JSONDecoder().decode(SyncPetMeta.self, from: plain)
    }

    /// The synced tomomix, on a device that doesn't have one.
    func addMissingTomomix() {
        guard let gallery, gallery.canAddTomomix,
              state?.pets.contains(where: { $0.id == DeviceCatalog.tomomix.id }) == true else { return }
        gallery.addSyncedTomomix()
    }

    func isSynced(_ id: String) -> Bool { isActive && !excluded.contains(id) }

    func holderName(of id: String) -> String? {
        guard let holder = holders[id], !holder.isEmpty else { return nil }
        return holder == Self.deviceID ? deviceName : name(ofDevice: holder)
    }

    // MARK: Pages

    /// Called before a page starts its pet. True: start it now. False: the
    /// pet is being brought here (or is elsewhere); the page shows
    /// `pageStatus` and starts once it's here.
    func mayStart(_ device: TamaDevice) -> Bool {
        let id = device.id
        guard isSynced(id) else { return true }
        if pageStatus[id] != nil { return false }
        if forced.contains(id) { return true }
        let holder = holders[id]
        let onServer = state?.pets.first { $0.id == id }
        let newer = (onServer?.version ?? 0) > (versions[id] ?? 0)
        if holder == nil {
            // Never synced yet: uploads when it stops.
            return true
        }
        if holder == Self.deviceID && !newer {
            // Already here, as far as this device knows. Another device may
            // have taken it while this one was offline, so ask the server
            // first (unless it just said yes).
            if let at = confirmedAt[id], Date().timeIntervalSince(at) < 30 { return true }
            Task { await confirm(device) }
            return false
        }
        if holder == "" && !newer {
            // No one had it, as far as this device knows: take it first (another device may have
            // opened it since), then play. Never plays without the server's yes.
            Task { await confirm(device) }
            return false
        }
        Task { await bringHere(device, mode: .auto) }
        return false
    }

    /// A quick check (up to 4 s) that this device's copy is still the one to
    /// play: plays it if so, brings the newer one over if not, and says so
    /// when sync can't be reached.
    private func confirm(_ device: TamaDevice) async {
        guard let client else { return }
        let id = device.id
        pageStatus[id] = .confirming
        do {
            let result = try await Self.withTimeout(seconds: 4) { try await client.take(id, mode: .auto) }
            Self.log.info("confirm \(id, privacy: .public): taken=\(result.taken) holder=\(result.holder ?? "-", privacy: .public)")
            if result.taken && (result.version ?? 0) <= (versions[id] ?? 0) {
                holders[id] = Self.deviceID
                confirmedAt[id] = Date()
                claim(id)
                pageStatus[id] = nil
                restartIfOnScreen(device)
            } else {
                // Straight on to bringing it (which shows its own status):
                // clearing the status here would start the old copy.
                await bringHere(device, mode: .auto)
            }
        } catch SyncError.offline {
            pageStatus[id] = .offline(nil)
        } catch SyncError.server(404, _) {
            holders[id] = nil
            pageStatus[id] = nil
            restartIfOnScreen(device)
        } catch is CancellationError {
            pageStatus[id] = nil
        } catch {
            pageStatus[id] = .failed(error.localizedDescription)
        }
    }

    /// Runs `work`, or throws `.offline` if it takes longer than `seconds`.
    private static func withTimeout<T: Sendable>(seconds: Double, _ work: @escaping @Sendable () async throws -> T) async throws -> T {
        try await withThrowingTaskGroup(of: T.self) { group in
            group.addTask { try await work() }
            group.addTask {
                try await Task.sleep(for: .seconds(seconds))
                throw SyncError.offline
            }
            defer { group.cancelAll() }
            guard let first = try await group.next() else { throw SyncError.offline }
            return first
        }
    }

    /// Brings a pet to this device: `.auto` when the holder isn't playing
    /// it, `.ask` to ask the holder for it, `.force` when it's lost.
    func bringHere(_ device: TamaDevice, mode: SyncClient.TakeMode) async {
        guard let client, let secret else { return }
        let id = device.id
        // One at a time per pet: two at once each put a copy in place and started it.
        guard bringingNow.insert(id).inserted else {
            Self.log.info("already bringing \(id, privacy: .public)")
            return
        }
        defer { bringingNow.remove(id) }
        let previous = holders[id]
        pageStatus[id] = mode == .ask ? .asking(name(ofDevice: previous)) : .checking
        let fromName = previous.flatMap { $0.isEmpty || $0 == Self.deviceID ? nil : name(ofDevice: $0) }
        // Asking waits for the holder's next beat, 30 s at most (see below).
        bringing[id] = Bringing(from: fromName, fraction: nil, askUntil: mode == .ask ? Date().addingTimeInterval(31) : nil)
        defer { bringing[id] = nil }
        do {
            var result = try await client.take(id, mode: mode)
            Self.log.info("take \(id, privacy: .public) \(mode.rawValue, privacy: .public): taken=\(result.taken) holder=\(result.holder ?? "-", privacy: .public)")
            if !result.taken && mode == .ask {
                // The holder hands it over at its next heartbeat (every
                // 10 s while it's open there). One that stops beating (closed, in the background)
                // isn't playing it, and the server lets it go after 25 s: wait 30 s at most.
                for _ in 0..<12 where !result.taken {
                    try await Task.sleep(for: .seconds(2.5))
                    result = try await client.take(id, mode: .auto)
                }
                if !result.taken {
                    Self.log.info("\(id, privacy: .public): no answer from \(result.holder ?? "-", privacy: .public)")
                    let savedAt = state?.pets.first { $0.id == id }?.savedAt.map { Date(timeIntervalSince1970: $0 / 1000) }
                    pageStatus[id] = .noAnswer(name(ofDevice: result.holder ?? previous), savedAt)
                    return
                }
            }
            guard result.taken else {
                holders[id] = result.holder ?? previous ?? ""
                pageStatus[id] = .busy(name(ofDevice: result.holder ?? previous))
                return
            }
            holders[id] = Self.deviceID
            forced.remove(id)
            confirmedAt[id] = Date()
            claim(id)
            if let version = result.version, version > (versions[id] ?? 0) {
                pageStatus[id] = .checking
                let expected = state?.pets.first { $0.id == id }?.size
                bringing[id]?.askUntil = nil
                let (data, got) = try await client.download(id, expected: expected) { done, total in
                    Task { @MainActor in
                        if SyncManager.shared.bringing[id] != nil {
                            SyncManager.shared.bringing[id]?.fraction = min(1, Double(done) / Double(total))
                            SyncManager.shared.bringing[id]?.done = done
                            SyncManager.shared.bringing[id]?.total = total
                        }
                    }
                }
                bringing[id]?.placing = true
                let bundle = try JSONDecoder().decode(SyncBundle.self, from: SyncCrypto.open(data, key: secret.key))
                gallery?.stopForSync(device)
                try SyncPetCodec.apply(bundle, to: device)
                versions[id] = got
                if bundle.name != TamaNames.name(for: id) || gallery?.device(withID: id)?.title != device.title {
                    gallery?.renameDevice(device, to: bundle.name)
                }
                let title = gallery?.device(withID: id)?.title ?? device.title
                if playedOffline.contains(id) {
                    // What was played here offline lost to newer progress.
                    playedOffline.remove(id)
                    let from = previous.flatMap { $0.isEmpty || $0 == Self.deviceID ? nil : name(ofDevice: $0) }
                        ?? String(localized: "another device")
                    banner = String(localized: "\(title)'s newer progress from \(from) replaced what you played here while offline. That copy is in Backups.")
                } else if let from = previous, !from.isEmpty, from != Self.deviceID {
                    banner = String(localized: "Brought \(title) over from \(name(ofDevice: from)).")
                }
                if device.family == .ctama, let theirs = bundle.firmware,
                   let ours = SyncPetCodec.firmwareHash(device), theirs != ours {
                    banner = String(localized: "\(device.title) came from a different firmware dump, so it may restart from its last game save.")
                }
            }
            pageStatus[id] = nil
            restartIfOnScreen(device)
            await refresh()
        } catch SyncError.offline {
            pageStatus[id] = .offline(previous.flatMap { $0.isEmpty ? nil : name(ofDevice: $0) })
        } catch SyncError.server(404, _) {
            // Not in the group any more: it's this device's own again.
            holders[id] = nil
            pageStatus[id] = nil
            restartIfOnScreen(device)
        } catch is CancellationError {
            pageStatus[id] = nil
        } catch {
            pageStatus[id] = .failed(error.localizedDescription)
        }
    }

    /// "Leave it there": the page keeps showing where the pet is.
    func leaveThere(_ device: TamaDevice) {
        pageStatus[device.id] = .elsewhere(holderName(of: device.id) ?? name(ofDevice: nil))
    }

    /// Sync can't be reached: play this copy anyway. It takes over at
    /// the next upload.
    func playAnyway(_ device: TamaDevice) {
        forced.insert(device.id)
        playedOffline.insert(device.id)
        holders[device.id] = Self.deviceID
        pageStatus[device.id] = nil
        restartIfOnScreen(device)
    }

    /// Pets being brought here right now (bringHere runs once per pet at a time).
    private var bringingNow: Set<String> = []

    func retry(_ device: TamaDevice) {
        // Not by clearing the status first: a page whose status clears starts its pet, which
        // brought it a second time alongside this (two copies running, found by the two-device tests).
        Task { await bringHere(device, mode: .auto) }
    }

    /// Input reached a stopped pet: start the page on screen if this device
    /// may play it (when it's on another device, its page says so instead).
    func wakePageOnScreen() {
        guard let gallery, let id = gallery.selectedPage, let device = gallery.device(withID: id) else { return }
        Self.log.info("input while \(id, privacy: .public) is stopped: trying to start it")
        restartIfOnScreen(device)
    }

    private func restartIfOnScreen(_ device: TamaDevice) {
        guard let gallery, gallery.selectedPage == device.id, UIApplication.shared.applicationState != .background else { return }
        gallery.pageDidAppear(device)
    }

    /// A pet stopped (and saved). Uploads it if this device holds it.
    func petStopped(_ device: TamaDevice) {
        let id = device.id
        guard isSynced(id), pageStatus[id] == nil else { return }
        let holder = holders[id]
        // Never over a newer copy from another device.
        let serverVersion = state?.pets.first { $0.id == id }?.version
        let current = serverVersion == nil || serverVersion == versions[id]
        guard forced.contains(id) || holder == Self.deviceID || holder == nil || (holder == "" && current) else { return }
        let task = UIApplication.shared.beginBackgroundTask(withName: "Sync upload")
        Task {
            // Stopped here (app in the background, or another pet on screen): let go of it too, so
            // another device showing it gets it within a beat instead of waiting until this one
            // stops counting as playing (25 s) or the app is reopened. Not if it's on screen here
            // again by now (a restart of its page). Android: same.
            if await upload(device),
               !(UIApplication.shared.applicationState == .active && gallery?.selectedPage == id), let client {
                try? await client.release(id)
                // Nobody has it now (no heartbeats for it from here); opening it again takes it back.
                if holders[id] == Self.deviceID { holders[id] = "" }
                Self.log.info("\(id, privacy: .public): uploaded and released")
            }
            if task != .invalid { UIApplication.shared.endBackgroundTask(task) }
        }
    }

    @discardableResult
    func upload(_ device: TamaDevice) async -> Bool {
        let id = device.id
        // A pet the group already has, that this device never got the synced
        // copy of (e.g. a tomomix added because Sync has one): its local copy
        // never goes up over the group's.
        if state?.pets.contains(where: { $0.id == id }) == true, versions[id] == nil, !forced.contains(id) {
            Self.log.info("not uploading \(id, privacy: .public): this device never had its synced copy")
            return false
        }
        guard let client, let secret, let bundle = SyncPetCodec.bundle(for: device) else { return false }
        do {
            if forced.contains(id) {
                // Played here while sync couldn't be reached. Newer progress
                // from another device always wins: then this copy isn't
                // sent, and the next open brings the newer one (backing
                // this one up) and says so.
                apply(try await client.state())
                let serverVersion = state?.pets.first { $0.id == id }?.version ?? 0
                forced.remove(id)
                if serverVersion > (versions[id] ?? 0) {
                    holders[id] = state?.pets.first { $0.id == id }?.holder ?? ""
                    return false
                }
                _ = try? await client.take(id, mode: .force)
            }
            let sealed = try SyncCrypto.seal(try JSONEncoder().encode(bundle), key: secret.key)
            let meta = try SyncCrypto.seal(try JSONEncoder().encode(SyncPetCodec.meta(for: device)), key: secret.key).base64EncodedString()
            let savedAt = Date(timeIntervalSince1970: TimeInterval(bundle.savedAt) / 1000)
            if let version = try await client.upload(id, sealed: sealed, savedAt: savedAt, meta: meta, baseVersion: versions[id]) {
                versions[id] = version
                holders[id] = Self.deviceID
                playedOffline.remove(id)
                return true
            }
            // Another device has it now.
            await refresh()
        } catch {
            lastError = error.localizedDescription
        }
        return false
    }

    /// After turning sync on or joining: the pets only this device has
    /// (the ones the group already has aren't sent again), three at a time.
    private func uploadLocalOnlyPets() async {
        guard let gallery else { return }
        let onServer = Set(state?.pets.map(\.id) ?? [])
        let ids = gallery.ownedDevices.map(\.id).filter { !onServer.contains($0) }
        guard !ids.isEmpty else { return }
        if let selected = gallery.selectedPage, ids.contains(selected), let device = gallery.device(withID: selected) {
            gallery.flushForSync(device)
        }
        var done = 0
        setupStep = .uploading(done: 0, total: ids.count)
        await withTaskGroup(of: Void.self) { group in
            var next = 0
            func addNext() {
                guard next < ids.count else { return }
                let id = ids[next]
                next += 1
                group.addTask { @MainActor [weak self] in
                    guard let self, let device = self.gallery?.device(withID: id) else { return }
                    await self.upload(device)
                }
            }
            for _ in 0..<3 { addNext() }
            while await group.next() != nil {
                done += 1
                setupStep = .uploading(done: done, total: ids.count)
                addNext()
            }
        }
    }

    /// Background refresh caught up the pets this device holds: upload them.
    func uploadAfterBackgroundPass() async {
        guard isActive else { return }
        for device in ActiveDeviceLookup.allImported() where isSynced(device.id) && holders[device.id] == Self.deviceID {
            await upload(device)
        }
    }

    // MARK: Heartbeat

    /// While the app is open: tells the group which pet is in use here,
    /// and hands it over when another device asks.
    func startBeats() {
        beatTask?.cancel()
        // Runs even if sync or Premium isn't ready yet (Premium is checked
        // a moment after the app opens): each beat checks for itself.
        guard secret != nil else { return }
        beatTask = Task { [weak self] in
            while !Task.isCancelled {
                await self?.beatOnce()
                // Every 10 s, so a device asking for the pet on screen
                // here gets it quickly.
                try? await Task.sleep(for: .seconds(10))
            }
        }
    }

    /// Right after taking a pet: tell the server at once that it's in use
    /// here. Until the first beat the server counted it as idle, so another
    /// device's automatic take (opening the same pet there) took it straight
    /// back, and this device then stopped it with nothing to show.
    private func claim(_ id: String) {
        guard let client else { return }
        Task { _ = try? await client.beat(id) }
    }

    func stopBeats() {
        beatTask?.cancel()
        beatTask = nil
    }

    private func beatOnce() async {
        // On screen and open on another device: once that device lets it go (closed, in the
        // background), bring it over by itself, without relaunching the app. Android: same.
        if isActive, let gallery, let id = gallery.selectedPage, let device = gallery.device(withID: id),
           isSynced(id), case .busy = pageStatus[id] {
            await refresh()
            if let pet = state?.pets.first(where: { $0.id == id }), pet.holder == nil || !pet.playing {
                Self.log.info("\(id, privacy: .public): no longer open on the other device, bringing it here")
                await bringHere(device, mode: .auto)
            }
            return
        }
        guard isActive, let client, let gallery, let id = gallery.selectedPage,
              let device = gallery.device(withID: id), isSynced(id), pageStatus[id] == nil,
              holders[id] == Self.deviceID else { return }
        do {
            if let asker = try await client.beat(id) {
                Self.log.info("\(id, privacy: .public) asked for by \(asker, privacy: .public): handing over")
                // Another device asked for it: save, upload, step back.
                // The page says so first: stopping the pet re-creates its
                // page, and a page with no status starts the pet again --
                // which took it back from the server before the asker could
                // (the hand-off that never arrived).
                pageStatus[id] = .elsewhere(name(ofDevice: asker))
                holders[id] = asker
                gallery.stopForSync(device)
                let uploaded = await upload(device)
                holders[id] = asker
                do {
                    try await client.release(id)
                    Self.log.info("\(id, privacy: .public) handed over: uploaded=\(uploaded), released")
                } catch {
                    Self.log.error("\(id, privacy: .public) release failed: \(error.localizedDescription, privacy: .public)")
                }
                if device.family == .tomomix { TomomixNotifications.cancel() }
                banner = String(localized: "\(device.title) moved to \(name(ofDevice: asker)).")
            }
        } catch SyncError.server(409, _) {
            // Taken over while this device wasn't looking.
            Self.log.info("\(id, privacy: .public) taken by another device: stopping it here")
            await refresh()
            gallery.stopForSync(device)
            if device.family == .tomomix { TomomixNotifications.cancel() }
            pageStatus[id] = .elsewhere(holderName(of: id) ?? name(ofDevice: nil))
        } catch {
            // Offline for a moment: try again next time.
        }
    }
}
