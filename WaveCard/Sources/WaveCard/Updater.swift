import AppKit
import Foundation
import os

private let updLog = Logger(subsystem: "com.local.wavecard", category: "updater")

// Otomatik güncelleme (GitHub Releases).
// • Açılıştan ~20 sn sonra ve her 6 saatte bir `tunacode0/WaveCard` sürümlerine bakar (yalnızca Mac: "v…" etiketi, .dmg).
// • Yeni sürüm varsa DMG'yi indirir, açar, içindeki uygulamayı doğrular (paket kimliği, sürüm, imza),
//   kart kapalıyken eskisinin yerine koyar ve yeniden başlatır. "Otomatik yükle" kapalıysa yalnızca haber verir.
// • İndirilen dosyaya karantina işareti konmaz (URLSession), Gatekeeper uyarısı çıkmaz.
// • Uygulama ad-hoc imzalı olduğu için macOS güncellemeden sonra izinleri yeniden sorabilir.

final class Updater: ObservableObject {
    static let shared = Updater()
    static let repo = "tunacode0/WaveCard"

    enum Status: Equatable {
        case idle
        case checking
        case upToDate
        case available(String)
        case downloading(String)
        case installing(String)
        case failed(String)
    }

    struct Release {
        let version: String
        let dmgURL: URL
        let page: URL
    }

    @Published private(set) var status: Status = .idle {
        didSet { updLog.notice("status: \(String(describing: self.status), privacy: .public)") }
    }
    @Published private(set) var lastCheck: Date?
    /// Kart açıkken kurulum ertelenir (sorulur)
    var canInstallNow: () -> Bool = { true }
    weak var settings: AppSettings?

    private var timer: Timer?
    private var pending: Release?
    private var busy = false

    static var currentVersion: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"
    }

    func start(settings: AppSettings) {
        self.settings = settings
        DispatchQueue.main.asyncAfter(deadline: .now() + 20) { [weak self] in self?.check(userInitiated: false) }
        timer = Timer.scheduledTimer(withTimeInterval: 6 * 3600, repeats: true) { [weak self] _ in
            self?.check(userInitiated: false)
        }
    }

    // MARK: Denetle

    func check(userInitiated: Bool) {
        guard !busy else { return }
        if !userInitiated, settings?.autoUpdate == false { return }
        busy = true
        status = .checking
        Task {
            do {
                let release = try await Self.latestRelease()
                await MainActor.run {
                    self.lastCheck = Date()
                    self.busy = false
                    guard let release, Self.isNewer(release.version, than: Self.currentVersion) else {
                        self.status = .upToDate
                        return
                    }
                    self.pending = release
                    self.status = .available(release.version)
                    if userInitiated || self.settings?.autoUpdate == true {
                        self.install(release, userInitiated: userInitiated)
                    }
                }
            } catch {
                updLog.error("check failed: \(String(describing: error), privacy: .public)")
                await MainActor.run {
                    self.busy = false
                    self.lastCheck = Date()
                    self.status = userInitiated ? .failed(error.localizedDescription) : .idle
                }
            }
        }
    }

    /// GitHub'daki en yeni Mac sürümü (Android ön sürümleri ve taslaklar atlanır)
    static func latestRelease() async throws -> Release? {
        var req = URLRequest(url: URL(string: "https://api.github.com/repos/\(repo)/releases?per_page=20")!)
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        req.setValue("WaveCard-Updater", forHTTPHeaderField: "User-Agent")
        req.timeoutInterval = 20
        let (data, resp) = try await URLSession.shared.data(for: req)
        guard (resp as? HTTPURLResponse)?.statusCode == 200,
              let list = try JSONSerialization.jsonObject(with: data) as? [[String: Any]] else {
            throw NSError(domain: "Updater", code: 1, userInfo: [NSLocalizedDescriptionKey: L("Couldn’t reach GitHub.", "GitHub'a ulaşılamadı.")])
        }
        let releases: [Release] = list.compactMap { r in
            guard (r["draft"] as? Bool) != true, (r["prerelease"] as? Bool) != true,
                  let tag = r["tag_name"] as? String, tag.hasPrefix("v"),
                  let assets = r["assets"] as? [[String: Any]],
                  let dmg = assets.first(where: { ($0["name"] as? String)?.hasSuffix(".dmg") == true }),
                  let urlString = dmg["browser_download_url"] as? String, let url = URL(string: urlString),
                  url.host?.hasSuffix("github.com") == true,
                  let page = URL(string: r["html_url"] as? String ?? "") else { return nil }
            return Release(version: String(tag.dropFirst()), dmgURL: url, page: page)
        }
        return releases.max { isNewer($1.version, than: $0.version) }
    }

    /// "1.2.0" > "1.1.13" (sayısal karşılaştırma)
    static func isNewer(_ a: String, than b: String) -> Bool {
        let pa = a.split(separator: ".").map { Int($0) ?? 0 }
        let pb = b.split(separator: ".").map { Int($0) ?? 0 }
        for i in 0..<max(pa.count, pb.count) {
            let x = i < pa.count ? pa[i] : 0, y = i < pb.count ? pb[i] : 0
            if x != y { return x > y }
        }
        return false
    }

    // MARK: İndir + doğrula + yerine koy

    func install(_ release: Release, userInitiated: Bool) {
        guard !busy else { return }
        // Kart açıkken kendiliğinden yeniden başlatma: kapanınca tekrar denenir
        if !userInitiated && !canInstallNow() {
            DispatchQueue.main.asyncAfter(deadline: .now() + 600) { [weak self] in self?.install(release, userInitiated: false) }
            return
        }
        busy = true
        status = .downloading(release.version)
        Task {
            do {
                let newApp = try await Self.prepare(release)
                await MainActor.run {
                    self.status = .installing(release.version)
                    self.replaceAndRelaunch(with: newApp)
                }
            } catch {
                updLog.error("install failed: \(String(describing: error), privacy: .public)")
                await MainActor.run {
                    self.busy = false
                    self.status = .failed(error.localizedDescription)
                }
            }
        }
    }

    private static func fail(_ en: String, _ tr: String) -> NSError {
        NSError(domain: "Updater", code: 2, userInfo: [NSLocalizedDescriptionKey: L(en, tr)])
    }

    /// DMG'yi indirir, salt okunur bağlar, içindeki WaveCard.app'i doğrulayıp geçici klasöre kopyalar
    static func prepare(_ release: Release) async throws -> URL {
        let work = FileManager.default.temporaryDirectory.appendingPathComponent("WaveCardUpdate-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)
        var req = URLRequest(url: release.dmgURL)
        req.setValue("WaveCard-Updater", forHTTPHeaderField: "User-Agent")
        let (tmp, resp) = try await URLSession.shared.download(for: req)
        guard (resp as? HTTPURLResponse)?.statusCode == 200 else { throw fail("Download failed.", "İndirme başarısız.") }
        let dmg = work.appendingPathComponent("update.dmg")
        try FileManager.default.moveItem(at: tmp, to: dmg)

        let mount = work.appendingPathComponent("mnt")
        try FileManager.default.createDirectory(at: mount, withIntermediateDirectories: true)
        guard run("/usr/bin/hdiutil", ["attach", "-nobrowse", "-readonly", "-noautoopen", "-mountpoint", mount.path, dmg.path]) == 0 else {
            throw fail("Couldn’t open the update.", "Güncelleme açılamadı.")
        }
        defer { _ = run("/usr/bin/hdiutil", ["detach", "-force", mount.path]) }

        let src = mount.appendingPathComponent("WaveCard.app")
        guard let info = NSDictionary(contentsOf: src.appendingPathComponent("Contents/Info.plist")),
              info["CFBundleIdentifier"] as? String == Bundle.main.bundleIdentifier,
              let version = info["CFBundleShortVersionString"] as? String, version == release.version else {
            throw fail("The downloaded app doesn’t look like WaveCard \(release.version).", "İndirilen uygulama WaveCard \(release.version) gibi görünmüyor.")
        }
        guard run("/usr/bin/codesign", ["--verify", "--deep", "--strict", src.path]) == 0 else {
            throw fail("The update’s signature is invalid.", "Güncellemenin imzası geçersiz.")
        }
        let staged = work.appendingPathComponent("WaveCard.app")
        guard run("/usr/bin/ditto", [src.path, staged.path]) == 0 else { throw fail("Couldn’t copy the update.", "Güncelleme kopyalanamadı.") }
        return staged
    }

    /// Küçük bir kabuk betiği: bu uygulama kapanınca eskisini yenisiyle değiştirir (hata olursa geri alır) ve açar
    private func replaceAndRelaunch(with newApp: URL) {
        let dest = Bundle.main.bundleURL
        guard FileManager.default.isWritableFile(atPath: dest.deletingLastPathComponent().path) else {
            busy = false
            status = .failed(L("No permission to replace \(dest.path).", "\(dest.path) değiştirilemiyor (izin yok)."))
            return
        }
        let script = """
        while kill -0 \(ProcessInfo.processInfo.processIdentifier) 2>/dev/null; do sleep 0.2; done
        rm -rf "$DEST.old"
        if mv "$DEST" "$DEST.old" && /usr/bin/ditto "$NEW" "$DEST"; then
            rm -rf "$DEST.old"
        else
            rm -rf "$DEST"; mv "$DEST.old" "$DEST"
        fi
        /usr/bin/xattr -dr com.apple.quarantine "$DEST" 2>/dev/null
        /usr/bin/open "$DEST"
        rm -rf "$(dirname "$NEW")"
        """
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/bin/sh")
        p.arguments = ["-c", script]
        p.environment = ["DEST": dest.path, "NEW": newApp.path, "PATH": "/usr/bin:/bin:/usr/sbin:/sbin"]
        do {
            try p.run()
        } catch {
            busy = false
            status = .failed(error.localizedDescription)
            return
        }
        settings?.flush()
        NSApp.terminate(nil)
    }

    @discardableResult
    private static func run(_ tool: String, _ args: [String]) -> Int32 {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: tool)
        p.arguments = args
        p.standardOutput = FileHandle.nullDevice
        p.standardError = FileHandle.nullDevice
        do { try p.run() } catch { return -1 }
        p.waitUntilExit()
        return p.terminationStatus
    }

    // MARK: Arayüz metni

    var statusText: String {
        switch status {
        case .idle: return lastCheck == nil ? "" : L("Up to date", "Güncel")
        case .checking: return L("Checking…", "Denetleniyor…")
        case .upToDate: return L("WaveCard \(Self.currentVersion) is up to date", "WaveCard \(Self.currentVersion) güncel")
        case .available(let v): return L("Version \(v) is available", "\(v) sürümü hazır")
        case .downloading(let v): return L("Downloading \(v)…", "\(v) indiriliyor…")
        case .installing(let v): return L("Installing \(v) and relaunching…", "\(v) kuruluyor, yeniden başlatılıyor…")
        case .failed(let m): return m
        }
    }

    var pendingRelease: Release? { pending }
}
