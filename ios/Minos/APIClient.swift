import Foundation
import Security

enum PRSource: String, Decodable, Hashable {
    case minos      // Forgejo via the minos proxy (Access service token)
    case github     // api.github.com directly (Keychain PAT)
    case forgejo    // any Gitea-family server directly (Keychain token)
}

struct PRSummary: Decodable, Identifiable, Hashable {
    let repo: String
    let number: Int
    let title: String
    let author: String
    let additions: Int?
    let deletions: Int?
    let ci: String
    var source: PRSource?   // absent in minos-server JSON → defaults to .minos
    var reviewRequested: Bool?   // GitHub only: my review was requested
    var state: String? = nil     // open | closed; nil → open
    var src: PRSource { source ?? .minos }
    var closed: Bool { state == "closed" }
    var id: String { "\(src.rawValue):\(repo)#\(number)" }
}

struct CheckRun: Decodable, Identifiable, Hashable {
    let name: String
    let status: String        // queued | in_progress | completed
    let conclusion: String?   // success | failure | …
    let summary: String?
    var id: String { name }
    var failed: Bool {
        ["failure", "timed_out", "cancelled", "action_required"].contains(conclusion ?? "")
    }
}

struct ThreadItem: Decodable, Identifiable, Hashable {
    let id: Int
    let author: String
    let body: String
    let kind: String          // comment | approved | changes_requested | commented
    let date: String?
}

struct FileDiff: Decodable, Identifiable, Hashable {
    let name: String
    let status: String       // added | modified | deleted | renamed
    let additions: Int
    let deletions: Int
    let diff: String
    var id: String { name }
}

struct PRDetail: Decodable {
    let repo: String
    let number: Int
    let title: String
    let author: String
    let body: String
    let base: String
    let head: String
    let ci: String
    let mergeable: Bool
    let canMerge: Bool
    let diff: String
    let diffTruncated: Bool
    let files: [FileDiff]
    // GitHub-only extras; absent in minos-server JSON
    var headSha: String?
    var checks: [CheckRun]?
    var timeline: [ThreadItem]?
}

struct ActionResult: Decodable {
    let ok: Bool
    let detail: String?
}

enum APIError: LocalizedError {
    case badStatus(Int)
    case notConfigured
    case accessWall
    var errorDescription: String? {
        switch self {
        case .badStatus(let c): return c == 403
            ? "Not authorized (check the service token / Access policy)."
            : "Server error (\(c))."
        case .notConfigured: return "No proxy configured — add one in Settings."
        case .accessWall:
            return "Got the Cloudflare Access login page instead of the proxy — check the service-token ID and secret."
        }
    }
}

/// Client for a self-hosted minos proxy: a tiny server next to a private
/// Forgejo/Gitea, published through a Cloudflare Tunnel and gated by an
/// Access service token. Configured at runtime in Settings.
final class APIClient {
    static let shared = APIClient()

    enum Keychain {
        private static var query: [String: Any] {
            [kSecClass as String: kSecClassGenericPassword,
             kSecAttrService as String: "org.botelle.minos",
             kSecAttrAccount as String: "proxy-access-secret"]
        }

        static func save(_ secret: String) {
            SecItemDelete(query as CFDictionary)
            var add = query
            add[kSecValueData as String] = Data(secret.utf8)
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
            SecItemAdd(add as CFDictionary, nil)
        }

        static func load() -> String? {
            var q = query
            q[kSecReturnData as String] = true
            q[kSecMatchLimit as String] = kSecMatchLimitOne
            var out: AnyObject?
            guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess,
                  let data = out as? Data else { return nil }
            return String(data: data, encoding: .utf8)
        }

        static func delete() { SecItemDelete(query as CFDictionary) }
    }

    var baseURL: URL? {
        guard var raw = UserDefaults.standard.string(forKey: "proxyBaseURL")?
            .trimmingCharacters(in: .whitespaces), !raw.isEmpty else { return nil }
        if !raw.contains("://") { raw = "https://" + raw }
        while raw.hasSuffix("/") { raw.removeLast() }
        return URL(string: raw)
    }

    var configured: Bool { baseURL != nil }

    private func makeRequest(_ path: String) throws -> URLRequest {
        guard let base = baseURL else { throw APIError.notConfigured }
        var req = URLRequest(url: URL(string: base.absoluteString + "/" + path)!)
        let id = UserDefaults.standard.string(forKey: "proxyClientId") ?? ""
        if !id.isEmpty, let secret = Keychain.load() {
            // Cloudflare Access service-token auth: no interactive login, ever.
            req.setValue(id, forHTTPHeaderField: "CF-Access-Client-Id")
            req.setValue(secret, forHTTPHeaderField: "CF-Access-Client-Secret")
        }
        return req
    }

    private static func check(_ data: Data, _ resp: URLResponse) throws {
        let http = resp as? HTTPURLResponse
        let code = http?.statusCode ?? 0
        // A rejected service token lands on Access's HTML login page (via 302).
        if (http?.value(forHTTPHeaderField: "Content-Type") ?? "").contains("text/html") {
            throw APIError.accessWall
        }
        guard code == 200 else { throw APIError.badStatus(code) }
    }

    private func get<T: Decodable>(_ path: String) async throws -> T {
        let (data, resp) = try await URLSession.shared.data(for: makeRequest(path))
        try Self.check(data, resp)
        let dec = JSONDecoder()
        dec.keyDecodingStrategy = .convertFromSnakeCase
        return try dec.decode(T.self, from: data)
    }

    private func post(_ path: String, body: [String: String] = [:]) async throws -> ActionResult {
        var req = try makeRequest(path)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try JSONEncoder().encode(body)
        let (data, resp) = try await URLSession.shared.data(for: req)
        try Self.check(data, resp)
        return try JSONDecoder().decode(ActionResult.self, from: data)
    }

    struct PRList: Decodable { let prs: [PRSummary] }
    private struct Health: Decodable { let ok: Bool }

    /// Confirms the proxy answers as JSON through the Access gate.
    func validate() async throws {
        let h: Health = try await get("healthz")
        guard h.ok else { throw APIError.badStatus(0) }
    }

    func listPRs(state: String = "open") async throws -> [PRSummary] {
        let list: PRList = try await get("api/prs?state=\(state)")
        return list.prs
    }

    func detail(_ pr: PRSummary) async throws -> PRDetail {
        try await get("api/pr/\(pr.repo)/\(pr.number)")
    }

    func comment(_ pr: PRSummary, text: String) async throws -> ActionResult {
        try await post("api/pr/\(pr.repo)/\(pr.number)/comment", body: ["comment": text])
    }

    func approve(_ pr: PRSummary) async throws -> ActionResult {
        try await post("api/pr/\(pr.repo)/\(pr.number)/approve")
    }

    func merge(_ pr: PRSummary) async throws -> ActionResult {
        try await post("api/pr/\(pr.repo)/\(pr.number)/merge")
    }

    /// Hand our APNs device token to minos (stored per Access identity) so its
    /// webhooks can push new-PR alerts to this device. `sources` says which event
    /// streams this device wants (forgejo, github).
    @discardableResult
    func registerDevice(token: String, sources: String) async throws -> ActionResult {
        try await post("api/devices", body: ["token": token, "sources": sources])
    }
}
