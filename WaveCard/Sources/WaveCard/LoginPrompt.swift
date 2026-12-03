import AppKit
import SwiftUI

// İlk açılış sorusu: "Mac açıldığında WaveCard açılsın mı?"
// • Yalnızca bir kez sorulur (cevap verilince bir daha asla); uygulama kapatılıp açılsa da tekrar gelmez.
// • İlk 5 saniye düğmeler kilitli; pencere kapatılamaz, Esc / ⌘W çalışmaz.
// • Cevap vermeden uygulamadan çıkılırsa bir sonraki açılışta yeniden sorulur.

@MainActor
final class LoginPromptController: NSObject, NSWindowDelegate {
    static let answeredKey = "onboarding.loginPromptAnswered"
    static var needed: Bool { !UserDefaults.standard.bool(forKey: answeredKey) }

    private let settings: AppSettings
    private let model = LoginPromptModel()
    private var window: LockedWindow?

    init(settings: AppSettings) { self.settings = settings }

    func show() {
        let view = LoginPromptView(model: model, icon: NSApp.applicationIconImage) { [weak self] yes in
            self?.answer(yes)
        }
        let host = NSHostingView(rootView: view)
        let w = LockedWindow(contentRect: NSRect(x: 0, y: 0, width: 380, height: 300),
                             styleMask: [.titled, .fullSizeContentView], backing: .buffered, defer: false)
        w.titleVisibility = .hidden
        w.titlebarAppearsTransparent = true
        w.isMovableByWindowBackground = true
        w.isReleasedWhenClosed = false
        w.level = .floating
        w.contentView = host
        w.setContentSize(host.fittingSize)
        w.delegate = self
        w.center()
        window = w
        NSApp.activate(ignoringOtherApps: true)
        w.makeKeyAndOrderFront(nil)
        model.start()
    }

    private func answer(_ yes: Bool) {
        guard model.remaining == 0 else { return }
        UserDefaults.standard.set(true, forKey: Self.answeredKey)
        settings.launchAtLogin = yes
        window?.allowClose = true
        window?.close()
        window = nil
    }

    func windowShouldClose(_ sender: NSWindow) -> Bool { (sender as? LockedWindow)?.allowClose ?? true }
}

/// Esc ve ⌘W ile kapanmayan pencere
final class LockedWindow: NSWindow {
    var allowClose = false
    override var canBecomeKey: Bool { true }
    override func cancelOperation(_ sender: Any?) {}
    override func performClose(_ sender: Any?) { if allowClose { super.performClose(sender) } }
}

@MainActor
final class LoginPromptModel: ObservableObject {
    @Published var remaining = 5
    private var timer: Timer?

    func start() {
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] t in
            MainActor.assumeIsolated {
                guard let self else { t.invalidate(); return }
                self.remaining = max(0, self.remaining - 1)
                if self.remaining == 0 { t.invalidate() }
            }
        }
    }
}

struct LoginPromptView: View {
    @ObservedObject var model: LoginPromptModel
    let icon: NSImage
    let onAnswer: (Bool) -> Void

    private var locked: Bool { model.remaining > 0 }

    var body: some View {
        VStack(spacing: 14) {
            Image(nsImage: icon)
                .resizable()
                .frame(width: 72, height: 72)
                .padding(.top, 6)
            VStack(spacing: 6) {
                Text(L("Open WaveCard when your Mac starts?", "Mac açıldığında WaveCard açılsın mı?"))
                    .font(.system(size: 15, weight: .semibold))
                    .multilineTextAlignment(.center)
                Text(L("WaveCard will wait quietly in the menu bar, ready when your music is.",
                       "WaveCard menü çubuğunda sessizce bekler, müzik başlayınca hazır olur."))
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
            HStack(spacing: 10) {
                Button { onAnswer(false) } label: {
                    Text(L("Not Now", "Şimdi Değil")).frame(maxWidth: .infinity)
                }
                .controlSize(.large)
                Button { onAnswer(true) } label: {
                    Text(L("Open at Login", "Açılışta Başlat")).frame(maxWidth: .infinity)
                }
                .controlSize(.large)
                .buttonStyle(.borderedProminent)
                .keyboardShortcut(.defaultAction)
            }
            .disabled(locked)
            .padding(.top, 4)
            Text(locked
                 ? L("You can answer in \(model.remaining) s", "\(model.remaining) sn sonra cevaplayabilirsin")
                 : L("You can change this anytime in Settings › General.",
                     "Bunu istediğin zaman Ayarlar › Genel'den değiştirebilirsin."))
                .font(.system(size: 11))
                .foregroundStyle(.tertiary)
                .monospacedDigit()
                .animation(.easeInOut(duration: 0.2), value: model.remaining)
        }
        .padding(.horizontal, 26)
        .padding(.top, 22)
        .padding(.bottom, 18)
        .frame(width: 380)
    }
}
