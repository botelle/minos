import SwiftUI

struct SettingsView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var pat = ""
    @State private var repos = UserDefaults.standard.string(forKey: "githubRepos")
        ?? GitHubClient.defaultRepos
    @State private var login = UserDefaults.standard.string(forKey: "githubLogin") ?? ""
    @State private var busy = false
    @State private var statusText: String?
    @State private var mergeMethod = UserDefaults.standard.string(forKey: "mergeMethod") ?? "merge"
    @State private var showHelp = false
    @State private var fjServer = UserDefaults.standard.string(forKey: "forgejoBaseURL") ?? ""
    @State private var fjPat = ""
    @State private var fjRepos = UserDefaults.standard.string(forKey: "forgejoRepos") ?? ""
    @State private var fjLogin = UserDefaults.standard.string(forKey: "forgejoLogin") ?? ""
    @State private var fjBusy = false
    @State private var tokenHelp: TokenHelp?
    @State private var proxyURL = UserDefaults.standard.string(forKey: "proxyBaseURL") ?? ""
    @State private var proxyId = UserDefaults.standard.string(forKey: "proxyClientId") ?? ""
    @State private var proxySecret = ""
    @State private var proxyBusy = false
    @State private var proxySaved = APIClient.keychain.load() != nil
    @State private var proxyMsg: String?
    @State private var proxyMsgOK = false
    @State private var syncKeychain = KeychainStore.syncEnabled
    @State private var setupAvailable = DeviceSetup.available
    var onChange: () -> Void = {}

    private var connected: Bool { GitHubClient.shared.hasToken }
    private var fjConnected: Bool { ForgejoClient.shared.hasToken }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if connected {
                        Label(login.isEmpty ? "Token saved" : "Connected as \(login)",
                              systemImage: "checkmark.circle.fill")
                            .foregroundStyle(.green)
                        Button("Remove token", role: .destructive) {
                            GitHubClient.keychain.delete()
                            UserDefaults.standard.removeObject(forKey: "githubLogin")
                            login = ""
                            statusText = "Token removed."
                            onChange()
                        }
                    } else {
                        SecureField("Fine-grained personal access token", text: $pat)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                        Button(busy ? "Checking…" : "Validate & Save") {
                            Task { await saveToken() }
                        }
                        .disabled(busy || pat.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                    TextField("Repositories (owner/repo, comma-separated)", text: $repos)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .font(.callout)
                        .onSubmit { saveRepos() }
                } header: {
                    HStack {
                        Text("GitHub")
                        Spacer()
                        Button { tokenHelp = .github } label: {
                            Image(systemName: "questionmark.circle")
                        }
                    }
                } footer: {
                    Text("The token is stored in the Keychain and sent only to api.github.com. Needs: Pull requests (R/W), Contents (R/W), Issues (R/W) on the repos above. No token? Public repositories work read-only.")
                }

                Section {
                    TextField("Server (e.g. codeberg.org)", text: $fjServer)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .onSubmit { saveForgejo() }
                    if fjConnected {
                        Label(fjLogin.isEmpty ? "Token saved" : "Connected as \(fjLogin)",
                              systemImage: "checkmark.circle.fill")
                            .foregroundStyle(.green)
                        Button("Remove token", role: .destructive) {
                            ForgejoClient.keychain.delete()
                            UserDefaults.standard.removeObject(forKey: "forgejoLogin")
                            fjLogin = ""
                            statusText = "Server token removed."
                            onChange()
                        }
                    } else {
                        SecureField("Access token", text: $fjPat)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                        Button(fjBusy ? "Checking…" : "Validate & Save") {
                            Task { await saveForgejoToken() }
                        }
                        .disabled(fjBusy || fjServer.trimmingCharacters(in: .whitespaces).isEmpty
                                  || fjPat.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                    TextField("Repositories (owner/repo, comma-separated)", text: $fjRepos)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .font(.callout)
                        .onSubmit { saveForgejo() }
                } header: {
                    HStack {
                        Text("Gitea / Forgejo / Codeberg")
                        Spacer()
                        Button { tokenHelp = .gitea } label: {
                            Image(systemName: "questionmark.circle")
                        }
                    }
                } footer: {
                    Text("Any Gitea-family server. Token scopes: read:user, read/write:repository, read/write:issue. No token? Public repositories work read-only.")
                }

                Section {
                    Picker("Default merge method", selection: $mergeMethod) {
                        Text("Merge commit").tag("merge")
                        Text("Squash").tag("squash")
                        Text("Rebase").tag("rebase")
                    }
                    .onChange(of: mergeMethod) { _, m in
                        UserDefaults.standard.set(m, forKey: "mergeMethod")
                        DeviceSetup.push()
                    }
                } header: {
                    Text("Merging")
                } footer: {
                    Text("Used when you tap Merge. Hold the Merge button to pick a different method for one pull request.")
                }

                Section {
                    Button {
                        showHelp = true
                    } label: {
                        Label("Notification setup guide", systemImage: "questionmark.circle")
                    }
                } footer: {
                    Text("How to get a push when a pull request opens — via the shared Minos server or your own relay.")
                }

                Section {
                    TextField("Proxy URL (e.g. minos.example.org)", text: $proxyURL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .onSubmit { saveProxy() }
                    TextField("Access client ID", text: $proxyId)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .font(.callout)
                        .onSubmit { saveProxy() }
                    if proxySaved {
                        Label("Service-token secret saved", systemImage: "checkmark.circle.fill")
                            .foregroundStyle(.green)
                        Button(proxyBusy ? "Checking…" : "Test connection") {
                            Task { await testProxy() }
                        }
                        .disabled(proxyBusy
                                  || proxyURL.trimmingCharacters(in: .whitespaces).isEmpty)
                        Button("Remove proxy credentials", role: .destructive) {
                            APIClient.keychain.delete()
                            proxySaved = false
                            statusText = "Proxy credentials removed."
                            onChange()
                        }
                    } else {
                        SecureField("Access client secret", text: $proxySecret)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                        Button(proxyBusy ? "Checking…" : "Validate & Save") {
                            Task { await saveProxyCreds() }
                        }
                        .disabled(proxyBusy
                                  || proxyURL.trimmingCharacters(in: .whitespaces).isEmpty
                                  || proxyId.trimmingCharacters(in: .whitespaces).isEmpty
                                  || proxySecret.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                    if let m = proxyMsg {
                        Label(m, systemImage: proxyMsgOK
                              ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                            .foregroundStyle(proxyMsgOK ? .green : .orange)
                            .font(.callout)
                    }
                } header: {
                    HStack {
                        Text("Custom proxy (advanced)")
                        Spacer()
                        Button { tokenHelp = .proxy } label: {
                            Image(systemName: "questionmark.circle")
                        }
                    }
                } footer: {
                    Text("For a git server on a private network: run a small minos proxy next to it, publish the proxy through a Cloudflare Tunnel, and gate it with an Access service token. Tap ? for the walkthrough.")
                }

                Section {
                    Toggle("Sync with iCloud Keychain", isOn: $syncKeychain)
                        .onChange(of: syncKeychain) { _, on in
                            KeychainStore.syncEnabled = on
                            if on { DeviceSetup.push() }
                            setupAvailable = DeviceSetup.available
                            statusText = on
                                ? "Your tokens will appear on your other devices."
                                : "Tokens removed from iCloud — other devices will ask for them again."
                        }
                    if syncKeychain && setupAvailable {
                        Button("Restore setup from iCloud") {
                            let changed = DeviceSetup.restore()
                            reloadFromDefaults()
                            statusText = changed
                                ? "Restored servers and repositories from your other device."
                                : "Nothing new to restore — this device is already up to date."
                            onChange()
                        }
                    }
                } header: {
                    Text("Devices")
                } footer: {
                    Text("Tokens live in the Keychain. With sync on they ride iCloud Keychain — end-to-end encrypted, readable only on your devices — so a new phone or an iPad is already signed in. Turning it off removes them from iCloud and keeps them here only. Restore brings over your servers and repository lists; notifications stay per-device.")
                }

                if let s = statusText {
                    Section { Text(s).font(.callout) }
                }
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") {
                        saveRepos()
                        saveForgejo()
                        saveProxy()
                        dismiss()
                    }
                }
            }
            .sheet(isPresented: $showHelp) { NotificationsHelpView() }
            .sheet(item: $tokenHelp) { TokenHelpView(kind: $0) }
        }
    }

    /// A restore writes UserDefaults behind the form's back; pull the fields
    /// back into line so the screen isn't showing stale text.
    private func reloadFromDefaults() {
        let d = UserDefaults.standard
        repos = d.string(forKey: "githubRepos") ?? GitHubClient.defaultRepos
        login = d.string(forKey: "githubLogin") ?? ""
        fjServer = d.string(forKey: "forgejoBaseURL") ?? ""
        fjRepos = d.string(forKey: "forgejoRepos") ?? ""
        fjLogin = d.string(forKey: "forgejoLogin") ?? ""
        proxyURL = d.string(forKey: "proxyBaseURL") ?? ""
        proxyId = d.string(forKey: "proxyClientId") ?? ""
        mergeMethod = d.string(forKey: "mergeMethod") ?? "merge"
    }

    private func saveToken() async {
        busy = true
        defer { busy = false }
        let candidate = pat.trimmingCharacters(in: .whitespacesAndNewlines)
        GitHubClient.keychain.save(candidate)
        do {
            let who = try await GitHubClient.shared.validate()
            login = who
            UserDefaults.standard.set(who, forKey: "githubLogin")
            DeviceSetup.push()
            statusText = "Token works — hello, \(who)."
            pat = ""
            saveRepos()
            onChange()
        } catch {
            GitHubClient.keychain.delete()
            statusText = error.localizedDescription
        }
    }

    private func saveRepos() {
        UserDefaults.standard.set(repos, forKey: "githubRepos")
        DeviceSetup.push()
        onChange()
    }

    private func saveForgejo() {
        UserDefaults.standard.set(fjServer.trimmingCharacters(in: .whitespaces),
                                  forKey: "forgejoBaseURL")
        UserDefaults.standard.set(fjRepos, forKey: "forgejoRepos")
        DeviceSetup.push()
        onChange()
    }

    private func saveProxy() {
        UserDefaults.standard.set(proxyURL.trimmingCharacters(in: .whitespaces),
                                  forKey: "proxyBaseURL")
        UserDefaults.standard.set(proxyId.trimmingCharacters(in: .whitespaces),
                                  forKey: "proxyClientId")
        DeviceSetup.push()
        onChange()
    }

    private func saveProxyCreds() async {
        proxyBusy = true
        defer { proxyBusy = false }
        saveProxy()
        APIClient.keychain.save(proxySecret.trimmingCharacters(in: .whitespacesAndNewlines))
        do {
            try await APIClient.shared.validate()
            proxySaved = true
            proxySecret = ""
            proxyMsg = "Connected — the proxy answered."
            proxyMsgOK = true
            onChange()
        } catch {
            APIClient.keychain.delete()
            proxyMsg = error.localizedDescription
            proxyMsgOK = false
        }
    }

    private func testProxy() async {
        proxyBusy = true
        defer { proxyBusy = false }
        saveProxy()   // the secret can outlive a reinstall while URL/ID don't
        do {
            try await APIClient.shared.validate()
            proxyMsg = "Connected — the proxy answered."
            proxyMsgOK = true
        } catch {
            proxyMsg = error.localizedDescription
            proxyMsgOK = false
        }
    }

    enum TokenHelp: String, Identifiable {
        case github, gitea, proxy
        var id: String { rawValue }
    }

    private func saveForgejoToken() async {
        fjBusy = true
        defer { fjBusy = false }
        saveForgejo()
        let candidate = fjPat.trimmingCharacters(in: .whitespacesAndNewlines)
        ForgejoClient.keychain.save(candidate)
        do {
            let who = try await ForgejoClient.shared.validate()
            fjLogin = who
            UserDefaults.standard.set(who, forKey: "forgejoLogin")
            DeviceSetup.push()
            statusText = "Server token works — hello, \(who)."
            fjPat = ""
            onChange()
        } catch {
            ForgejoClient.keychain.delete()
            statusText = error.localizedDescription
        }
    }
}

struct TokenHelpView: View {
    let kind: SettingsView.TokenHelp
    @Environment(\.dismiss) private var dismiss

    private var title: String {
        switch kind {
        case .github: return "GitHub token"
        case .gitea: return "Gitea / Forgejo / Codeberg token"
        case .proxy: return "Custom proxy"
        }
    }

    private var steps: [String] {
        switch kind {
        case .github:
            return [
                "On github.com, tap your profile photo → Settings.",
                "Scroll to the bottom of the sidebar → Developer settings.",
                "Personal access tokens → Fine-grained tokens → Generate new token.",
                "Repository access: \"Only select repositories\" — pick the repos you want in Minos.",
                "Permissions → Repository permissions: set Pull requests, Contents, and Issues to Read and write.",
                "Generate token, copy it, and paste it here. GitHub shows it only once.",
            ]
        case .gitea:
            return [
                "On your server (e.g. codeberg.org), tap your avatar → Settings.",
                "Open the Applications tab.",
                "Under Manage Access Tokens, give the token a name (e.g. \"Minos\").",
                "Select permissions: user → Read, repository → Read and Write, issue → Read and Write.",
                "Generate Token, copy it, and paste it here. It's shown only once.",
            ]
        case .proxy:
            return [
                "Use this when your git server lives on a private network you don't want to expose. Instead, you publish a small proxy that talks to it.",
                "Run the minos proxy server next to your Forgejo/Gitea (a single Python app; point it at your server with an API token and a repo list).",
                "Publish the proxy with a Cloudflare Tunnel: install cloudflared, create a tunnel, and give it a public hostname (e.g. minos.example.org).",
                "In Cloudflare Zero Trust → Access, add an application for that hostname so only you can reach it.",
                "Zero Trust → Access → Service Auth → create a Service Token. Add a Service Auth policy for it on the application.",
                "Enter the hostname, the token's Client ID, and Client Secret here, then Validate & Save.",
            ]
        }
    }

    private var footer: String {
        kind == .proxy
            ? "The client secret is stored in the Keychain and sent only to your proxy. Both Cloudflare's free tier and the proxy itself cost nothing to run."
            : "The token is stored in the Keychain and sent only to the server it belongs to. You can revoke it on the server at any time."
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(Array(steps.enumerated()), id: \.offset) { i, step in
                        HStack(alignment: .top, spacing: 10) {
                            Text("\(i + 1)")
                                .font(.caption.weight(.bold))
                                .frame(width: 22, height: 22)
                                .background(.tint.opacity(0.15), in: Circle())
                            Text(step)
                        }
                    }
                } footer: {
                    Text(footer)
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }
}
