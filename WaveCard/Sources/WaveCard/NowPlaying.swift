import AppKit
import AVFoundation
import Combine

enum PlayerSource: String {
    case spotify = "Spotify"
    case music = "Apple Music"
    case vlc = "VLC"
    case youtube = "YouTube"
    case system = "Sistem sesi"

    var bundleID: String? {
        switch self {
        case .spotify: return "com.spotify.client"
        case .music: return "com.apple.Music"
        case .vlc: return "org.videolan.vlc"
        case .youtube, .system: return nil   // YouTube bir tarayıcı sekmesi
        }
    }
    var appName: String {
        switch self {
        case .spotify: return "Spotify"
        case .music: return "Music"
        case .vlc: return "VLC"
        case .youtube, .system: return ""
        }
    }
}

struct TrackSnapshot {
    var source: PlayerSource
    var title: String
    var artist: String
    var duration: Double
    var position: Double
    var playing: Bool
    var artURL: String
    var id: String
    var shuffle = false
    var favorite = false
    var volume: Double? = nil
    var youtube: YouTubeTarget? = nil
    var isYouTubeMusic = false
    var youtubeJS = true
}

/// Spotify / Apple Music'ten AppleScript ile şarkı bilgisi ve kapak okur.
final class NowPlaying: ObservableObject {
    @Published var source: PlayerSource = .system
    @Published var title = L("System audio", "Sistem sesi")
    @Published var artist = L("Listening to all system audio", "Çalan her ses dinleniyor")
    @Published var artwork: NSImage?
    @Published var duration: Double = 0
    @Published var position: Double = 0
    @Published var positionDate = Date()
    @Published var isPlaying = false
    @Published var palette: [RGB] = Palette.fallback
    @Published var statusMessage: String?
    /// Kullanıcı tutamağı sürüklerken 0...1 konum (nil = sürüklenmiyor)
    @Published var scrubFraction: Double?
    /// İmleç çizginin üstündeyken 0...1 konum (süre önizleme baloncuğu için)
    @Published var hoverFraction: Double?
    /// Uygulamanın ses seviyesi 0...100 (Spotify / Music); bilinmiyorsa nil
    @Published var volume: Double?
    @Published var shuffleOn = false
    /// Spotify'da çalan şarkının URI'si (spotify:track:…) — listede vurgulamak için
    @Published var trackURI = ""
    @Published var favorite = false
    /// Kapak her değiştiğinde artar (geçiş animasyonu için)
    @Published var artworkVersion = 0
    /// Başlık değiştiği an (kayan yazı baştan başlasın diye)
    @Published var titleChangedAt = Date()
    @Published var isYouTubeMusic = false
    var canShuffle: Bool { source == .spotify || source == .music }
    /// Kartta gösterilen kaynak adı
    var sourceName: String {
        switch source {
        case .youtube: return isYouTubeMusic ? "YouTube Music" : "YouTube"
        case .system: return L("System audio", "Sistem sesi")
        default: return source.rawValue
        }
    }

    /// Dil değişince, kaynak "Sistem sesi" iken gösterilen yer tutucu metinleri yenile
    func relocalize() {
        guard source == .system else { return }
        title = L("System audio", "Sistem sesi")
        artist = L("Listening to all system audio", "Çalan her ses dinleniyor")
    }
    /// Komutların gideceği YouTube sekmesi
    private var youtubeTarget: YouTubeTarget?
    /// YouTube çalıyor ama tarayıcıda "Apple Etkinliklerinden JavaScript" kapalı → süre/kontrol yok.
    /// Kart bu durumda "Canlı" yerine tıklanabilir bir yardım gösterir.
    @Published var youtubeNeedsJS: BrowserInfo?
    /// Sistemde şu an gerçekten ses var mı? (AppDelegate dalga seviyelerinden bağlar; ana iş parçacığında çağrılır)
    var audioActive: () -> Bool = { false }

    var canSeek: Bool { source != .system && duration > 0 }
    /// Atlamadan hemen sonra eski konumu getiren yoklamalar tutamağı geri zıplatmasın
    private var ignorePositionUntil = Date.distantPast

    var onPalette: (([RGB]) -> Void)?

    private let queue = DispatchQueue(label: "wavecard.nowplaying")
    private var timer: Timer?
    private var observers: [NSObjectProtocol] = []
    private var ignoreVolumeUntil = Date.distantPast
    private var pendingVolume: Double?
    private var volumeWork: DispatchWorkItem?
    private var currentTrackKey = ""
    private var scriptCache: [String: NSAppleScript] = [:]
    /// Dosya etiketlerinden okunan başlık/sanatçı (VLC için)
    private var metaTitle: String?
    private var metaArtist: String?

    func start() {
        poll()
        // Spotify ve Music şarkı/durum değişince sisteme duyuru yapar: anında yakala.
        // Böylece sürekli yoklama seyrekleşebilir (konum zaten arada tahmin ediliyor).
        let center = DistributedNotificationCenter.default()
        for name in ["com.spotify.client.PlaybackStateChanged", "com.apple.Music.playerInfo"] {
            observers.append(center.addObserver(forName: Notification.Name(name), object: nil, queue: .main) { [weak self] _ in
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.12) { self?.poll() }
            })
        }
        timer = Timer.scheduledTimer(withTimeInterval: 1.5, repeats: true) { [weak self] _ in self?.poll() }
        timer?.tolerance = 0.3
    }

    var canControlVolume: Bool { (source == .spotify || source == .music || source == .youtube) && volume != nil }

    /// Ses seviyesini değiştir (kaydırma/klavye). Komutlar ~16/sn ile sınırlanır.
    func adjustVolume(by delta: Double) {
        guard canControlVolume, let current = volume else { return }
        let target = min(100, max(0, current + delta))
        volume = target
        ignoreVolumeUntil = Date().addingTimeInterval(1.2)
        pendingVolume = target
        guard volumeWork == nil else { return }
        let app = source.appName
        let yt = source == .youtube ? youtubeTarget : nil
        let work = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.volumeWork = nil
            guard let v = self.pendingVolume else { return }
            self.pendingVolume = nil
            let script = yt.map { YouTubeBridge.commandScript(YouTubeBridge.volumeJS(v), target: $0) }
                ?? "tell application \"\(app)\" to set sound volume to \(Int(v.rounded()))"
            self.queue.async { _ = self.run(script) }
        }
        volumeWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.06, execute: work)
    }

    /// Bulunulan yerden ileri/geri atla
    func seek(by seconds: Double) {
        guard canSeek else { return }
        seek(to: livePosition(at: Date()) + seconds)
    }

    /// Şu anki konumu (saniye) arada interpolasyonla verir
    func livePosition(at date: Date) -> Double {
        guard duration > 0 else { return 0 }
        let p = position + (isPlaying ? date.timeIntervalSince(positionDate) : 0)
        return min(duration, max(0, p))
    }

    // MARK: - Kontroller

    func playPause() { send("playpause") }

    /// Şarkıda belirtilen saniyeye atla
    func seek(to seconds: Double) {
        guard canSeek else { return }
        let target = min(max(0, seconds), max(0, duration - 0.5))
        position = target
        positionDate = Date()
        ignorePositionUntil = Date().addingTimeInterval(1.2)

        let script: String
        switch source {
        case .spotify, .music:
            script = "tell application \"\(source.appName)\" to set player position to \(String(format: "%.2f", target))"
        case .vlc:
            script = "tell application \"VLC\" to set current time to \(Int(target.rounded()))"
        case .youtube:
            guard let yt = youtubeTarget, youtubeNeedsJS == nil else { return }
            script = YouTubeBridge.commandScript(YouTubeBridge.seekJS(target), target: yt)
        case .system:
            return
        }
        queue.async { [weak self] in
            _ = self?.run(script)
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { self?.poll() }
        }
    }
    func next() { send("next track") }

    /// Web API ile çalma istendi: vurgu hemen geçsin, durum kısa süre sonra okunsun
    func spotifyPlayRequested(uri: String) {
        trackURI = uri
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in self?.poll() }
    }

    /// Spotify'da bir şarkıyı, verilen listenin/albümün içinden çal (liste sırası korunur).
    /// Spotify bu komutla penceresini öne getirir; önceden görünmüyorsa (küçültülmüş/gizli) tekrar gizlenir.
    func playSpotify(uri: String, context: String?) {
        let spotify = NSRunningApplication.runningApplications(withBundleIdentifier: "com.spotify.client").first
        let wasOutOfSight = spotify.map { $0.isHidden || !Self.hasVisibleWindow(pid: $0.processIdentifier) } ?? false
        let front = NSWorkspace.shared.frontmostApplication
        let wasActive = spotify?.isActive ?? false
        if let spotify, !wasActive {
            for delay in [0.35, 0.9, 1.6] {
                DispatchQueue.main.asyncAfter(deadline: .now() + delay) {
                    if wasOutOfSight, spotify.isActive || Self.hasVisibleWindow(pid: spotify.processIdentifier) {
                        spotify.hide()   // küçültülmüş/gizliydi → yine görünmesin
                    }
                    // Odak, kullanıcının çalıştığı uygulamaya geri dönsün
                    if spotify.isActive, let front, front != spotify, !front.isTerminated { front.activate() }
                }
            }
        }
        let safe: (String) -> String = { $0.replacingOccurrences(of: "\"", with: "") }
        var script = "tell application \"Spotify\" to play track \"\(safe(uri))\""
        if let context, !context.isEmpty { script += " in context \"\(safe(context))\"" }
        trackURI = uri   // vurgu hemen geçsin
        queue.async { [weak self] in
            _ = self?.run(script)
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { self?.poll() }
        }
    }

    func toggleShuffle() {
        let script: String
        switch source {
        case .spotify: script = "tell application \"Spotify\" to set shuffling to not shuffling"
        case .music: script = "tell application \"Music\" to set shuffle enabled to not shuffle enabled"
        default: return
        }
        shuffleOn.toggle()
        queue.async { [weak self] in
            _ = self?.run(script)
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { self?.poll() }
        }
    }

    /// "+" butonu: Music'te favorilere ekle/çıkar; Spotify ve VLC'de AppleScript karşılığı yok → uygulamayı öne getir
    func addAction() {
        switch source {
        case .music:
            favorite.toggle()
            queue.async { [weak self] in
                _ = self?.run("tell application \"Music\" to set favorited of current track to not (favorited of current track)")
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { self?.poll() }
            }
        case .spotify, .vlc:
            if let id = source.bundleID {
                NSRunningApplication.runningApplications(withBundleIdentifier: id).first?.activate()
            }
        case .youtube:
            if let b = youtubeTarget?.browser {
                NSRunningApplication.runningApplications(withBundleIdentifier: b.bundleID).first?.activate()
            }
        case .system:
            break
        }
    }
    func previous() { send("previous track") }

    private func send(_ command: String) {
        let src = source
        guard src != .system else { return }
        if src == .youtube {
            guard let yt = youtubeTarget else { return }
            if youtubeNeedsJS != nil { showYouTubeHelp(); return }
            let js: String
            switch command {
            case "playpause": js = YouTubeBridge.playPauseJS
            case "next track": js = YouTubeBridge.nextJS
            default: js = YouTubeBridge.previousJS
            }
            if command == "playpause" {
                // Anında geri bildirim; konumu önce sabitle ki tutamak geriye sıçramasın
                position = livePosition(at: Date())
                positionDate = Date()
                isPlaying.toggle()
            }
            queue.async { [weak self] in
                _ = self?.run(YouTubeBridge.commandScript(js, target: yt))
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { self?.poll() }
            }
            return
        }
        var cmd = command
        if src == .vlc {
            cmd = ["playpause": "play", "next track": "next", "previous track": "previous"][command] ?? command
        }
        queue.async { [weak self] in
            _ = self?.run("tell application \"\(src.appName)\" to \(cmd)")
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { self?.poll() }
        }
    }

    // MARK: - Okuma

    private func poll() {
        queue.async { [weak self] in
            guard let self else { return }
            var candidates: [TrackSnapshot] = []
            if Self.isRunning(.spotify), let s = self.readSpotify() { candidates.append(s) }
            if Self.isRunning(.music), let s = self.readMusic() { candidates.append(s) }
            if Self.isRunning(.vlc), let s = self.readVLC() { candidates.append(s) }
            if let s = self.readYouTube() { candidates.append(s) }
            DispatchQueue.main.async { self.apply(self.choose(candidates)) }
        }
    }

    /// Uygulamanın ekranda görünen normal bir penceresi var mı (izin gerektirmez: yalnızca sahip/katman)
    static func hasVisibleWindow(pid: pid_t) -> Bool {
        guard let list = CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID) as? [[String: Any]] else { return false }
        return list.contains {
            ($0[kCGWindowOwnerPID as String] as? pid_t) == pid && ($0[kCGWindowLayer as String] as? Int) == 0
                && (($0[kCGWindowBounds as String] as? [String: Any])?["Height"] as? Double ?? 0) > 100
        }
    }

    private static func isRunning(_ s: PlayerSource) -> Bool {
        guard let id = s.bundleID else { return false }
        return !NSRunningApplication.runningApplications(withBundleIdentifier: id).isEmpty
    }

    private func readSpotify() -> TrackSnapshot? {
        let script = """
        tell application "Spotify"
            try
                if player state is stopped then return {}
                set t to current track
                return {name of t, artist of t, (duration of t) / 1000, player position, (player state as text), artwork url of t, id of t, (shuffling as text), "false", sound volume}
            on error
                return {}
            end try
        end tell
        """
        return parse(run(script, cache: true), source: .spotify)
    }

    private func readMusic() -> TrackSnapshot? {
        let script = """
        tell application "Music"
            try
                if player state is stopped then return {}
                set t to current track
                return {name of t, artist of t, duration of t, player position, (player state as text), "", persistent ID of t, (shuffle enabled as text), ((favorited of t) as text), sound volume}
            on error
                return {}
            end try
        end tell
        """
        return parse(run(script, cache: true), source: .music)
    }

    private func readVLC() -> TrackSnapshot? {
        // VLC 3: sanatçı/kapak yok; dosya yolunu alıp etiketleri AVFoundation ile okuyacağız
        let script = """
        tell application "VLC"
            try
                set n to name of current item
                if n is missing value or n is "" then return {}
                set p to ""
                try
                    set p to path of current item
                end try
                if p is missing value then set p to ""
                return {n, "", duration of current item, current time, (playing as text), p, p, "false", "false", -1}
            on error
                return {}
            end try
        end tell
        """
        return parse(run(script, cache: true), source: .vlc)
    }

    /// Hangi kaynak gösterilsin?
    /// 1) "Çalıyorum" diyen ilk kaynak.
    /// 2) Kimse demiyor ama sistemde ses varsa: durumunu bildiremeyen YouTube sekmesi (JavaScript kapalı) —
    ///    duraklatılmış Spotify ses çıkaramaz, sesin kaynağı odur.
    /// 3) Hâlâ yoksa mevcut kaynakta kal (duraklatınca kart başka uygulamaya atlamasın), sonra ilk aday.
    func choose(_ candidates: [TrackSnapshot]) -> TrackSnapshot? {
        if let playing = candidates.first(where: { $0.playing }) { return playing }
        if audioActive(), var yt = candidates.first(where: { $0.source == .youtube && !$0.youtubeJS }) {
            yt.playing = true
            return yt
        }
        return candidates.first(where: { $0.source == source }) ?? candidates.first
    }

    /// YouTube için tarayıcı izni yardımı (JavaScript kapalıyken kontrollere basılınca da açılır)
    func showYouTubeHelp() {
        let browser = youtubeNeedsJS ?? youtubeTarget?.browser ?? YouTubeBridge.browsers[0]
        let alert = NSAlert()
        alert.messageText = L("Browser permission for YouTube", "YouTube için tarayıcı izni")
        let path = YouTubeBridge.menuPath(for: browser)
        let other = YouTubeBridge.otherMenuPath(for: browser)
        if browser.chromium {
            alert.informativeText = L("""
            To get time, seeking and play/pause, do this once in \(browser.name):

            1. Click the \(browser.name) window where YouTube is open (the setting is per profile).
            2. In the menu bar: \(path)
               (Turkish menu: \(other))
            3. A ✓ should appear next to the item.

            The card starts showing the time within a few seconds. If you use several profiles, enable it in the profile where you watch YouTube.
            """, """
            Süre, sarma ve oynat/duraklat için \(browser.name)'da bir kez:

            1. YouTube'un açık olduğu \(browser.name) penceresine tıkla (ayar her profilde ayrıdır).
            2. Menü çubuğunda: \(path)
               (İngilizce menüde: \(other))
            3. Öğenin yanında ✓ görünmeli.

            Birkaç saniye içinde kart süreyi göstermeye başlar. Birden fazla profil kullanıyorsan, YouTube'u hangi profilde açıyorsan orada açman gerekir.
            """)
        } else {
            alert.informativeText = L("""
            To get time, seeking and play/pause, do this once in Safari:

            1. Safari › Settings › Advanced › turn on "Show features for web developers".
            2. In the menu bar: \(path)
            """, """
            Süre, sarma ve oynat/duraklat için Safari'de bir kez:

            1. Safari › Ayarlar › Gelişmiş › "Web geliştiricileri için özellikleri göster"i aç.
            2. Menü çubuğunda: \(path)
            """)
        }
        alert.addButton(withTitle: L("OK", "Tamam"))
        alert.window.level = .statusBar + 1   // kartın üstünde görünsün
        NSApp.activate(ignoringOtherApps: true)
        alert.runModal()
    }

    /// Açık tarayıcılardaki YouTube sekmeleri: çalan sekme öncelikli
    private func readYouTube() -> TrackSnapshot? {
        var tabs: [YouTubeTab] = []
        for browser in YouTubeBridge.runningBrowsers() {
            tabs += YouTubeBridge.parse(run(YouTubeBridge.scanScript(for: browser), cache: true), browser: browser)
        }
        guard let tab = tabs.first(where: { $0.jsEnabled && !$0.paused }) ?? tabs.first else { return nil }
        return TrackSnapshot(
            source: .youtube, title: tab.title, artist: tab.artist,
            duration: tab.duration, position: tab.position,
            playing: tab.jsEnabled && !tab.paused,
            artURL: tab.artworkURL, id: tab.videoID ?? tab.url,
            volume: tab.volume,
            youtube: tab.target, isYouTubeMusic: tab.isMusic, youtubeJS: tab.jsEnabled)
    }

    private func parse(_ d: NSAppleEventDescriptor?, source: PlayerSource) -> TrackSnapshot? {
        guard let d, d.numberOfItems >= 7 else { return nil }
        func str(_ i: Int) -> String { d.atIndex(i)?.stringValue ?? "" }
        func num(_ i: Int) -> Double {
            guard let item = d.atIndex(i) else { return 0 }
            if let s = item.stringValue, let v = Double(s.replacingOccurrences(of: ",", with: ".")) { return v }
            return item.doubleValue
        }
        return TrackSnapshot(
            source: source, title: str(1), artist: str(2), duration: num(3), position: num(4),
            playing: { let p = str(5).lowercased(); return p.contains("playing") || p == "true" }(), artURL: str(6), id: str(7),
            shuffle: d.numberOfItems >= 8 && str(8).lowercased() == "true",
            favorite: d.numberOfItems >= 9 && str(9).lowercased() == "true",
            volume: d.numberOfItems >= 10 && num(10) >= 0 ? num(10) : nil)
    }

    /// `cache: true` yalnızca sürekli çalışan yoklama betikleri için. Ses/konum/şarkı gibi değişken
    /// komutlar önbelleğe alınmaz (her farklı değer yeni bir betik olurdu → sınırsız büyüme).
    private func run(_ source: String, cache: Bool = false) -> NSAppleEventDescriptor? {
        let script: NSAppleScript
        if let cached = scriptCache[source] {
            script = cached
        } else {
            guard let s = NSAppleScript(source: source) else { return nil }
            if cache { scriptCache[source] = s }
            script = s
        }
        var error: NSDictionary?
        let result = script.executeAndReturnError(&error)
        if let error {
            let code = error[NSAppleScript.errorNumber] as? Int ?? 0
            if code == -1743 {
                DispatchQueue.main.async {
                    self.statusMessage = L("Automation permission needed: System Settings › Privacy & Security › Automation", "Otomasyon izni gerekli: Sistem Ayarları › Gizlilik › Otomasyon")
                }
            }
            return nil
        }
        return result
    }

    // MARK: - Uygula

    private func apply(_ snap: TrackSnapshot?) {
        guard let snap else {
            if source != .system || currentTrackKey != "system" {
                currentTrackKey = "system"
                source = .system
                title = L("System audio", "Sistem sesi")
                artist = L("Listening to all system audio", "Çalan her ses dinleniyor")
                artwork = nil
                artworkVersion += 1
                titleChangedAt = Date()
                duration = 0
                isPlaying = false
                setPalette(Palette.fallback)
            }
            return
        }
        let key = "\(snap.source.rawValue)|\(snap.id)|\(snap.title)"
        let isNewTrack = key != currentTrackKey
        if isNewTrack { metaTitle = nil; metaArtist = nil }

        // Yalnızca değişen değerleri yaz: @Published her atamada kartı yeniden çizdirir
        if source != snap.source { source = snap.source }
        youtubeTarget = snap.youtube
        if isYouTubeMusic != snap.isYouTubeMusic { isYouTubeMusic = snap.isYouTubeMusic }
        let needsJS = (snap.source == .youtube && !snap.youtubeJS) ? snap.youtube?.browser : nil
        if youtubeNeedsJS != needsJS { youtubeNeedsJS = needsJS }
        let newTitle = metaTitle ?? (snap.title.isEmpty ? L("Unknown track", "Bilinmeyen parça") : snap.title)
        if title != newTitle { title = newTitle }
        let newArtist = metaArtist ?? (snap.source == .vlc && snap.artist.isEmpty ? "VLC" : snap.artist)
        if artist != newArtist { artist = newArtist }
        if duration != snap.duration { duration = snap.duration }
        if isPlaying != snap.playing { isPlaying = snap.playing }
        if shuffleOn != snap.shuffle { shuffleOn = snap.shuffle }
        if favorite != snap.favorite { favorite = snap.favorite }
        if Date() >= ignoreVolumeUntil, volume != snap.volume { volume = snap.volume }
        let uri = snap.source == .spotify ? snap.id : ""
        if trackURI != uri { trackURI = uri }
        if isNewTrack || Date() >= ignorePositionUntil {
            // Tahmin zaten doğruysa dokunma: gereksiz yeniden çizim ve tutamakta mikro titreme olmasın
            let drift = abs(livePosition(at: Date()) - snap.position)
            if isNewTrack || drift > 0.35 {
                position = snap.position
                positionDate = Date()
            }
        }

        guard isNewTrack else { return }
        currentTrackKey = key
        titleChangedAt = Date()
        loadArtwork(for: snap, key: key)
    }

    private func loadArtwork(for snap: TrackSnapshot, key: String) {
        let finish: (NSImage?) -> Void = { [weak self] image in
            guard let self, self.currentTrackKey == key else { return }
            let pal = image.map { Palette.extract(from: $0) }
                ?? (snap.source == .system ? Palette.fallback : Palette.forTrack(snap.title + "|" + snap.artist))
            DispatchQueue.main.async {
                guard self.currentTrackKey == key else { return }
                self.artwork = image
                self.artworkVersion += 1
                self.setPalette(pal)
            }
        }
        switch snap.source {
        case .spotify, .youtube:
            guard let url = URL(string: snap.artURL), !snap.artURL.isEmpty else { finish(nil); return }
            URLSession.shared.dataTask(with: url) { data, _, _ in
                finish(data.flatMap { ImageLoader.downsampled($0) })
            }.resume()
        case .music:
            queue.async { [weak self] in
                let d = self?.run("""
                tell application "Music"
                    try
                        return raw data of artwork 1 of current track
                    on error
                        return ""
                    end try
                end tell
                """)
                let data = d?.data
                finish(data.flatMap { ImageLoader.downsampled($0) })
            }
        case .vlc:
            loadVLCMedia(path: snap.artURL, key: key, finish: finish)
        case .system:
            finish(nil)
        }
    }

    /// VLC'de çalan dosyadan gömülü kapak + başlık/sanatçı; video ise bir kare.
    private func loadVLCMedia(path: String, key: String, finish: @escaping (NSImage?) -> Void) {
        let url: URL?
        if path.hasPrefix("/") { url = URL(fileURLWithPath: path) }
        else if path.hasPrefix("file://") { url = URL(string: path) }
        else { url = nil } // akış/URL: kapak yok
        guard let url, FileManager.default.fileExists(atPath: url.path) else { finish(nil); return }

        Task.detached { [weak self] in
            let asset = AVURLAsset(url: url)
            let meta = (try? await asset.load(.commonMetadata)) ?? []
            var title: String?, artist: String?, image: NSImage?
            for item in meta {
                switch item.commonKey {
                case .commonKeyTitle?: title = try? await item.load(.stringValue)
                case .commonKeyArtist?: artist = try? await item.load(.stringValue)
                case .commonKeyArtwork?:
                    if let d = try? await item.load(.dataValue) { image = ImageLoader.downsampled(d) }
                default: break
                }
            }
            // Kapak yoksa ve video ise: %10 noktasından bir kare
            if image == nil, let tracks = try? await asset.loadTracks(withMediaType: .video), !tracks.isEmpty {
                let dur = (try? await asset.load(.duration)).map(CMTimeGetSeconds) ?? 0
                let gen = AVAssetImageGenerator(asset: asset)
                gen.appliesPreferredTrackTransform = true
                gen.maximumSize = CGSize(width: 600, height: 600)
                let t = CMTime(seconds: dur > 0 ? min(30, dur * 0.1) : 1, preferredTimescale: 600)
                if let cg = try? await gen.image(at: t).image {
                    image = NSImage(cgImage: cg, size: .zero)
                }
            }
            let foundTitle = title, foundArtist = artist
            let owner = self
            await MainActor.run {
                guard let owner, owner.currentTrackKey == key else { return }
                if let t = foundTitle, !t.isEmpty { owner.metaTitle = t; owner.title = t }
                if let a = foundArtist, !a.isEmpty { owner.metaArtist = a; owner.artist = a }
            }
            finish(image)
        }
    }

    private func setPalette(_ p: [RGB]) {
        palette = p
        onPalette?(p)
    }
}
