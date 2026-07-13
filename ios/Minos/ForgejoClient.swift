import Foundation
import Security

/// Direct client for any Gitea-family server (Forgejo, Gitea, Codeberg).
/// The token lives in the iOS Keychain and is sent only to the user's server.
final class ForgejoClient {
    static let shared = ForgejoClient()

    var hasToken: Bool { Keychain.load() != nil }

    /// Active when a server is set and there's anything to list. Public
    /// instances (e.g. codeberg.org) work read-only without a token.
    var configured: Bool { baseURL != nil && !repos.isEmpty }

    var baseURL: URL? {
        guard var raw = UserDefaults.standard.string(forKey: "forgejoBaseURL")?
            .trimmingCharacters(in: .whitespaces), !raw.isEmpty else { return nil }
        if !raw.contains("://") { raw = "https://" + raw }
        while raw.hasSuffix("/") { raw.removeLast() }
        return URL(string: raw)
    }

    var repos: [String] {
        let raw = UserDefaults.standard.string(forKey: "forgejoRepos") ?? ""
        return raw.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { $0.contains("/") }
    }

    // MARK: - Keychain

    enum Keychain {
        private static var query: [String: Any] {
            [kSecClass as String: kSecClassGenericPassword,
             kSecAttrService as String: "org.botelle.minos",
             kSecAttrAccount as String: "forgejo-pat"]
        }

        static func save(_ pat: String) {
            SecItemDelete(query as CFDictionary)
            var add = query
            add[kSecValueData as String] = Data(pat.utf8)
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

    // MARK: - Requests

    enum FJError: LocalizedError {
        case noServer
        case noToken
        case status(Int, String)
        var errorDescription: String? {
            switch self {
            case .noServer: return "No Gitea/Forgejo server set — add one in Settings."
            case .noToken: return "No server token — add one in Settings."
            case .status(let c, let msg):
                if c == 401 { return "The server rejected the token (expired or revoked?)." }
                if c == 403 {
                    return msg.contains("scope")
                        ? "Token is missing a scope. It needs: read:user, read/write:repository, read/write:issue. \(msg)"
                        : "Not permitted. \(msg)"
                }
                return "Server error \(c). \(msg)"
            }
        }
    }

    private struct FJMessage: Decodable { let message: String }

    private func request(_ method: String, _ path: String,
                         body: [String: Any]? = nil) async throws -> Data {
        guard let base = baseURL else { throw FJError.noServer }
        let token = Keychain.load()
        if method != "GET" && token == nil { throw FJError.noToken }
        var req = URLRequest(url: URL(string: base.absoluteString + "/api/v1" + path)!)
        req.httpMethod = method
        if let token {
            req.setValue("token \(token)", forHTTPHeaderField: "Authorization")
        }
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        if let body {
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        let (data, resp) = try await URLSession.shared.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else {
            let msg = (try? JSONDecoder().decode(FJMessage.self, from: data))?.message ?? ""
            throw FJError.status(code, msg)
        }
        return data
    }

    private func get<T: Decodable>(_ path: String) async throws -> T {
        let dec = JSONDecoder()
        dec.keyDecodingStrategy = .convertFromSnakeCase
        return try dec.decode(T.self, from: try await request("GET", path))
    }

    // MARK: - Gitea payloads

    private struct FJUser: Decodable { let login: String }
    private struct FJBranch: Decodable { let ref: String; let sha: String }
    private struct FJPull: Decodable {
        let number: Int
        let title: String
        let body: String?
        let user: FJUser
        let base: FJBranch
        let head: FJBranch
        let mergeable: Bool?
        let requestedReviewers: [FJUser]?
    }
    private struct FJCombinedStatus: Decodable {
        struct Status: Decodable {
            let context: String?
            let status: String?       // Gitea calls the state "status" per entry
            let description: String?
        }
        let state: String?            // pending | success | error | failure | warning | ""
        let statuses: [Status]?
    }
    private struct FJComment: Decodable {
        let id: Int
        let user: FJUser
        let body: String?
        let createdAt: String?
    }
    private struct FJReview: Decodable {
        let id: Int
        let user: FJUser?
        let body: String?
        let state: String             // APPROVED | REQUEST_CHANGES | COMMENT | PENDING | …
        let submittedAt: String?
    }

    /// Validates the token; returns the login it belongs to.
    /// Needs the read:user scope — the error message says so if it's missing.
    func validate() async throws -> String {
        let user: FJUser = try await get("/user")
        return user.login
    }

    func listPRs(state: String = "open") async throws -> [PRSummary] {
        let me = UserDefaults.standard.string(forKey: "forgejoLogin") ?? ""
        var out: [PRSummary] = []
        let query = state == "closed"
            ? "state=closed&sort=recentupdate&limit=20" : "state=open&limit=50"
        for repo in repos {
            let pulls: [FJPull] = try await get("/repos/\(repo)/pulls?\(query)")
            for p in pulls {
                let requested = (p.requestedReviewers ?? []).contains { $0.login == me }
                out.append(PRSummary(repo: repo, number: p.number, title: p.title,
                                     author: p.user.login, additions: nil, deletions: nil,
                                     ci: "", source: .forgejo, reviewRequested: requested,
                                     state: state))
            }
        }
        return out
    }

    private func checkRuns(_ repo: String, sha: String) async throws -> (String, [CheckRun]) {
        let combined: FJCombinedStatus = try await get("/repos/\(repo)/commits/\(sha)/status")
        let runs = (combined.statuses ?? []).map { s -> CheckRun in
            let state = s.status ?? ""
            let done = state != "pending"
            return CheckRun(name: s.context ?? "check",
                            status: done ? "completed" : "in_progress",
                            conclusion: done ? (state == "error" ? "failure" : state) : nil,
                            summary: s.description)
        }
        return (combined.state ?? "", runs)
    }

    private func timeline(_ pr: PRSummary) async throws -> [ThreadItem] {
        let comments: [FJComment] = try await get("/repos/\(pr.repo)/issues/\(pr.number)/comments")
        let reviews: [FJReview] = try await get("/repos/\(pr.repo)/pulls/\(pr.number)/reviews")
        var items = comments.map {
            ThreadItem(id: $0.id, author: $0.user.login, body: $0.body ?? "",
                       kind: "comment", date: $0.createdAt)
        }
        for r in reviews {
            let body = r.body ?? ""
            let kind: String
            switch r.state {
            case "APPROVED": kind = "approved"
            case "REQUEST_CHANGES": kind = "changes_requested"
            case "COMMENT": kind = "commented"
            default: continue   // PENDING / REQUEST_REVIEW / UNKNOWN — noise here
            }
            if kind == "commented" && body.isEmpty { continue }
            items.append(ThreadItem(id: r.id, author: r.user?.login ?? "?", body: body,
                                    kind: kind, date: r.submittedAt))
        }
        return items.sorted { ($0.date ?? "") < ($1.date ?? "") }
    }

    func detail(_ pr: PRSummary) async throws -> PRDetail {
        let p: FJPull = try await get("/repos/\(pr.repo)/pulls/\(pr.number)")
        let rawDiff = String(data: try await request("GET", "/repos/\(pr.repo)/pulls/\(pr.number).diff"),
                             encoding: .utf8) ?? ""
        let (ciState, runs) = (try? await checkRuns(pr.repo, sha: p.head.sha)) ?? ("", [])
        let ci = ciState == "warning" ? "pending" : ciState
        let thread = (try? await timeline(pr)) ?? []
        let files = Self.splitDiff(rawDiff)
        let mergeable = p.mergeable ?? false
        return PRDetail(repo: pr.repo, number: p.number, title: p.title,
                        author: p.user.login, body: p.body ?? "",
                        base: p.base.ref, head: p.head.ref, ci: ci,
                        mergeable: mergeable,
                        canMerge: mergeable && ci != "failure" && ci != "error" && ci != "pending",
                        diff: rawDiff, diffTruncated: false, files: files,
                        headSha: p.head.sha, checks: runs, timeline: thread)
    }

    /// Splits a raw unified diff into per-file sections with +/− counts.
    static func splitDiff(_ raw: String) -> [FileDiff] {
        var files: [FileDiff] = []
        var name = ""; var status = "modified"
        var adds = 0; var dels = 0; var lines: [String] = []
        func flush() {
            guard !name.isEmpty else { return }
            files.append(FileDiff(name: name, status: status, additions: adds,
                                  deletions: dels, diff: lines.joined(separator: "\n")))
        }
        for sub in raw.split(separator: "\n", omittingEmptySubsequences: false) {
            let line = String(sub)
            if line.hasPrefix("diff --git ") {
                flush()
                status = "modified"; adds = 0; dels = 0; lines = [line]
                name = (line.range(of: " b/").map { String(line[$0.upperBound...]) }) ?? line
                continue
            }
            lines.append(line)
            if line.hasPrefix("new file mode") { status = "added" }
            else if line.hasPrefix("deleted file mode") { status = "deleted" }
            else if line.hasPrefix("rename from") { status = "renamed" }
            else if line.hasPrefix("+"), !line.hasPrefix("+++") { adds += 1 }
            else if line.hasPrefix("-"), !line.hasPrefix("---") { dels += 1 }
        }
        flush()
        return files
    }

    func comment(_ pr: PRSummary, text: String) async throws -> ActionResult {
        _ = try await request("POST", "/repos/\(pr.repo)/issues/\(pr.number)/comments",
                              body: ["body": text])
        return ActionResult(ok: true, detail: nil)
    }

    func approve(_ pr: PRSummary) async throws -> ActionResult {
        _ = try await request("POST", "/repos/\(pr.repo)/pulls/\(pr.number)/reviews",
                              body: ["event": "APPROVED"])
        return ActionResult(ok: true, detail: nil)
    }

    func requestChanges(_ pr: PRSummary, text: String) async throws -> ActionResult {
        _ = try await request("POST", "/repos/\(pr.repo)/pulls/\(pr.number)/reviews",
                              body: ["event": "REQUEST_CHANGES", "body": text])
        return ActionResult(ok: true, detail: nil)
    }

    func merge(_ pr: PRSummary, method: String) async throws -> ActionResult {
        _ = try await request("POST", "/repos/\(pr.repo)/pulls/\(pr.number)/merge",
                              body: ["Do": method])
        return ActionResult(ok: true, detail: nil)
    }
}
