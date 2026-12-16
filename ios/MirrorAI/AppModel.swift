import Foundation
import SwiftUI
import UIKit

struct Frame: Identifiable, Codable {
    enum State: String, Codable { case review, waiting, sending, inGallery, removed, needsYou }
    let id: String
    let localPath: String
    let originalName: String
    var state: State
    var note: String?
}

/// Review queue + uploader. The journal is a JSON file so nothing is lost if the
/// app is closed; on next launch "sending" frames go back to "waiting".
@MainActor
final class AppModel: ObservableObject {
    @AppStorage("supabaseURL") var supabaseURL = ""
    @AppStorage("anonKey") var anonKey = ""
    @AppStorage("reviewFirst") var reviewFirst = true
    @AppStorage("studioId") var studioId = ""
    @AppStorage("weddingId") var weddingId = ""
    @AppStorage("weddingName") var weddingName = ""

    @Published var frames: [Frame] = []
    @Published var weddings: [Wedding] = []
    @Published var notice: String?
    @Published var signedIn = false

    private(set) var api: MirrorAPI?
    let importer: CameraImporter
    private let journal: URL
    private var draining = false

    init() {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        journal = docs.appendingPathComponent("frames.json")
        importer = CameraImporter(inbox: docs.appendingPathComponent("camera-inbox"))
        if let d = try? Data(contentsOf: journal), let saved = try? JSONDecoder().decode([Frame].self, from: d) {
            frames = saved.map { var f = $0; if f.state == .sending { f.state = .waiting }; return f }
        }
        importer.onImported = { [weak self] url, name in self?.add(url, name: name) }
    }

    private func save() { try? JSONEncoder().encode(frames).write(to: journal, options: .atomic) }

    func signIn(email: String, password: String) async {
        guard let url = URL(string: supabaseURL), !anonKey.isEmpty else { notice = "Add the MirrorAI server in Settings first"; return }
        let api = MirrorAPI(config: MirrorConfig(supabaseURL: url, anonKey: anonKey), session: nil)
        do {
            _ = try await api.signIn(email: email, password: password)
            guard let studio = try await api.ownStudioId() else { notice = "This account has no studio yet"; return }
            self.api = api; studioId = studio; signedIn = true
            weddings = try await api.weddings(studioId: studio)
        } catch { notice = "That email and password didn’t work" }
    }

    func add(_ url: URL, name: String) {
        frames.insert(Frame(id: UUID().uuidString, localPath: url.path, originalName: name,
                            state: reviewFirst ? .review : .waiting), at: 0)
        save(); Task { await drain() }
    }

    func set(_ ids: Set<String>, to state: Frame.State) {
        for i in frames.indices where ids.contains(frames[i].id) { frames[i].state = state }
        save(); Task { await drain() }
    }

    /// Sends waiting frames one at a time. Asks iOS for extra time so a send that
    /// started before the screen locked can finish.
    func drain() async {
        guard !draining, let api, !weddingId.isEmpty else { return }
        draining = true
        let bg = UIApplication.shared.beginBackgroundTask(withName: "mirror-upload")
        defer { draining = false; UIApplication.shared.endBackgroundTask(bg) }
        var sent = 0
        while let i = frames.firstIndex(where: { $0.state == .waiting }) {
            frames[i].state = .sending
            let f = frames[i]
            do {
                try await upload(f, api: api)
                update(f.id) { $0.state = .inGallery; $0.note = nil }
                sent += 1
            } catch MirrorError.storageFull {
                update(f.id) { $0.state = .needsYou; $0.note = "Your MirrorAI storage is full" }; break
            } catch MirrorError.subscription {
                update(f.id) { $0.state = .needsYou; $0.note = "Your subscription needs attention" }; break
            } catch {
                update(f.id) { $0.state = .waiting; $0.note = "Waiting for internet" }; break
            }
        }
        if sent > 0 { await api.wakeDisplayRepair(eventId: weddingId) }
    }

    private func update(_ id: String, _ change: (inout Frame) -> Void) {
        if let i = frames.firstIndex(where: { $0.id == id }) { change(&frames[i]); save() }
    }

    private func upload(_ f: Frame, api: MirrorAPI) async throws {
        let file = URL(fileURLWithPath: f.localPath)
        let size = (try FileManager.default.attributesOfItem(atPath: f.localPath)[.size] as? Int) ?? 0
        let key = try MirrorAPI.storageKey(studioId: studioId, eventId: weddingId, file: file)
        let signed = try await api.getUploadURL(storageKey: key, size: size)
        var put = URLRequest(url: URL(string: signed.signedUrl)!)
        put.httpMethod = "PUT"
        put.setValue("image/jpeg", forHTTPHeaderField: "Content-Type")
        let (_, resp) = try await URLSession.shared.upload(for: put, fromFile: file)
        guard (resp as? HTTPURLResponse).map({ (200..<300).contains($0.statusCode) }) == true else { throw MirrorError.http(0, "upload") }
        try await api.verify(storageKey: signed.storageKey ?? key, size: size)
        let order = try await api.reserveSortOrder(eventId: weddingId, chapterId: nil)
        let dims = UIImage(contentsOfFile: f.localPath)?.size ?? .zero
        _ = try await api.insertPhoto([
            "event_id": weddingId, "storage_key": signed.storageKey ?? key, "url": signed.publicUrl ?? "",
            "size": size, "width": Int(dims.width), "height": Int(dims.height),
            "sort_order": order, "derivative_status": "pending", "display_filename": f.originalName,
        ])
    }
}
