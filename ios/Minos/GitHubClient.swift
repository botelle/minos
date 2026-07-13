import Foundation
import Security

/// Direct client for api.github.com. The PAT lives in the iOS Keychain and never
/// touches the minos server — GitHub actions happen as the token's owner.
final class GitHubClient {
    static let shared = GitHubClient()

    static let defaultRepos = ""

    /// A public demo repo with steady PR traffic — used by "Try a demo repository".
    static let demoRepo = "apple/swift-nio"

    var hasToken: Bool { Keychain.load() != nil }

    /// The GitHub feed is active if there's anything to list. Without a token,
    /// public repos still work read-only (60 unauthenticated requests/hour).
    var configured: Bool { hasToken || !repos.isEmpty }

    var repos: [String] {
        let raw = UserDefaults.standard.string(forKey: "githubRepos") ?? Self.defaultRepos
        return raw.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { $0.contains("/") }
    }

    // MARK: - Keychain

    enum Keychain {
        private static var query: [String: Any] {
            [kSecClass as String: kSecClassGenericPassword,
             kSecAttrService as String: "org.botelle.minos",
             kSecAttrAccount as String: "github-pat"]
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

    enum GHError: LocalizedError {
        case noToken
        case status(Int, String)
        var errorDescription: String? {
            switch self {
            case .noToken: return "No GitHub token — add one in Settings."
            case .status(let c, let msg):
                if c == 401 { return "GitHub rejected the token (expired or revoked?)." }
                if c == 403 { return "GitHub: not permitted. \(msg)" }
                return "GitHub error \(c). \(msg)"
            }
        }
    }

    private func request(_ method: String, _ path: String, body: [String: Any]? = nil) async throws -> Data {
        let pat = Keychain.load()
        if method != "GET" && pat == nil { throw GHError.noToken }
        var req = URLRequest(url: URL(string: "https://api.github.com\(path)")!)
        req.httpMethod = method
        if let pat {
            req.setValue("Bearer \(pat)", forHTTPHeaderField: "Authorization")
        }
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        req.setValue("2022-11-28", forHTTPHeaderField: "X-GitHub-Api-Version")
        if let body {
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        let (data, resp) = try await URLSession.shared.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else {
            let msg = (try? JSONDecoder().decode(GHMessage.self, from: data))?.message ?? ""
            throw GHError.status(code, msg)
        }
        return data
    }

    private func get<T: Decodable>(_ path: String) async throws -> T {
        let dec = JSONDecoder()
        dec.keyDecodingStrategy = .convertFromSnakeCase
        return try dec.decode(T.self, from: try await request("GET", path))
    }

    // MARK: - GitHub payloads

    private struct GHMessage: Decodable { let message: String }
    private struct GHUser: Decodable { let login: String }
    private struct GHRef: Decodable { let ref: String; let sha: String }
    private struct GHPull: Decodable {
        let number: Int
        let title: String
        let body: String?
        let user: GHUser
        let base: GHRef
        let head: GHRef
        let mergeable: Bool?
        let additions: Int?
        let deletions: Int?
        let requestedReviewers: [GHUser]?
    }
    private struct GHFile: Decodable {
        let filename: String
        let status: String
        let additions: Int
        let deletions: Int
        let patch: String?
    }
    private struct GHCheckRuns: Decodable {
        struct Output: Decodable { let title: String?; let summary: String? }
        struct Run: Decodable {
            let name: String
            let status: String
            let conclusion: String?
            let output: Output?
        }
        let totalCount: Int
        let checkRuns: [Run]
    }
    private struct GHComment: Decodable {
        let id: Int
        let user: GHUser
        let body: String?
        let createdAt: String?
    }
    private struct GHReview: Decodable {
        let id: Int
        let user: GHUser
        let body: String?
        let state: String
        let submittedAt: String?
    }

    /// Validates the PAT; returns the GitHub login it belongs to.
    func validate() async throws -> String {
        let user: GHUser = try await get("/user")
        return user.login
    }

    func listPRs(state: String = "open") async throws -> [PRSummary] {
        let me = UserDefaults.standard.string(forKey: "githubLogin") ?? ""
        var out: [PRSummary] = []
        let query = state == "closed"
            ? "state=closed&sort=updated&direction=desc&per_page=20"
            : "state=open&per_page=50"
        for repo in repos {
            let pulls: [GHPull] = try await get("/repos/\(repo)/pulls?\(query)")
            for p in pulls {
                let requested = (p.requestedReviewers ?? []).contains { $0.login == me }
                out.append(PRSummary(repo: repo, number: p.number, title: p.title,
                                     author: p.user.login, additions: nil, deletions: nil,
                                     ci: "", source: .github, reviewRequested: requested,
                                     state: state))
            }
        }
        return out
    }

    private func checkRuns(_ repo: String, sha: String) async throws -> [CheckRun] {
        let checks: GHCheckRuns = try await get("/repos/\(repo)/commits/\(sha)/check-runs?per_page=100")
        return checks.checkRuns.map {
            CheckRun(name: $0.name, status: $0.status, conclusion: $0.conclusion,
                     summary: $0.output?.summary ?? $0.output?.title)
        }
    }

    private static func ciState(_ runs: [CheckRun]) -> String {
        guard !runs.isEmpty else { return "" }
        if runs.contains(where: { $0.status != "completed" }) { return "pending" }
        return runs.contains(where: \.failed) ? "failure" : "success"
    }

    private func timeline(_ pr: PRSummary) async throws -> [ThreadItem] {
        let comments: [GHComment] = try await get("/repos/\(pr.repo)/issues/\(pr.number)/comments?per_page=100")
        let reviews: [GHReview] = try await get("/repos/\(pr.repo)/pulls/\(pr.number)/reviews?per_page=100")
        var items = comments.map {
            ThreadItem(id: $0.id, author: $0.user.login, body: $0.body ?? "",
                       kind: "comment", date: $0.createdAt)
        }
        for r in reviews {
            let body = r.body ?? ""
            // Bodiless COMMENTED reviews are just containers for line comments — noise here.
            if r.state == "COMMENTED" && body.isEmpty { continue }
            items.append(ThreadItem(id: r.id, author: r.user.login, body: body,
                                    kind: r.state.lowercased(), date: r.submittedAt))
        }
        return items.sorted { ($0.date ?? "") < ($1.date ?? "") }
    }

    func detail(_ pr: PRSummary) async throws -> PRDetail {
        let p: GHPull = try await get("/repos/\(pr.repo)/pulls/\(pr.number)")
        let ghFiles: [GHFile] = try await get("/repos/\(pr.repo)/pulls/\(pr.number)/files?per_page=100")
        let runs = (try? await checkRuns(pr.repo, sha: p.head.sha)) ?? []
        let ci = Self.ciState(runs)
        let thread = (try? await timeline(pr)) ?? []
        let files = ghFiles.map {
            FileDiff(name: $0.filename, status: $0.status == "removed" ? "deleted" : $0.status,
                     additions: $0.additions, deletions: $0.deletions,
                     diff: $0.patch ?? "(binary or too large — no text diff)")
        }
        let mergeable = p.mergeable ?? false
        return PRDetail(repo: pr.repo, number: p.number, title: p.title,
                        author: p.user.login, body: p.body ?? "",
                        base: p.base.ref, head: p.head.ref, ci: ci,
                        mergeable: mergeable,
                        canMerge: mergeable && ci != "failure" && ci != "pending",
                        diff: files.map(\.diff).joined(separator: "\n"),
                        diffTruncated: false, files: files,
                        headSha: p.head.sha, checks: runs, timeline: thread)
    }

    func comment(_ pr: PRSummary, text: String) async throws -> ActionResult {
        _ = try await request("POST", "/repos/\(pr.repo)/issues/\(pr.number)/comments",
                              body: ["body": text])
        return ActionResult(ok: true, detail: nil)
    }

    func approve(_ pr: PRSummary) async throws -> ActionResult {
        _ = try await request("POST", "/repos/\(pr.repo)/pulls/\(pr.number)/reviews",
                              body: ["event": "APPROVE"])
        return ActionResult(ok: true, detail: nil)
    }

    func requestChanges(_ pr: PRSummary, text: String) async throws -> ActionResult {
        _ = try await request("POST", "/repos/\(pr.repo)/pulls/\(pr.number)/reviews",
                              body: ["event": "REQUEST_CHANGES", "body": text])
        return ActionResult(ok: true, detail: nil)
    }

    /// Comments on a specific line of the new (RIGHT) side of a file's diff.
    func lineComment(_ pr: PRSummary, headSha: String, path: String,
                     line: Int, text: String) async throws -> ActionResult {
        _ = try await request("POST", "/repos/\(pr.repo)/pulls/\(pr.number)/comments",
                              body: ["body": text, "commit_id": headSha,
                                     "path": path, "line": line, "side": "RIGHT"])
        return ActionResult(ok: true, detail: nil)
    }

    func merge(_ pr: PRSummary, method: String) async throws -> ActionResult {
        _ = try await request("PUT", "/repos/\(pr.repo)/pulls/\(pr.number)/merge",
                              body: ["merge_method": method])
        return ActionResult(ok: true, detail: nil)
    }
}
