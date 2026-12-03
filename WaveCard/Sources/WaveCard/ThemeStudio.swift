import AppKit
import SwiftUI
import UniformTypeIdentifiers

// MARK: - Tema Stüdyosu
//
// Tasarım ilkeleri:
// • Doğrudan etkileşim: ortadaki kart gerçek; müzikle (ya da demo ritimle) canlı hareket eder.
// • Kaydet butonu yok: her şey otomatik kaydedilir; güvenlik ağı geri al / ileri al ve L("Revert to Original", "Orijinale Dön").
// • Hazır temalar kilitli: kazara bozulmaz; yaratıcı araçlar gerekirse kendiliğinden kopya açar.
// • Az ama daha iyi: her ayar tek bir yerde; seçenek yalnızca anlamlı olduğunda görünür.

enum StageBackdrop: String, CaseIterable, Identifiable {
    case dark, light, desktop
    var id: String { rawValue }
    var symbol: String {
        switch self {
        case .dark: return "moon.fill"
        case .light: return "sun.max.fill"
        case .desktop: return "photo"
        }
    }
    var help: String {
        switch self {
        case .dark: return L("Dark stage", "Koyu sahne")
        case .light: return L("Light stage", "Açık sahne")
        case .desktop: return L("Desktop wallpaper", "Masaüstü duvar kağıdı")
        }
    }
}

/// Stüdyo oturumu: geçmiş, karşılaştırma, sahne ve demo ayarları
final class StudioState: ObservableObject {
    /// Bu oturumda düzenlenen temaların ilk halleri (L("Revert to Original", "Orijinale Dön") ve L("Compare", "Karşılaştır") için)
    @Published var originals: [String: ThemeSpec] = [:]
    @Published private(set) var undoStacks: [String: [ThemeSpec]] = [:]
    @Published private(set) var redoStacks: [String: [ThemeSpec]] = [:]
    @Published var comparing = false
    @Published var backdrop: StageBackdrop = .dark
    @Published var demoEnabled = false { didSet { onDemoChange?(demoEnabled) } }
    @Published var toast: String?

    var onDemoChange: ((Bool) -> Void)?
    private var lastEdit: [String: Date] = [:]

    lazy var desktopImage: NSImage? = {
        guard let screen = NSScreen.main, let url = NSWorkspace.shared.desktopImageURL(for: screen) else { return nil }
        return NSImage(contentsOf: url)
    }()

    func canUndo(_ id: String) -> Bool { !(undoStacks[id] ?? []).isEmpty }
    func canRedo(_ id: String) -> Bool { !(redoStacks[id] ?? []).isEmpty }

    /// Değişiklikten önceki hali geçmişe yazar. Kaydırıcı sürüklemeleri tek adımda birleşir.
    func record(_ s: ThemeSpec, coalesce: Bool) {
        if originals[s.id] == nil { originals[s.id] = s }
        let now = Date()
        if !coalesce || now.timeIntervalSince(lastEdit[s.id] ?? .distantPast) > 0.6 {
            var stack = undoStacks[s.id] ?? []
            stack.append(s)
            if stack.count > 120 { stack.removeFirst() }
            undoStacks[s.id] = stack
        }
        lastEdit[s.id] = coalesce ? now : .distantPast
        redoStacks[s.id] = []
    }

    func undo(_ settings: AppSettings) {
        let current = settings.theme
        guard var stack = undoStacks[current.id], let previous = stack.popLast() else { return }
        undoStacks[current.id] = stack
        redoStacks[current.id, default: []].append(current)
        lastEdit[current.id] = .distantPast
        withAnimation(.snappy) { settings.update(previous) }
    }

    func redo(_ settings: AppSettings) {
        let current = settings.theme
        guard var stack = redoStacks[current.id], let next = stack.popLast() else { return }
        redoStacks[current.id] = stack
        undoStacks[current.id, default: []].append(current)
        lastEdit[current.id] = .distantPast
        withAnimation(.snappy) { settings.update(next) }
    }

    func showToast(_ text: String) {
        withAnimation(.spring(response: 0.35, dampingFraction: 0.8)) { toast = text }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.8) { [weak self] in
            guard let self, self.toast == text else { return }
            withAnimation(.easeOut(duration: 0.25)) { self.toast = nil }
        }
    }
}

/// Inspector bağlamaları: her değişiklik aktif kullanıcı temasına yazılır (geçmişe kaydedilerek)
struct ThemeBinder {
    let settings: AppSettings
    let studio: StudioState

    var spec: ThemeSpec { settings.theme }

    /// Hazır bir temada değişiklik yapılırsa: hazır tema korunur, değişiklik otomatik açılan
    /// kişisel kopyaya yazılır (kullanıcı hiçbir zaman kilitli bir panelle karşılaşmaz).
    func modify(coalesce: Bool = true, newName: String? = nil, _ change: (inout ThemeSpec) -> Void) {
        var s = settings.theme
        if s.isBuiltIn {
            var trial = s
            change(&trial)
            guard trial != s else { return }            // gerçek bir değişiklik yoksa kopya açma
            s = settings.duplicate(s)
            if let newName {
                s.name = settings.uniqueName(newName)
                settings.update(s)
            }
            studio.showToast(L("Built-in theme kept intact · changes are saved to “\(s.name)”", "Hazır tema korunuyor · değişiklikler “\(s.name)” kopyasına kaydediliyor"))
        }
        let before = s
        change(&s)
        guard s != before else { return }
        studio.record(before, coalesce: coalesce)
        settings.update(s)
    }

    func callAsFunction<T>(_ kp: WritableKeyPath<ThemeSpec, T>) -> Binding<T> {
        Binding(get: { settings.theme[keyPath: kp] },
                set: { v in modify { $0[keyPath: kp] = v } })
    }

    func color(_ kp: WritableKeyPath<ThemeSpec, RGB>) -> Binding<Color> {
        Binding(get: { Color(rgb: settings.theme[keyPath: kp]) },
                set: { c in modify { $0[keyPath: kp] = RGB(c) } })
    }
}

/// Stüdyonun yaratıcı eylemleri
struct StudioActions {
    let settings: AppSettings
    let studio: StudioState
    let np: NowPlaying
    let exportAction: (ThemeSpec) -> Void
    let importAction: () -> Void

    var binder: ThemeBinder { ThemeBinder(settings: settings, studio: studio) }

    /// Temaya uygular; hazır tema seçiliyse otomatik kişisel kopya açılır. Değişiklik olduysa true.
    @discardableResult
    func applyEditable(newName: String? = nil, _ change: (inout ThemeSpec) -> Void) -> Bool {
        let before = settings.theme
        withAnimation(.snappy) { binder.modify(coalesce: false, newName: newName, change) }
        return settings.theme != before
    }

    /// Renkler her şarkıda kapaktan gelsin (dinamik)
    func followArtwork() {
        var probe = settings.theme
        ThemeGenerator.followArtwork(&probe)
        guard probe.waveColors != settings.theme.waveColors || probe.thumbColor != settings.theme.thumbColor else {
            studio.showToast(L("“\(settings.theme.displayName)” already follows every song’s artwork ✓", "“\(settings.theme.displayName)” zaten her şarkının kapağını takip ediyor ✓"))
            return
        }
        applyEditable(newName: L("Artwork Follower", "Kapak Takipçisi")) { ThemeGenerator.followArtwork(&$0) }
        studio.showToast(L("Colors now follow every song’s artwork", "Renkler artık her şarkının kapağını takip ediyor"))
    }

    /// Şu anki kapağın renklerini kalıcı yap (sabit) + kapağa uygun koyu gradyan zemin
    func freezeArtwork() {
        let palette = np.palette
        applyEditable(newName: np.title.isEmpty ? L("Artwork Theme", "Kapak Teması") : np.title) {
            ThemeGenerator.applyArtwork(&$0, palette: palette)
        }
        studio.showToast(L("This artwork’s colors are pinned", "Bu kapağın renkleri sabitlendi"))
    }

    func surprise() {
        applyEditable(newName: ThemeGenerator.names.randomElement()) { ThemeGenerator.surprise(&$0) }
    }

    /// Bass kapağı takip ediyorsa uyum da her şarkıda kapaktan yeniden hesaplanır;
    /// Bass sabit bir renkse uyum da sabit renklerle kurulur.
    func harmony(_ h: Harmony) {
        let spec = settings.theme
        if spec.waveColors.first?.followsArtwork ?? true {
            applyEditable { ThemeGenerator.followHarmony(&$0, harmony: h) }
            studio.showToast(L("\(h.title) harmony · follows every song’s artwork", "\(h.title) uyum · her şarkının kapağına göre"))
        } else {
            let base = spec.waveColor(0, palette: np.palette)
            applyEditable { ThemeGenerator.applyHarmony(&$0, harmony: h, base: base) }
            studio.showToast(L("\(h.title) harmony applied", "\(h.title) uyum uygulandı"))
        }
    }

    func copyShareCode(_ spec: ThemeSpec) {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(ThemeGenerator.shareCode(spec), forType: .string)
        studio.showToast(L("Theme code copied to the clipboard", "Tema kodu panoya kopyalandı"))
    }

    func pasteShareCode() {
        guard let text = NSPasteboard.general.string(forType: .string),
              let data = ThemeGenerator.decodeShare(text),
              let spec = try? settings.importTheme(data: data) else {
            studio.showToast(L("No valid theme code on the clipboard", "Panoda geçerli bir tema kodu yok"))
            return
        }
        studio.showToast(L("Added “\(spec.name)”", "“\(spec.name)” eklendi"))
    }

    func undo() { studio.undo(settings) }
    func redo() { studio.redo(settings) }

    func revert() {
        let id = settings.theme.id
        guard let original = studio.originals[id] else { return }
        binder.modify(coalesce: false) { $0 = original }
        studio.showToast(L("Reverted to the original", "Orijinal hale dönüldü"))
    }
}

// MARK: - Pencere

final class ThemeStudioController: NSObject, NSWindowDelegate {
    private var window: NSWindow?
    private let settings: AppSettings
    private let np: NowPlaying
    private let output: AudioOutputInfo
    private let engine: WaveEngine
    private let studio = StudioState()

    init(settings: AppSettings, np: NowPlaying, output: AudioOutputInfo, engine: WaveEngine) {
        self.settings = settings
        self.np = np
        self.output = output
        self.engine = engine
        super.init()
        studio.onDemoChange = { [weak self] on in
            guard let self else { return }
            self.engine.demoMode = on && (self.window?.isVisible ?? false)
        }
    }

    func show() {
        if window == nil {
            let actions = StudioActions(
                settings: settings, studio: studio, np: np,
                exportAction: { [weak self] spec in self?.export(spec) },
                importAction: { [weak self] in self?.importThemes() })
            let root = ThemeStudioView(settings: settings, np: np, output: output, studio: studio,
                                       engine: engine, actions: actions)
            let host = NSHostingView(rootView: root)
            let w = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1240, height: 800),
                             styleMask: [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView],
                             backing: .buffered, defer: false)
            w.title = L("Theme Studio", "Tema Stüdyosu")
            w.titleVisibility = .hidden
            w.titlebarAppearsTransparent = true
            w.minSize = NSSize(width: 1100, height: 700)
            w.isReleasedWhenClosed = false
            w.contentView = host
            w.delegate = self
            w.setFrameAutosaveName("ThemeStudio")
            if !w.setFrameUsingName("ThemeStudio") { w.center() }
            window = w
        }
        engine.beginReveal()
        Activity.shared.poke()
        NSApp.activate(ignoringOtherApps: true)
        window?.makeKeyAndOrderFront(nil)
        engine.demoMode = studio.demoEnabled
    }

    func windowWillClose(_ notification: Notification) {
        engine.demoMode = false
        studio.comparing = false
        // Görünüm ağacını bellekten bırak (geçmiş StudioState'te korunur)
        DispatchQueue.main.async { [weak self] in
            self?.window?.contentView = nil
            self?.window = nil
        }
    }

    private static let themeType = UTType(filenameExtension: "wavetheme") ?? .json

    func export(_ spec: ThemeSpec) {
        let panel = NSSavePanel()
        panel.title = L("Export Theme", "Temayı Dışa Aktar")
        panel.nameFieldStringValue = "\(spec.name).wavetheme"
        panel.allowedContentTypes = [Self.themeType]
        panel.canCreateDirectories = true
        guard panel.runModal() == .OK, let url = panel.url else { return }
        do {
            try spec.encoded().write(to: url)
            studio.showToast(L("Exported", "Dışa aktarıldı"))
        } catch {
            NSAlert(error: error).runModal()
        }
    }

    func importThemes() {
        let panel = NSOpenPanel()
        panel.title = L("Import Theme", "Tema İçe Aktar")
        panel.allowedContentTypes = [Self.themeType, .json]
        panel.allowsMultipleSelection = true
        guard panel.runModal() == .OK else { return }
        for url in panel.urls {
            do {
                try settings.importTheme(from: url)
            } catch {
                let alert = NSAlert()
                alert.messageText = L("Couldn’t open “\(url.lastPathComponent)”", "“\(url.lastPathComponent)” açılamadı")
                alert.informativeText = L("This file isn’t a valid WaveCard theme.", "Bu dosya geçerli bir WaveCard teması değil.")
                alert.runModal()
            }
        }
    }
}

struct ThemeStudioView: View {
    @ObservedObject var settings: AppSettings
    @ObservedObject var np: NowPlaying
    @ObservedObject var output: AudioOutputInfo
    @ObservedObject var studio: StudioState
    let engine: WaveEngine
    let actions: StudioActions

    var body: some View {
        HStack(spacing: 0) {
            StudioSidebar(settings: settings, actions: actions)
                .frame(width: 236)
            Divider()
            StudioStage(settings: settings, np: np, output: output, studio: studio, engine: engine, actions: actions)
                .frame(minWidth: 520, maxWidth: .infinity, maxHeight: .infinity)
            Divider()
            StudioInspector(settings: settings, studio: studio, np: np, actions: actions)
                .frame(width: 352)
        }
        .frame(minWidth: 1100, minHeight: 700)
        .ignoresSafeArea()
        .id(settings.language)   // dil değişince tüm metinler yeniden kurulsun
    }
}

// MARK: - Kenar çubuğu: temalar

private struct StudioSidebar: View {
    @ObservedObject var settings: AppSettings
    let actions: StudioActions

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 2) {
                    sectionLabel(L("Built-in", "Hazır"))
                    ForEach(ThemeSpec.builtIns) { row($0) }

                    sectionLabel(L("My Themes", "Temalarım")).padding(.top, 16)
                    if settings.customThemes.isEmpty {
                        Text(L("Duplicate a built-in theme, press Surprise, or create one from the artwork.", "Bir hazır temayı çoğalt, Şaşırt'a bas ya da kapaktan tema oluştur."))
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 6)
                    }
                    ForEach(settings.customThemes) { row($0) }
                }
                .padding(.horizontal, 10)
                .padding(.top, 52)       // başlık çubuğu payı (trafik ışıkları)
                .padding(.bottom, 12)
            }
            Divider()
            HStack(spacing: 2) {
                Menu {
                    ForEach(ThemeSpec.builtIns) { base in
                        Button(L("From \(base.displayName)", "\(base.displayName) temasından")) { settings.duplicate(base) }
                    }
                    Divider()
                    Button(L("From the selected theme", "Seçili temadan")) { settings.duplicate(settings.theme) }
                    Button(L("Following the artwork", "Kapağı takip eden")) { actions.followArtwork() }
                    Button(L("From this artwork’s colors", "Bu kapağın renklerinden")) { actions.freezeArtwork() }
                    Button(L("Surprise me", "Şaşırt beni")) { actions.surprise() }
                } label: {
                    Image(systemName: "plus")
                }
                .menuStyle(.borderlessButton)
                .menuIndicator(.hidden)
                .fixedSize()
                .help(L("New theme", "Yeni tema"))

                Menu {
                    Button(L("Import from File…", "Dosyadan İçe Aktar…"), action: actions.importAction)
                    Button(L("Paste Theme Code from Clipboard", "Panodaki Tema Kodunu Yapıştır"), action: actions.pasteShareCode)
                } label: {
                    Image(systemName: "square.and.arrow.down")
                }
                .menuStyle(.borderlessButton)
                .menuIndicator(.hidden)
                .fixedSize()
                .help(L("Import", "İçe aktar"))
                .padding(.leading, 8)
                Spacer()
                Text(L("\(ThemeSpec.builtIns.count + settings.customThemes.count) themes", "\(ThemeSpec.builtIns.count + settings.customThemes.count) tema"))
                    .font(.system(size: 10.5))
                    .foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 14)
            .frame(height: 38)
        }
        .background(VisualEffectBlur(material: .sidebar))
    }

    private func sectionLabel(_ text: String) -> some View {
        Text(text)
            .font(.system(size: 11, weight: .semibold))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 8)
            .padding(.bottom, 4)
    }

    private func row(_ spec: ThemeSpec) -> some View {
        let selected = settings.themeID == spec.id
        return Button {
            withAnimation(.snappy) { settings.themeID = spec.id }
        } label: {
            HStack(spacing: 10) {
                ThemePreview(spec: spec)
                    .frame(width: 54, height: 54 * spec.cardSize.height / spec.cardSize.width)
                    .frame(width: 54, height: 32)
                VStack(alignment: .leading, spacing: 1) {
                    Text(spec.displayName)
                        .font(.system(size: 13, weight: selected ? .semibold : .regular))
                        .lineLimit(1)
                    Text(spec.isBuiltIn
                         ? "\(spec.waveStyle.title) · \(spec.background.title)"
                         : "\(spec.layout.title) · \(spec.waveStyle.title) · \(spec.background.title)")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                Spacer(minLength: 0)
                if spec.isBuiltIn {
                    Image(systemName: "lock.fill")
                        .font(.system(size: 9))
                        .foregroundStyle(.tertiary)
                }
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 6)
            .background(RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(selected ? Color.accentColor.opacity(0.2) : Color.clear))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .contextMenu {
            Button(L("Duplicate", "Çoğalt")) { settings.duplicate(spec) }
            Button(L("Copy Theme Code", "Tema Kodunu Kopyala")) { actions.copyShareCode(spec) }
            Button(L("Export…", "Dışa Aktar…")) { actions.exportAction(spec) }
            if !spec.isBuiltIn {
                Divider()
                Button(L("Delete", "Sil"), role: .destructive) { settings.delete(spec.id) }
            }
        }
    }
}

// MARK: - Sahne: gerçek, canlı kart

private struct StudioStage: View {
    @ObservedObject var settings: AppSettings
    @ObservedObject var np: NowPlaying
    @ObservedObject var output: AudioOutputInfo
    @ObservedObject var studio: StudioState
    let engine: WaveEngine
    let actions: StudioActions

    var body: some View {
        let live = settings.theme
        // Basılı tutarken düzenlemeden önceki hali göster
        let spec = (studio.comparing ? studio.originals[live.id] : nil) ?? live
        return GeometryReader { geo in
            let card = spec.cardSize
            let scale = max(0.3, min(1, (geo.size.width - 96) / card.width, (geo.size.height - 290) / card.height))
            ZStack {
                backdrop(geo.size)
                VStack(spacing: 0) {
                    StageToolbar(studio: studio, actions: actions)
                        .padding(.top, 18)
                    Spacer(minLength: 0)
                    ZStack(alignment: .top) {
                        ThemedCard(np: np, settings: settings, output: output, engine: engine, spec: spec, shown: true)
                            .background(
                                RoundedRectangle(cornerRadius: spec.scaledCornerRadius, style: .continuous)
                                    .fill(.black)
                                    .shadow(color: .black.opacity(0.5 * spec.shadow), radius: 26, y: 14)
                                    .opacity(spec.shadow > 0.01 ? 1 : 0)
                            )
                            .scaleEffect(scale)
                            .frame(width: card.width * scale, height: card.height * scale)
                            .animation(.spring(response: 0.45, dampingFraction: 0.85), value: spec.cardScale)
                        if studio.comparing && studio.originals[live.id] != nil {
                            Text(L("ORIGINAL", "ORİJİNAL"))
                                .font(.system(size: 10, weight: .bold))
                                .tracking(1)
                                .foregroundStyle(.white)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 4)
                                .background(Capsule().fill(Color.accentColor))
                                .offset(y: -12)
                                .transition(.scale.combined(with: .opacity))
                        }
                    }
                    caption.padding(.top, 24)
                    Spacer(minLength: 0)
                    if live.isBuiltIn {
                        lockedBar(live)
                            .padding(.bottom, 28)
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .animation(.spring(response: 0.4, dampingFraction: 0.9), value: live.isBuiltIn)
                .animation(.spring(response: 0.3, dampingFraction: 0.8), value: studio.comparing)

                if let toast = studio.toast {
                    VStack {
                        Spacer()
                        Text(toast)
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 8)
                            .background(.regularMaterial, in: Capsule())
                            .environment(\.colorScheme, .dark)
                            .padding(.bottom, live.isBuiltIn ? 110 : 34)
                    }
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
        }
    }

    @ViewBuilder private func backdrop(_ size: CGSize) -> some View {
        switch studio.backdrop {
        case .dark:
            ZStack {
                LinearGradient(colors: [Color(white: 0.13), Color(white: 0.07)], startPoint: .top, endPoint: .bottom)
                RadialGradient(colors: [Color(rgb: np.palette[0], opacity: 0.22), .clear],
                               center: .center, startRadius: 0, endRadius: 460)
            }
        case .light:
            ZStack {
                LinearGradient(colors: [Color(white: 0.95), Color(white: 0.84)], startPoint: .top, endPoint: .bottom)
                RadialGradient(colors: [Color(rgb: np.palette[0], opacity: 0.16), .clear],
                               center: .center, startRadius: 0, endRadius: 460)
            }
        case .desktop:
            if let image = studio.desktopImage {
                Image(nsImage: image)
                    .resizable()
                    .aspectRatio(contentMode: .fill)
                    .frame(width: size.width, height: size.height)
                    .clipped()
            } else {
                LinearGradient(colors: [Color(white: 0.13), Color(white: 0.07)], startPoint: .top, endPoint: .bottom)
            }
        }
    }

    private var caption: some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { _ in
            HStack(spacing: 6) {
                Circle()
                    .fill(engine.usingDemo ? Color.orange : (np.isPlaying ? Color.green : Color.white.opacity(0.35)))
                    .frame(width: 6, height: 6)
                if engine.usingDemo {
                    Text(L("Demo rhythm · switches to real audio when music plays", "Demo ritim · müzik çalınca gerçek sese geçer"))
                } else if np.isPlaying {
                    Text(L("Live preview · \(np.sourceName)", "Canlı önizleme · \(np.sourceName)"))
                } else {
                    Text(L("The preview comes alive when music plays", "Müzik çaldığında önizleme canlanır"))
                }
                Text("·").opacity(0.4)
                Text(L("Changes are saved automatically", "Değişiklikler otomatik kaydedilir"))
            }
            .font(.system(size: 11, weight: .medium))
            .foregroundStyle(.white.opacity(0.75))
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(.ultraThinMaterial, in: Capsule())
            .environment(\.colorScheme, .dark)
        }
    }

    private func lockedBar(_ spec: ThemeSpec) -> some View {
        HStack(spacing: 14) {
            Image(systemName: "lock.fill")
                .font(.system(size: 15))
                .foregroundStyle(.secondary)
            VStack(alignment: .leading, spacing: 2) {
                Text(L("“\(spec.displayName)” is a built-in theme", "“\(spec.displayName)” hazır bir tema"))
                    .font(.system(size: 13, weight: .semibold))
                Text(L("Change any setting and your own copy is created; this theme stays intact.", "Bir ayarı değiştirdiğin anda kendi kopyan oluşur; bu tema bozulmaz."))
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
            }
            Button(L("Duplicate & Edit", "Çoğalt ve Düzenle")) { settings.duplicate(spec) }
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
                .keyboardShortcut("d", modifiers: .command)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 14)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .environment(\.colorScheme, .dark)
    }
}

/// Sahnenin üstünde yüzen araç çubuğu
private struct StageToolbar: View {
    @ObservedObject var studio: StudioState
    let actions: StudioActions

    var body: some View {
        HStack(spacing: 2) {
            Menu {
                Button(L("Follow Artwork — changes with every song", "Kapağı Takip Et — her şarkıda değişir"), action: actions.followArtwork)
                Button(L("Pin This Artwork", "Bu Kapağı Sabitle"), action: actions.freezeArtwork)
            } label: {
                Label(L("Artwork", "Kapaktan"), systemImage: "wand.and.stars")
            }
            .menuStyle(.borderlessButton)
            .menuIndicator(.hidden)
            .fixedSize()
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .help(L("Take colors from the artwork: follow every song or pin this one", "Renkleri kapaktan al: her şarkıda takip et ya da bu kapağı sabitle"))

            Button(action: actions.surprise) {
                Label(L("Surprise", "Şaşırt"), systemImage: "dice")
            }
            .buttonStyle(ToolPillStyle())
            .keyboardShortcut("r", modifiers: .command)
            .help(L("A harmonious random theme (⌘R)", "Uyumlu rastgele bir tema (⌘R)"))

            divider

            Picker("", selection: $studio.backdrop) {
                ForEach(StageBackdrop.allCases) { b in
                    Image(systemName: b.symbol).help(b.help).tag(b)
                }
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .fixedSize()
            .help(L("Stage background", "Sahne arka planı"))

            divider

            Toggle(isOn: $studio.demoEnabled) {
                Label("Demo", systemImage: "metronome")
            }
            .toggleStyle(.button)
            .help(L("Animate the waves with a fake rhythm when no music is playing", "Müzik çalmıyorken dalgaları sahte bir ritimle canlandır"))
        }
        .font(.system(size: 12, weight: .medium))
        .padding(5)
        .background(.regularMaterial, in: Capsule())
        .overlay(Capsule().strokeBorder(.white.opacity(0.08), lineWidth: 1))
        .environment(\.colorScheme, .dark)
    }

    private var divider: some View {
        Rectangle().fill(.white.opacity(0.12)).frame(width: 1, height: 16).padding(.horizontal, 6)
    }
}

private struct ToolPillStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(.white.opacity(0.92))
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background(Capsule().fill(.white.opacity(configuration.isPressed ? 0.18 : 0.0001)))
            .contentShape(Capsule())
            .scaleEffect(configuration.isPressed ? 0.96 : 1)
            .animation(.spring(response: 0.25, dampingFraction: 0.7), value: configuration.isPressed)
    }
}

// MARK: - Inspector

private struct StudioInspector: View {
    @ObservedObject var settings: AppSettings
    @ObservedObject var studio: StudioState
    @ObservedObject var np: NowPlaying
    let actions: StudioActions

    var body: some View {
        let spec = settings.theme
        let b = ThemeBinder(settings: settings, studio: studio)
        let original = studio.originals[spec.id]
        return VStack(spacing: 0) {
            Form {
                IdentitySection(b: b, spec: spec)
                WavesSection(b: b, spec: spec)
                ColorsSection(b: b, spec: spec, actions: actions)
                BackgroundSection(b: b, spec: spec)
                CardSection(b: b, spec: spec)
                ThumbSection(b: b, spec: spec)
                TypeSection(b: b, spec: spec)
                ButtonsSection(b: b, spec: spec)
            }
            .formStyle(.grouped)
            .padding(.top, 24)

            Divider()
            HStack(spacing: 14) {
                Button(action: actions.undo) {
                    Image(systemName: "arrow.uturn.backward")
                }
                .keyboardShortcut("z", modifiers: .command)
                .disabled(!studio.canUndo(spec.id))
                .help(L("Undo (⌘Z)", "Geri al (⌘Z)"))

                Button(action: actions.redo) {
                    Image(systemName: "arrow.uturn.forward")
                }
                .keyboardShortcut("z", modifiers: [.command, .shift])
                .disabled(!studio.canRedo(spec.id))
                .help(L("Redo (⇧⌘Z)", "İleri al (⇧⌘Z)"))

                CompareHoldButton(studio: studio, enabled: original != nil && original != spec)

                Spacer()

                Menu {
                    Button(L("Copy Theme Code", "Tema Kodunu Kopyala")) { actions.copyShareCode(spec) }
                    Button(L("Export…", "Dışa Aktar…")) { actions.exportAction(spec) }
                    Divider()
                    Button(L("Revert to Original", "Orijinale Dön"), action: actions.revert)
                        .disabled(original == nil || original == spec)
                } label: {
                    Label(L("Share", "Paylaş"), systemImage: "square.and.arrow.up")
                }
                .menuStyle(.borderlessButton)
                .fixedSize()
            }
            .buttonStyle(.borderless)
            .font(.system(size: 12, weight: .medium))
            .padding(.horizontal, 16)
            .frame(height: 44)
        }
    }
}

/// Basılı tutulduğu sürece temanın düzenleme öncesi halini gösterir
private struct CompareHoldButton: View {
    @ObservedObject var studio: StudioState
    let enabled: Bool

    var body: some View {
        Label(L("Compare", "Karşılaştır"), systemImage: studio.comparing ? "eye.fill" : "eye")
            .foregroundStyle(enabled ? (studio.comparing ? Color.accentColor : Color.primary) : Color.secondary.opacity(0.5))
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { _ in if enabled && !studio.comparing { studio.comparing = true } }
                    .onEnded { _ in studio.comparing = false })
            .help(L("Hold to show the version before editing", "Basılı tut: düzenlemeden önceki hali göster"))
    }
}

private struct SliderRow: View {
    let title: String
    let value: Binding<Double>
    let range: ClosedRange<Double>
    var format: (Double) -> String = { "\(Int(($0 * 100).rounded()))%" }

    var body: some View {
        HStack(spacing: 10) {
            Text(title).frame(width: 78, alignment: .leading)
            Slider(value: value, in: range)
            Text(format(value.wrappedValue))
                .monospacedDigit()
                .foregroundStyle(.secondary)
                .frame(width: 42, alignment: .trailing)
        }
    }
}

private struct IdentitySection: View {
    let b: ThemeBinder
    let spec: ThemeSpec

    var body: some View {
        Section {
            TextField(L("Name", "Ad"), text: b(\.name))
            Picker(L("Layout", "Düzen"), selection: b(\.layout)) {
                ForEach(ThemeLayout.allCases, id: \.self) { Text($0.title).tag($0) }
            }
            .pickerStyle(.segmented)
        } header: {
            Text(L("Theme", "Tema"))
        }
    }
}

private struct WavesSection: View {
    let b: ThemeBinder
    let spec: ThemeSpec

    var body: some View {
        Section(L("Waves", "Dalgalar")) {
            Picker(L("Style", "Stil"), selection: b(\.waveStyle)) {
                ForEach(WaveDrawStyle.allCases, id: \.self) { Text($0.title).tag($0) }
            }
            .pickerStyle(.segmented)
            HStack {
                Text(L("Visible", "Görünen"))
                Spacer()
                ForEach(0..<4, id: \.self) { i in
                    Toggle(WaveRenderer.bandNames[i], isOn: Binding(
                        get: { b.spec.visibleWaves[i] },
                        set: { v in b.modify { $0.visibleWaves[i] = v } }))
                        .toggleStyle(.button)
                        .controlSize(.small)
                }
            }
            if spec.waveStyle != .filled {
                SliderRow(title: L("Thickness", "Kalınlık"), value: b(\.lineWidth), range: 0.4...2.5)
            }
            SliderRow(title: L("Height", "Yükseklik"), value: b(\.waveHeight), range: 0.3...1.4)
            SliderRow(title: L("Speed", "Hız"), value: b(\.flowSpeed), range: 0...2.5)
            Toggle(L("Faint waves on the unplayed part", "Kalan kısımda soluk dalgalar"), isOn: b(\.ghostWaves))
            Picker(L("Flow", "Akış"), selection: b(\.flowDirection)) {
                ForEach(FlowDirection.allCases, id: \.self) { Text($0.title).tag($0) }
            }
            .pickerStyle(.segmented)
        }
    }
}

private struct ColorsSection: View {
    let b: ThemeBinder
    let spec: ThemeSpec
    let actions: StudioActions

    var body: some View {
        Section {
            // Mevcut paletin şeridi: renklerin birlikte nasıl durduğu tek bakışta
            HStack(spacing: 0) {
                ForEach(0..<4, id: \.self) { i in
                    Rectangle().fill(Color(rgb: spec.waveColor(i, palette: actions.np.palette)))
                }
            }
            .frame(height: 10)
            .clipShape(Capsule())
            .padding(.vertical, 2)

            ForEach(0..<4, id: \.self) { i in
                ColorSourceRow(
                    title: WaveRenderer.bandNames[i],
                    source: Binding(get: { b.spec.waveColors[i] },
                                    set: { v in b.modify { $0.waveColors[i] = v } }),
                    resolved: spec.waveColor(i, palette: actions.np.palette))
            }
            ColorSourceRow(title: L("Thumb", "Tutamak"), source: b(\.thumbColor),
                           resolved: spec.resolvedThumbColor(palette: actions.np.palette))
        } header: {
            HStack {
                Text(L("Colors", "Renkler"))
                Spacer()
                Menu {
                    ForEach(Harmony.allCases) { h in
                        Button { actions.harmony(h) } label: { Label(h.title, systemImage: h.symbol) }
                    }
                    Divider()
                    Button { actions.followArtwork() } label: { Label(L("Follow Artwork", "Kapağı Takip Et"), systemImage: "arrow.triangle.2.circlepath") }
                    Button { actions.freezeArtwork() } label: { Label(L("Pin This Artwork", "Bu Kapağı Sabitle"), systemImage: "pin") }
                } label: {
                    Label(L("Harmony", "Uyum"), systemImage: "paintpalette")
                }
                .menuStyle(.borderlessButton)
                .fixedSize()
                .help(L("Harmonious palette based on the Bass color", "Bass rengine göre uyumlu palet"))
            }
        } footer: {
            Text(L("Artwork: the color comes from each new song’s artwork. Clicking a color well switches to a fixed color. Harmony is based on the Bass color; if Bass follows the artwork, the harmonious palette updates with every song too.", "Kapak: renk her şarkıda yeni kapaktan alınır. Renk kutusuna tıklamak sabit renge geçirir. Uyum, Bass rengini temel alır; Bass kapağı takip ediyorsa uyumlu palet de her şarkıda yenilenir."))
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }
}

private struct ColorSourceRow: View {
    let title: String
    let source: Binding<ColorSource>
    /// Şu an ekranda görünen (çözümlenmiş) renk
    let resolved: RGB

    private var isAlbum: Bool { source.wrappedValue.followsArtwork }
    private var current: RGB {
        if case .custom(let c) = source.wrappedValue { return c }
        return resolved
    }
    private var harmonyName: String? {
        if case .albumHarmony(let h) = source.wrappedValue { return h.title }
        return nil
    }

    var body: some View {
        HStack {
            Text(title)
            if let harmonyName {
                Text(harmonyName)
                    .font(.system(size: 10, weight: .medium))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 1)
                    .background(Capsule().fill(Color.secondary.opacity(0.15)))
            }
            Spacer()
            Picker("", selection: Binding(
                get: { isAlbum },
                set: { album in source.wrappedValue = album ? .album : .custom(current) })) {
                Text(L("Artwork", "Kapak")).tag(true)
                Text(L("Custom", "Özel")).tag(false)
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .fixedSize()
            ColorPicker("", selection: Binding(
                get: { Color(rgb: current) },
                set: { source.wrappedValue = .custom(RGB($0)) }), supportsOpacity: false)
                .labelsHidden()
                .opacity(isAlbum ? 0.45 : 1)
        }
    }
}

private struct BackgroundSection: View {
    let b: ThemeBinder
    let spec: ThemeSpec

    var body: some View {
        Section {
            Picker(L("Style", "Stil"), selection: b(\.background)) {
                ForEach(BackgroundStyle.allCases, id: \.self) { Text($0.title).tag($0) }
            }
            if spec.background == .artBlurred {
                SliderRow(title: L("Blur", "Bulanıklık"), value: b(\.backgroundBlur), range: 0...40,
                          format: { "\(Int($0.rounded())) pt" })
            }
            if spec.background == .solid || spec.background == .gradient {
                ColorPicker(spec.background == .solid ? L("Color", "Renk") : L("Color 1", "Renk 1"),
                            selection: b.color(\.backgroundColor1), supportsOpacity: false)
            }
            if spec.background == .gradient {
                ColorPicker(L("Color 2", "Renk 2"), selection: b.color(\.backgroundColor2), supportsOpacity: false)
            }
            SliderRow(title: L("Dimming", "Karartma"), value: b(\.backgroundDim), range: 0...0.9)
            SliderRow(title: L("Grain", "Gren"), value: b(\.grain), range: 0...1)
        } header: {
            Text(L("Background", "Arka Plan"))
        } footer: {
            switch spec.background {
            case .glass:
                Text(L("Glass blurs the desktop behind the card and tints it slightly with the artwork color.", "Cam, kartın arkasındaki masaüstünü bulanıklaştırır ve kapağın rengiyle hafifçe tonlar."))
                    .font(.caption).foregroundStyle(.secondary)
            case .mesh:
                Text(L("Fluid creates a slowly flowing background from the artwork’s colors.", "Akışkan, kapağın renklerinden yavaşça dalgalanan bir zemin üretir."))
                    .font(.caption).foregroundStyle(.secondary)
            default:
                EmptyView()
            }
        }
    }
}

private struct CardSection: View {
    let b: ThemeBinder
    let spec: ThemeSpec

    var body: some View {
        Section(L("Card", "Kart")) {
            Picker(L("Size", "Boyut"), selection: b(\.cardScale)) {
                ForEach(CardScale.allCases, id: \.self) { Text($0.title).tag($0) }
            }
            .pickerStyle(.segmented)
            SliderRow(title: L("Corners", "Köşe"), value: b(\.cornerRadius), range: 0...Double(spec.layout.baseSize.height / 2),
                      format: { "\(Int($0.rounded())) pt" })
            SliderRow(title: L("Border", "Kenarlık"), value: b(\.borderOpacity), range: 0...0.4)
            SliderRow(title: L("Shadow", "Gölge"), value: b(\.shadow), range: 0...1)
        }
    }
}

/// `spec` parametresi yalnızca görünümün tema değişince yeniden çizilmesi için:
/// olmadan SwiftUI bölümü "değişmedi" sayıp yüzde etiketlerini güncellemiyordu.
private struct ThumbSection: View {
    let b: ThemeBinder
    let spec: ThemeSpec

    var body: some View {
        Section(L("Thumb", "Tutamak")) {
            SliderRow(title: L("Size", "Boyut"), value: b(\.thumbSize), range: 0.6...1.6)
            SliderRow(title: L("Ring", "Halka"), value: b(\.thumbRing), range: 0...2)
            SliderRow(title: L("Glow", "Parlama"), value: b(\.glow), range: 0...1.6)
        }
    }
}

private struct TypeSection: View {
    let b: ThemeBinder
    let spec: ThemeSpec

    var body: some View {
        Section(L("Text", "Yazı")) {
            Picker(L("Font", "Yazı tipi"), selection: b(\.fontStyle)) {
                ForEach(FontStyle.allCases, id: \.self) { Text($0.title).tag($0) }
            }
            .pickerStyle(.segmented)
            Toggle(L("Artist name", "Sanatçı adı"), isOn: b(\.showArtist))
            Toggle(L("App logo", "Uygulama logosu"), isOn: b(\.showAppLogo))
            Toggle(L("Show audio output", "Ses çıkışını göster"), isOn: b(\.showOutput))
            if spec.layout == .wave {
                Toggle(L("Band legend", "Bant göstergesi"), isOn: b(\.showLegend))
            }
        }
    }
}

private struct ButtonsSection: View {
    let b: ThemeBinder
    let spec: ThemeSpec

    var body: some View {
        Section(L("Buttons", "Butonlar")) {
            Picker(L("Shape", "Şekil"), selection: b(\.buttonShape)) {
                ForEach(ButtonShape.allCases, id: \.self) { Text($0.title).tag($0) }
            }
            .pickerStyle(.segmented)
            Toggle(L("Shuffle", "Karıştır"), isOn: b(\.showShuffle))
            Toggle(L("Add (+)", "Ekle (+)"), isOn: b(\.showAdd))
        }
    }
}
