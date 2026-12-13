import Foundation
import Security

struct Chat: Identifiable, Decodable {
    let uuid: String
    let name: String?
    let updatedAt: String?
    var id: String { uuid }
    var title: String { (name?.isEmpty == false) ? name! : "Untitled chat" }
    enum CodingKeys: String, CodingKey { case uuid, name, updatedAt = "updated_at" }
}

enum Keychain {
    private static let service = "org.sivananda.claudeshare"
    static func get() -> String? {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                kSecAttrService as String: service,
                                kSecReturnData as String: true]
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess,
              let d = out as? Data else { return nil }
        return String(data: d, encoding: .utf8)
    }
    static func set(_ value: String) {
        let base: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                   kSecAttrService as String: service]
        SecItemDelete(base as CFDictionary)
        var add = base
        add[kSecValueData as String] = Data(value.utf8)
        SecItemAdd(add as CFDictionary, nil)
    }
}

/// Reads your recent chats from claude.ai using your own session cookie.
/// This is an unofficial endpoint and may change or be blocked without notice.
final class ChatStore {
    static let shared = ChatStore()
    private var cache: [Chat] = []
    private var fetchedAt = Date.distantPast

    func recent(limit: Int = 15) async -> [Chat] {
        if Date().timeIntervalSince(fetchedAt) < 60, !cache.isEmpty { return cache }
        guard let key = Keychain.get(), !key.isEmpty else { return [] }
        do {
            let orgs: [[String: Any]] = try await get("https://claude.ai/api/organizations", key: key)
            guard let org = orgs.first?["uuid"] as? String else { return cache }
            let data = try await raw("https://claude.ai/api/organizations/\(org)/chat_conversations?limit=\(limit)", key: key)
            var chats = try JSONDecoder().decode([Chat].self, from: data)
            chats.sort { ($0.updatedAt ?? "") > ($1.updatedAt ?? "") }
            cache = Array(chats.prefix(limit))
            fetchedAt = Date()
        } catch { /* keep stale cache */ }
        return cache
    }

    private func get<T>(_ url: String, key: String) async throws -> T {
        let data = try await raw(url, key: key)
        return try JSONSerialization.jsonObject(with: data) as! T
    }

    private func raw(_ url: String, key: String) async throws -> Data {
        var req = URLRequest(url: URL(string: url)!)
        req.setValue("sessionKey=\(key)", forHTTPHeaderField: "Cookie")
        req.setValue("Mozilla/5.0 (Macintosh) AppleWebKit/605.1.15 Safari/605.1.15", forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await URLSession.shared.data(for: req)
        guard (resp as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        return data
    }
}
