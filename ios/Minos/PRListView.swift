import SwiftUI

struct PRListView: View {
    @State private var prs: [PRSummary] = []
    @State private var loading = true
    @State private var errorText: String?
    @State private var path: [PRSummary] = []
    @State private var showSettings = false
    @State private var listState = "open"
    @ObservedObject private var router = Router.shared

    var body: some View {
        NavigationStack(path: $path) {
            VStack(spacing: 0) {
                if configured {
                    Picker("State", selection: $listState) {
                        Text("Open").tag("open")
                        Text("Closed").tag("closed")
                    }
                    .pickerStyle(.segmented)
                    .padding(.horizontal)
                    .padding(.bottom, 6)
                }
                if loading {
                    Spacer()
                    ProgressView("Loading pull requests…")
                    Spacer()
                } else if let err = errorText {
                    ContentUnavailableView("Can't load pull requests",
                                           systemImage: "bolt.horizontal.circle",
                                           description: Text(err))
                } else if prs.isEmpty {
                    if configured {
                        ContentUnavailableView(
                            listState == "closed" ? "No closed pull requests"
                                                  : "No open pull requests",
                            systemImage: "checkmark.seal",
                            description: Text(listState == "closed"
                                              ? "Nothing has been merged or closed yet."
                                              : "Nothing waiting on you. 🎉"))
                    } else {
                        onboarding
                    }
                } else {
                    List {
                        if listState == "closed" {
                            ForEach(closedByRepo, id: \.0) { repo, items in
                                Section {
                                    DisclosureGroup {
                                        ForEach(items) { pr in
                                            NavigationLink(value: pr) { PRRow(pr: pr) }
                                        }
                                    } label: {
                                        HStack {
                                            Text(repo).font(.subheadline.weight(.medium))
                                            Spacer()
                                            Text("\(items.count)")
                                                .foregroundStyle(.secondary)
                                        }
                                    }
                                }
                            }
                        } else {
                            prSection("Needs your review", queue.needsReview)
                            prSection("Yours", queue.mine)
                            prSection(queue.needsReview.isEmpty && queue.mine.isEmpty
                                      ? nil : "Open", queue.rest)
                        }
                    }
                    .refreshable { await load() }
                }
            }
            .navigationTitle("Minos")
            .navigationDestination(for: PRSummary.self) { PRDetailView(summary: $0) }
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button {
                        showSettings = true
                    } label: { Image(systemName: "gearshape") }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        Task { await load() }
                    } label: { Image(systemName: "arrow.clockwise") }
                }
            }
        }
        .sheet(isPresented: $showSettings, onDismiss: { Task { await load() } }) {
            SettingsView(onChange: { PRService.reregisterDevice() })
        }
        .task { await load() }
        .onChange(of: listState) { _, _ in
            loading = true
            prs = []
            Task { await load() }
        }
        .onChange(of: router.target) { _, target in
            if let target {
                path = [target]
                router.target = nil
            }
        }
    }

    private var configured: Bool {
        APIClient.shared.configured || GitHubClient.shared.configured
            || ForgejoClient.shared.configured
    }

    private var onboarding: some View {
        VStack(spacing: 20) {
            ContentUnavailableView(
                "Welcome to Minos",
                systemImage: "tray.and.arrow.down",
                description: Text("Review, comment on, and merge pull requests from your phone. Add a GitHub token and your repositories in Settings — or browse a public repo first."))
            Button("Open Settings") { showSettings = true }
                .buttonStyle(.borderedProminent)
            Button("Try a demo repository") {
                UserDefaults.standard.set(GitHubClient.demoRepo, forKey: "githubRepos")
                loading = true
                Task { await load() }
            }
        }
    }

    private var closedByRepo: [(String, [PRSummary])] {
        Dictionary(grouping: prs, by: \.repo).sorted { $0.key < $1.key }
    }

    private var queue: (needsReview: [PRSummary], mine: [PRSummary], rest: [PRSummary]) {
        let ghMe = UserDefaults.standard.string(forKey: "githubLogin") ?? ""
        let fjMe = UserDefaults.standard.string(forKey: "forgejoLogin") ?? ""
        var needs: [PRSummary] = [], mine: [PRSummary] = [], rest: [PRSummary] = []
        for pr in prs {
            let me = pr.src == .forgejo ? fjMe : ghMe
            if pr.reviewRequested == true { needs.append(pr) }
            else if !me.isEmpty && pr.author == me { mine.append(pr) }
            else { rest.append(pr) }
        }
        return (needs, mine, rest)
    }

    @ViewBuilder
    private func prSection(_ title: String?, _ items: [PRSummary]) -> some View {
        if !items.isEmpty {
            Section {
                ForEach(items) { pr in
                    NavigationLink(value: pr) { PRRow(pr: pr) }
                }
            } header: {
                if let title { Text(title) }
            }
        }
    }

    private func load() async {
        do {
            prs = try await PRService.listPRs(state: listState)
            errorText = nil
        } catch {
            errorText = error.localizedDescription
        }
        loading = false
    }
}

struct PRRow: View {
    let pr: PRSummary
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(pr.title).font(.headline).lineLimit(2)
            HStack(spacing: 8) {
                if pr.src == .github {
                    Image(systemName: "cat.circle").foregroundStyle(.secondary)
                } else if pr.src == .forgejo {
                    // Gitea's logo is a cup of tea.
                    Image(systemName: "cup.and.saucer").foregroundStyle(.secondary)
                }
                Text("\(pr.repo) #\(pr.number)")
                CIBadge(state: pr.ci)
                if let a = pr.additions, let d = pr.deletions {
                    Text("+\(a) −\(d)").foregroundStyle(.secondary)
                }
                Text("by \(pr.author)").foregroundStyle(.secondary)
            }
            .font(.caption)
        }
        .padding(.vertical, 2)
    }
}

struct CIBadge: View {
    let state: String
    var body: some View {
        Text("CI: \(state.isEmpty ? "none" : state)")
            .font(.caption2.weight(.bold))
            .padding(.horizontal, 6).padding(.vertical, 2)
            .background(color.opacity(0.15), in: Capsule())
            .foregroundStyle(color)
    }
    private var color: Color {
        switch state {
        case "success": return .green
        case "failure", "error": return .red
        case "", "none": return .gray
        default: return .orange
        }
    }
}
