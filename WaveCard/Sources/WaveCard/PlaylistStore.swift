import os
import AppKit
import Combine
import Foundation

// MARK: - Model

struct SpotifyTrack: Identifiable, Equatable {
    let id: String          // satır kimliği (aynı şarkı listede iki kez olabilir)
    let uri: String
    let title: String
    let artists: String
    let durationMs: Int
    let imageURL: URL?
}

struct PlaylistContent: Equatable {
    var kindLabel: String       // L("Playlist", "Çalma listesi"), L("Album", "Albüm"), L("Liked Songs", "Beğenilen Şarkılar"), L("Up Next", "Sıradakiler")
    var title: String
    var subtitle: String
    var imageURL: URL?
    var contextURI: String?     // tıklanan şarkı bu bağlamda çalınır; "Spotify'da aç" bunu açar
    var rows: [SpotifyTrack]
    var nextURL: String?        // sayfalama
    var note: String?           // örn. liste içeriği paylaşılmıyorsa açıklama
}

// MARK: - Web API

/// Şubat 2026 geliştirici modu kurallarına göre:
/// • Bağlam: GET /me/player  • Liste: GET /playlists/{id} (+ /items)  • Albüm: GET /albums/{id}
/// • Beğenilenler: GET /me/tracks  • Sıradakiler: GET /me/player/queue
/// Yanıtlar hoşgörülü okunur (yeni "item" ve eski "track" alanlarının ikisi de tanınır).
/// Tanılama kaydı: `log show --predicate 'subsystem == "com.local.wavecard"'`
let spotifyLog = Logger(subsystem: "com.local.wavecard", category: "spotify")

final class SpotifyAPI {
    private let auth: SpotifyAuth
    init(auth: SpotifyAuth) { self.auth = auth }

    func get(_ pathOrURL: String) async throws -> [String: Any]? {
        guard let url = URL(string: pathOrURL.hasPrefix("http") ? pathOrURL : "https://api.spotify.com/v1" + pathOrURL) else {
            throw SpotifyError.http(0, L("Invalid address.", "Geçersiz adres."))
        }
        for attempt in 0..<2 {
            let token = try await auth.accessToken(forceRefresh: attempt == 1)
            var req = URLRequest(url: url)
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            let (data, resp) = try await URLSession.shared.data(for: req)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            if code == 204 || data.isEmpty { return nil }
            if code == 401 && attempt == 0 { continue }
            let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
            guard (200..<300).contains(code) else {
                let message = ((json?["error"] as? [String: Any])?["message"] as? String) ?? ""
                switch code {
                case 429: throw SpotifyError.http(429, L("Spotify’s rate limit was reached. Try again in a moment.", "Spotify istek sınırına ulaşıldı. Biraz sonra tekrar dene."))
                case 403: throw SpotifyError.http(403, message.isEmpty ? L("Spotify doesn’t allow access to this content.", "Spotify bu içeriğe erişime izin vermiyor.") : message)
                default: throw SpotifyError.http(code, message)
                }
            }
            return json ?? [:]
        }
        throw SpotifyError.notConnected
    }

    /// Şarkıyı Web API ile çal (Spotify penceresine dokunmaz). Bağlam: liste/albüm URI'si ya da şarkı listesi.
    func play(contextURI: String?, uris: [String]?, offsetURI: String) async throws {
        guard let url = URL(string: "https://api.spotify.com/v1/me/player/play") else { return }
        var body: [String: Any] = ["offset": ["uri": offsetURI]]
        if let contextURI { body["context_uri"] = contextURI } else { body["uris"] = uris ?? [offsetURI] }
        let payload = try JSONSerialization.data(withJSONObject: body)
        for attempt in 0..<2 {
            let token = try await auth.accessToken(forceRefresh: attempt == 1)
            var req = URLRequest(url: url)
            req.httpMethod = "PUT"
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = payload
            let (data, resp) = try await URLSession.shared.data(for: req)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            if (200..<300).contains(code) { return }
            if code == 401 && attempt == 0 { continue }
            let message = (((try? JSONSerialization.jsonObject(with: data)) as? [String: Any])?["error"] as? [String: Any])?["message"] as? String ?? ""
            spotifyLog.error("PUT /me/player/play → \(code, privacy: .public) \(message, privacy: .public)")
            throw SpotifyError.http(code, message)
        }
    }

    // MARK: Şu an çalan bağlam

    func loadCurrentContext() async throws -> PlaylistContent {
        let player = try await get("/me/player")
        let context = player?["context"] as? [String: Any]
        let type = context?["type"] as? String
        let uri = context?["uri"] as? String

        switch type {
        case "playlist":
            if let uri, let id = uri.split(separator: ":").last { return try await playlist(id: String(id), uri: uri) }
        case "album":
            if let uri, let id = uri.split(separator: ":").last { return try await album(id: String(id), uri: uri) }
        case "collection":
            return try await likedSongs(contextURI: uri)
        default:
            break
        }
        // Sanatçı, podcast, radyo ya da bağlam yok → sıradakiler
        var q = try await queue(contextURI: uri)
        if type == "artist" { q.note = L("Playing from an artist page. Showing what’s up next.", "Sanatçı sayfasından çalıyor. Sıradaki şarkılar gösteriliyor.") }
        return q
    }

    private func playlist(id: String, uri: String) async throws -> PlaylistContent {
        let meta = try await get("/playlists/\(id)") ?? [:]
        let name = meta["name"] as? String ?? L("Playlist", "Çalma listesi")
        let owner = (meta["owner"] as? [String: Any])?["display_name"] as? String
        let image = Self.bestImage(meta["images"], target: 120)

        // Yeni şema: "items": { "items": [ { "item": {...} } ], "total", "next" }  (eski: "tracks"/"track")
        let page = (meta["items"] as? [String: Any]) ?? (meta["tracks"] as? [String: Any])
        if let page, let entries = page["items"] as? [Any], !entries.isEmpty || (page["total"] as? Int ?? 0) == 0 {
            let total = page["total"] as? Int ?? entries.count
            let rows = Self.parseEntries(entries, startIndex: 0, fallbackImage: nil)
            return PlaylistContent(
                kindLabel: L("Playlist", "Çalma listesi"), title: name,
                subtitle: [owner, L("\(total) songs", "\(total) şarkı")].compactMap { $0 }.joined(separator: " · "),
                imageURL: image, contextURI: uri, rows: rows,
                nextURL: page["next"] as? String, note: nil)
        }

        // İçerik gelmedi: Spotify yalnızca kendi/ortak listelerin şarkılarını paylaşıyor
        var q = try await queue(contextURI: uri)
        q.kindLabel = L("Playlist · Up Next", "Çalma listesi · Sıradakiler")
        q.title = name
        q.subtitle = owner.map { L("by \($0)", "\($0) tarafından") } ?? "Spotify"
        q.imageURL = image
        q.note = L("Spotify only shows the full list to its owner. Showing what’s up next.", "Spotify bu listenin tamamını yalnızca sahibine gösteriyor. Sıradaki şarkılar listeleniyor.")
        return q
    }

    private func album(id: String, uri: String) async throws -> PlaylistContent {
        let meta = try await get("/albums/\(id)") ?? [:]
        let name = meta["name"] as? String ?? L("Album", "Albüm")
        let artists = Self.artistNames(meta["artists"])
        let image = Self.bestImage(meta["images"], target: 120)
        let small = Self.bestImage(meta["images"], target: 64)
        let page = meta["tracks"] as? [String: Any] ?? meta["items"] as? [String: Any] ?? [:]
        let entries = page["items"] as? [Any] ?? []
        let total = page["total"] as? Int ?? entries.count
        return PlaylistContent(
            kindLabel: L("Album", "Albüm"), title: name,
            subtitle: [artists, L("\(total) songs", "\(total) şarkı")].filter { !$0.isEmpty }.joined(separator: " · "),
            imageURL: image, contextURI: uri,
            rows: Self.parseEntries(entries, startIndex: 0, fallbackImage: small),
            nextURL: page["next"] as? String, note: nil)
    }

    private func likedSongs(contextURI: String?) async throws -> PlaylistContent {
        let page = try await get("/me/tracks?limit=50") ?? [:]
        let entries = page["items"] as? [Any] ?? []
        let total = page["total"] as? Int ?? entries.count
        return PlaylistContent(
            kindLabel: L("Library", "Kitaplık"), title: L("Liked Songs", "Beğenilen Şarkılar"), subtitle: L("\(total) songs", "\(total) şarkı"),
            imageURL: nil, contextURI: contextURI,
            rows: Self.parseEntries(entries, startIndex: 0, fallbackImage: nil),
            nextURL: page["next"] as? String, note: nil)
    }

    func queue(contextURI: String?) async throws -> PlaylistContent {
        let json = try await get("/me/player/queue") ?? [:]
        var entries: [Any] = []
        if let current = json["currently_playing"] as? [String: Any] { entries.append(current) }
        entries += json["queue"] as? [Any] ?? []
        return PlaylistContent(
            kindLabel: L("Up Next", "Sıradakiler"), title: L("Up Next", "Sıradakiler"), subtitle: L("Now playing and after", "Şu an çalan ve sonrası"),
            imageURL: nil, contextURI: contextURI,
            rows: Self.parseEntries(entries, startIndex: 0, fallbackImage: nil),
            nextURL: nil, note: nil)
    }

    /// Sonraki sayfa (liste, albüm ya da beğenilenler)
    func nextPage(_ url: String, startIndex: Int, fallbackImage: URL?) async throws -> (rows: [SpotifyTrack], next: String?) {
        let page = try await get(url) ?? [:]
        let entries = page["items"] as? [Any] ?? []
        return (Self.parseEntries(entries, startIndex: startIndex, fallbackImage: fallbackImage), page["next"] as? String)
    }

    // MARK: Ayrıştırma

    static func parseEntries(_ entries: [Any], startIndex: Int, fallbackImage: URL?) -> [SpotifyTrack] {
        var rows: [SpotifyTrack] = []
        for (offset, raw) in entries.enumerated() {
            guard let entry = raw as? [String: Any] else { continue }
            // Doğrudan şarkı nesnesi mi, yoksa { item / track } sarmalayıcısı mı?
            let track: [String: Any]?
            if entry["uri"] is String, entry["name"] is String {
                track = entry
            } else {
                track = (entry["item"] as? [String: Any]) ?? (entry["track"] as? [String: Any])
            }
            guard let t = track,
                  let uri = t["uri"] as? String,
                  let name = t["name"] as? String,
                  (t["type"] as? String ?? "track") == "track" else { continue }
            let image = bestImage((t["album"] as? [String: Any])?["images"], target: 64) ?? fallbackImage
            rows.append(SpotifyTrack(
                id: "\(startIndex + offset)-\(uri)", uri: uri, title: name,
                artists: artistNames(t["artists"]),
                durationMs: t["duration_ms"] as? Int ?? 0,
                imageURL: image))
        }
        return rows
    }

    static func artistNames(_ any: Any?) -> String {
        (any as? [[String: Any]] ?? []).compactMap { $0["name"] as? String }.joined(separator: ", ")
    }

    /// Hedef boyuta en yakın (ondan küçük olmayan) görsel
    static func bestImage(_ any: Any?, target: Int) -> URL? {
        let images = (any as? [[String: Any]] ?? []).compactMap { img -> (Int, URL)? in
            guard let s = img["url"] as? String, let u = URL(string: s) else { return nil }
            return (img["width"] as? Int ?? 640, u)
        }
        guard !images.isEmpty else { return nil }
        let sorted = images.sorted { $0.0 < $1.0 }
        return (sorted.first { $0.0 >= target } ?? sorted.last)?.1
    }
}

// MARK: - Liste durumu

/// Durum yalnızca ana iş parçacığında değişir (ağ işleri arka planda, sonuçlar MainActor'da yazılır).
final class PlaylistStore: ObservableObject, @unchecked Sendable {
    enum Phase: Equatable {
        case needsSetup, needsAuth, connecting, loading, loaded, failed(String)
    }

    @Published private(set) var phase: Phase = .loading
    @Published private(set) var content: PlaylistContent?
    @Published var rowsRevealed = false
    @Published var hoveredRowID: String?
    @Published private(set) var loadingMore = false

    let auth: SpotifyAuth
    private let api: SpotifyAPI
    private let np: NowPlaying
    private var isActive = false
    private var loadTask: Task<Void, Never>?
    private var cancellables: Set<AnyCancellable> = []

    init(auth: SpotifyAuth, np: NowPlaying) {
        self.auth = auth
        self.api = SpotifyAPI(auth: auth)
        self.np = np

        // Bağlantı durumu değişince (ör. onay geldi) liste açıksa yeniden yükle
        auth.$status
            .removeDuplicates()
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.reloadIfActive() }
            .store(in: &cancellables)

        // Şarkı değişince bağlam da değişmiş olabilir
        np.$titleChangedAt
            .dropFirst()
            .debounce(for: .milliseconds(600), scheduler: DispatchQueue.main)
            .sink { [weak self] _ in self?.refreshContextIfNeeded() }
            .store(in: &cancellables)
    }

    func open() {
        isActive = true
        reload()
    }

    func close() {
        isActive = false
        hoveredRowID = nil
    }

    private func reloadIfActive() {
        if isActive { reload() }
    }

    func reload() {
        switch auth.status {
        case .notConfigured: phase = .needsSetup
        case .disconnected: phase = .needsAuth
        case .failed: phase = .needsAuth   // hata mesajı bağlan ekranında gösterilir
        case .connecting: phase = .connecting
        case .connected: fetch(showSkeleton: content == nil)
        }
    }

    private func fetch(showSkeleton: Bool) {
        loadTask?.cancel()
        if showSkeleton { phase = .loading; rowsRevealed = false }
        loadTask = Task { [weak self] in
            guard let self else { return }
            do {
                let c = try await self.api.loadCurrentContext()
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    let changed = self.content?.contextURI != c.contextURI || self.content?.title != c.title
                    if changed { self.rowsRevealed = false }
                    self.content = c
                    self.phase = .loaded
                    // Satırlar bir sonraki karede kademeli belirsin
                    RunLoop.main.perform { self.rowsRevealed = true }
                }
            } catch {
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    if case SpotifyError.notConnected = error {
                        self.phase = .needsAuth
                    } else if self.content == nil {
                        self.phase = .failed(error.localizedDescription)
                    }
                }
            }
        }
    }

    /// Liste açıkken şarkı değiştiyse: farklı bir listeye geçildiyse yeniden yükle
    private func refreshContextIfNeeded() {
        guard isActive, auth.isConnected, np.source == .spotify else { return }
        if let c = content, c.kindLabel != L("Up Next", "Sıradakiler"), c.rows.contains(where: { $0.uri == np.trackURI }) {
            return   // aynı listede ilerliyoruz
        }
        fetch(showSkeleton: false)
    }

    func loadMore() {
        guard !loadingMore, let c = content, let next = c.nextURL else { return }
        loadingMore = true
        let fallback = c.kindLabel == L("Album", "Albüm") ? c.rows.first?.imageURL : nil
        Task { [weak self] in
            guard let self else { return }
            let result = try? await self.api.nextPage(next, startIndex: c.rows.count, fallbackImage: fallback)
            await MainActor.run {
                if let result, var updated = self.content, updated.nextURL == next {
                    updated.rows += result.rows
                    updated.nextURL = result.next
                    self.content = updated
                }
                self.loadingMore = false
            }
        }
    }

    /// Önizleme/test için içeriği doğrudan ayarla
    func debugShow(_ c: PlaylistContent?, phase: Phase = .loaded) {
        content = c
        self.phase = phase
        rowsRevealed = true
    }

    func play(_ row: SpotifyTrack) {
        let context = content?.contextURI
        spotifyLog.info("play: canControlPlayback=\(self.auth.canControlPlayback, privacy: .public) context=\(context ?? "nil", privacy: .public)")
        guard auth.canControlPlayback else {
            np.playSpotify(uri: row.uri, context: context)
            return
        }
        np.spotifyPlayRequested(uri: row.uri)
        // Web API bağlam olarak yalnızca liste/albüm/sanatçı kabul eder; Beğenilenler için şarkı listesi gönderilir
        let isCollection = context?.hasSuffix(":collection") ?? true
        let uris = isCollection ? (content?.rows.map(\.uri)).map { Array($0.prefix(200)) } : nil
        Task { [weak self] in
            guard let self else { return }
            do {
                try await self.api.play(contextURI: isCollection ? nil : context, uris: uris, offsetURI: row.uri)
            } catch {
                spotifyLog.error("Web API play failed: \(String(describing: error), privacy: .public)")
                // Etkin cihaz yok, Premium yok vb. → eski yol (Spotify'ı geri gizler)
                await MainActor.run { self.np.playSpotify(uri: row.uri, context: context) }
            }
        }
    }

    func openInSpotify() {
        guard let uri = content?.contextURI, let url = URL(string: uri) else { return }
        NSWorkspace.shared.open(url)
    }
}
