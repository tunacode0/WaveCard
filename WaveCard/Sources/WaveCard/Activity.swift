import Combine
import Foundation
import SwiftUI

/// Çizim hızı tercihi
enum PerformanceMode: String, CaseIterable, Identifiable {
    case fluid, balanced, battery
    var id: String { rawValue }

    var title: String {
        switch self {
        case .fluid: return L("Fluid", "Akıcı")
        case .balanced: return L("Balanced", "Dengeli")
        case .battery: return L("Battery Saver", "Pil Dostu")
        }
    }

    var detail: String {
        switch self {
        case .fluid: return L("At display rate (120 Hz on ProMotion)", "Ekran hızında (ProMotion'da 120 Hz)")
        case .balanced: return L("60 fps", "60 kare/sn")
        case .battery: return L("30 fps", "30 kare/sn")
        }
    }

    /// TimelineView en küçük kare aralığı (nil = ekran hızı)
    var frameInterval: Double? {
        switch self {
        case .fluid: return nil
        case .balanced: return 1.0 / 60
        case .battery: return 1.0 / 30
        }
    }
}

/// Uygulama genelinde "şu an canlı çizim gerekli mi?" bilgisi.
///
/// Müzik çalmıyor ve dalgalar durgunsa tüm animasyonlar duraklatılır; kart son karesini
/// gösterir ve işlemci/GPU uyur. Ses gelir gelmez (≤250 ms) yeniden canlanır.
final class Activity: ObservableObject {
    static let shared = Activity()

    @Published private(set) var animating = true
    @Published var frameInterval: Double? = 1.0 / 60

    private var lastActive = Date()
    /// Bu süre boyunca hareket yoksa uykuya geç
    private let idleAfter: TimeInterval = 2.5

    /// Periyodik olarak çağrılır: ses/çalma durumu aktif mi?
    func report(active: Bool) {
        let now = Date()
        if active { lastActive = now }
        let shouldAnimate = now.timeIntervalSince(lastActive) < idleAfter
        if shouldAnimate != animating { animating = shouldAnimate }
    }

    /// Kullanıcı etkileşimi (kart açıldı, liste açıldı…): hemen uyan
    func poke() {
        lastActive = Date()
        if !animating { animating = true }
    }

    /// Tüm canlı görünümlerin ortak zamanlayıcısı
    var schedule: AnimationTimelineSchedule {
        .animation(minimumInterval: frameInterval, paused: !animating)
    }

    /// Daha yavaş öğeler için (ör. akışkan arka plan) üst sınır
    func schedule(maxRate: Double) -> AnimationTimelineSchedule {
        let cap = 1.0 / maxRate
        return .animation(minimumInterval: max(cap, frameInterval ?? 0), paused: !animating)
    }
}

/// Gradyan bantlaşmasını kıran ince film greni (bir kez üretilir, döşenir)
enum Grain {
    static let image: NSImage = {
        let side = 128
        var px = [UInt8](repeating: 0, count: side * side * 4)
        var rng = SystemRandomNumberGenerator()
        for i in 0..<(side * side) {
            let v = UInt8.random(in: 0...255, using: &rng)
            px[i * 4] = v; px[i * 4 + 1] = v; px[i * 4 + 2] = v; px[i * 4 + 3] = 255
        }
        let cg = px.withUnsafeMutableBytes { buf -> CGImage? in
            guard let ctx = CGContext(data: buf.baseAddress, width: side, height: side, bitsPerComponent: 8,
                                      bytesPerRow: side * 4, space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
            return ctx.makeImage()
        }
        return cg.map { NSImage(cgImage: $0, size: NSSize(width: side, height: side)) } ?? NSImage()
    }()
}
