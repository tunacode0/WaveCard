import AppKit
import Combine
import CryptoKit
import Foundation
import Network
import Security

// Spotify Web API bağlantısı: Authorization Code + PKCE (gizli anahtar gerekmez).
// Tarayıcıdaki onaydan sonra Spotify, yalnızca 127.0.0.1'de dinleyen küçük bir yerel adrese döner.
// Erişim/yenileme anahtarları macOS Anahtar Zinciri'nde saklanır.

enum SpotifyConfig {
    static let redirectPort: UInt16 = 43821
    static var redirectURI: String { "http://127.0.0.1:\(redirectPort)/callback" }
    static let scopes = [
        "user-read-playback-state",
        "user-read-currently-playing",
        "playlist-read-private",
        "playlist-read-collaborative",
        "user-library-read",
        // Listeden şarkı seçince Web API ile çal: Spotify penceresi öne gelmez
        "user-modify-playback-state",
    ]
    static let dashboardURL = URL(string: "https://developer.spotify.com/dashboard")!
}

enum SpotifyError: LocalizedError {
    case notConfigured
    case notConnected
    case auth(String)
    case http(Int, String)

    var errorDescription: String? {
        switch self {
        case .notConfigured: return L("No Spotify Client ID entered.", "Spotify Client ID girilmemiş.")
        case .notConnected: return L("Not connected to Spotify.", "Spotify bağlantısı yok.")
        case .auth(let m): return m
        case .http(let code, let m): return m.isEmpty ? L("Spotify returned an error (\(code)).", "Spotify hata döndürdü (\(code)).") : m
        }
    }
}

// MARK: - Anahtar Zinciri

enum Keychain {
    static let service = "com.local.wavecard.spotify"

    static func set(_ data: Data, account: String) {
        delete(account)
        let query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: account,
            kSecValueData: data,
            kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlock,
        ]
        SecItemAdd(query as CFDictionary, nil)
    }

    static func get(_ account: String) -> Data? {
        let query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: account,
            kSecReturnData: true,
            kSecMatchLimit: kSecMatchLimitOne,
        ]
        var out: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &out) == errSecSuccess else { return nil }
        return out as? Data
    }

    static func delete(_ account: String) {
        let query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: account,
        ]
        SecItemDelete(query as CFDictionary)
    }
}

struct SpotifyTokens: Codable {
    var access: String
    var refresh: String
    var expiresAt: Date
    /// Verilen izinler (eski kayıtlarda yok → nil)
    var scope: String?
}

// MARK: - Bağlantı

final class SpotifyAuth: ObservableObject {
    enum Status: Equatable {
        case notConfigured
        case disconnected
        case connecting
        case connected(String)   // kullanıcı adı
        case failed(String)
    }

    @Published private(set) var status: Status = .disconnected
    @Published var clientID: String {
        didSet {
            let trimmed = clientID.trimmingCharacters(in: .whitespacesAndNewlines)
            UserDefaults.standard.set(trimmed, forKey: "spotifyClientID")
            if trimmed != oldValue.trimmingCharacters(in: .whitespacesAndNewlines) {
                // Farklı uygulamanın anahtarları geçersizdir
                clearTokens()
                updateStatus()
            }
        }
    }

    private var tokens: SpotifyTokens?
    private var listener: NWListener?
    private var verifier = ""
    private var state = ""
    private var timeoutWork: DispatchWorkItem?
    private let tokenLock = NSLock()

    var isConnected: Bool { if case .connected = status { return true } else { return false } }
    /// Çalmayı Web API ile başlatma izni var mı (yoksa bir kez yeniden bağlanmak gerekir)
    var canControlPlayback: Bool {
        currentTokens()?.scope?.split(separator: " ").contains("user-modify-playback-state") ?? false
    }
    private var trimmedClientID: String { clientID.trimmingCharacters(in: .whitespacesAndNewlines) }

    init() {
        clientID = UserDefaults.standard.string(forKey: "spotifyClientID") ?? ""
        if let data = Keychain.get("tokens"), let t = try? JSONDecoder().decode(SpotifyTokens.self, from: data) {
            tokens = t
        }
        updateStatus()
        if tokens != nil { fetchProfile() }
    }

    private func updateStatus() {
        if trimmedClientID.isEmpty {
            status = .notConfigured
        } else if tokens == nil {
            if status != .connecting { status = .disconnected }
        } else if case .connected = status {
            // aynı kal
        } else {
            status = .connected("")
        }
    }

    // MARK: Bağlan / kes

    func connect() {
        guard !trimmedClientID.isEmpty else { status = .notConfigured; return }
        stopListener()
        verifier = Self.randomURLSafe(48)
        state = Self.randomURLSafe(16)
        let challenge = Self.base64URL(Data(SHA256.hash(data: Data(verifier.utf8))))

        do {
            try startListener()
        } catch {
            status = .failed(L("Couldn’t open local port \(SpotifyConfig.redirectPort).", "Yerel bağlantı noktası (\(SpotifyConfig.redirectPort)) açılamadı."))
            return
        }

        var comps = URLComponents(string: "https://accounts.spotify.com/authorize")!
        comps.queryItems = [
            URLQueryItem(name: "client_id", value: trimmedClientID),
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "redirect_uri", value: SpotifyConfig.redirectURI),
            URLQueryItem(name: "code_challenge_method", value: "S256"),
            URLQueryItem(name: "code_challenge", value: challenge),
            URLQueryItem(name: "scope", value: SpotifyConfig.scopes.joined(separator: " ")),
            URLQueryItem(name: "state", value: state),
        ]
        guard let url = comps.url else { return }
        status = .connecting
        NSWorkspace.shared.open(url)

        // 3 dakika içinde onay gelmezse vazgeç
        let work = DispatchWorkItem { [weak self] in
            guard let self, self.status == .connecting else { return }
            self.stopListener()
            self.status = .failed(L("Approval timed out. Try again.", "Onay zaman aşımına uğradı. Tekrar dene."))
        }
        timeoutWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 180, execute: work)
    }

    func disconnect() {
        stopListener()
        clearTokens()
        updateStatus()
        if !trimmedClientID.isEmpty { status = .disconnected }
    }

    /// Kilitli okuma (async bağlamdan doğrudan kilit çağrılmaz)
    private func currentTokens() -> SpotifyTokens? {
        tokenLock.lock()
        defer { tokenLock.unlock() }
        return tokens
    }

    private func clearTokens() {
        tokenLock.lock()
        tokens = nil
        tokenLock.unlock()
        Keychain.delete("tokens")
    }

    private func store(_ t: SpotifyTokens) {
        tokenLock.lock()
        tokens = t
        tokenLock.unlock()
        if let data = try? JSONEncoder().encode(t) { Keychain.set(data, account: "tokens") }
    }

    // MARK: Erişim anahtarı (gerekirse yenilenir)

    func accessToken(forceRefresh: Bool = false) async throws -> String {
        guard let current = currentTokens() else { throw SpotifyError.notConnected }
        if !forceRefresh, current.expiresAt > Date().addingTimeInterval(60) { return current.access }

        do {
            let json = try await postToken([
                "grant_type": "refresh_token",
                "refresh_token": current.refresh,
                "client_id": trimmedClientID,
            ])
            var t = try Self.tokens(from: json, previousRefresh: current.refresh)
            if t.scope == nil { t.scope = current.scope }
            store(t)
            return t.access
        } catch SpotifyError.auth(let message) {
            // Yenileme reddedildi → yeniden bağlanmak gerekir
            await MainActor.run {
                self.clearTokens()
                self.status = .failed(L("Spotify session expired. Please reconnect. (\(message))", "Spotify oturumu sona erdi. Yeniden bağlan. (\(message))"))
            }
            throw SpotifyError.notConnected
        }
    }

    // MARK: Yerel dönüş adresi (yalnızca 127.0.0.1)

    private func startListener() throws {
        let params = NWParameters.tcp
        params.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback),
                                                 port: NWEndpoint.Port(rawValue: SpotifyConfig.redirectPort)!)
        params.allowLocalEndpointReuse = true
        let l = try NWListener(using: params)
        l.newConnectionHandler = { [weak self] conn in
            conn.start(queue: .main)
            conn.receive(minimumIncompleteLength: 1, maximumLength: 16_384) { data, _, _, _ in
                self?.handle(request: data ?? Data(), on: conn)
            }
        }
        l.start(queue: .main)
        listener = l
    }

    private func stopListener() {
        listener?.cancel()
        listener = nil
        timeoutWork?.cancel()
        timeoutWork = nil
    }

    private func handle(request: Data, on conn: NWConnection) {
        let text = String(decoding: request, as: UTF8.self)
        let firstLine = text.split(separator: "\r\n").first.map(String.init) ?? ""
        let parts = firstLine.split(separator: " ")
        guard parts.count >= 2, parts[1].hasPrefix("/callback"),
              let comps = URLComponents(string: "http://127.0.0.1" + parts[1]) else {
            respond(conn, ok: false, message: L("Invalid request.", "Geçersiz istek."))
            return
        }
        let items = Dictionary(uniqueKeysWithValues: (comps.queryItems ?? []).map { ($0.name, $0.value ?? "") })
        if let err = items["error"] {
            respond(conn, ok: false, message: err == "access_denied" ? L("Permission denied.", "İzin verilmedi.") : L("Spotify returned an error: \(err)", "Spotify hata döndürdü: \(err)"))
            stopListener()
            status = .failed(err == "access_denied" ? L("Spotify access was denied.", "Spotify izni verilmedi.") : L("Spotify returned an error: \(err)", "Spotify hata döndürdü: \(err)"))
            return
        }
        guard items["state"] == state, let code = items["code"], !code.isEmpty else {
            respond(conn, ok: false, message: L("Security check failed.", "Güvenlik doğrulaması başarısız."))
            return
        }
        respond(conn, ok: true, message: L("WaveCard is connected to Spotify. You can close this tab.", "WaveCard Spotify'a bağlandı. Bu sekmeyi kapatabilirsin."))
        stopListener()

        let verifier = self.verifier
        let clientID = trimmedClientID
        Task {
            do {
                let json = try await self.postToken([
                    "grant_type": "authorization_code",
                    "code": code,
                    "redirect_uri": SpotifyConfig.redirectURI,
                    "client_id": clientID,
                    "code_verifier": verifier,
                ])
                let t = try Self.tokens(from: json, previousRefresh: nil)
                self.store(t)
                await MainActor.run { self.status = .connected("") }
                self.fetchProfile()
            } catch {
                await MainActor.run { self.status = .failed(error.localizedDescription) }
            }
        }
    }

    private func respond(_ conn: NWConnection, ok: Bool, message: String) {
        let html = """
        <!doctype html><html lang="\(Lang.current.rawValue)"><head><meta charset="utf-8"><title>WaveCard</title>
        <style>
        html,body{height:100%;margin:0}
        body{display:flex;align-items:center;justify-content:center;background:#0b0b0f;color:#f5f5f7;
        font:15px -apple-system,BlinkMacSystemFont,"SF Pro Text",sans-serif}
        .c{text-align:center;max-width:420px;padding:32px}
        .i{width:56px;height:56px;border-radius:50%;margin:0 auto 18px;display:flex;align-items:center;justify-content:center;
        background:\(ok ? "#1db95433" : "#ff453a33");color:\(ok ? "#1ed760" : "#ff6961");font-size:28px}
        h1{font-size:20px;font-weight:600;margin:0 0 8px}p{color:#a1a1a6;margin:0;line-height:1.45}
        </style></head><body><div class="c"><div class="i">\(ok ? "✓" : "!")</div>
        <h1>\(ok ? L("Connected", "Bağlandı") : L("Couldn’t connect", "Bağlanamadı"))</h1><p>\(message)</p></div></body></html>
        """
        let body = Data(html.utf8)
        var head = "HTTP/1.1 \(ok ? "200 OK" : "400 Bad Request")\r\n"
        head += "Content-Type: text/html; charset=utf-8\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n"
        conn.send(content: Data(head.utf8) + body, completion: .contentProcessed { _ in conn.cancel() })
    }

    // MARK: Ağ

    private func postToken(_ form: [String: String]) async throws -> [String: Any] {
        var req = URLRequest(url: URL(string: "https://accounts.spotify.com/api/token")!)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        req.httpBody = form.map { "\($0.key)=\(Self.formEncode($0.value))" }.joined(separator: "&").data(using: .utf8)
        let (data, resp) = try await URLSession.shared.data(for: req)
        let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
        guard (resp as? HTTPURLResponse)?.statusCode == 200 else {
            let message = json["error_description"] as? String ?? json["error"] as? String ?? L("Couldn’t get an access token.", "Anahtar alınamadı.")
            throw SpotifyError.auth(message)
        }
        return json
    }

    private func fetchProfile() {
        Task {
            guard let token = try? await accessToken() else { return }
            var req = URLRequest(url: URL(string: "https://api.spotify.com/v1/me")!)
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            guard let (data, _) = try? await URLSession.shared.data(for: req),
                  let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return }
            let name = json["display_name"] as? String ?? json["id"] as? String ?? ""
            await MainActor.run {
                if case .connected = self.status { self.status = .connected(name) }
            }
        }
    }

    private static func tokens(from json: [String: Any], previousRefresh: String?) throws -> SpotifyTokens {
        guard let access = json["access_token"] as? String else { throw SpotifyError.auth(L("Couldn’t get an access token.", "Anahtar alınamadı.")) }
        let refresh = json["refresh_token"] as? String ?? previousRefresh ?? ""
        let expires = json["expires_in"] as? Double ?? Double(json["expires_in"] as? Int ?? 3600)
        return SpotifyTokens(access: access, refresh: refresh, expiresAt: Date().addingTimeInterval(expires),
                             scope: json["scope"] as? String)
    }

    // MARK: Yardımcılar

    private static func randomURLSafe(_ bytes: Int) -> String {
        var buf = [UInt8](repeating: 0, count: bytes)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes, &buf)
        return base64URL(Data(buf))
    }

    private static func base64URL(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private static func formEncode(_ s: String) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        return s.addingPercentEncoding(withAllowedCharacters: allowed) ?? s
    }
}
