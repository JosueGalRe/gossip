import AppKit
import ServiceManagement

final class AppDelegate: NSObject, NSApplicationDelegate {
    weak var workspace: MandoWorkspace?
    private var openedURL = false
    /// Set by `ConnectApp` once its dependencies (in particular `DNDSyncManager`) exist,
    /// since app delegate creation (`@NSApplicationDelegateAdaptor`) and
    /// `ConnectApp.init()` are two separate initialization paths.
    var onOpenURLs: (([URL]) -> Void)?

    /// Held for the life of the app: a menu-bar app with no visible window is otherwise App Napped and its timers and
    /// network reads throttled, and automatic/sudden termination is allowed.
    private var activity: NSObjectProtocol?

    func applicationDidFinishLaunching(_ notification: Notification) {
        activity = ProcessInfo.processInfo.beginActivity(options: [.userInitiatedAllowingIdleSystemSleep, .automaticTerminationDisabled, .suddenTerminationDisabled],
                                                         reason: "Keeping paired devices connected")
        registerAsLoginItem()
        let login = NSAppleEventManager.shared().currentAppleEvent?
            .paramDescriptor(forKeyword: AEKeyword(keyAELaunchedAsLogInItem)) != nil
        guard !ProductionBlobStore.isRunningUnderTest, !login, !openedURL else { return }
        workspace?.show()
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        workspace?.show()
        return false
    }

    /// Opens at login, so paired devices (and the Droppy droplet) are connected without launching Mando by hand. Only the
    /// copy in /Applications registers, so a build run from Xcode's products folder never claims the login item.
    private func registerAsLoginItem() {
        guard Bundle.main.bundleURL.path.hasPrefix("/Applications/"), SMAppService.mainApp.status != .enabled else { return }
        do {
            try SMAppService.mainApp.register()
        } catch {
            gossipError("Gossip: could not register as a login item: \(error)")
        }
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        false
    }

    /// Handles `mando://...` URLs and existing `connect://...` Shortcuts. Mando is a menu-bar app
    /// with no `WindowGroup` scene, so there's no SwiftUI `onOpenURL` to receive these
    /// directly — this app-delegate hook is the standard AppKit equivalent.
    func application(_ application: NSApplication, open urls: [URL]) {
        openedURL = true
        onOpenURLs?(urls)
    }
}
