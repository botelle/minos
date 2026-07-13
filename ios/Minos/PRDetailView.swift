import SwiftUI

struct PRDetailView: View {
    let summary: PRSummary
    @State private var detail: PRDetail?
    @State private var loading = true
    @State private var comment = ""
    @State private var busy = false
    @State private var statusText: String?
    @State private var confirmMerge = false
    @State private var mergeMethod = PRService.defaultMergeMethod
    @State private var lineTarget: LineTarget?
    @Environment(\.dismiss) private var dismiss

    private static let mergeMethods = [
        ("merge", "Merge commit"), ("squash", "Squash & merge"), ("rebase", "Rebase & merge"),
    ]

    var body: some View {
        ScrollViewReader { scroller in
        ScrollView {
            if loading {
                ProgressView().padding(.top, 60)
            } else if let d = detail {
                VStack(alignment: .leading, spacing: 12) {
                    Text(d.title).font(.title3.weight(.semibold))
                    HStack(spacing: 8) {
                        Text("by \(d.author)")
                        CIBadge(state: d.ci)
                        Text("\(d.base) ← \(d.head)").foregroundStyle(.secondary)
                    }
                    .font(.caption)

                    if let s = statusText {
                        Text(s)
                            .font(.callout.weight(.medium))
                            .padding(10)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(.yellow.opacity(0.15),
                                        in: RoundedRectangle(cornerRadius: 8))
                            .id("status")
                    }

                    if !d.body.isEmpty {
                        Text(d.body).font(.callout)
                    }

                    if let checks = d.checks, !checks.isEmpty {
                        ChecksSection(checks: checks)
                    }

                    if let thread = d.timeline, !thread.isEmpty {
                        ThreadSection(items: thread)
                    }

                    if readOnly {
                        Text("Read-only — add a GitHub token in Settings to comment, approve, or merge.")
                            .font(.caption).foregroundStyle(.secondary)
                    } else {
                        TextField("Optional comment…", text: $comment, axis: .vertical)
                            .textFieldStyle(.roundedBorder)
                            .lineLimit(2...4)

                        HStack {
                            Button("Comment") { Task { await run { try await
                                PRService.comment(summary, text: comment) } } }
                                .buttonStyle(.bordered)
                                .disabled(commentEmpty)
                            Button("Approve") { Task { await run { try await
                                PRService.approve(summary) } } }
                                .buttonStyle(.bordered).tint(.green)
                                .disabled(summary.closed)
                            if summary.src != .minos {
                                Button("Changes") { Task { await run { try await
                                    PRService.requestChanges(summary, text: comment) } } }
                                    .buttonStyle(.bordered).tint(.orange)
                                    .disabled(commentEmpty || summary.closed)
                            }
                            mergeButton(d)
                        }
                        .disabled(busy)

                        if summary.closed {
                            Text("This pull request is closed — only commenting is available.")
                                .font(.caption2).foregroundStyle(.secondary)
                        } else if summary.src != .minos {
                            Text("Changes = request changes (uses the comment above). Hold Merge to pick a method.")
                                .font(.caption2).foregroundStyle(.secondary)
                        }
                    }
                    if !readOnly && !summary.closed && !d.canMerge {
                        Text("Merge disabled: CI \(d.ci.isEmpty ? "none" : d.ci), mergeable \(d.mergeable ? "yes" : "no")")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    if d.diffTruncated {
                        Text("Diff truncated — full diff in Forgejo.")
                            .font(.caption).foregroundStyle(.secondary)
                    }

                    if d.files.count > 1 {
                        MultiFileDiff(files: d.files, onLineTap: lineTapHandler(d))
                    } else if let f = d.files.first {
                        DiffView(diff: f.diff) { line, text in
                            lineTapHandler(d)?(f.name, line, text)
                        }
                    } else {
                        DiffView(diff: d.diff)
                    }
                }
                .padding()
            }
        }
        .onChange(of: statusText) { _, s in
            // Action results render above the fold — bring them into view.
            if s != nil { withAnimation { scroller.scrollTo("status", anchor: .center) } }
        }
        }
        .navigationTitle("\(summary.repo) #\(summary.number)")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .confirmationDialog(mergeTitle, isPresented: $confirmMerge, titleVisibility: .visible) {
            Button("Merge into \(detail?.base ?? "main")", role: .destructive) {
                Task {
                    await run { try await PRService.merge(summary, method: mergeMethod) }
                    await load()
                }
            }
        }
        .sheet(item: $lineTarget) { target in
            LineCommentSheet(target: target) { text in
                guard let sha = detail?.headSha else { return false }
                return await run { try await PRService.lineComment(
                    summary, headSha: sha, path: target.file, line: target.line, text: text) }
            }
        }
    }

    private var commentEmpty: Bool {
        comment.trimmingCharacters(in: .whitespaces).isEmpty
    }

    private var readOnly: Bool {
        switch summary.src {
        case .minos: return false
        case .github: return !GitHubClient.shared.hasToken
        case .forgejo: return !ForgejoClient.shared.hasToken
        }
    }

    private var mergeTitle: String {
        let label = Self.mergeMethods.first { $0.0 == mergeMethod }?.1 ?? mergeMethod
        return summary.src != .minos
            ? "\(label) — merge this pull request?" : "Merge this pull request?"
    }

    @ViewBuilder
    private func mergeButton(_ d: PRDetail) -> some View {
        if summary.src != .minos {
            // Tap = default method; long-press = pick one for this PR.
            Menu {
                ForEach(Self.mergeMethods, id: \.0) { method, label in
                    Button(label) {
                        mergeMethod = method
                        confirmMerge = true
                    }
                }
            } label: {
                Text("Merge")
            } primaryAction: {
                mergeMethod = PRService.defaultMergeMethod
                confirmMerge = true
            }
            .buttonStyle(.borderedProminent)
            .disabled(!d.canMerge || summary.closed)
        } else {
            Button("Merge") { confirmMerge = true }
                .buttonStyle(.borderedProminent)
                .disabled(!d.canMerge || summary.closed)
        }
    }

    private func lineTapHandler(_ d: PRDetail) -> ((String, Int, String) -> Void)? {
        guard summary.src == .github, !readOnly, d.headSha != nil else { return nil }
        return { file, line, text in
            lineTarget = LineTarget(file: file, line: line, text: text)
        }
    }

    private func load() async {
        do { detail = try await PRService.detail(summary) }
        catch { statusText = error.localizedDescription }
        loading = false
    }

    @discardableResult
    private func run(_ op: () async throws -> ActionResult) async -> Bool {
        busy = true
        defer { busy = false }
        do {
            let r = try await op()
            statusText = r.ok ? "Done ✓" : "Refused: \(r.detail ?? "unknown")"
            if r.ok { comment = "" }
            return r.ok
        } catch {
            statusText = error.localizedDescription
            return false
        }
    }
}

struct LineTarget: Identifiable {
    let file: String
    let line: Int
    let text: String
    var id: String { "\(file):\(line)" }
}

struct LineCommentSheet: View {
    let target: LineTarget
    let send: (String) async -> Bool
    @State private var text = ""
    @State private var busy = false
    @State private var errorText: String?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 12) {
                Text("\(target.file):\(target.line)")
                    .font(.caption.weight(.semibold)).foregroundStyle(.secondary)
                Text(target.text)
                    .font(.system(size: 11, design: .monospaced))
                    .lineLimit(3)
                    .padding(8)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(.quaternary, in: RoundedRectangle(cornerRadius: 8))
                TextField("Comment on this line…", text: $text, axis: .vertical)
                    .textFieldStyle(.roundedBorder)
                    .lineLimit(3...8)
                if let e = errorText {
                    Text(e).font(.caption).foregroundStyle(.red)
                }
                Spacer()
            }
            .padding()
            .navigationTitle("Line comment")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(busy ? "Sending…" : "Send") {
                        Task {
                            busy = true
                            defer { busy = false }
                            if await send(text) { dismiss() }
                            else { errorText = "Couldn't post the comment." }
                        }
                    }
                    .disabled(busy || text.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        .presentationDetents([.medium])
    }
}

struct ChecksSection: View {
    let checks: [CheckRun]
    @State private var expanded = false

    private var anyFailed: Bool { checks.contains(where: \.failed) }

    var body: some View {
        DisclosureGroup(isExpanded: $expanded) {
            VStack(alignment: .leading, spacing: 8) {
                ForEach(checks) { run in
                    VStack(alignment: .leading, spacing: 2) {
                        HStack(spacing: 6) {
                            Image(systemName: icon(run)).foregroundStyle(color(run))
                            Text(run.name).lineLimit(1)
                        }
                        .font(.caption)
                        if run.failed, let s = run.summary, !s.isEmpty {
                            Text(s)
                                .font(.caption2).foregroundStyle(.secondary)
                                .lineLimit(4)
                                .padding(.leading, 20)
                        }
                    }
                }
            }
            .padding(.top, 6)
        } label: {
            HStack(spacing: 6) {
                Image(systemName: anyFailed ? "xmark.octagon.fill" : "checkmark.seal")
                    .foregroundStyle(anyFailed ? .red : .secondary)
                Text("\(checks.count) check\(checks.count == 1 ? "" : "s")")
                    .font(.subheadline.weight(.medium))
            }
        }
        .onAppear { expanded = anyFailed }
    }

    private func icon(_ r: CheckRun) -> String {
        if r.status != "completed" { return "clock" }
        return r.failed ? "xmark.circle.fill" : "checkmark.circle.fill"
    }
    private func color(_ r: CheckRun) -> Color {
        if r.status != "completed" { return .orange }
        return r.failed ? .red : .green
    }
}

struct ThreadSection: View {
    let items: [ThreadItem]

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Conversation").font(.subheadline.weight(.medium))
            ForEach(items) { item in
                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 6) {
                        Image(systemName: icon(item.kind)).foregroundStyle(color(item.kind))
                        Text(item.author).fontWeight(.semibold)
                        Text(label(item.kind)).foregroundStyle(.secondary)
                        Spacer()
                    }
                    .font(.caption)
                    if !item.body.isEmpty {
                        Text(item.body).font(.callout)
                    }
                }
                .padding(10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 8))
            }
        }
    }

    private func icon(_ kind: String) -> String {
        switch kind {
        case "approved": return "checkmark.circle.fill"
        case "changes_requested": return "exclamationmark.circle.fill"
        default: return "text.bubble"
        }
    }
    private func color(_ kind: String) -> Color {
        switch kind {
        case "approved": return .green
        case "changes_requested": return .orange
        default: return .secondary
        }
    }
    private func label(_ kind: String) -> String {
        switch kind {
        case "approved": return "approved"
        case "changes_requested": return "requested changes"
        case "commented": return "reviewed"
        default: return "commented"
        }
    }
}

struct MultiFileDiff: View {
    let files: [FileDiff]
    var onLineTap: ((String, Int, String) -> Void)?
    @State private var index = 0
    @State private var showList = false

    var body: some View {
        VStack(spacing: 8) {
            Button { showList = true } label: {
                HStack(spacing: 8) {
                    Image(systemName: statusIcon(files[index].status))
                        .foregroundStyle(statusColor(files[index].status))
                    Text(files[index].name).lineLimit(1).truncationMode(.middle)
                    Spacer()
                    Text("\(index + 1) of \(files.count)").foregroundStyle(.secondary)
                    Image(systemName: "chevron.down").font(.caption2)
                }
                .font(.subheadline)
                .padding(10)
                .background(.quaternary, in: RoundedRectangle(cornerRadius: 8))
            }
            .buttonStyle(.plain)

            TabView(selection: $index) {
                ForEach(Array(files.enumerated()), id: \.offset) { i, f in
                    ScrollView {
                        DiffView(diff: f.diff, onLineTap: onLineTap.map { tap in
                            { line, text in tap(f.name, line, text) }
                        })
                    }.tag(i)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: files.count <= 8 ? .automatic : .never))
            .frame(height: 380)

            Text(onLineTap != nil
                 ? "swipe ‹ › to change files · tap a line to comment on it"
                 : "swipe ‹ › to change files")
                .font(.caption2).foregroundStyle(.secondary)
        }
        .sheet(isPresented: $showList) {
            NavigationStack {
                List(Array(files.enumerated()), id: \.offset) { i, f in
                    Button {
                        index = i
                        showList = false
                    } label: {
                        HStack(spacing: 10) {
                            Image(systemName: statusIcon(f.status))
                                .foregroundStyle(statusColor(f.status))
                            Text(f.name).lineLimit(1).truncationMode(.middle)
                            Spacer()
                            Text("+\(f.additions) −\(f.deletions)")
                                .font(.caption).foregroundStyle(.secondary)
                            if i == index { Image(systemName: "checkmark").font(.caption) }
                        }
                    }
                    .foregroundStyle(.primary)
                }
                .navigationTitle("\(files.count) files")
                .navigationBarTitleDisplayMode(.inline)
            }
            .presentationDetents([.medium, .large])
        }
    }

    private func statusIcon(_ s: String) -> String {
        switch s {
        case "added": return "plus.circle"
        case "deleted": return "minus.circle"
        case "renamed": return "arrow.triangle.branch"
        default: return "pencil.circle"
        }
    }
    private func statusColor(_ s: String) -> Color {
        switch s {
        case "added": return .green
        case "deleted": return .red
        case "renamed": return .orange
        default: return .blue
        }
    }
}

struct DiffView: View {
    let diff: String
    var onLineTap: ((Int, String) -> Void)?

    struct ParsedLine {
        let text: String
        let newLine: Int?   // right-side line number, nil for removed/meta lines
    }

    var body: some View {
        let lines = Self.parse(diff)
        ScrollView(.horizontal) {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                    HStack(spacing: 6) {
                        if onLineTap != nil {
                            Text(line.newLine.map(String.init) ?? "")
                                .font(.system(size: 9, design: .monospaced))
                                .foregroundStyle(.secondary)
                                .frame(width: 30, alignment: .trailing)
                        }
                        Text(line.text.isEmpty ? " " : line.text)
                            .font(.system(size: 11, design: .monospaced))
                            .foregroundStyle(color(for: line.text))
                    }
                    .contentShape(Rectangle())
                    .onTapGesture {
                        if let n = line.newLine, let tap = onLineTap {
                            tap(n, line.text)
                        }
                    }
                }
            }
            .padding(10)
        }
        .background(Color(red: 0.05, green: 0.07, blue: 0.09),
                    in: RoundedRectangle(cornerRadius: 10))
    }

    /// Walks unified-diff hunks tracking right-side (new file) line numbers.
    static func parse(_ diff: String) -> [ParsedLine] {
        var out: [ParsedLine] = []
        var newLine = 0
        var inHunk = false
        for raw in diff.split(separator: "\n", omittingEmptySubsequences: false) {
            let line = String(raw)
            if line.hasPrefix("diff --git") {
                inHunk = false
                out.append(ParsedLine(text: line, newLine: nil))
            } else if line.hasPrefix("@@") {
                if let plus = line.firstIndex(of: "+") {
                    let after = line[line.index(after: plus)...]
                    let digits = after.prefix { $0.isNumber }
                    if let n = Int(digits) {
                        newLine = n
                        inHunk = true
                    }
                }
                out.append(ParsedLine(text: line, newLine: nil))
            } else if inHunk && (line.hasPrefix("+") || line.hasPrefix(" ") || line.isEmpty) {
                out.append(ParsedLine(text: line, newLine: newLine))
                newLine += 1
            } else {
                out.append(ParsedLine(text: line, newLine: nil))
            }
        }
        return out
    }

    private func color(for line: String) -> Color {
        if line.hasPrefix("diff --git") || line.hasPrefix("+++") || line.hasPrefix("---") {
            return Color(red: 0.82, green: 0.66, blue: 1.0)
        }
        if line.hasPrefix("@@") { return Color(red: 0.47, green: 0.75, blue: 1.0) }
        if line.hasPrefix("+") { return Color(red: 0.25, green: 0.73, blue: 0.31) }
        if line.hasPrefix("-") { return Color(red: 0.97, green: 0.32, blue: 0.29) }
        return Color(red: 0.79, green: 0.82, blue: 0.85)
    }
}
