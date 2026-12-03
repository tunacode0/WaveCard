import AppKit
import Darwin
import Combine
import SwiftUI

/// Pencere sürüklemeyi SwiftUI yönetir (tutamak sürüklemesiyle çakışmasın)
final class CardHostingView<Content: View>: NSHostingView<Content> {
    override var mouseDownCanMoveWindow: Bool { false }
}

final class CardPanel: NSPanel {
    override var canBecomeKey: Bool { true }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    private var panel: CardPanel!
    /// Kart görünümü yalnızca kart açıkken bellekte; kapanınca bırakılır, açılışta yeniden kurulur
    private var host: CardHostingView<CardRoot>?
    private var statusItem: NSStatusItem!
    private let menu = NSMenu()
    private var toggleItem: NSMenuItem!
    private var pinItem: NSMenuItem!

    private let settings = AppSettings()
    private let spotifyAuth = SpotifyAuth()
    private lazy var playlistStore = PlaylistStore(auth: spotifyAuth, np: nowPlaying)
    private lazy var settingsWindow = SettingsWindowController(settings: settings, auth: spotifyAuth) { [weak self] in
        self?.studio.show()
    }
    private var listShrinkWork: DispatchWorkItem?
    private var hotKeys: [HotKey] = []
    private var hotkeyObserver: AnyCancellable?
    private var peekObserver: AnyCancellable?
    /// Şarkı değişince kısa gösterim modunda mı?
    private var peeking = false
    private var peekWork: DispatchWorkItem?
    private let launchDate = Date()
    private var scrollMonitor: Any?
    private var hudWork: DispatchWorkItem?
    private var performanceObserver: AnyCancellable?
    private var languageObserver: AnyCancellable?
    private var reliefTimer: Timer?
    private lazy var studio = ThemeStudioController(settings: settings, np: nowPlaying, output: output, engine: engine)
    private var sizeObserver: AnyCancellable?
    private let analyzer = SpectrumAnalyzer()
    private lazy var engine = WaveEngine(analyzer: analyzer, settings: settings)
    private let nowPlaying = NowPlaying()
    private let pres = Presentation()
    private let output = AudioOutputInfo()
    private var themeObserver: AnyCancellable?
    private var tap: SystemAudioTap?

    private var isOpen = false
    private var pinned = false
    private var hasPositioned = false
    private var lastOutsideClose = Date.distantPast
    private var closeWork: DispatchWorkItem?
    private var outsideClickMonitor: Any?
    private var keyMonitor: Any?
    private var iconTimer: Timer?
    private var lastIconKey = ""
    private var iconPhase: Double = 0

    // MARK: - Başlangıç

    func applicationDidFinishLaunching(_ notification: Notification) {
        // Kapak indirmeleri için küçük bellek önbelleği (disk önbelleği ayrı)
        URLCache.shared = URLCache(memoryCapacity: 2 * 1024 * 1024, diskCapacity: 40 * 1024 * 1024)
        setupPanel()
        setupStatusItem()
        setupKeyMonitor()
        setupScrollMonitor()
        performanceObserver = settings.$performance.sink { mode in
            Activity.shared.frameInterval = mode.frameInterval
        }
        // Dil değişince çalışma anında üretilmiş metinleri yenile (görünümler kendiliğinden yenilenir)
        languageObserver = settings.$language.dropFirst().sink { [weak self] _ in
            DispatchQueue.main.async {
                self?.nowPlaying.relocalize()
                self?.output.refresh()
            }
        }

        nowPlaying.onPalette = { [weak self] p in self?.engine.setTargetColors(p) }
        // Kaynak seçimi için: sistemde gerçekten ses var mı?
        nowPlaying.audioActive = { [weak self] in
            self?.engine.levels.contains { $0 > 0.03 } ?? false
        }
        nowPlaying.start()

        let tap = SystemAudioTap(analyzer: analyzer)
        do {
            try tap.start()
        } catch {
            nowPlaying.statusMessage = L("Couldn’t capture audio: \(error.localizedDescription)", "Ses yakalanamadı: \(error.localizedDescription)")
        }
        self.tap = tap

        startIconTimer()
        // Tema değişince panel yeni kart boyutuna göre yeniden yerleşsin
        themeObserver = settings.$themeID.removeDuplicates().dropFirst().sink { [weak self] _ in
            DispatchQueue.main.async { self?.themeDidChange() }
        }
        // Stüdyoda düzen/boyut değişirse paneli yeni kart boyutuna uydur
        sizeObserver = settings.$customThemes.sink { [weak self] _ in
            DispatchQueue.main.async {
                guard let self else { return }
                let expected = CardRoot.panelSize(for: self.settings.theme.cardSize, listHeight: self.pres.listHeight)
                if self.panel.frame.size != expected { self.themeDidChange() }
            }
        }
        // Sistem geneli kısayollar (Ayarlar'dan özelleştirilebilir). Kayıt sırasında geçici olarak kapanır.
        hotkeyObserver = Publishers.CombineLatest3(settings.$hotkeyEnabled, settings.$shortcuts, settings.$recordingShortcut)
            .sink { [weak self] enabled, map, recording in
                DispatchQueue.main.async { self?.registerShortcuts(enabled: enabled && !recording, map: map) }
            }
        // Şarkı değişince eski tempo unutulsun (yeni şarkının BPM'i birkaç saniyede ölçülür)
        tempoObserver = nowPlaying.$titleChangedAt.dropFirst()
            .sink { [weak self] _ in DispatchQueue.main.async { self?.engine.tempo.reset() } }
        // Şarkı değişince kartı birkaç saniye göster
        peekObserver = nowPlaying.$titleChangedAt.dropFirst()
            .debounce(for: .milliseconds(450), scheduler: DispatchQueue.main)
            .sink { [weak self] _ in self?.peekIfNeeded() }

        if settings.showCardOnLaunch {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { [weak self] in self?.open() }
        }
        // GitHub'dan otomatik güncelleme (kart açıkken kurulum ertelenir)
        Updater.shared.canInstallNow = { [weak self] in !(self?.isOpen ?? false) }
        Updater.shared.start(settings: settings)

        // İlk açılışta bir kez: "Mac açılınca başlasın mı?"
        if LoginPromptController.needed {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) { [weak self] in
                guard let self else { return }
                let prompt = LoginPromptController(settings: self.settings)
                self.loginPrompt = prompt
                prompt.show()
            }
        }
    }
    private var loginPrompt: LoginPromptController?
    private var tempoObserver: AnyCancellable?

    func applicationWillTerminate(_ notification: Notification) {
        settings.flush()
        tap?.stop()
    }

    private func setupPanel() {
        panel = CardPanel(
            contentRect: NSRect(origin: .zero, size: CardRoot.panelSize(for: settings.theme.cardSize)),
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered, defer: false)
        panel.isFloatingPanel = true
        panel.level = .statusBar
        panel.backgroundColor = .clear
        panel.isOpaque = false
        panel.hasShadow = false            // gölgeyi SwiftUI çiziyor (animasyonla birlikte küçülsün diye)
        panel.isMovableByWindowBackground = false
        panel.hidesOnDeactivate = false
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .transient]
        panel.acceptsMouseMovedEvents = true   // çizgi üstünde süre önizlemesi için

        pres.onTogglePlaylist = { [weak self] in self?.togglePlaylist() }
        pres.window = panel
    }

    private func ensureHost() {
        guard host == nil else { return }
        let h = CardHostingView(rootView: CardRoot(
            pres: pres, np: nowPlaying, settings: settings, output: output, store: playlistStore, engine: engine,
            openSettings: { [weak self] in self?.settingsWindow.show() }))
        h.wantsLayer = true
        h.layer?.backgroundColor = .clear
        panel.contentView = h
        h.layoutSubtreeIfNeeded()   // gizli (kapalı) hali hemen çizilsin ki açılış animasyonu atlanmasın
        host = h
    }

    /// Kart gizliyken SwiftUI ağacını, katmanlarını ve çizim tamponlarını serbest bırak
    private func releaseHost() {
        reliefTimer?.invalidate()
        reliefTimer = nil
        panel.contentView = nil
        host = nil
        // Serbest kalan ama ayırıcıda bekleyen sayfaları sisteme geri ver
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { malloc_zone_pressure_relief(nil, 0) }
    }

    private func setupStatusItem() {
        statusItem = NSStatusBar.system.statusItem(withLength: 26)
        if let button = statusItem.button {
            button.image = Self.stillIcon()
            button.target = self
            button.action = #selector(statusClicked)
            button.sendAction(on: [.leftMouseUp, .rightMouseUp])
            button.toolTip = "WaveCard"
        }

        buildMenu()
    }

    /// Menü her açılışta seçili dille yeniden kurulur
    private func buildMenu() {
        menu.removeAllItems()
        toggleItem = menu.addItem(withTitle: isOpen ? L("Close Card", "Kartı Kapat") : L("Open Card", "Kartı Aç"),
                                  action: #selector(toggle), keyEquivalent: "")
        toggleItem.target = self
        pinItem = menu.addItem(withTitle: L("Pin to Desktop", "Masaüstüne Sabitle"), action: #selector(togglePin), keyEquivalent: "")
        pinItem.target = self
        pinItem.state = pinned ? .on : .off
        menu.addItem(.separator())
        menu.addItem(withTitle: L("Theme Studio…", "Tema Stüdyosu…"), action: #selector(openStudio), keyEquivalent: "t").target = self
        menu.addItem(withTitle: L("Settings…", "Ayarlar…"), action: #selector(openSettings), keyEquivalent: ",").target = self
        menu.addItem(.separator())
        menu.addItem(withTitle: L("About WaveCard", "WaveCard Hakkında"), action: #selector(showAbout), keyEquivalent: "").target = self
        menu.addItem(withTitle: L("Check for Updates…", "Güncellemeleri Denetle…"), action: #selector(checkForUpdates), keyEquivalent: "").target = self
        menu.addItem(withTitle: L("Quit WaveCard", "Çıkış"), action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
    }

    // MARK: - Menü çubuğu

    @objc private func statusClicked() {
        let event = NSApp.currentEvent
        if event?.type == .rightMouseUp || event?.modifierFlags.contains(.control) == true {
            buildMenu()
            statusItem.menu = menu
            statusItem.button?.performClick(nil)
            statusItem.menu = nil
        } else {
            toggle()
        }
    }

    @objc private func toggle() {
        if isOpen && peeking {
            // Kısa gösterim sırasında simgeye/kısayola basıldı: kart açık kalsın
            keepPeekOpen()
        } else if isOpen {
            close()
        } else {
            // Güvenlik ağı: aynı tıklamayla az önce "dışarıdan" kapandıysa yeniden açma
            if Date().timeIntervalSince(lastOutsideClose) < 0.4 { return }
            open()
        }
    }

    @objc private func openSettings() {
        settingsWindow.show()
    }

    @objc private func openStudio() {
        studio.show()
    }

    /// Standart "Hakkında" penceresi: uygulama simgesi, sürüm ve yapımcı
    @objc private func showAbout() {
        let center = NSMutableParagraphStyle()
        center.alignment = .center
        let credits = NSMutableAttributedString(
            string: L("Created by\n", "Yapımcı\n"),
            attributes: [.font: NSFont.systemFont(ofSize: 11), .foregroundColor: NSColor.secondaryLabelColor,
                         .paragraphStyle: center])
        credits.append(NSAttributedString(
            string: AppInfo.creator,
            attributes: [.font: NSFont.systemFont(ofSize: 13, weight: .semibold), .foregroundColor: NSColor.labelColor,
                         .paragraphStyle: center]))
        NSApp.activate(ignoringOtherApps: true)
        NSApp.orderFrontStandardAboutPanel(options: [
            .applicationName: "WaveCard",
            .applicationVersion: AppInfo.version,
            .applicationIcon: Self.aboutIcon(),
            .credits: credits,
            NSApplication.AboutPanelOptionKey(rawValue: "Copyright"): "© 2026 \(AppInfo.creator) · GPL-3.0",
        ])
    }

    /// Hakkında penceresi için simge: renkli kart üstünde menü çubuğu dalgasının büyük hali
    private static func aboutIcon() -> NSImage {
        let size = NSSize(width: 256, height: 256)
        return NSImage(size: size, flipped: false) { rect in
            let card = NSBezierPath(roundedRect: rect.insetBy(dx: 16, dy: 16), xRadius: 54, yRadius: 54)
            NSGradient(colors: [NSColor(red: 1, green: 0.3, blue: 0.62, alpha: 1),
                                NSColor(red: 0.55, green: 0.33, blue: 1, alpha: 1),
                                NSColor(red: 0.22, green: 0.5, blue: 1, alpha: 1)])?.draw(in: card, angle: -45)
            // Dalga simgesini beyaza boyayıp ortala
            let glyph = stillIcon()
            let tinted = NSImage(size: glyph.size, flipped: false) { r in
                glyph.draw(in: r)
                NSColor.white.set()
                r.fill(using: .sourceAtop)
                return true
            }
            let w: CGFloat = 170, h = w * glyph.size.height / glyph.size.width
            tinted.draw(in: NSRect(x: (rect.width - w) / 2, y: (rect.height - h) / 2 - 6, width: w, height: h))
            return true
        }
    }

    @objc private func checkForUpdates() {
        openSettings()
        Updater.shared.check(userInitiated: true)
    }

    @objc private func togglePin() {
        pinned.toggle()
        pres.pinned = pinned
        panel.level = pinned ? .floating : .statusBar
        if pinned {
            if !isOpen { open() }
            removeOutsideClickMonitor()
            statusItem.button?.highlight(false)
        } else if isOpen {
            // Sabitleme kalkınca kart yumuşakça menü çubuğunun altına geri döner
            let target = frameUnderStatusItem()
            NSAnimationContext.runAnimationGroup { ctx in
                ctx.duration = 0.4
                ctx.timingFunction = CAMediaTimingFunction(controlPoints: 0.2, 0.9, 0.25, 1)
                panel.animator().setFrame(target.frame, display: true)
            }
            pres.anchor = target.anchor
            statusItem.button?.highlight(true)
            installOutsideClickMonitor()
        }
    }

    private func themeDidChange() {
        let target = frameUnderStatusItem()
        if pinned && hasPositioned {
            // Sabitliyken sol üst köşe yerinde kalsın
            let old = panel.frame
            let size = target.frame.size
            panel.setFrame(NSRect(x: old.minX, y: old.maxY - size.height, width: size.width, height: size.height), display: true)
        } else {
            panel.setFrame(target.frame, display: true)
            pres.anchor = target.anchor
        }
        if isOpen { engine.beginReveal() }
    }

    // MARK: - Aç / Kapat

    // MARK: - Kısayollar

    private func registerShortcuts(enabled: Bool, map: [String: KeyCombo]) {
        hotKeys.removeAll()   // önce eskileri bırak (aynı kimlikler yeniden kullanılacak)
        var conflicts = Set<String>()
        if enabled {
            for (index, action) in ShortcutAction.allCases.enumerated() {
                guard let combo = map[action.rawValue] else { continue }
                if let hk = HotKey(combo: combo, id: UInt32(index + 1), action: { [weak self] in self?.perform(action) }) {
                    hotKeys.append(hk)
                } else {
                    conflicts.insert(action.rawValue)
                }
            }
        }
        if settings.shortcutConflicts != conflicts { settings.shortcutConflicts = conflicts }
    }

    private func perform(_ action: ShortcutAction) {
        switch action {
        case .toggleCard: toggle()
        case .playPause: nowPlaying.playPause()
        case .nextTrack: nowPlaying.next()
        case .previousTrack: nowPlaying.previous()
        }
    }

    /// `focus`: kartı kullanıcı açtıysa klavye odağını alır (Boşluk/oklar hemen çalışsın).
    /// Kısa gösterimde odak alınmaz (yazı yazarken Boşluk şarkıyı durdurmasın).
    private func open(focus: Bool = true) {
        closeWork?.cancel()
        closeWork = nil
        let target = frameUnderStatusItem()
        if !pinned || !hasPositioned {
            panel.setFrame(target.frame, display: false)
            hasPositioned = true
        }
        // Sabitliyken kart kendi merkezinden açılır, değilse simgeden
        pres.anchor = pinned ? UnitPoint(x: 0.5, y: 0.5) : target.anchor
        isOpen = true
        Activity.shared.poke()
        let freshHost = host == nil
        ensureHost()
        panel.orderFrontRegardless()
        if focus { panel.makeKey() }
        engine.beginReveal()
        if !pinned {
            statusItem.button?.highlight(true)
            installOutsideClickMonitor()
        }
        // Gizli hal bir kare çizilsin, sonra yay animasyonu başlasın
        DispatchQueue.main.asyncAfter(deadline: .now() + (freshHost ? 0.04 : 0.016)) { [weak self] in
            guard let self, self.isOpen else { return }
            self.pres.shown = true
        }
        // Açılışta (gölge, ilk çizim, gölgelendirici derlemesi) geçici kullanılan büyük bellek
        // blokları serbest kalır ama ayırıcıda bekler: yerleşince ve açık kaldıkça sisteme iade et
        reliefTimer?.invalidate()
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { [weak self] in
            guard let self, self.isOpen else { return }
            malloc_zone_pressure_relief(nil, 0)
            let t = Timer(timeInterval: 60, repeats: true) { _ in malloc_zone_pressure_relief(nil, 0) }
            t.tolerance = 10
            RunLoop.main.add(t, forMode: .common)
            self.reliefTimer = t
        }
    }

    private func close() {
        guard isOpen else { return }
        isOpen = false
        peeking = false
        peekWork?.cancel()
        pres.shown = false
        if pres.listShown {
            pres.listShown = false
            playlistStore.close()
        }
        listShrinkWork?.cancel()
        statusItem.button?.highlight(false)
        removeOutsideClickMonitor()
        let work = DispatchWorkItem { [weak self] in
            guard let self, !self.isOpen else { return }
            self.panel.orderOut(nil)
            // Bir sonraki açılış yalnızca kartla başlasın
            if self.pres.listHeight > 0 {
                self.pres.listHeight = 0
                self.resizePanelKeepingTop()
            }
            self.releaseHost()
        }
        closeWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + CardRoot.closeDuration, execute: work)
    }

    // MARK: - Şarkı değişince kısa gösterim (Dynamic Island hissi)

    private func peekIfNeeded() {
        guard settings.autoPeek, !isOpen, !pinned,
              Date().timeIntervalSince(launchDate) > 4,          // açılıştaki ilk şarkı için değil
              nowPlaying.isPlaying, nowPlaying.source != .system else { return }
        open(focus: false)
        peeking = true
        statusItem.button?.highlight(false)
        schedulePeekClose(after: 3.6)
    }

    private func schedulePeekClose(after delay: TimeInterval) {
        peekWork?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self, self.peeking, self.isOpen else { return }
            // Fare kartın üstündeyse kapatma, biraz daha bekle
            if self.panel.frame.contains(NSEvent.mouseLocation) || self.pres.listShown {
                self.schedulePeekClose(after: 1.5)
            } else {
                self.close()
            }
        }
        peekWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: work)
    }

    private func keepPeekOpen() {
        peeking = false
        peekWork?.cancel()
        panel.makeKey()
        statusItem.button?.highlight(true)
    }

    // MARK: - Çalma listesi (kartın altından açılır)

    private func togglePlaylist() {
        if peeking { keepPeekOpen() }
        pres.listShown ? closePlaylist() : openPlaylist()
    }

    private func openPlaylist() {
        guard isOpen else { return }
        listShrinkWork?.cancel()
        let height = availableListHeight()
        if pres.listHeight != height {
            pres.listHeight = height
            resizePanelKeepingTop()    // önce pencere büyür (kart yerinde kalır)…
        }
        playlistStore.open()
        Activity.shared.poke()
        // …sonra liste kartın arkasından aşağı doğru açılır
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.016) { [weak self] in
            guard let self, self.isOpen else { return }
            self.pres.listShown = true
        }
    }

    private func closePlaylist() {
        guard pres.listShown else { return }
        pres.listShown = false
        playlistStore.close()
        let work = DispatchWorkItem { [weak self] in
            guard let self, !self.pres.listShown else { return }
            self.pres.listHeight = 0
            self.resizePanelKeepingTop()   // animasyon bittikten sonra pencere küçülür
        }
        listShrinkWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + CardRoot.listCloseDuration, execute: work)
    }

    /// Pencere boyunu değiştirirken üst kenarı sabit tutar (kart yerinden oynamaz)
    private func resizePanelKeepingTop() {
        let size = CardRoot.panelSize(for: settings.theme.cardSize, listHeight: pres.listHeight)
        let old = panel.frame
        panel.setFrame(NSRect(x: old.minX, y: old.maxY - size.height, width: size.width, height: size.height), display: true)
    }

    /// Kartın altında ekranda kalan alana göre liste yüksekliği (220…380 pt)
    private func availableListHeight() -> CGFloat {
        let vf = (panel.screen ?? NSScreen.main)?.visibleFrame ?? NSRect(x: 0, y: 0, width: 1440, height: 875)
        let cardBottom = panel.frame.maxY - CardRoot.margin - settings.theme.cardSize.height
        let available = cardBottom - CardRoot.listGap - vf.minY - 24
        return max(220, min(380, available))
    }

    /// Kartı menü çubuğu simgesinin hemen altına yerleştirir; animasyon simgeden başlar.
    private func frameUnderStatusItem() -> (frame: NSRect, anchor: UnitPoint) {
        let card = settings.theme.cardSize
        let m = CardRoot.margin
        let iconFrame = statusItem.button?.window?.frame
        let screen = statusItem.button?.window?.screen ?? NSScreen.main
        let vf = screen?.visibleFrame ?? NSRect(x: 0, y: 0, width: 1440, height: 875)

        let iconMidX = iconFrame?.midX ?? (vf.maxX - 40)
        let cardX = min(max(iconMidX - card.width / 2, vf.minX + 8), vf.maxX - card.width - 8)
        let cardTop = vf.maxY - 6
        let size = CardRoot.panelSize(for: card, listHeight: pres.listHeight)
        let frame = NSRect(x: cardX - m, y: cardTop + m - size.height,
                           width: size.width, height: size.height)
        let anchor = UnitPoint(x: min(1, max(0, (iconMidX - cardX) / card.width)), y: -0.04)
        return (frame, anchor)
    }

    // MARK: - Dışarı tıklama ve Esc

    private func installOutsideClickMonitor() {
        guard outsideClickMonitor == nil else { return }
        outsideClickMonitor = NSEvent.addGlobalMonitorForEvents(matching: [.leftMouseDown, .rightMouseDown]) { [weak self] _ in
            guard let self, !self.pinned, self.settings.closeOnOutsideClick else { return }
            // Menü çubuğu simgesine tıklama "dışarı tıklama" sayılmasın; onu simgenin kendi eylemi yönetiyor.
            // (Aksi halde mouseDown'da kapanıp mouseUp'ta tekrar açılıyordu.)
            if self.isOnStatusItem(NSEvent.mouseLocation) { return }
            self.lastOutsideClose = Date()
            self.close()
        }
    }

    private func isOnStatusItem(_ point: NSPoint) -> Bool {
        guard let frame = statusItem.button?.window?.frame else { return false }
        return frame.insetBy(dx: -4, dy: -4).contains(point)
    }

    private func removeOutsideClickMonitor() {
        if let m = outsideClickMonitor { NSEvent.removeMonitor(m) }
        outsideClickMonitor = nil
    }

    /// Esc her zaman; diğer tuşlar karta tıklanıp odak verildiğinde:
    /// Boşluk = oynat/duraklat · ←/→ = 10 sn geri/ileri · ↑/↓ = ses
    private func setupKeyMonitor() {
        keyMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            // Yalnızca kartın kendi tuşları: Ayarlar / Stüdyo / ilk açılış penceresindeki Esc ve Boşluk
            // o pencerelere kalsın (ör. kısayol kaydını Esc ile iptal etmek kartı kapatmasın)
            guard let self, self.isOpen, event.window === self.panel else { return event }
            if event.keyCode == 53 {   // Esc: önce liste, sonra kart
                if self.pres.listShown { self.closePlaylist() } else { self.close() }
                return nil
            }
            guard event.modifierFlags.intersection([.command, .control, .option]).isEmpty else { return event }
            switch event.keyCode {
            case 49: self.nowPlaying.playPause()                 // Boşluk
            case 123: self.nowPlaying.seek(by: -10)              // ←
            case 124: self.nowPlaying.seek(by: 10)               // →
            case 126: self.changeVolume(by: 5)                   // ↑
            case 125: self.changeVolume(by: -5)                  // ↓
            default: return event
            }
            if self.peeking { self.keepPeekOpen() }
            return nil
        }
    }

    /// Kartın üstünde kaydırma = ses seviyesi (liste kendi kaydırmasını korur)
    private func setupScrollMonitor() {
        scrollMonitor = NSEvent.addLocalMonitorForEvents(matching: .scrollWheel) { [weak self] event in
            guard let self, self.isOpen, event.window === self.panel,
                  self.isOverCard(NSEvent.mouseLocation), self.nowPlaying.canControlVolume else { return event }
            // Parmak/teker yukarı = ses artar (doğal kaydırma açık olsa da)
            var dy = Double(event.scrollingDeltaY)
            if event.isDirectionInvertedFromDevice { dy = -dy }
            guard abs(dy) > 0.01 else { return nil }
            self.changeVolume(by: event.hasPreciseScrollingDeltas ? dy * 0.25 : dy * 3)
            if self.peeking { self.keepPeekOpen() }
            return nil
        }
    }

    private func changeVolume(by delta: Double) {
        nowPlaying.adjustVolume(by: delta)
        guard let level = nowPlaying.volume else { return }
        pres.volumeHUD = level
        hudWork?.cancel()
        let work = DispatchWorkItem { [weak self] in self?.pres.volumeHUD = nil }
        hudWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.1, execute: work)
    }

    /// İmleç kartın kendisinin (listenin değil) üstünde mi?
    private func isOverCard(_ point: NSPoint) -> Bool {
        let card = settings.theme.cardSize
        let f = panel.frame
        let rect = NSRect(x: f.minX + CardRoot.margin, y: f.maxY - CardRoot.margin - card.height,
                          width: card.width, height: card.height)
        return rect.contains(point)
    }

    // MARK: - Canlı menü çubuğu simgesi (Bass / Vokal / Tiz / Ritim çubukları)

    /// Kart kapalı ve müzik varken 10 Hz, diğer durumlarda 4 Hz
    private func startIconTimer(interval: TimeInterval = 0.25) {
        iconTimer?.invalidate()
        let timer = Timer(timeInterval: interval, repeats: true) { [weak self] _ in
            self?.updateIcon()
        }
        timer.tolerance = interval * 0.2
        RunLoop.main.add(timer, forMode: .common)
        iconTimer = timer
    }

    private func updateIcon() {
        // Kart görünmüyorsa ya da animasyonlar uyuyorsa analizi buradan yürüt
        let activity = Activity.shared
        if !panel.isVisible || !activity.animating {
            engine.step(now: Date().timeIntervalSinceReferenceDate)
        }
        let levels = engine.levels
        activity.report(active: nowPlaying.isPlaying || levels.contains { $0 > 0.02 }
                        || engine.usingDemo || nowPlaying.scrubFraction != nil)
        // Menü çubuğu simgesini güncellemek pahalı: macOS her güncellemede simgenin tüm ekran
        // kopyalarını yeniden yakalar (~4–5 ms). Kart açıkken dalgalar zaten kartta → simge durur;
        // kapalıyken 10 Hz yeterince akıcı; boştayken 4 Hz yalnızca ses gelince uyanmak için.
        let cardVisible = panel.isVisible
        let desired: TimeInterval = (activity.animating && !cardVisible) ? 0.125 : 0.25
        if let t = iconTimer, abs(t.timeInterval - desired) > 0.001 { startIconTimer(interval: desired) }
        if cardVisible {
            setIcon(key: "still") { Self.stillIcon() }
            return
        }
        let silent = levels.allSatisfy { $0 < 0.02 }

        switch settings.iconStyle {
        case .still:
            setIcon(key: "still") { Self.stillIcon() }
        case .bars:
            let key = "bars" + levels.map { String(Int(($0 * 12).rounded())) }.joined(separator: ",")
            setIcon(key: key) { Self.levelIcon(levels) }
        case .liveWave:
            if silent {
                setIcon(key: "still") { Self.stillIcon() }
            } else {
                // 16 pt'de gözün ayırt edebileceği adımlara yuvarla: görsel aynıysa hiç güncelleme
                let w = engine.waves
                let lv = [w[0].level, w[1].level].map { (($0 * 8).rounded()) / 8 }
                let ph = [w[0].phase, w[1].phase].map { p -> Double in
                    let step = 2 * Double.pi / 20
                    return (p / step).rounded() * step
                }
                let key = "w\(lv)\(ph.map { Int(($0 / (2 * .pi) * 20).rounded()) % 20 })"
                setIcon(key: key) { Self.waveIcon(levels: lv, phases: ph) }
            }
        }
    }

    /// key aynıysa yeniden çizme (nil = her karede çiz)
    private func setIcon(key: String?, make: () -> NSImage) {
        if let key {
            guard key != lastIconKey else { return }
            lastIconKey = key
        } else {
            lastIconKey = ""
        }
        statusItem.button?.image = make()
    }

    /// Kartın minyatürü: çizgi + üstünde iki dalga (Bass, Vokal) + tutamak
    private static func waveIcon(levels: [Double], phases: [Double]) -> NSImage {
        let image = NSImage(size: NSSize(width: 22, height: 16), flipped: false) { rect in
            let base = 3.0
            let left = 1.5
            let right = Double(rect.width) - 1.5
            let thumbX = left + (right - left) * 0.70

            for i in levels.indices.reversed() {
                let amp = 3.0 + 9.5 * min(1, max(0, levels[i]))
                let f = i == 0 ? 2.0 : 3.3
                let path = NSBezierPath()
                path.lineWidth = i == 0 ? 1.4 : 1.0
                path.lineCapStyle = .round
                path.lineJoinStyle = .round
                let steps = 40
                for s in 0...steps {
                    let t = Double(s) / Double(steps)
                    let x = left + t * (thumbX - left)
                    let u = x / Double(rect.width)
                    let env = pow(sin(.pi * t), 1.2)
                    let shape = 0.5
                        + 0.35 * sin(2 * .pi * f * u - phases[i])
                        + 0.15 * sin(2 * .pi * f * 2.13 * u - 1.37 * phases[i])
                    let p = NSPoint(x: x, y: base + amp * env * max(0, shape))
                    if s == 0 { path.move(to: p) } else { path.line(to: p) }
                }
                NSColor.black.withAlphaComponent(i == 0 ? 1 : 0.6).setStroke()
                path.stroke()
            }

            NSColor.black.setStroke()
            let played = NSBezierPath()
            played.lineWidth = 1.4
            played.lineCapStyle = .round
            played.move(to: NSPoint(x: left, y: base))
            played.line(to: NSPoint(x: thumbX, y: base))
            played.stroke()

            NSColor.black.withAlphaComponent(0.35).setStroke()
            let rest = NSBezierPath()
            rest.lineWidth = 1.2
            rest.lineCapStyle = .round
            rest.move(to: NSPoint(x: thumbX + 3.4, y: base))
            rest.line(to: NSPoint(x: right, y: base))
            rest.stroke()

            NSColor.black.setFill()
            NSBezierPath(ovalIn: NSRect(x: thumbX - 2.1, y: base - 2.1, width: 4.2, height: 4.2)).fill()
            return true
        }
        image.isTemplate = true
        return image
    }

    /// Sessizken / "Sabit" stilinde: aynı tasarımın donmuş hali
    private static func stillIcon() -> NSImage {
        waveIcon(levels: [0.6, 0.35], phases: [0.9, 2.2])
    }

    private static func levelIcon(_ levels: [Double]) -> NSImage {
        let size = NSSize(width: 18, height: 16)
        let image = NSImage(size: size, flipped: false) { rect in
            let barW: CGFloat = 2.6, gap: CGFloat = 2.0
            let count = CGFloat(max(1, levels.count))
            let total = count * barW + (count - 1) * gap
            var x = (rect.width - total) / 2
            NSColor.black.setFill()
            for level in levels {
                let h = 3 + 11 * CGFloat(min(1, max(0, level)))
                let bar = NSRect(x: x, y: (rect.height - h) / 2, width: barW, height: h)
                NSBezierPath(roundedRect: bar, xRadius: barW / 2, yRadius: barW / 2).fill()
                x += barW + gap
            }
            return true
        }
        image.isTemplate = true
        return image
    }
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.accessory)
app.run()
