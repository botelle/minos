import Foundation

/// Routes PR operations to the right backend: the minos proxy (Forgejo) or
/// GitHub directly. The list view shows both feeds merged.
enum PRService {

    /// Which event streams this device should get pushes for.
    static var sources: String {
        var s: [String] = []
        if APIClient.shared.configured { s.append("forgejo") }
        if GitHubClient.shared.hasToken { s.append("github") }
        return s.joined(separator: ",")
    }

    /// Re-register the device (called after Settings changes the GitHub config).
    static func reregisterDevice() {
        guard let token = UserDefaults.standard.string(forKey: "apnsToken") else { return }
        Task { _ = try? await APIClient.shared.registerDevice(token: token, sources: sources) }
    }

    static func listPRs(state: String = "open") async throws -> [PRSummary] {
        var prs: [PRSummary] = []
        var firstError: Error?
        if APIClient.shared.configured {
            do { prs += try await APIClient.shared.listPRs(state: state) }
            catch { firstError = error }
        }
        if GitHubClient.shared.configured {
            do { prs += try await GitHubClient.shared.listPRs(state: state) }
            catch { if firstError == nil { firstError = error } }
        }
        if ForgejoClient.shared.configured {
            do { prs += try await ForgejoClient.shared.listPRs(state: state) }
            catch { if firstError == nil { firstError = error } }
        }
        // Surface an error only when it left us with nothing to show.
        if prs.isEmpty, let err = firstError { throw err }
        return prs
    }

    static func detail(_ pr: PRSummary) async throws -> PRDetail {
        switch pr.src {
        case .minos: return try await APIClient.shared.detail(pr)
        case .github: return try await GitHubClient.shared.detail(pr)
        case .forgejo: return try await ForgejoClient.shared.detail(pr)
        }
    }

    static func comment(_ pr: PRSummary, text: String) async throws -> ActionResult {
        switch pr.src {
        case .minos: return try await APIClient.shared.comment(pr, text: text)
        case .github: return try await GitHubClient.shared.comment(pr, text: text)
        case .forgejo: return try await ForgejoClient.shared.comment(pr, text: text)
        }
    }

    static func approve(_ pr: PRSummary) async throws -> ActionResult {
        switch pr.src {
        case .minos: return try await APIClient.shared.approve(pr)
        case .github: return try await GitHubClient.shared.approve(pr)
        case .forgejo: return try await ForgejoClient.shared.approve(pr)
        }
    }

    /// The Settings-selected default; overridable per merge.
    static var defaultMergeMethod: String {
        UserDefaults.standard.string(forKey: "mergeMethod") ?? "merge"
    }

    static func merge(_ pr: PRSummary, method: String? = nil) async throws -> ActionResult {
        switch pr.src {
        case .minos: return try await APIClient.shared.merge(pr)   // proxy picks the method
        case .github: return try await GitHubClient.shared.merge(pr, method: method ?? defaultMergeMethod)
        case .forgejo: return try await ForgejoClient.shared.merge(pr, method: method ?? defaultMergeMethod)
        }
    }

    static func requestChanges(_ pr: PRSummary, text: String) async throws -> ActionResult {
        switch pr.src {
        case .minos: return ActionResult(ok: false, detail: "Not available via the proxy yet.")
        case .github: return try await GitHubClient.shared.requestChanges(pr, text: text)
        case .forgejo: return try await ForgejoClient.shared.requestChanges(pr, text: text)
        }
    }

    static func lineComment(_ pr: PRSummary, headSha: String, path: String,
                            line: Int, text: String) async throws -> ActionResult {
        switch pr.src {
        case .github: return try await GitHubClient.shared.lineComment(
            pr, headSha: headSha, path: path, line: line, text: text)
        default: return ActionResult(ok: false, detail: "Line comments are GitHub-only for now.")
        }
    }
}
