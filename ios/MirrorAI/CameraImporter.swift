import Foundation
import ImageCaptureCore

/// Imports JPEGs from a camera plugged into the iPhone/iPad USB-C port (PTP),
/// using Apple's ImageCaptureCore. iOS gives apps no way to run an always-on FTP
/// server in the background, so on iPhone the cable is the dependable path.
@MainActor
final class CameraImporter: NSObject, ObservableObject {
    @Published var cameraName: String?
    @Published var statusLine = "Plug your camera into this iPhone with a USB-C cable"
    @Published var importedCount = 0

    private let browser = ICDeviceBrowser()
    private var camera: ICCameraDevice?
    private var seen = Set<String>()
    private let inbox: URL
    var onImported: ((URL, String) -> Void)?

    init(inbox: URL) {
        self.inbox = inbox
        super.init()
        try? FileManager.default.createDirectory(at: inbox, withIntermediateDirectories: true)
        browser.delegate = self
        browser.browsedDeviceTypeMask = ICDeviceTypeMask(rawValue:
            ICDeviceTypeMask.camera.rawValue | ICDeviceLocationTypeMask.local.rawValue)!
    }

    func start() {
        // iOS asks the person once before an app may read a connected camera.
        browser.requestContentsAuthorization { [weak self] status in
            Task { @MainActor in
                guard let self else { return }
                if status == .authorized { self.browser.start() }
                else { self.statusLine = "Allow camera access for MirrorAI in iPhone Settings" }
            }
        }
    }

    func stop() { browser.stop(); camera?.requestCloseSession() }

    fileprivate func consider(_ item: ICCameraItem) {
        guard let file = item as? ICCameraFile, let name = file.name else { return }
        let ext = (name as NSString).pathExtension.lowercased()
        guard ext == "jpg" || ext == "jpeg" else { return }   // RAW stays on the card
        let key = "\(name)-\(file.fileSize)-\(file.creationDate?.timeIntervalSince1970 ?? 0)"
        guard !seen.contains(key) else { return }
        seen.insert(key)
        let options: [ICDownloadOption: Any] = [
            .downloadsDirectoryURL: inbox,
            .saveAsFilename: "\(UUID().uuidString)-\(name)",
            .overwrite: false,
        ]
        file.requestDownloadFile(options: options) { [weak self] savedName, error in
            Task { @MainActor in
                guard let self, error == nil, let savedName else { return }
                self.importedCount += 1
                self.onImported?(self.inbox.appendingPathComponent(savedName), name)
            }
        }
    }
}

extension CameraImporter: ICDeviceBrowserDelegate {
    nonisolated func deviceBrowser(_ browser: ICDeviceBrowser, didAdd device: ICDevice, moreComing: Bool) {
        Task { @MainActor in
            guard let cam = device as? ICCameraDevice else { return }
            self.camera = cam
            cam.delegate = self
            self.cameraName = cam.name
            self.statusLine = "Connecting to \(cam.name ?? "camera")"
            cam.requestOpenSession()
        }
    }
    nonisolated func deviceBrowser(_ browser: ICDeviceBrowser, didRemove device: ICDevice, moreGoing: Bool) {
        Task { @MainActor in
            self.cameraName = nil; self.camera = nil
            self.statusLine = "Camera unplugged. Frames already imported are safe."
        }
    }
}

extension CameraImporter: ICCameraDeviceDelegate {
    nonisolated func device(_ device: ICDevice, didOpenSessionWithError error: Error?) {
        Task { @MainActor in self.statusLine = error == nil ? "Camera connected. New JPEGs import as you shoot." : "The camera didn’t open. Unplug it and plug it in again." }
    }
    nonisolated func cameraDevice(_ camera: ICCameraDevice, didAdd items: [ICCameraItem]) {
        Task { @MainActor in items.forEach(self.consider) }
    }
    nonisolated func deviceDidBecomeReady(withCompleteContentCatalog device: ICCameraDevice) {
        // Existing card contents are listed but not imported: only frames shot from now on.
        Task { @MainActor in
            for item in device.mediaFiles ?? [] {
                if let f = item as? ICCameraFile, let n = f.name { self.seen.insert("\(n)-\(f.fileSize)-\(f.creationDate?.timeIntervalSince1970 ?? 0)") }
            }
        }
    }
    nonisolated func device(_ device: ICDevice, didCloseSessionWithError error: Error?) {}
    nonisolated func didRemove(_ device: ICDevice) {}
    nonisolated func cameraDevice(_ camera: ICCameraDevice, didRemove items: [ICCameraItem]) {}
    nonisolated func cameraDevice(_ camera: ICCameraDevice, didReceiveThumbnail thumbnail: CGImage?, for item: ICCameraItem, error: Error?) {}
    nonisolated func cameraDevice(_ camera: ICCameraDevice, didReceiveMetadata metadata: [AnyHashable: Any]?, for item: ICCameraItem, error: Error?) {}
    nonisolated func cameraDevice(_ camera: ICCameraDevice, didRenameItems items: [ICCameraItem]) {}
    nonisolated func cameraDeviceDidChangeCapability(_ camera: ICCameraDevice) {}
    nonisolated func cameraDevice(_ camera: ICCameraDevice, didReceivePTPEvent eventData: Data) {}
    nonisolated func cameraDeviceDidRemoveAccessRestriction(_ device: ICDevice) {}
    nonisolated func cameraDeviceDidEnableAccessRestriction(_ device: ICDevice) {}
}
