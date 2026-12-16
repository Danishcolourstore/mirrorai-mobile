import Foundation
import CryptoKit

struct MirrorConfig: Codable { var supabaseURL: URL; var anonKey: String }
struct AuthSession: Codable { var accessToken: String; var refreshToken: String; var expiresAt: Date; var userId: String }
struct Wedding: Identifiable, Decodable { let id: String; let couple_names: String?; let date_start: String?; let studio_id: String }
struct SignedUpload: Decodable { let signedUrl: String; let publicUrl: String?; let storageKey: String? }

enum MirrorError: LocalizedError {
    case http(Int, String), storageFull, subscription
    var errorDescription: String? {
        switch self {
        case .http(let s, let m): return "The server said \(s): \(m)"
        case .storageFull: return "Your MirrorAI storage is full"
        case .subscription: return "Your subscription needs attention on the website"
        }
    }
}

/// Mirrors core/api/MirrorApi.kt. Every call goes to the existing Supabase project;
/// nothing new is deployed for mobile.
final class MirrorAPI {
    let config: MirrorConfig
    var session: AuthSession?
    private let http = URLSession(configuration: .default)

    init(config: MirrorConfig, session: AuthSession?) { self.config = config; self.session = session }

    private func url(_ path: String) -> URL { config.supabaseURL.appendingPathComponent(path) }

    private func request(_ path: String, method: String = "GET", json: Any? = nil, query: [URLQueryItem] = [], auth: Bool = true, prefer: String? = nil) async throws -> Data {
        if auth { try await refreshIfNeeded() }
        var comps = URLComponents(url: url(path), resolvingAgainstBaseURL: false)!
        if !query.isEmpty { comps.queryItems = query }
        var req = URLRequest(url: comps.url!)
        req.httpMethod = method
        req.setValue(config.anonKey, forHTTPHeaderField: "apikey")
        req.setValue("Bearer \(auth ? (session?.accessToken ?? config.anonKey) : config.anonKey)", forHTTPHeaderField: "Authorization")
        if let prefer { req.setValue(prefer, forHTTPHeaderField: "Prefer") }
        if let json {
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = try JSONSerialization.data(withJSONObject: json)
        }
        let (data, resp) = try await http.data(for: req)
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            let body = String(data: data, encoding: .utf8) ?? ""
            if status == 403 && body.contains("STORAGE_LIMIT_REACHED") { throw MirrorError.storageFull }
            if status == 403 && body.contains("SUBSCRIPTION_RESTRICTED") { throw MirrorError.subscription }
            throw MirrorError.http(status, String(body.prefix(300)))
        }
        return data
    }

    func signIn(email: String, password: String) async throws -> AuthSession {
        let data = try await request("auth/v1/token", method: "POST", json: ["email": email, "password": password],
                                     query: [URLQueryItem(name: "grant_type", value: "password")], auth: false)
        let s = try Self.parseSession(data); session = s; return s
    }

    private func refreshIfNeeded() async throws {
        guard let s = session, s.expiresAt.timeIntervalSinceNow < 60 else { return }
        let data = try await request("auth/v1/token", method: "POST", json: ["refresh_token": s.refreshToken],
                                     query: [URLQueryItem(name: "grant_type", value: "refresh_token")], auth: false)
        session = try Self.parseSession(data)
    }

    private static func parseSession(_ data: Data) throws -> AuthSession {
        let o = try JSONSerialization.jsonObject(with: data) as? [String: Any] ?? [:]
        let user = o["user"] as? [String: Any]
        return AuthSession(accessToken: o["access_token"] as? String ?? "",
                           refreshToken: o["refresh_token"] as? String ?? "",
                           expiresAt: Date().addingTimeInterval(o["expires_in"] as? Double ?? 3600),
                           userId: user?["id"] as? String ?? "")
    }

    func ownStudioId() async throws -> String? {
        let data = try await request("rest/v1/studios", query: [
            URLQueryItem(name: "select", value: "id"),
            URLQueryItem(name: "owner_id", value: "eq.\(session?.userId ?? "")"),
            URLQueryItem(name: "limit", value: "1")])
        return (try JSONSerialization.jsonObject(with: data) as? [[String: Any]])?.first?["id"] as? String
    }

    func weddings(studioId: String) async throws -> [Wedding] {
        let data = try await request("rest/v1/events", query: [
            URLQueryItem(name: "select", value: "id,couple_names,date_start,studio_id"),
            URLQueryItem(name: "studio_id", value: "eq.\(studioId)"),
            URLQueryItem(name: "order", value: "date_start.desc"),
            URLQueryItem(name: "limit", value: "50")])
        return try JSONDecoder().decode([Wedding].self, from: data)
    }

    // Upload pipeline, same order as the web app's uploadManager.
    static func storageKey(studioId: String, eventId: String, file: URL) throws -> String {
        let digest = SHA256.hash(data: try Data(contentsOf: file, options: .mappedIfSafe))
        return "\(studioId)/\(eventId)/\(digest.map { String(format: "%02x", $0) }.joined()).jpg"
    }

    func getUploadURL(storageKey: String, size: Int) async throws -> SignedUpload {
        let data = try await request("functions/v1/get-upload-url", method: "POST",
                                     json: ["filePath": storageKey, "contentType": "image/jpeg", "fileSize": size])
        return try JSONDecoder().decode(SignedUpload.self, from: data)
    }

    func verify(storageKey: String, size: Int) async throws {
        _ = try await request("functions/v1/verify-r2-upload", method: "POST", json: ["storageKey": storageKey, "expectedSize": size])
    }

    func reserveSortOrder(eventId: String, chapterId: String?) async throws -> Int {
        let data = try await request("rest/v1/rpc/reserve_photo_sort_orders", method: "POST",
                                     json: ["p_event_id": eventId, "p_chapter_id": chapterId as Any, "p_count": 1])
        let v = try JSONSerialization.jsonObject(with: data, options: .fragmentsAllowed)
        if let n = v as? Int { return n }
        if let a = v as? [[String: Any]], let n = a.first?.values.first as? Int { return n }
        return 0
    }

    /// Returns false when the row already exists (same content key), which counts as saved.
    func insertPhoto(_ row: [String: Any]) async throws -> Bool {
        do { _ = try await request("rest/v1/photos", method: "POST", json: row, prefer: "return=minimal"); return true }
        catch MirrorError.http(409, _) { return false }
    }

    func wakeDisplayRepair(eventId: String) async {
        _ = try? await request("rest/v1/rpc/repair_missing_display_derivatives", method: "POST", json: ["p_event_id": eventId])
    }
}
