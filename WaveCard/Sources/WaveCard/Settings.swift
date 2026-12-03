import AppKit
import Combine
import ServiceManagement
import SwiftUI

enum MenuBarIconStyle: Int, CaseIterable {
    case liveWave = 0   // kartın minyatürü: dalga + tutamak, canlı
    case bars = 1       // 4 canlı çubuk (Bass / Vokal / Tiz / Ritim)
    case still = 2      // sabit simge

    var title: String {
        switch self {
        case .liveWave: return L("Live wave", "Canlı dalga")
        case .bars: return L("Bars", "Çubuklar")
        case .still: return L("Static", "Sabit")
        }
    }
}

/// Kalıcı ayarlar (UserDefaults). SwiftUI makroları CLT'de olmadığı için düz ObservableObject.
/// Görsel her şey temada; burada yalnızca uygulama davranışı ve ses hassasiyeti var.
final class AppSettings: ObservableObject {
    private let d = UserDefaults.standard

    @Published var sensitivity: Double { didSet { d.set(sensitivity, forKey: "sensitivity") } }
    /// Dalga hızı şarkının temposunu (BPM) izler (varsayılan açık)
    @Published var tempoSync: Bool { didSet { d.set(tempoSync, forKey: "tempoSync") } }
    /// Tempo eşitleme kapalıyken elle seçilen hız (1 = varsayılan)
    @Published var waveSpeed: Double { didSet { d.set(waveSpeed, forKey: "waveSpeed") } }
    @Published var iconStyle: MenuBarIconStyle { didSet { d.set(iconStyle.rawValue, forKey: "iconStyle") } }
    @Published var closeOnOutsideClick: Bool { didSet { d.set(closeOnOutsideClick, forKey: "closeOnOutsideClick") } }
    @Published var showCardOnLaunch: Bool { didSet { d.set(showCardOnLaunch, forKey: "showCardOnLaunch") } }
    @Published var themeID: String { didSet { d.set(themeID, forKey: "themeID"); refreshTheme() } }
    @Published var performance: PerformanceMode { didSet { d.set(performance.rawValue, forKey: "performance") } }
    /// Arayüz dili (varsayılan İngilizce)
    @Published var language: AppLanguage {
        didSet {
            d.set(language.rawValue, forKey: "language")
            Lang.current = language
        }
    }
    /// Şarkı değişince kart birkaç saniye belirip kaybolur
    @Published var autoPeek: Bool { didSet { d.set(autoPeek, forKey: "autoPeek") } }
    /// GitHub'dan yeni sürümü kendiliğinden indirip kur (varsayılan açık)
    @Published var autoUpdate: Bool { didSet { d.set(autoUpdate, forKey: "autoUpdate") } }
    /// Sistem geneli kısayolları etkin mi
    @Published var hotkeyEnabled: Bool { didSet { d.set(hotkeyEnabled, forKey: "hotkeyEnabled") } }
    /// Eylem → kısayol (ShortcutAction.rawValue anahtarlı)
    @Published var shortcuts: [String: KeyCombo] {
        didSet { if let data = try? JSONEncoder().encode(shortcuts) { d.set(data, forKey: "shortcuts") } }
    }
    /// Ayarlar'da yeni kısayol kaydedilirken mevcut kısayollar geçici olarak devre dışı kalır
    @Published var recordingShortcut = false
    /// Kaydedilemeyen (başka bir uygulamanın kullandığı) kısayollar
    @Published var shortcutConflicts: Set<String> = []
    @Published var customThemes: [ThemeSpec] { didSet { scheduleSave(); refreshTheme() } }
    /// Seçili tema (önbellek: her karede listede aranmaz)
    @Published private(set) var theme: ThemeSpec = .waveCard
    private var saveWork: DispatchWorkItem?

    /// Oturum açıldığında başlat (SMAppService — Sistem Ayarları › Genel › Giriş Öğeleri'nde görünür)
    @Published var launchAtLogin: Bool {
        didSet {
            guard !isSyncingLogin, launchAtLogin != oldValue else { return }
            applyLaunchAtLogin()
        }
    }
    @Published var loginError: String?
    private var isSyncingLogin = false

    static let defaults: [String: Any] = [
        "sensitivity": 1.0,
        "tempoSync": true, "waveSpeed": 1.0,
        "iconStyle": MenuBarIconStyle.liveWave.rawValue,
        "closeOnOutsideClick": true, "showCardOnLaunch": false,
        "themeID": ThemeSpec.waveCard.id,
        "autoPeek": true, "hotkeyEnabled": true, "autoUpdate": true,
        "performance": PerformanceMode.balanced.rawValue,
        "language": AppLanguage.english.rawValue,
    ]

    init() {
        d.register(defaults: Self.defaults)
        let lang = AppLanguage(rawValue: d.string(forKey: "language") ?? "") ?? .english
        Lang.current = lang
        language = lang
        sensitivity = d.double(forKey: "sensitivity")
        tempoSync = d.bool(forKey: "tempoSync")
        waveSpeed = d.double(forKey: "waveSpeed")
        iconStyle = MenuBarIconStyle(rawValue: d.integer(forKey: "iconStyle")) ?? .liveWave
        closeOnOutsideClick = d.bool(forKey: "closeOnOutsideClick")
        showCardOnLaunch = d.bool(forKey: "showCardOnLaunch")
        themeID = d.string(forKey: "themeID") ?? ThemeSpec.waveCard.id
        autoPeek = d.bool(forKey: "autoPeek")
        autoUpdate = d.bool(forKey: "autoUpdate")
        hotkeyEnabled = d.bool(forKey: "hotkeyEnabled")
        if let data = d.data(forKey: "shortcuts"),
           let saved = try? JSONDecoder().decode([String: KeyCombo].self, from: data) {
            shortcuts = saved
        } else {
            shortcuts = [ShortcutAction.toggleCard.rawValue: .defaultToggle]
        }
        performance = PerformanceMode(rawValue: d.string(forKey: "performance") ?? "") ?? .balanced
        customThemes = Self.loadCustomThemes(d)
        launchAtLogin = SMAppService.mainApp.status == .enabled
        refreshTheme()
    }

    // MARK: Temalar

    var availableThemes: [ThemeSpec] { ThemeSpec.builtIns + customThemes }
    // MARK: Kısayollar

    func combo(for action: ShortcutAction) -> KeyCombo? { shortcuts[action.rawValue] }

    /// Aynı birleşim iki eyleme atanamaz: yenisi atanınca eskisinden kaldırılır
    func setCombo(_ combo: KeyCombo?, for action: ShortcutAction) {
        var map = shortcuts
        if let combo {
            for (key, value) in map where value == combo && key != action.rawValue { map[key] = nil }
            map[action.rawValue] = combo
        } else {
            map[action.rawValue] = nil
        }
        shortcuts = map
    }

    private func refreshTheme() {
        let t = availableThemes.first { $0.id == themeID } ?? .waveCard
        if t != theme { theme = t }
    }

    /// Kopyasını oluşturur ve (varsayılan olarak) onu seçer
    @discardableResult
    func duplicate(_ spec: ThemeSpec, select: Bool = true) -> ThemeSpec {
        var copy = spec
        copy.id = UUID().uuidString
        copy.name = uniqueName(spec.isBuiltIn ? L("\(spec.displayName) — Mine", "\(spec.displayName) — Benim") : L("\(spec.displayName) Copy", "\(spec.displayName) Kopya"))
        customThemes.append(copy)
        if select { themeID = copy.id }
        return copy
    }

    func update(_ spec: ThemeSpec) {
        guard let i = customThemes.firstIndex(where: { $0.id == spec.id }), customThemes[i] != spec else { return }
        customThemes[i] = spec
    }

    func delete(_ id: String) {
        let wasActive = themeID == id
        customThemes.removeAll { $0.id == id }
        if wasActive { themeID = customThemes.last?.id ?? ThemeSpec.waveCard.id }
    }

    @discardableResult
    func importTheme(from url: URL) throws -> ThemeSpec {
        try importTheme(data: Data(contentsOf: url), fallbackName: url.deletingPathExtension().lastPathComponent)
    }

    @discardableResult
    func importTheme(data: Data, fallbackName: String = L("Imported", "İçe Aktarılan")) throws -> ThemeSpec {
        var spec = try ThemeSpec.decodeLenient(data)
        spec.id = UUID().uuidString
        spec.name = uniqueName(spec.name.isEmpty ? fallbackName : spec.name)
        customThemes.append(spec)
        themeID = spec.id
        return spec
    }

    func uniqueName(_ base: String) -> String {
        var name = base
        var n = 2
        while availableThemes.contains(where: { $0.name == name }) {
            name = "\(base) \(n)"
            n += 1
        }
        return name
    }

    /// Kaydırıcı sürüklenirken her adımda değil, durduğunda yaz
    private func scheduleSave() {
        saveWork?.cancel()
        let work = DispatchWorkItem { [weak self] in self?.flush() }
        saveWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4, execute: work)
    }

    /// Bekleyen kaydı hemen diske yaz (uygulama kapanırken de çağrılır)
    func flush() {
        saveWork?.cancel()
        saveWork = nil
        if let data = try? JSONEncoder().encode(customThemes) {
            d.set(data, forKey: "customThemes")
        }
    }

    /// Her tema tek tek ve hoşgörülü çözülür: biri bozuksa diğerleri kaybolmaz
    private static func loadCustomThemes(_ d: UserDefaults) -> [ThemeSpec] {
        guard let data = d.data(forKey: "customThemes"),
              let items = try? JSONSerialization.jsonObject(with: data) as? [Any] else { return [] }
        var themes: [ThemeSpec] = items.compactMap { item in
            guard let itemData = try? JSONSerialization.data(withJSONObject: item) else { return nil }
            return try? ThemeSpec.decodeLenient(itemData)
        }
        // Tek seferlik geçiş (2026-12): tutamak %100'ü yeni tabana taşındı (görünüm aynı kalır),
        // tüm temalarda kart varsayılanı Küçük ve sanatçı adı açık.
        let migrationKey = "migration.2026-12.thumbScale-small-artist"
        if !d.bool(forKey: migrationKey) {
            themes = themes.map { t in
                var t = t
                t.thumbSize = min(1.6, max(0.6, t.thumbSize / ThumbScale.size))
                t.thumbRing = min(2, max(0, t.thumbRing / ThumbScale.ring))
                t.cardScale = .small
                t.showArtist = true
                return t
            }
            if let out = try? JSONEncoder().encode(themes) { d.set(out, forKey: "customThemes") }
            d.set(true, forKey: migrationKey)
        }
        return themes
    }

    // MARK: Oturum açılışı

    private func applyLaunchAtLogin() {
        do {
            if launchAtLogin {
                try SMAppService.mainApp.register()
            } else {
                try SMAppService.mainApp.unregister()
            }
            loginError = nil
        } catch {
            loginError = L("Couldn’t change it: \(error.localizedDescription)", "Ayarlanamadı: \(error.localizedDescription)")
        }
        // Gerçek durumla eşitle
        isSyncingLogin = true
        launchAtLogin = SMAppService.mainApp.status == .enabled
        isSyncingLogin = false
        if SMAppService.mainApp.status == .requiresApproval {
            loginError = L("Allow WaveCard in System Settings › General › Login Items.", "Sistem Ayarları › Genel › Giriş Öğeleri'nden WaveCard'a izin ver.")
        }
    }
}

// MARK: - Ayarlar penceresi

struct SettingsView: View {
    @ObservedObject var settings: AppSettings
    @ObservedObject var auth: SpotifyAuth
    let openStudio: () -> Void

    var body: some View {
        Form {
            Section {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 12) {
                        ForEach(settings.availableThemes) { spec in
                            ThemeTile(spec: spec, selected: settings.themeID == spec.id) {
                                settings.themeID = spec.id
                            }
                        }
                    }
                    .padding(.vertical, 4)
                }
                HStack {
                    Text(L("Design, edit and share your own themes.", "Kendi temanı tasarla, düzenle ve paylaş."))
                        .font(.callout)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button(L("Theme Studio…", "Tema Stüdyosu…"), action: openStudio)
                }
            } header: {
                Text(L("Theme", "Tema"))
            }

            Section {
                HStack {
                    Text(L("Sensitivity", "Hassasiyet")).frame(width: 80, alignment: .leading)
                    Slider(value: $settings.sensitivity, in: 0.4...2.0)
                    Text("\(Int((settings.sensitivity * 100).rounded()))%")
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                        .frame(width: 44, alignment: .trailing)
                }
                TempoSyncRow(settings: settings)
                if !settings.tempoSync {
                    HStack {
                        Text(L("Wave speed", "Dalga hızı")).frame(width: 80, alignment: .leading)
                        Slider(value: $settings.waveSpeed, in: 0.25...2.0)
                        Text("\(Int((settings.waveSpeed * 100).rounded()))%")
                            .monospacedDigit()
                            .foregroundStyle(.secondary)
                            .frame(width: 44, alignment: .trailing)
                    }
                }
            } header: {
                Text(L("Sound", "Ses"))
            } footer: {
                Text(L("Sensitivity: how strongly the waves react to the music. With tempo sync on, faster songs make the waves flow faster; when no beat is found they use the default speed. Applies to all themes.",
                       "Hassasiyet: dalgaların müziğe ne kadar güçlü tepki vereceği. Tempo eşitleme açıkken hızlı şarkılarda dalgalar daha hızlı akar; ritim bulunamazsa varsayılan hız kullanılır. Tüm temalar için geçerlidir."))
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            SpotifySection(auth: auth)

            Section(L("General", "Genel")) {
                Picker(L("Language", "Dil"), selection: $settings.language) {
                    ForEach(AppLanguage.allCases) { Text($0.title).tag($0) }
                }
                .pickerStyle(.segmented)
                Toggle(L("Launch at login", "Oturum açıldığında başlat"), isOn: $settings.launchAtLogin)
                Toggle(L("Briefly show the card when the song changes", "Şarkı değişince kartı kısaca göster"), isOn: $settings.autoPeek)
                if let err = settings.loginError {
                    Text(err).font(.caption).foregroundStyle(.orange)
                }
                Toggle(L("Show the card when the app starts", "Uygulama açılınca kartı göster"), isOn: $settings.showCardOnLaunch)
                Toggle(L("Close the card when clicking outside", "Dışarı tıklayınca kartı kapat"), isOn: $settings.closeOnOutsideClick)
            }

            UpdatesSection(settings: settings)

            ShortcutsSection(settings: settings)

            Section {
                Picker(L("Frame rate", "Çizim hızı"), selection: $settings.performance) {
                    ForEach(PerformanceMode.allCases) { Text($0.title).tag($0) }
                }
                .pickerStyle(.segmented)
            } header: {
                Text(L("Performance", "Performans"))
            } footer: {
                Text(L("\(settings.performance.detail). In every mode, animations pause automatically when no music is playing.", "\(settings.performance.detail). Müzik çalmıyorken animasyonlar her modda otomatik olarak durur."))
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Section {
                Picker(L("Icon", "Simge"), selection: $settings.iconStyle) {
                    ForEach(MenuBarIconStyle.allCases, id: \.self) { Text($0.title).tag($0) }
                }
                .pickerStyle(.segmented)
            } header: {
                Text(L("Menu bar", "Menü çubuğu"))
            } footer: {
                Text(L("macOS redraws every copy of a menu bar icon whenever it changes. Choose “Static” for the lowest energy use; the icon already stops while the card is open.", "macOS menü çubuğu simgesinin her değişiminde ekran kopyalarını yeniden çizer. En az enerji için “Sabit”i seç; kart açıkken simge zaten durur."))
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Section(L("About", "Hakkında")) {
                LabeledContent(L("App", "Uygulama"), value: "WaveCard")
                LabeledContent(L("Version", "Sürüm"), value: AppInfo.version)
                LabeledContent(L("Created by", "Yapımcı"), value: AppInfo.creator)
            }
        }
        .formStyle(.grouped)
        .frame(width: 520)
        .id(settings.language)   // dil değişince tüm metinler yeniden kurulsun
    }
}

final class SettingsWindowController: NSObject, NSWindowDelegate {
    private var window: NSWindow?
    private let settings: AppSettings
    private let auth: SpotifyAuth
    private let openStudio: () -> Void

    init(settings: AppSettings, auth: SpotifyAuth, openStudio: @escaping () -> Void) {
        self.settings = settings
        self.auth = auth
        self.openStudio = openStudio
    }

    func show() {
        if window == nil {
            let host = NSHostingView(rootView: SettingsView(settings: settings, auth: auth, openStudio: openStudio))
            // Ekrana sığsın: içerik uzunsa form kendi içinde kayar
            let screenHeight = NSScreen.main?.visibleFrame.height ?? 900
            let height = min(host.fittingSize.height, screenHeight - 80, 820)
            let w = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 520, height: height),
                             styleMask: [.titled, .closable], backing: .buffered, defer: false)
            w.title = L("WaveCard Settings", "WaveCard Ayarları")
            w.isReleasedWhenClosed = false
            w.contentView = host
            w.delegate = self
            w.center()
            window = w
        }
        NSApp.activate(ignoringOtherApps: true)
        window?.makeKeyAndOrderFront(nil)
    }

    /// Kapanınca görünüm ağacını bellekten bırak; bir sonraki açılışta yeniden kurulur
    func windowWillClose(_ notification: Notification) {
        DispatchQueue.main.async { [weak self] in
            self?.window?.contentView = nil
            self?.window = nil
        }
    }
}

// MARK: - Uygulama bilgisi

enum AppInfo {
    static let creator = "Tuna Büyükpınar"
    static var version: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.2.0"
    }
}

// MARK: - Klavye kısayolları

/// Güncellemeler: otomatik kurulum + elle denetleme
private struct UpdatesSection: View {
    @ObservedObject var settings: AppSettings
    @ObservedObject private var updater = Updater.shared

    var body: some View {
        Section {
            Toggle(L("Install updates automatically", "Güncellemeleri otomatik yükle"), isOn: $settings.autoUpdate)
            HStack {
                Text(updater.statusText.isEmpty ? L("Version \(Updater.currentVersion)", "Sürüm \(Updater.currentVersion)") : updater.statusText)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
                Spacer()
                if case .checking = updater.status { ProgressView().controlSize(.small) }
                if case .downloading = updater.status { ProgressView().controlSize(.small) }
                if case .available = updater.status, let r = updater.pendingRelease, !settings.autoUpdate {
                    Button(L("Install", "Yükle")) { updater.install(r, userInitiated: true) }
                        .buttonStyle(.borderedProminent)
                }
                Button(L("Check Now", "Şimdi Denetle")) { updater.check(userInitiated: true) }
            }
        } header: {
            Text(L("Updates", "Güncellemeler"))
        } footer: {
            Text(L("WaveCard checks GitHub every few hours. New versions are installed while the card is closed, then WaveCard relaunches. macOS may ask for permissions again after an update.",
                   "WaveCard birkaç saatte bir GitHub'ı denetler. Yeni sürüm kart kapalıyken kurulur ve WaveCard yeniden açılır. Güncellemeden sonra macOS izinleri yeniden sorabilir."))
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }
}

/// "Dalgalar tempoyu izlesin" + canlı BPM
private struct TempoSyncRow: View {
    @ObservedObject var settings: AppSettings
    @ObservedObject private var info = TempoInfo.shared

    var body: some View {
        Toggle(isOn: $settings.tempoSync) {
            VStack(alignment: .leading, spacing: 2) {
                Text(L("Waves follow the song's tempo (BPM)", "Dalgalar şarkının temposunu (BPM) izlesin"))
                if settings.tempoSync {
                    Text(info.bpm.map { L("Now: \($0) BPM", "Şu an: \($0) BPM") }
                         ?? L("No beat detected — default speed", "Ritim algılanmadı — varsayılan hız"))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }
            }
        }
    }
}

private struct ShortcutsSection: View {
    @ObservedObject var settings: AppSettings

    var body: some View {
        Section {
            Toggle(L("System-wide shortcuts", "Sistem geneli kısayollar"), isOn: $settings.hotkeyEnabled)
            ForEach(ShortcutAction.allCases) { action in
                HStack {
                    Text(action.title)
                    if settings.shortcutConflicts.contains(action.rawValue) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .foregroundStyle(.orange)
                            .help(L("This shortcut is already used by another app or the system", "Bu kısayol başka bir uygulama ya da sistem tarafından kullanılıyor"))
                    }
                    Spacer()
                    ShortcutRecorder(
                        combo: settings.combo(for: action),
                        onChange: { settings.setCombo($0, for: action) },
                        onRecording: { settings.recordingShortcut = $0 })
                        .frame(width: 132, height: 24)
                    Button {
                        settings.setCombo(nil, for: action)
                    } label: {
                        Image(systemName: "xmark.circle.fill").foregroundStyle(.tertiary)
                    }
                    .buttonStyle(.borderless)
                    .opacity(settings.combo(for: action) == nil ? 0 : 1)
                    .disabled(settings.combo(for: action) == nil)
                    .help(L("Remove shortcut", "Kısayolu kaldır"))
                }
                .disabled(!settings.hotkeyEnabled)
            }
        } header: {
            Text(L("Keyboard Shortcuts", "Klavye Kısayolları"))
        } footer: {
            Text(L("Click a box and press the new shortcut (with ⌘, ⌃ or ⌥; F keys work alone). ⎋ cancels, ⌫ clears. While the card is open: Space play/pause · ←/→ 10 s · ↑/↓ volume · ⎋ close.", "Kutuya tıkla ve yeni kısayolu bas (⌘, ⌃ ya da ⌥ ile birlikte; F tuşları tek başına olabilir). ⎋ vazgeçer, ⌫ siler. Kart açıkken ayrıca: Boşluk oynat/duraklat · ←/→ 10 sn · ↑/↓ ses · ⎋ kapat."))
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }
}

/// AppKit kayıt alanının SwiftUI sarmalayıcısı
private struct ShortcutRecorder: NSViewRepresentable {
    let combo: KeyCombo?
    let onChange: (KeyCombo?) -> Void
    let onRecording: (Bool) -> Void

    func makeNSView(context: Context) -> ShortcutRecorderView {
        let view = ShortcutRecorderView()
        view.combo = combo
        view.onChange = onChange
        view.onRecordingChange = onRecording
        return view
    }

    func updateNSView(_ view: ShortcutRecorderView, context: Context) {
        view.onChange = onChange
        view.onRecordingChange = onRecording
        if !view.recording { view.combo = combo }
    }
}

// MARK: - Spotify bağlantısı

private struct SpotifySection: View {
    @ObservedObject var auth: SpotifyAuth

    var body: some View {
        Section {
            HStack(spacing: 8) {
                Circle().fill(dotColor).frame(width: 8, height: 8)
                Text(statusText).lineLimit(2)
                Spacer()
                switch auth.status {
                case .connected:
                    Button(L("Disconnect", "Bağlantıyı Kes")) { auth.disconnect() }
                case .connecting:
                    ProgressView().controlSize(.small)
                    Button(L("Cancel", "Vazgeç")) { auth.disconnect() }
                default:
                    Button(L("Connect", "Bağlan")) { auth.connect() }
                        .buttonStyle(.borderedProminent)
                        .disabled(auth.clientID.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            if auth.isConnected && !auth.canControlPlayback {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Image(systemName: "arrow.triangle.2.circlepath").foregroundStyle(.orange)
                    Text(L("Reconnect once so tracks you pick from the list play without bringing Spotify to the front.",
                           "Listeden seçtiğin şarkıların Spotify'ı öne getirmeden çalması için bir kez yeniden bağlan."))
                        .font(.caption)
                    Spacer()
                    Button(L("Reconnect", "Yeniden Bağlan")) { auth.disconnect(); auth.connect() }
                        .controlSize(.small)
                }
            }
            TextField("Client ID", text: $auth.clientID, prompt: Text(L("Copy from the developer dashboard", "Geliştirici panelinden kopyala")))
                .font(.system(size: 12, design: .monospaced))
            HStack {
                Text("Redirect URI")
                Spacer()
                Text(SpotifyConfig.redirectURI)
                    .font(.system(size: 12, design: .monospaced))
                    .foregroundStyle(.secondary)
                    .textSelection(.enabled)
                Button {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(SpotifyConfig.redirectURI, forType: .string)
                } label: {
                    Image(systemName: "doc.on.doc")
                }
                .buttonStyle(.borderless)
                .help(L("Copy", "Kopyala"))
            }
            Button(L("Open Spotify Developer Dashboard", "Spotify Geliştirici Paneli'ni Aç")) { NSWorkspace.shared.open(SpotifyConfig.dashboardURL) }
        } header: {
            Text("Spotify")
        } footer: {
            Text(L("One-time setup to show playlists: 1) In the dashboard, choose “Create app” and select Web API. 2) Add the Redirect URI above exactly as shown. 3) Paste the Client ID here and press Connect. Spotify requires the owner of a developer app to have Premium.", "Çalma listesini göstermek için bir kerelik kurulum: 1) Panelde “Create app” ile bir uygulama oluştur ve Web API'yi seç. 2) Yukarıdaki Redirect URI'yi birebir ekle. 3) Client ID'yi buraya yapıştırıp Bağlan'a bas. Spotify, geliştirici uygulamalarında hesap sahibinin Premium olmasını istiyor."))
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }

    private var dotColor: Color {
        switch auth.status {
        case .connected: return .green
        case .connecting: return .yellow
        case .failed: return .red
        default: return .secondary
        }
    }

    private var statusText: String {
        switch auth.status {
        case .notConfigured: return L("No Client ID entered", "Client ID girilmedi")
        case .disconnected: return L("Not connected", "Bağlı değil")
        case .connecting: return L("Waiting for approval in the browser…", "Tarayıcıda onay bekleniyor…")
        case .connected(let name): return name.isEmpty ? L("Connected", "Bağlı") : L("Connected: \(name)", "Bağlı: \(name)")
        case .failed(let m): return m
        }
    }
}

// MARK: - Tema kutucuğu

struct ThemeTile: View {
    let spec: ThemeSpec
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 8) {
                ThemePreview(spec: spec)
                    .frame(width: 140, height: 140 * spec.cardSize.height / spec.cardSize.width)
                    .frame(height: 84)
                HStack(spacing: 4) {
                    if spec.isBuiltIn {
                        Image(systemName: "lock.fill").font(.system(size: 8)).foregroundStyle(.tertiary)
                    }
                    Text(spec.displayName)
                        .font(.system(size: 12, weight: selected ? .semibold : .regular))
                        .lineLimit(1)
                }
                .frame(width: 140)
            }
            .padding(8)
            .background(RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(selected ? Color.accentColor.opacity(0.12) : Color.clear))
            .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous)
                .strokeBorder(selected ? Color.accentColor : Color.secondary.opacity(0.25), lineWidth: selected ? 2 : 1))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// Temanın küçük, sabit bir çizimi: düzeni, renkleri, arka planı ve dalga stilini yansıtır
struct ThemePreview: View {
    let spec: ThemeSpec

    var body: some View {
        Canvas { ctx, size in
            ThemePreview.draw(&ctx, size: size, spec: spec)
        }
    }

    private static func draw(_ ctx: inout GraphicsContext, size: CGSize, spec: ThemeSpec) {
        let w = Double(size.width), h = Double(size.height)
        let radius = Double(spec.scaledCornerRadius / spec.cardSize.width) * w
        let card = Path(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: radius, style: .continuous)

        // Arka plan
        let bg: GraphicsContext.Shading
        switch spec.background {
        case .mesh:
            bg = .linearGradient(Gradient(colors: [Color(red: 0.55, green: 0.2, blue: 0.45), Color(red: 0.2, green: 0.15, blue: 0.5), Color(red: 0.08, green: 0.05, blue: 0.12)]),
                                 startPoint: .zero, endPoint: CGPoint(x: w, y: h))
        case .artSharp, .artBlurred:
            bg = .linearGradient(Gradient(colors: [Color(red: 0.42, green: 0.2, blue: 0.16), Color(red: 0.08, green: 0.05, blue: 0.08)]),
                                 startPoint: .zero, endPoint: CGPoint(x: w, y: h))
        case .glass:
            bg = .linearGradient(Gradient(colors: [Color(white: 0.45), Color(white: 0.25)]),
                                 startPoint: .zero, endPoint: CGPoint(x: w, y: h))
        case .solid:
            bg = .color(Color(rgb: spec.backgroundColor1))
        case .gradient:
            bg = .linearGradient(Gradient(colors: [Color(rgb: spec.backgroundColor1), Color(rgb: spec.backgroundColor2)]),
                                 startPoint: .zero, endPoint: CGPoint(x: w, y: h))
        }
        ctx.fill(card, with: bg)
        ctx.fill(card, with: .color(.black.opacity(spec.backgroundDim * 0.6)))
        if spec.borderOpacity > 0.01 {
            ctx.stroke(card, with: .color(.white.opacity(spec.borderOpacity * 2)), lineWidth: 0.5)
        }

        let isOneUI = spec.layout == .oneUI
        let left = w * 0.08, right = w * 0.92
        let lineY = isOneUI ? h * 0.5 : h * 0.66
        let thumbX = left + (right - left) * 0.6
        let palette = Palette.fallback

        // Dalgalar
        if spec.waveStyle != .line {
            var screen = ctx
            screen.blendMode = .screen
            for i in [3, 2, 0, 1] where spec.visibleWaves[i] {
                var p = Path()
                p.move(to: CGPoint(x: left, y: lineY))
                for s in 0...40 {
                    let t: Double = Double(s) / 40
                    let x: Double = left + t * (thumbX - left)
                    let fi: Double = Double(i)
                    let raw: Double = sin(2.0 * Double.pi * (1.1 + fi * 0.45) * t + fi * 1.7)
                    let hill: Double = pow(max(0.0, raw), 1.3) * sin(Double.pi * t)
                    p.addLine(to: CGPoint(x: x, y: lineY - h * 0.16 * spec.waveHeight * hill))
                }
                p.closeSubpath()
                screen.fill(p, with: .color(Color(rgb: spec.waveColor(i, palette: palette), opacity: 0.9)))
            }
        }
        if spec.waveStyle != .filled {
            for i in 0..<4 where spec.visibleWaves[i] {
                var p = Path()
                for s in 0...40 {
                    let t: Double = Double(s) / 40
                    let x: Double = left + t * (thumbX - left)
                    let fi: Double = Double(i)
                    let wave: Double = 0.5 + 0.5 * sin(2.0 * Double.pi * (1.0 + fi * 0.6) * t + fi)
                    let y: Double = lineY - h * 0.2 * spec.waveHeight * sin(Double.pi * t) * wave
                    if s == 0 { p.move(to: CGPoint(x: x, y: y)) } else { p.addLine(to: CGPoint(x: x, y: y)) }
                }
                ctx.stroke(p, with: .color(Color(rgb: spec.waveColor(i, palette: palette))), lineWidth: 1.2 * spec.lineWidth)
            }
        }

        // Çizgi + tutamak
        var played = Path()
        played.move(to: CGPoint(x: left, y: lineY)); played.addLine(to: CGPoint(x: thumbX, y: lineY))
        ctx.stroke(played, with: .color(.white), style: StrokeStyle(lineWidth: 1.6, lineCap: .round))
        var rest = Path()
        rest.move(to: CGPoint(x: thumbX + 6, y: lineY)); rest.addLine(to: CGPoint(x: right, y: lineY))
        ctx.stroke(rest, with: .color(.white.opacity(0.35)), style: StrokeStyle(lineWidth: 1.4, lineCap: .round))
        let tr = 4.0 * spec.thumbSize * ThumbScale.size
        let thumb = Color(rgb: spec.resolvedThumbColor(palette: palette))
        if spec.thumbRing > 0.1 {
            ctx.fill(Path(ellipseIn: CGRect(x: thumbX - tr, y: lineY - tr, width: 2 * tr, height: 2 * tr)), with: .color(.white))
        }
        let ir = spec.thumbRing > 0.1 ? tr * 0.7 : tr
        ctx.fill(Path(ellipseIn: CGRect(x: thumbX - ir, y: lineY - ir, width: 2 * ir, height: 2 * ir)), with: .color(thumb))

        // Kontrol butonları
        let cy = isOneUI ? h * 0.79 : h * 0.86
        let cr = isOneUI ? h * 0.13 : h * 0.07
        for dx in [-1.0, 0, 1] {
            let cx = w / 2 + dx * (isOneUI ? w * 0.17 : w * 0.11)
            let rect = CGRect(x: cx - cr, y: cy - cr, width: 2 * cr, height: 2 * cr)
            if spec.buttonShape == .circle {
                ctx.fill(Path(ellipseIn: rect), with: .color(.white.opacity(0.15)))
            }
            ctx.fill(Path(ellipseIn: rect.insetBy(dx: cr * 0.62, dy: cr * 0.62)), with: .color(.white.opacity(0.9)))
        }

        // Başlık çubuğu
        let ty = isOneUI ? h * 0.32 : h * 0.3
        let tw = w * (isOneUI ? 0.4 : 0.35)
        let tx = isOneUI ? (w - tw) / 2 : w * 0.2
        ctx.fill(Path(roundedRect: CGRect(x: tx, y: ty - 2.5, width: tw, height: 5), cornerRadius: 2.5),
                 with: .color(.white.opacity(0.85)))
    }
}
