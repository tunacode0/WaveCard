import SwiftUI

/// Kartın açık/kapalı durumu ve animasyonun çıkış noktası (menü çubuğu simgesi).
final class Presentation: ObservableObject {
    @Published var shown = false
    /// Kart koordinatlarında simgenin konumu: kart buradan "doğar" ve buraya geri döner
    @Published var anchor = UnitPoint(x: 0.5, y: 0)

    /// Çalma listesi: görünür mü (animasyon) ve panelde ona ayrılan yükseklik
    @Published var listShown = false
    @Published var listHeight: CGFloat = 0
    var onTogglePlaylist: (() -> Void)?
    /// Kaydırarak/klavyeyle ses değiştirilirken gösterilen seviye (nil = gizli)
    @Published var volumeHUD: Double?

    // Sabitlenmiş modda kartı arka planından sürükleyerek taşıma
    weak var window: NSWindow?
    var pinned = false
    private var dragStartMouse: NSPoint?
    private var dragStartOrigin: NSPoint = .zero

    func dragChanged() {
        guard pinned, let window else { return }
        let m = NSEvent.mouseLocation
        if dragStartMouse == nil {
            dragStartMouse = m
            dragStartOrigin = window.frame.origin
        }
        guard let s = dragStartMouse else { return }
        window.setFrameOrigin(NSPoint(x: dragStartOrigin.x + m.x - s.x, y: dragStartOrigin.y + m.y - s.y))
    }

    func dragEnded() { dragStartMouse = nil }
}

/// Kartı (ve altındaki listeyi) gölge payıyla saran kök görünüm. Açılış/kapanış animasyonları burada.
struct CardRoot: View {
    @ObservedObject var pres: Presentation
    @ObservedObject var np: NowPlaying
    @ObservedObject var settings: AppSettings
    @ObservedObject var output: AudioOutputInfo
    @ObservedObject var store: PlaylistStore
    let engine: WaveEngine
    let openSettings: () -> Void

    /// Gölge taşabilsin diye panelin kart etrafındaki boşluğu
    static let margin: CGFloat = 36
    /// Kart ile liste arası
    static let listGap: CGFloat = 10

    static func panelSize(for card: CGSize, listHeight: CGFloat = 0) -> CGSize {
        CGSize(width: card.width + margin * 2,
               height: card.height + margin * 2 + (listHeight > 0 ? listGap + listHeight : 0))
    }

    /// Açılış: hafif sekmeli yay. Kapanış: sekmesiz, daha hızlı.
    static let openSpring = Animation.spring(response: 0.46, dampingFraction: 0.74)
    static let closeSpring = Animation.spring(response: 0.30, dampingFraction: 1.0)
    static let closeDuration = 0.32
    /// Liste: kartın arkasından aşağı doğru "çekmece" gibi açılır
    static let listOpenSpring = Animation.spring(response: 0.5, dampingFraction: 0.82)
    static let listCloseSpring = Animation.spring(response: 0.32, dampingFraction: 1.0)
    static let listCloseDuration = 0.34

    var body: some View {
        let spec = settings.theme
        let panel = Self.panelSize(for: spec.cardSize, listHeight: pres.listHeight)
        let hook = PlaylistHook(isOpen: pres.listShown) { pres.onTogglePlaylist?() }

        return VStack(spacing: Self.listGap) {
            ThemedCard(np: np, settings: settings, output: output, engine: engine, spec: spec,
                       shown: pres.shown, playlist: hook)
                .overlay(alignment: .top) {
                    if let level = pres.volumeHUD {
                        VolumeHUD(level: level)
                            .padding(.top, 14)
                            .transition(.move(edge: .top).combined(with: .opacity).combined(with: .scale(scale: 0.9)))
                    }
                }
                .animation(.spring(response: 0.32, dampingFraction: 0.8), value: pres.volumeHUD == nil)
                // Arka plan sürükleme (tutamak ve butonların kendi hareketleri önceliklidir)
                .gesture(DragGesture(minimumDistance: 3)
                    .onChanged { _ in pres.dragChanged() }
                    .onEnded { _ in pres.dragEnded() })
                // Gölge kartın canlı içeriğinden değil, arkadaki sabit şekilden hesaplanır:
                // içerik her karede değişse de gölge yeniden çizilmez (GPU dokusu + iş tasarrufu)
                .background(
                    RoundedRectangle(cornerRadius: spec.scaledCornerRadius, style: .continuous)
                        .fill(.black)
                        .shadow(color: .black.opacity(0.5 * spec.shadow), radius: 26, y: 14)
                        .opacity(spec.shadow > 0.01 ? 1 : 0)
                )
                .scaleEffect(pres.shown ? 1 : 0.18, anchor: pres.anchor)
                .opacity(pres.shown ? 1 : 0)
                .blur(radius: pres.shown ? 0 : 18)
                .animation(pres.shown ? Self.openSpring : Self.closeSpring, value: pres.shown)
                .zIndex(1)   // liste kartın arkasından çıksın

            if pres.listShown && pres.listHeight > 0 {
                PlaylistPanel(store: store, auth: store.auth, np: np, engine: engine, spec: spec,
                              size: CGSize(width: spec.cardSize.width, height: pres.listHeight),
                              openSettings: openSettings)
                    .background(
                        RoundedRectangle(cornerRadius: max(18, min(36, spec.scaledCornerRadius * 0.72)), style: .continuous)
                            .fill(.black)
                            .shadow(color: .black.opacity(0.4 * spec.shadow), radius: 22, y: 12)
                            .opacity(spec.shadow > 0.01 ? 1 : 0)
                    )
                    .transition(.modifier(active: DrawerEffect(progress: 0), identity: DrawerEffect(progress: 1)))
                    .zIndex(0)
            }
        }
        .animation(pres.listShown ? Self.listOpenSpring : Self.listCloseSpring, value: pres.listShown)
        .padding(.top, Self.margin)
        .frame(width: panel.width)
        // Pencere boyu değişirken kart yerinden oynamasın: her zaman üste yaslı
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .id(settings.language)   // dil değişince kart metinleri yeniden kurulsun
    }
}

/// Çekmece geçişi: yukarıdan (kartın arkasından) kayarak, hafif esneyerek ve netleşerek gelir
private struct DrawerEffect: ViewModifier {
    let progress: Double
    func body(content: Content) -> some View {
        content
            .opacity(progress)
            .offset(y: (1 - progress) * -48)
            .scaleEffect(x: 0.97 + 0.03 * progress, y: 0.9 + 0.1 * progress, anchor: .top)
            .blur(radius: (1 - progress) * 8)
    }
}


/// Ses göstergesi: hoparlör simgesi + dolan çubuk + yüzde
struct VolumeHUD: View {
    let level: Double

    private var icon: String {
        switch level {
        case ..<1: return "speaker.slash.fill"
        case ..<34: return "speaker.wave.1.fill"
        case ..<67: return "speaker.wave.2.fill"
        default: return "speaker.wave.3.fill"
        }
    }

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: icon)
                .font(.system(size: 12, weight: .semibold))
                .frame(width: 18)
                .contentTransition(.symbolEffect(.replace))
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.2))
                Capsule().fill(.white).frame(width: 120 * CGFloat(min(100, max(0, level))) / 100)
            }
            .frame(width: 120, height: 5)
            Text("\(Int(level.rounded()))")
                .font(.system(size: 11, weight: .semibold).monospacedDigit())
                .frame(width: 24, alignment: .trailing)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 14)
        .padding(.vertical, 9)
        .background(.ultraThinMaterial, in: Capsule())
        .overlay(Capsule().strokeBorder(.white.opacity(0.12), lineWidth: 0.5))
        .environment(\.colorScheme, .dark)
        .animation(.spring(response: 0.2, dampingFraction: 0.9), value: level)
        .allowsHitTesting(false)
    }
}
