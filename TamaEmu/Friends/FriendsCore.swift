import Foundation
import Security

// The friends list, the parts with no UI: what the server says, this
// device's key to it, and the calls. The Android app (core/Friends.kt)
// speaks to the same server: Server/friends, whose README lists every call.

/// Four named parts. An unknown name (from a newer app) draws the plain part.
struct FriendAvatar: Codable, Hashable {
    var color: String
    var eyes: String
    var nose: String
    var mouth: String

    static let first = FriendAvatar(color: "tan", eyes: "look", nose: "dot", mouth: "smile")
}

/// Another player, as far as anyone may see them.
struct FriendPerson: Codable, Identifiable, Hashable {
    enum State: String, Codable { case online, busy, offline }

    let id: String
    /// nil while a nickname that was reset has no replacement yet.
    let nickname: String?
    let avatar: FriendAvatar
    /// Friends only (not requests).
    var state: State?
    /// The model they play, or played last.
    var model: String?
    /// One model of each kind they can connect. nil: an app too old to say,
    /// or not there now.
    var toys: [String]?

    var name: String { nickname ?? String(localized: "Player") }
}

struct FriendDevice: Codable, Identifiable, Hashable {
    let id: String
    let name: String
    let platform: String
    var thisDevice: Bool?
}

struct FriendInvite: Codable, Hashable, Identifiable {
    let id: String
    /// Sent by this player.
    let mine: Bool
    let friend: FriendPerson?
    /// open, accepted, unavailable, expired, declined, cancelled, cant, ended
    let state: String
    let model: String?
    let seconds: Int
    let code: String?
}

/// Everything the Friends screen shows (GET /v1/me).
struct FriendsState: Codable, Equatable {
    struct Me: Codable, Equatable {
        let id: String
        let number: String
        let nickname: String
        let avatar: FriendAvatar
        /// active, rename (must pick a new nickname) or suspended
        let status: String
        let disabled: Bool
        let appearOffline: Bool
        let requestsOpen: Bool

        /// "4829-1736"
        var shownNumber: String { FriendsClient.shown(number) }
    }

    var me: Me
    var devices: [FriendDevice]
    var invite: FriendInvite?
    var friends: [FriendPerson]
    var incoming: [FriendPerson]
    var outgoing: [FriendPerson]
    var recovery: String?
}

enum FriendsError: Error, Equatable {
    case offline
    /// The server's word for it (README), and what came with it.
    case server(String, seconds: Int?, devices: [FriendDevice]?)

    var word: String? {
        if case .server(let word, _, _) = self { return word }
        return nil
    }

    var text: String {
        guard case .server(let word, let seconds, _) = self else {
            return String(localized: "Couldn't reach the Tomomix server. Check your internet connection and try again.")
        }
        switch word {
        case "nickname": return String(localized: "Please choose a different nickname.")
        case "number": return String(localized: "A friend number has 8 digits.")
        case "yourself": return String(localized: "That's your own friend number.")
        case "already_friends": return String(localized: "You're already friends.")
        case "unavailable": return String(localized: "This player isn't available.")
        case "friends_full": return String(localized: "Your friends list is full (100).")
        case "requests_full": return String(localized: "You have 20 requests waiting. Cancel one first.")
        case "blocks_full": return String(localized: "Your blocked list is full.")
        case "devices_full": return String(localized: "This profile already has 5 devices. Remove one first.")
        case "no_code": return String(localized: "That code didn't work. Check it and try again.")
        case "no_request", "no_invite": return String(localized: "That's no longer available.")
        case "slow_down": return String(localized: "Too many tries. Wait a while and try again.")
        case "suspended": return String(localized: "This profile can't use Friends.")
        case "off": return String(localized: "Friends is taking a break. Your friends list is safe.")
        case "one_at_a_time": return String(localized: "You already have an invitation open.")
        case "cooldown": return String(localized: "You can invite them again in \(seconds ?? 60) seconds.")
        default: return String(localized: "Something went wrong. Try again in a moment.")
        }
    }
}

/// This device's key to its profile: made here, kept in the Keychain. The
/// server only has a hash of the second half.
enum FriendsKey {
    private static let match: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "com.fluorescente.tomomix.friends",
    ]

    static func make() -> String { hex(16) + "." + hex(32) }

    private static func hex(_ count: Int) -> String {
        var raw = [UInt8](repeating: 0, count: count)
        _ = SecRandomCopyBytes(kSecRandomDefault, count, &raw)
        return raw.map { String(format: "%02x", $0) }.joined()
    }

    static var stored: String? {
        get {
            var query = match
            query[kSecReturnData as String] = true
            query[kSecMatchLimit as String] = kSecMatchLimitOne
            var result: AnyObject?
            guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return nil }
            return String(data: data, encoding: .utf8)
        }
        set {
            SecItemDelete(match as CFDictionary)
            guard let newValue else { return }
            var add = match
            add[kSecValueData as String] = Data(newValue.utf8)
            // Never copied to another device: each one has its own.
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            SecItemAdd(add as CFDictionary, nil)
        }
    }
}

struct FriendsClient {
    static let defaultServer = URL(string: "https://friends.tomomix-relay.workers.dev")!

    /// Debug builds can use a server on the Mac (`npm run dev`):
    /// tomomix://devfriends?url=http://127.0.0.1:8788
    static var server: URL {
        #if DEBUG
        if let text = UserDefaults.standard.string(forKey: "friends.devServer"), let url = URL(string: text) { return url }
        #endif
        return defaultServer
    }

    static func handleDevLink(_ url: URL) -> Bool {
        #if DEBUG
        guard url.scheme == "tomomix", url.host == "devfriends" else { return false }
        let value = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "url" }?.value
        UserDefaults.standard.set(value?.isEmpty == false ? value : nil, forKey: "friends.devServer")
        return true
        #else
        return false
        #endif
    }

    static func shown(_ number: String) -> String {
        number.count == 8 ? "\(number.prefix(4))-\(number.suffix(4))" : number
    }

    static func link(to number: String) -> URL { server.appendingPathComponent("f/\(shown(number))") }

    /// The friend number in a link: https://<server>/f/4829-1736, or
    /// tomomix://friend?number=48291736 from that page's button.
    static func number(from url: URL) -> String? {
        var text: String?
        if url.scheme == "tomomix", url.host == "friend" {
            text = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "number" }?.value
        } else if url.host == server.host || url.host == defaultServer.host {
            let path = url.pathComponents
            if path.count == 3, path[1] == "f" { text = path[2] }
        }
        return text.flatMap(digits)
    }

    /// The 8 digits of a typed number, or nil.
    static func digits(_ text: String) -> String? {
        let digits = text.filter { $0.isASCII && $0.isNumber }
        return digits.count == 8 ? digits : nil
    }

    let key: String

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 15
        config.waitsForConnectivity = false
        return URLSession(configuration: config)
    }()

    private func request(_ method: String, _ path: String) -> URLRequest {
        var request = URLRequest(url: Self.server.appendingPathComponent("v1/" + path))
        request.httpMethod = method
        request.setValue("Bearer " + key, forHTTPHeaderField: "Authorization")
        return request
    }

    @discardableResult
    func call<Answer: Decodable & Sendable>(_ method: String, _ path: String, _ body: [String: Any]? = nil,
                                 as type: Answer.Type = FriendsAnswer.self) async throws -> Answer {
        var request = request(method, path)
        if let body {
            request.httpBody = try JSONSerialization.data(withJSONObject: body)
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let data: Data, status: Int
        do {
            let (received, response) = try await Self.session.data(for: request)
            data = received
            status = (response as? HTTPURLResponse)?.statusCode ?? 0
        } catch {
            throw FriendsError.offline
        }
        if status == 200, let answer = try? JSONDecoder().decode(type, from: data) { return answer }
        let problem = try? JSONDecoder().decode(FriendsAnswer.self, from: data)
        throw FriendsError.server(problem?.error ?? "trouble", seconds: problem?.seconds, devices: problem?.devices)
    }

    /// The socket that makes the player online while the app is open.
    func live() -> URLSessionWebSocketTask {
        var request = request("GET", "live")
        var parts = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)!
        parts.scheme = parts.scheme == "http" ? "ws" : "wss"
        request.url = parts.url
        return Self.session.webSocketTask(with: request)
    }
}

/// The small answers, all in one.
struct FriendsAnswer: Decodable {
    var error: String?
    var seconds: Int?
    var devices: [FriendDevice]?
    var result: String?
    var code: String?
    var expires: Double?
    var recovery: String?
    var number: String?
    var invite: FriendInvite?
    var blocked: [FriendPerson]?
    // Whose profile a code opens
    var nickname: String?
    var avatar: FriendAvatar?
    var friends: Int?

    private enum CodingKeys: String, CodingKey {
        case error, seconds, devices, result, code, expires, recovery, number, invite, blocked, nickname, avatar, friends
    }

    init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        error = try? box.decode(String.self, forKey: .error)
        seconds = try? box.decode(Int.self, forKey: .seconds)
        devices = try? box.decode([FriendDevice].self, forKey: .devices)
        result = try? box.decode(String.self, forKey: .result)
        code = try? box.decode(String.self, forKey: .code)
        expires = try? box.decode(Double.self, forKey: .expires)
        recovery = try? box.decode(String.self, forKey: .recovery)
        number = try? box.decode(String.self, forKey: .number)
        invite = try? box.decode(FriendInvite.self, forKey: .invite)
        blocked = try? box.decode([FriendPerson].self, forKey: .blocked)
        nickname = try? box.decode(String.self, forKey: .nickname)
        avatar = try? box.decode(FriendAvatar.self, forKey: .avatar)
        friends = try? box.decode(Int.self, forKey: .friends)
    }
}
