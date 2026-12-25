import CryptoKit
import Foundation
import TamaCore

// Tomomix Sync, the parts with no UI: the group secret and what's derived
// from it, the server's API, and a pet's save as one encrypted bundle.
// The Android app (core/Sync*.kt) does exactly the same, byte for byte,
// so an iPhone and an Android phone share one group. Server: Server/relay
// (src/sync.js), which explains the design.

/// The one secret a sync group is. Every device in the group holds it in
/// the Keychain; the recovery code is this, written out.
struct SyncSecret: Equatable {
    static let length = 20
    let bytes: Data

    init(bytes: Data) { self.bytes = bytes }

    static func random() -> SyncSecret {
        var raw = [UInt8](repeating: 0, count: length)
        _ = SecRandomCopyBytes(kSecRandomDefault, length, &raw)
        return SyncSecret(bytes: Data(raw))
    }

    private func hash(_ label: String) -> Data {
        Data(SHA256.hash(data: Data(label.utf8) + bytes))
    }

    /// The server's name for the group.
    var groupID: String { hash("tomomix-sync-group").map { String(format: "%02x", $0) }.joined().prefix(32).description }
    /// Proves a request comes from the group (the server keeps only a hash).
    var auth: String { hash("tomomix-sync-auth").base64URL }
    /// Encrypts every save. Never leaves the device.
    var key: SymmetricKey { SymmetricKey(data: hash("tomomix-sync-key")) }

    // MARK: Recovery code

    /// 32 letters and digits that are hard to mix up (no I, O, 0 or 1).
    static let alphabet = Array("ABCDEFGHJKLMNPQRSTUVWXYZ23456789")

    /// The secret as 8 groups of 4, e.g. "K7QM-2XRA-…".
    var recoveryCode: String {
        var bits = 0, value = 0
        var chars: [Character] = []
        for byte in bytes {
            value = ((value << 8) | Int(byte)) & 0xFFFF
            bits += 8
            while bits >= 5 {
                chars.append(Self.alphabet[(value >> (bits - 5)) & 31])
                bits -= 5
            }
        }
        if bits > 0 { chars.append(Self.alphabet[(value << (5 - bits)) & 31]) }
        return stride(from: 0, to: chars.count, by: 4)
            .map { String(chars[$0..<min($0 + 4, chars.count)]) }
            .joined(separator: "-")
    }

    /// Reads a recovery code back, forgiving spaces, dashes and case.
    init?(recoveryCode text: String) {
        let clean = text.uppercased().filter { !$0.isWhitespace && $0 != "-" }
        guard clean.count == 32 else { return nil }
        var bits = 0, value = 0
        var out = Data()
        for ch in clean {
            guard let index = Self.alphabet.firstIndex(of: ch) else { return nil }
            value = ((value << 5) | index) & 0xFFFF
            bits += 5
            if bits >= 8 {
                out.append(UInt8((value >> (bits - 8)) & 0xFF))
                bits -= 8
            }
        }
        guard out.count == Self.length else { return nil }
        self.bytes = out
    }
}

/// Where the secret and this device's identity live.
enum SyncKeychain {
    private static let service = "com.fluorescente.tomomix.sync"

    static var secret: SyncSecret? {
        get {
            let query: [String: Any] = [
                kSecClass as String: kSecClassGenericPassword,
                kSecAttrService as String: service,
                kSecReturnData as String: true,
                kSecMatchLimit as String: kSecMatchLimitOne,
            ]
            var result: AnyObject?
            guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
                  let data = result as? Data, data.count == SyncSecret.length else { return nil }
            return SyncSecret(bytes: data)
        }
        set {
            let match: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service]
            SecItemDelete(match as CFDictionary)
            guard let newValue else { return }
            var add = match
            add[kSecValueData as String] = newValue.bytes
            // Readable in the background (refresh and uploads run with the
            // phone locked), never copied to another device by iCloud.
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            SecItemAdd(add as CFDictionary, nil)
        }
    }
}

enum SyncCrypto {
    /// nonce (12) | ciphertext | tag (16), the same layout Android writes.
    static func seal(_ plain: Data, key: SymmetricKey) throws -> Data {
        guard let combined = try AES.GCM.seal(plain, using: key).combined else { throw SyncError.damaged }
        return combined
    }

    static func open(_ sealed: Data, key: SymmetricKey) throws -> Data {
        do {
            return try AES.GCM.open(try AES.GCM.SealedBox(combined: sealed), using: key)
        } catch {
            throw SyncError.damaged
        }
    }

    /// Pairing: both sides turn their own private key and the other's
    /// public key (uncompressed P-256 point, base64) into one AES key.
    static func pairingKey(mine: P256.KeyAgreement.PrivateKey, theirs: String, code: String) throws -> SymmetricKey {
        guard let raw = Data(base64Encoded: theirs),
              let other = try? P256.KeyAgreement.PublicKey(x963Representation: raw) else { throw SyncError.damaged }
        let shared = try mine.sharedSecretFromKeyAgreement(with: other)
        let bytes = shared.withUnsafeBytes { Data($0) }
        return SymmetricKey(data: SHA256.hash(data: Data("tomomix-sync-pair".utf8) + bytes + Data(code.utf8)))
    }

    static func publicKeyString(_ key: P256.KeyAgreement.PrivateKey) -> String {
        key.publicKey.x963Representation.base64EncodedString()
    }
}

enum SyncError: LocalizedError, Equatable {
    case offline
    case server(Int, String?)
    case wrongCode
    case tooManyTries
    case tooManyDevices
    case removed
    /// The group was deleted on another of its devices.
    case deleted
    case damaged
    case expired
    case noAnswer

    var errorDescription: String? {
        switch self {
        case .offline: return String(localized: "Couldn't reach Tomomix Sync. Check your internet connection.")
        case .server(_, let message): return message.map { String(localized: "Sync failed: \($0)") } ?? String(localized: "Sync failed. Try again in a moment.")
        case .wrongCode: return String(localized: "That code didn't work. Check it and try again, or make a new one.")
        case .tooManyTries: return String(localized: "Too many wrong codes. Try again in an hour.")
        case .tooManyDevices: return String(localized: "This sync already has 5 devices. Remove one first.")
        case .removed: return String(localized: "This device was removed from Sync on another device. Your pets stay here.")
        case .deleted: return String(localized: "Sync was turned off on another device. Your pets stay on this device.")
        case .damaged: return String(localized: "The synced copy couldn't be read.")
        case .expired: return String(localized: "The code expired. Make a new one.")
        case .noAnswer: return String(localized: "Your other device didn't answer. Open Tomomix on it, go to Settings > Sync > Add a Device, and try again with the new code.")
        }
    }
}

// MARK: - Server API

struct SyncDeviceInfo: Decodable, Identifiable, Equatable {
    let id: String
    let name: String
    let platform: String
    let seen: Double
}

struct SyncPetInfo: Decodable, Identifiable, Equatable {
    let id: String
    let holder: String?
    let version: Int
    let savedAt: Double?
    let uploadedAt: Double?
    let playing: Bool
    let meta: String?
    let size: Int?
}

struct SyncState: Decodable, Equatable {
    let now: Double
    let devices: [SyncDeviceInfo]
    let pets: [SyncPetInfo]
}

/// What a device sees of a pet it may not have: kept encrypted on the
/// server, next to the save.
struct SyncPetMeta: Codable, Equatable {
    var model: String
    var family: String
    var title: String
}

struct SyncClient {
    static let defaultServer = URL(string: "https://relay.tomomix-relay.workers.dev/sync/v1")!

    let secret: SyncSecret
    let deviceID: String
    var server: URL = SyncClient.defaultServer

    /// Posted (any thread) when the server says this device's group is gone:
    /// deleted on another device, or this device removed from it. userInfo:
    /// "group" (the group id), "removed" (Bool). SyncManager turns sync off.
    static let goneNotification = Notification.Name("SyncClient.gone")

    private func gone(_ error: SyncError) -> SyncError {
        NotificationCenter.default.post(name: Self.goneNotification, object: nil,
                                        userInfo: ["group": secret.groupID, "removed": error == .removed])
        return error
    }

    private static let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 20
        config.waitsForConnectivity = false
        return URLSession(configuration: config)
    }()

    struct Response {
        let status: Int
        let body: Data
        let headers: [AnyHashable: Any]
        func header(_ name: String) -> String? {
            headers.first { ($0.key as? String)?.caseInsensitiveCompare(name) == .orderedSame }?.value as? String
        }
        func json<T: Decodable>(_ type: T.Type) throws -> T {
            do { return try JSONDecoder().decode(type, from: body) } catch { throw SyncError.server(status, nil) }
        }
    }

    private func request(_ method: String, _ path: String, json: [String: Any]? = nil, data: Data? = nil,
                         headers: [String: String] = [:], signed: Bool = true) throws -> URLRequest {
        var request = URLRequest(url: server.appendingPathComponent(path))
        request.httpMethod = method
        if signed {
            request.setValue(secret.groupID, forHTTPHeaderField: "X-Sync-Group")
            request.setValue(secret.auth, forHTTPHeaderField: "X-Sync-Auth")
            request.setValue(deviceID, forHTTPHeaderField: "X-Sync-Device")
        }
        for (k, v) in headers { request.setValue(v, forHTTPHeaderField: k) }
        if let json {
            request.httpBody = try JSONSerialization.data(withJSONObject: json)
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        } else if let data {
            request.httpBody = data
            request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        }
        return request
    }

    func call(_ method: String, _ path: String, json: [String: Any]? = nil, data: Data? = nil,
              headers: [String: String] = [:], signed: Bool = true) async throws -> Response {
        let request = try request(method, path, json: json, data: data, headers: headers, signed: signed)
        let (body, response): (Data, URLResponse)
        do {
            (body, response) = try await Self.session.data(for: request)
        } catch {
            throw SyncError.offline
        }
        let http = response as? HTTPURLResponse
        let result = Response(status: http?.statusCode ?? 0, body: body, headers: http?.allHeaderFields ?? [:])
        let message = (try? JSONSerialization.jsonObject(with: body) as? [String: Any])?["error"] as? String
        switch result.status {
        case 200..<300, 409: return result
        case 410: throw gone(message == "deleted" ? .deleted : .removed)
        // A server from before "deleted" answers a deleted group this way.
        case 404 where message == "no such group" && signed: throw gone(.deleted)
        case 429: throw SyncError.tooManyTries
        default: throw SyncError.server(result.status, message)
        }
    }

    // Group and devices

    func createOrJoinGroup(name: String) async throws -> SyncState {
        let r = try await call("POST", "group", json: ["name": name, "platform": "ios"])
        if r.status == 409 { throw SyncError.tooManyDevices }
        return try r.json(SyncState.self)
    }

    func hello(name: String) async throws -> SyncState {
        let r = try await call("POST", "hello", json: ["name": name, "platform": "ios"])
        if r.status == 409 { throw SyncError.tooManyDevices }
        return try r.json(SyncState.self)
    }

    func state() async throws -> SyncState {
        let r = try await call("GET", "state")
        if r.status == 401 { throw SyncError.server(401, nil) }
        return try r.json(SyncState.self)
    }

    func markLost(_ device: String) async throws { _ = try await call("POST", "device/\(device)/lost") }
    func leave() async throws { _ = try await call("POST", "leave") }
    func deleteEverything() async throws { _ = try await call("DELETE", "group") }

    // Pets

    enum TakeMode: String { case auto, ask, force }

    struct TakeResult {
        let taken: Bool
        let version: Int?
        let holder: String?
    }

    func take(_ pet: String, mode: TakeMode) async throws -> TakeResult {
        let r = try await call("POST", "pet/\(pet)/take", json: ["mode": mode.rawValue])
        let body = (try? JSONSerialization.jsonObject(with: r.body) as? [String: Any]) ?? [:]
        return TakeResult(taken: body["taken"] as? Bool ?? false, version: body["version"] as? Int, holder: body["holder"] as? String)
    }

    /// Returns another device's id when it asks for the pet; throws
    /// `SyncError.server(409…)` when this device no longer holds it.
    func beat(_ pet: String) async throws -> String? {
        let r = try await call("POST", "pet/\(pet)/beat")
        if r.status == 409 { throw SyncError.server(409, "moved") }
        return (try? JSONSerialization.jsonObject(with: r.body) as? [String: Any])?["ask"] as? String
    }

    func release(_ pet: String) async throws { _ = try await call("POST", "pet/\(pet)/release") }
    func forget(_ pet: String) async throws { _ = try await call("DELETE", "pet/\(pet)") }

    /// Returns the new version, or nil when another device holds it now.
    func upload(_ pet: String, sealed: Data, savedAt: Date, meta: String, baseVersion: Int?) async throws -> Int? {
        var headers = ["X-Saved-At": String(Int64(savedAt.timeIntervalSince1970 * 1000)), "X-Meta": meta]
        if let baseVersion { headers["X-Base-Version"] = String(baseVersion) }
        let r = try await call("PUT", "pet/\(pet)", data: sealed, headers: headers)
        if r.status == 409 { return nil }
        return (try? JSONSerialization.jsonObject(with: r.body) as? [String: Any])?["version"] as? Int
    }

    func download(_ pet: String) async throws -> (data: Data, version: Int) {
        let r = try await call("GET", "pet/\(pet)")
        return (r.body, Int(r.header("X-Version") ?? "") ?? 0)
    }

    /// Like `download`, reporting how much has arrived (0…1) along the way
    /// when the size is known (from the response, or `expected`).
    func download(_ pet: String, expected: Int?, progress: @escaping @Sendable (_ done: Int, _ total: Int) -> Void) async throws -> (data: Data, version: Int) {
        let request = try request("GET", "pet/\(pet)")
        let bytes: URLSession.AsyncBytes
        let response: URLResponse
        do {
            (bytes, response) = try await Self.session.bytes(for: request)
        } catch {
            throw SyncError.offline
        }
        let http = response as? HTTPURLResponse
        let status = http?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            switch status {
            case 410: throw gone(.removed)
            case 429: throw SyncError.tooManyTries
            default: throw SyncError.server(status, nil)
            }
        }
        let total = response.expectedContentLength > 0 ? Int(response.expectedContentLength) : (expected ?? 0)
        var data = Data()
        if total > 0 { data.reserveCapacity(total) }
        var buffer = [UInt8]()
        buffer.reserveCapacity(65_536)
        do {
            for try await byte in bytes {
                buffer.append(byte)
                if buffer.count == 65_536 {
                    data.append(contentsOf: buffer)
                    buffer.removeAll(keepingCapacity: true)
                    if total > 0 { progress(data.count, total) }
                }
            }
        } catch {
            throw SyncError.offline
        }
        data.append(contentsOf: buffer)
        if total > 0 { progress(data.count, max(total, data.count)) }
        let version = (http?.value(forHTTPHeaderField: "X-Version")).flatMap { Int($0) } ?? 0
        return (data, version)
    }

    // Pairing

    /// The group device's side: a 6-letter code for the new device.
    func newPairingCode() async throws -> String {
        let r = try await call("POST", "pair")
        guard let code = (try? JSONSerialization.jsonObject(with: r.body) as? [String: Any])?["code"] as? String else {
            throw SyncError.server(r.status, nil)
        }
        return code
    }

    /// The new device's key, once it has typed the code.
    func joinerKey(code: String) async throws -> String? {
        let r = try await call("GET", "pair/\(code)")
        if r.status == 404 { throw SyncError.expired }
        return (try? JSONSerialization.jsonObject(with: r.body) as? [String: Any])?["pub"] as? String
    }

    /// Seals the secret to the new device's key.
    func seal(code: String, joinerKey: String) async throws {
        let mine = P256.KeyAgreement.PrivateKey()
        let key = try SyncCrypto.pairingKey(mine: mine, theirs: joinerKey, code: code)
        let box = try SyncCrypto.seal(secret.bytes, key: key).base64EncodedString()
        _ = try await call("POST", "pair/\(code)/seal", json: ["pub": SyncCrypto.publicKeyString(mine), "box": box])
    }

    /// The new device's side: send a key under the code, then wait for the
    /// group device to seal the secret to it. Needs no group yet. Cancel the
    /// task to stop waiting; a dropped connection just retries.
    static func joinWithCode(_ code: String, server: URL = SyncClient.defaultServer) async throws -> SyncSecret {
        let code = code.uppercased().filter { $0.isLetter }
        guard code.count == 6 else { throw SyncError.wrongCode }
        let mine = P256.KeyAgreement.PrivateKey()
        let pub = SyncCrypto.publicKeyString(mine)
        let anon = SyncClient(secret: SyncSecret(bytes: Data(count: SyncSecret.length)), deviceID: "")
        var withServer = anon
        withServer.server = server
        do {
            _ = try await withServer.call("POST", "pair/\(code)/join", json: ["pub": pub], signed: false)
        } catch SyncError.server(404, _) {
            throw SyncError.wrongCode
        }
        let deadline = Date().addingTimeInterval(2 * 60)
        while Date() < deadline {
            try Task.checkCancellation()
            let r: Response
            do {
                r = try await withServer.call("POST", "pair/\(code)/sealed", json: ["pub": pub], signed: false)
            } catch SyncError.server(404, _) {
                throw SyncError.expired
            } catch SyncError.offline {
                // The app was in the background or the network blinked: keep waiting.
                try Task.checkCancellation()
                try await Task.sleep(for: .seconds(2))
                continue
            }
            let body = (try? JSONSerialization.jsonObject(with: r.body) as? [String: Any]) ?? [:]
            if let theirs = body["pub"] as? String, let box = (body["box"] as? String).flatMap({ Data(base64Encoded: $0) }) {
                let key = try SyncCrypto.pairingKey(mine: mine, theirs: theirs, code: code)
                let bytes = try SyncCrypto.open(box, key: key)
                guard bytes.count == SyncSecret.length else { throw SyncError.damaged }
                return SyncSecret(bytes: bytes)
            }
            try await Task.sleep(for: .seconds(2))
        }
        throw SyncError.noAnswer
    }
}

extension Data {
    var base64URL: String {
        base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

// MARK: - A pet as one bundle

/// A pet's save and the few things around it, as one JSON file that is
/// encrypted before upload. The save itself is the same file the
/// Export button makes (never the firmware), so both apps read it.
struct SyncBundle: Codable {
    static let formatName = "tomomix-sync"

    var format = SyncBundle.formatName
    var version = 1
    var id: String
    var model: String
    var family: String
    /// The player's own name for it, if any.
    var name: String?
    var theme: String?
    var paused: Bool
    /// The moment the save is current to (ms since 1970). The receiving
    /// device catches the pet up from here, like reopening the app.
    var savedAt: Int64
    /// SHA-256 of the firmware it ran on, so a device with another dump
    /// can say so. Never the firmware itself.
    var firmware: String?
    /// The exported save (.colorsave, .v1save, .t7save, .t18save,
    /// .v3save, the phone game's record store, or a .tomomix file).
    var save: Data
    /// A phone game's clock file (fast-forward time it's ahead).
    var clock: String?
}

extension TamaDeviceFamily {
    var syncName: String {
        switch self {
        case .ctama: return "ctama"
        case .v1: return "v1"
        case .t7: return "t7"
        case .t18: return "t18"
        case .v3: return "v3"
        case .mix: return "mix"
        case .smart: return "smart"
        case .pix: return "pix"
        case .j2me: return "j2me"
        case .tomomix: return "tomomix"
        }
    }
}

/// Reads a stopped pet's save off the disk as a bundle, and writes one
/// back. Callers make sure the pet's engine is stopped (and so saved).
enum SyncPetCodec {
    static func firmwareHash(_ device: TamaDevice) -> String? {
        guard device.family != .tomomix,
              let data = try? Data(contentsOf: SavePaths(device: device).importedROMPath) else { return nil }
        return SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    static func bundle(for device: TamaDevice) -> SyncBundle? {
        let paths = SavePaths(device: device)
        var savedAt = paths.lastSavedAt ?? Date()
        var clock: String?
        let save: Data?
        switch device.family {
        case .tomomix:
            guard let file = TomomixStore.load() else { return nil }
            let export = TomomixExport(save: file, playerName: TomomixViewModel.playerName, album: TomomixAlbum.load())
            save = try? JSONEncoder().encode(export)
            let attributes = try? FileManager.default.attributesOfItem(atPath: TomomixStore.saveURL.path)
            savedAt = (attributes?[.modificationDate] as? Date) ?? Date()
        case .ctama:
            guard let flash = try? Data(contentsOf: paths.liveFlashPath),
                  let firmware = try? Data(contentsOf: paths.importedROMPath) else { return nil }
            save = ColorSaveFile.encode(deviceID: device.modelID, flash: flash, firmware: firmware,
                                        state: try? Data(contentsOf: paths.stateFilePath))
        case .v1:
            save = (try? Data(contentsOf: paths.v1StatePath)).map { V1SaveFile.encode(deviceID: device.modelID, state: $0) }
        case .t7:
            save = (try? Data(contentsOf: paths.t7EepromPath)).map {
                T7SaveFile.encode(deviceID: device.modelID, eeprom: $0, state: try? Data(contentsOf: paths.t7StatePath))
            }
        case .t18:
            save = (try? Data(contentsOf: paths.t18FlashPath)).map {
                T18SaveFile.encode(deviceID: device.modelID, flash: $0, state: try? Data(contentsOf: paths.t18StatePath))
            }
        case .v3:
            save = (try? Data(contentsOf: paths.v3EepromPath)).map {
                V3SaveFile.encode(deviceID: device.modelID, eeprom: $0, state: try? Data(contentsOf: paths.v3StatePath))
            }
        case .mix:
            save = (try? Data(contentsOf: paths.mixGamePath)).map {
                MixSaveFile.encode(deviceID: device.modelID, game: $0, state: try? Data(contentsOf: paths.mixStatePath))
            }
        case .smart:
            save = (try? Data(contentsOf: paths.smartGamePath)).map {
                SmartSaveFile.encode(deviceID: device.modelID, game: $0, state: try? Data(contentsOf: paths.smartStatePath))
            }
        case .pix:
            save = (try? Data(contentsOf: paths.pixGamePath)).map {
                PixSaveFile.encode(deviceID: device.modelID, game: $0, state: try? Data(contentsOf: paths.pixStatePath))
            }
        case .j2me:
            save = try? Data(contentsOf: paths.j2meSavePath)
            clock = (try? Data(contentsOf: paths.j2meClockPath)).flatMap { String(data: $0, encoding: .utf8) }
        }
        guard let save else { return nil }
        return SyncBundle(
            id: device.id, model: device.modelID, family: device.family.syncName,
            name: TamaNames.name(for: device.id),
            theme: UserDefaults.standard.string(forKey: AppSettings.Keys.theme(for: device)),
            paused: device.family == .tomomix ? false : DevicePauseState.isPaused(device),
            savedAt: Int64(savedAt.timeIntervalSince1970 * 1000),
            firmware: firmwareHash(device), save: save, clock: clock)
    }

    static func meta(for device: TamaDevice) -> SyncPetMeta {
        SyncPetMeta(model: device.modelID, family: device.family.syncName, title: device.title)
    }

    /// Puts a synced copy in place of this device's own. The one here is
    /// kept in Backups first. The time since `savedAt` is lived, not
    /// skipped: the pet carries on as if it had been on this phone.
    static func apply(_ bundle: SyncBundle, to device: TamaDevice) throws {
        guard bundle.format == SyncBundle.formatName, bundle.model == device.modelID else { throw SyncError.damaged }
        let paths = SavePaths(device: device)
        try paths.ensureDirectoriesExist()
        let savedAt = Date(timeIntervalSince1970: TimeInterval(bundle.savedAt) / 1000)
        let fm = FileManager.default
        switch device.family {
        case .tomomix:
            guard let export = try? JSONDecoder().decode(TomomixExport.self, from: bundle.save),
                  export.format == TomomixExport.formatName else { throw SyncError.damaged }
            if TomomixStore.exists { paths.makeBackup(reason: .beforeSync) }
            TomomixStore.write(export.save)
            if let player = export.playerName, TomomixViewModel.playerName == nil { TomomixViewModel.playerName = player }
            TomomixAlbum.replace(with: export.album ?? [], alive: export.save.brain)
            TomomixStore.removedByPlayer = false
            return
        case .ctama:
            let size = device.romSize
            let firmware = DeviceDetector.padded(try Data(contentsOf: paths.importedROMPath), to: size)
            let save = try ColorSaveFile.decode(bundle.save)
            guard save.romSize == size else { throw SyncError.damaged }
            paths.makeBackup(reason: .beforeSync)
            try save.applied(to: firmware).write(to: paths.liveFlashPath, options: .atomic)
            paths.deleteStateOnly()
            if let state = save.state { try? state.write(to: paths.stateFilePath, options: .atomic) }
        case .v1:
            let save = try V1SaveFile.decode(bundle.save)
            paths.makeBackup(reason: .beforeSync)
            try save.state.write(to: paths.v1StatePath, options: .atomic)
        case .t7:
            let save = try T7SaveFile.decode(bundle.save)
            paths.makeBackup(reason: .beforeSync)
            try save.eeprom.write(to: paths.t7EepromPath, options: .atomic)
            if let state = save.state { try state.write(to: paths.t7StatePath, options: .atomic) }
            else { try? fm.removeItem(at: paths.t7StatePath) }
        case .t18:
            let save = try T18SaveFile.decode(bundle.save)
            paths.makeBackup(reason: .beforeSync)
            try save.flash.write(to: paths.t18FlashPath, options: .atomic)
            if let state = save.state { try state.write(to: paths.t18StatePath, options: .atomic) }
            else { try? fm.removeItem(at: paths.t18StatePath) }
        case .v3:
            let save = try V3SaveFile.decode(bundle.save)
            guard DeviceCatalog.parse(save.deviceID).modelID == device.modelID else { throw SyncError.damaged }
            paths.makeBackup(reason: .beforeSync)
            try save.eeprom.write(to: paths.v3EepromPath, options: .atomic)
            if let state = save.state { try state.write(to: paths.v3StatePath, options: .atomic) }
            else { try? fm.removeItem(at: paths.v3StatePath) }
        case .mix:
            let save = try MixSaveFile.decode(bundle.save)
            paths.makeBackup(reason: .beforeSync)
            try save.game.write(to: paths.mixGamePath, options: .atomic)
            if let state = save.state { try state.write(to: paths.mixStatePath, options: .atomic) }
            else { try? fm.removeItem(at: paths.mixStatePath) }
        case .smart:
            let save = try SmartSaveFile.decode(bundle.save, firmwareURL: paths.importedROMPath)
            paths.makeBackup(reason: .beforeSync)
            try save.game.write(to: paths.smartGamePath, options: .atomic)
            if let state = save.state { try state.write(to: paths.smartStatePath, options: .atomic) }
            else { try? fm.removeItem(at: paths.smartStatePath) }
        case .pix:
            let save = try PixSaveFile.decode(bundle.save, firmwareURL: paths.importedROMPath)
            guard DeviceCatalog.parse(save.deviceID).modelID == device.modelID else { throw SyncError.damaged }
            paths.makeBackup(reason: .beforeSync)
            try save.game.write(to: paths.pixGamePath, options: .atomic)
            if let state = save.state { try state.write(to: paths.pixStatePath, options: .atomic) }
            else { try? fm.removeItem(at: paths.pixStatePath) }
        case .j2me:
            guard bundle.save.count >= 8, bundle.save.prefix(4) == Data("RMS1".utf8) else { throw SyncError.damaged }
            paths.makeBackup(reason: .beforeSync)
            try bundle.save.write(to: paths.j2meSavePath, options: .atomic)
            if let clock = bundle.clock { try? Data(clock.utf8).write(to: paths.j2meClockPath, options: .atomic) }
        }
        paths.markSynced(at: savedAt)
        TamaNames.setName(bundle.name, for: device.id)
        if let theme = bundle.theme { UserDefaults.standard.set(theme, forKey: AppSettings.Keys.theme(for: device)) }
        DevicePauseState.setPaused(bundle.paused, for: device)
        // It was paused earlier, on the other device: unpausing owes nothing.
        DevicePauseState.forgetMoment(device)
    }
}
