import Foundation
import Security

/// The app's secrets: one generic-password item per credential, all under one
/// service. Every item is stored on the device already — this type adds the
/// *synchronizable* flag, which hands the item to iCloud Keychain so a new
/// phone, or a second device like an iPad, finds the token waiting instead of
/// making you dig the original out of wherever you filed it.
///
/// Sync needs no entitlement and no iCloud container: a synchronizable
/// generic-password item travels on the user's existing iCloud Keychain.
struct KeychainStore {
    let account: String

    private static let service = "org.botelle.minos"
    private static let syncDefaultsKey = "iCloudKeychainSync"

    static let githubPAT    = KeychainStore(account: "github-pat")
    static let forgejoPAT   = KeychainStore(account: "forgejo-pat")
    static let proxySecret  = KeychainStore(account: "proxy-access-secret")
    /// Non-secret setup (server URLs, repo lists, Access client ID) as JSON, so
    /// a second device can be restored without retyping any of it.
    static let setup        = KeychainStore(account: "device-setup")

    private static let secrets = [githubPAT, forgejoPAT, proxySecret, setup]

    // MARK: - Sync preference

    /// Whether credentials go to iCloud Keychain. On by default: the whole point
    /// of the app is reaching your PRs from whichever device is in your hand.
    static var syncEnabled: Bool {
        get { UserDefaults.standard.object(forKey: syncDefaultsKey) as? Bool ?? true }
        set {
            guard newValue != syncEnabled else { return }
            UserDefaults.standard.set(newValue, forKey: syncDefaultsKey)
            secrets.forEach { $0.move(toSync: newValue) }
        }
    }

    /// Promotes credentials written by an older build (device-only, because that
    /// was the only kind) into iCloud Keychain. Cheap and idempotent; run at launch.
    static func migrate() {
        guard syncEnabled else { return }
        secrets.forEach { $0.move(toSync: true) }
        // Seed the setup blob from whichever device upgrades first. Only when
        // it's empty: past that, it changes when you change Settings, so a
        // launch can't overwrite what another device just configured.
        if !DeviceSetup.available { DeviceSetup.push() }
    }

    // MARK: - Read / write

    func save(_ secret: String) { write(secret, sync: Self.syncEnabled) }

    /// Reads the copy matching the current preference, falling back to the other
    /// kind. The fallback is what makes a fresh install find a synced token
    /// before `migrate()` has had a chance to tidy up.
    func load() -> String? {
        let preferred = Self.syncEnabled
        return read(sync: preferred) ?? read(sync: !preferred)
    }

    /// Removes both copies. Deleting a synced item removes it from every device
    /// signed into the same iCloud Keychain — which is what "remove token" means.
    func delete() {
        SecItemDelete(query(sync: kSecAttrSynchronizableAny) as CFDictionary)
    }

    // MARK: - Internals

    private func query(sync: Any) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: Self.service,
         kSecAttrAccount as String: account,
         kSecAttrSynchronizable as String: sync]
    }

    private func read(sync: Bool) -> String? {
        var q = query(sync: sync)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess,
              let data = out as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private func write(_ secret: String, sync: Bool) {
        SecItemDelete(query(sync: sync) as CFDictionary)
        var add = query(sync: sync)
        add[kSecValueData as String] = Data(secret.utf8)
        // Not a ThisDeviceOnly class — those are refused for synchronizable items,
        // and pushes can arrive before the first unlock after a reboot.
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
        SecItemAdd(add as CFDictionary, nil)
    }

    /// Collapses the credential onto one side of the sync boundary, leaving a
    /// single copy. Both sides can be occupied at once — another device can push
    /// a token into iCloud while this one still holds a device-only copy — so
    /// the destination's copy wins and the other is deleted rather than left to
    /// resurface as a stale token the next time the toggle moves.
    private func move(toSync sync: Bool) {
        guard let value = read(sync: sync) ?? read(sync: !sync) else { return }
        SecItemDelete(query(sync: !sync) as CFDictionary)
        write(value, sync: sync)
    }
}

/// The non-secret half of a setup: which server, which repos, which merge
/// method. Useless without a token, but retyping a Cloudflare Access client ID
/// on a second device is exactly the errand this feature exists to kill — so it
/// rides along in its own synchronized Keychain item.
///
/// Pushed automatically whenever Settings saves; pulled only when you ask, so a
/// second device can never silently overwrite what you configured on it.
enum DeviceSetup {
    /// Deliberately excludes `apnsToken`: that one identifies *this* device and
    /// must never travel.
    private static let keys = ["githubRepos", "githubLogin",
                               "forgejoBaseURL", "forgejoRepos", "forgejoLogin",
                               "proxyBaseURL", "proxyClientId", "mergeMethod"]

    static func push() {
        guard KeychainStore.syncEnabled else { return }
        let d = UserDefaults.standard
        let pairs = keys.compactMap { k -> (String, String)? in
            guard let v = d.string(forKey: k), !v.isEmpty else { return nil }
            return (k, v)
        }
        guard !pairs.isEmpty,
              let json = try? JSONSerialization.data(withJSONObject: Dictionary(uniqueKeysWithValues: pairs)),
              let s = String(data: json, encoding: .utf8) else { return }
        KeychainStore.setup.save(s)
    }

    /// True if anything was restored.
    @discardableResult
    static func restore() -> Bool {
        guard let s = KeychainStore.setup.load(),
              let obj = try? JSONSerialization.jsonObject(with: Data(s.utf8)),
              let dict = obj as? [String: String] else { return false }
        let d = UserDefaults.standard
        var applied = false
        for k in keys {
            guard let v = dict[k], !v.isEmpty, d.string(forKey: k) != v else { continue }
            d.set(v, forKey: k)
            applied = true
        }
        return applied
    }

    /// Whether there is anything on the other end worth offering to restore.
    static var available: Bool { KeychainStore.setup.load() != nil }
}
