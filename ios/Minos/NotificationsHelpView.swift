import SwiftUI

/// Walks through the two ways to get new-PR push notifications:
/// the shared Minos server webhook, or a self-hosted relay function.
struct NotificationsHelpView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var copied = false

    private var deviceToken: String {
        UserDefaults.standard.string(forKey: "apnsToken") ?? ""
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text("When a pull request opens, GitHub calls a webhook. That webhook (or a tiny relay you host) asks Apple to push an alert to this phone. Your GitHub token is never involved — only the PR's repo, number, and title travel through.")
                        .font(.callout)
                } header: {
                    Text("How notifications work")
                }

                Section {
                    if deviceToken.isEmpty {
                        Label("No device token yet — allow notifications and reopen the app.",
                              systemImage: "bell.slash")
                            .font(.callout).foregroundStyle(.secondary)
                    } else {
                        Text(deviceToken)
                            .font(.system(size: 11, design: .monospaced))
                            .textSelection(.enabled)
                        Button {
                            UIPasteboard.general.string = deviceToken
                            copied = true
                        } label: {
                            Label(copied ? "Copied" : "Copy device token",
                                  systemImage: copied ? "checkmark" : "doc.on.doc")
                        }
                    }
                } header: {
                    Text("This phone's device token")
                } footer: {
                    Text("Only needed for the self-hosted option. Treat it like a house key: anyone who has it can send this phone Minos notifications.")
                }

                Section {
                    step(1, "On github.com, open your repository → Settings → Webhooks → Add webhook.")
                    step(2, "Payload URL: https://minos.botelle.org/webhook/github")
                    step(3, "Content type: application/json")
                    step(4, "Secret: ask Justin — it's shared out-of-band, never written down here.")
                    step(5, "Events: select only Pull requests, then save. GitHub's test ping should show a green check.")
                } header: {
                    Text("Option A — shared Minos server")
                } footer: {
                    Text("Easiest. The server sees PR titles and numbers, nothing else, and stores only device tokens.")
                }

                Section {
                    step(1, "Deploy a relay from the templates in the Minos repository (relay/ folder): Cloudflare Worker, AWS Lambda, or Azure Function — each is about 40 lines.")
                    step(2, "Set two secrets on it: WEBHOOK_SECRET (any random string) and DEVICE_TOKENS (the token above; comma-separate for several phones).")
                    step(3, "Point your repository's webhook at the relay's URL with that same secret, Pull requests events only.")
                    step(4, "The relay forwards a minimal alert — device token, repo, PR number, title — to the Minos push gateway, which signs it for Apple and keeps nothing.")
                } header: {
                    Text("Option B — host your own relay")
                } footer: {
                    Text("Your webhook secret and repo configuration stay entirely on infrastructure you control. Free tiers on all three platforms cover PR volumes easily.")
                }
            }
            .navigationTitle("Notification setup")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }

    private func step(_ n: Int, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Text("\(n)")
                .font(.caption.weight(.bold))
                .frame(width: 20, height: 20)
                .background(.quaternary, in: Circle())
            Text(text).font(.callout)
        }
    }
}
