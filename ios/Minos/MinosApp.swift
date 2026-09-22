import SwiftUI
import UIKit
import UserNotifications

@main
struct MinosApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var appDelegate

    var body: some Scene {
        WindowGroup {
            PRListView()
        }
    }
}

/// Handles remote-notification registration: ask permission, register with APNs,
/// and hand the device token to minos so its Forgejo webhook can push us PRs.
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        // Promote credentials written by an older, device-only build into iCloud
        // Keychain, so upgrading this phone is what seeds the next one.
        KeychainStore.migrate()
        UNUserNotificationCenter.current().delegate = self
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { granted, _ in
            guard granted else { return }
            DispatchQueue.main.async { application.registerForRemoteNotifications() }
        }
        return true
    }

    func application(
        _ application: UIApplication,
        didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data
    ) {
        let hex = deviceToken.map { String(format: "%02x", $0) }.joined()
        UserDefaults.standard.set(hex, forKey: "apnsToken")
        Task { _ = try? await APIClient.shared.registerDevice(token: hex, sources: PRService.sources) }
    }

    func application(
        _ application: UIApplication,
        didFailToRegisterForRemoteNotificationsWithError error: Error
    ) {
        NSLog("minos: APNs registration failed: \(error.localizedDescription)")
    }

    // Still show the banner when a PR notification lands while minos is open.
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        [.banner, .sound]
    }

    // Tapping a PR notification deep-links straight to that PR.
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse
    ) async {
        let info = response.notification.request.content.userInfo
        if let s = info["url"] as? String, let pr = Router.parse(s) {
            await MainActor.run { Router.shared.target = pr }
        }
    }
}

/// Carries a deep-link target from a tapped notification to the navigation stack.
final class Router: ObservableObject {
    static let shared = Router()
    @Published var target: PRSummary?

    // Parses minos://pr/{owner}/{repo}/{num}[?src=github]
    static func parse(_ s: String) -> PRSummary? {
        guard let u = URL(string: s), u.scheme == "minos" else { return nil }
        let parts = u.path.split(separator: "/").map(String.init)
        guard parts.count >= 3, let num = Int(parts[2]) else { return nil }
        let src = URLComponents(url: u, resolvingAgainstBaseURL: false)?
            .queryItems?.first(where: { $0.name == "src" })?.value
        return PRSummary(repo: parts[0] + "/" + parts[1], number: num,
                         title: "", author: "", additions: nil, deletions: nil, ci: "",
                         source: src.flatMap(PRSource.init(rawValue:)))
    }
}
