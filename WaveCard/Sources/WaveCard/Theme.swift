import AppKit
import Combine
import CoreAudio
import SwiftUI

// MARK: - Tema tanımı
//
// Tema = veri. Hazır temalar bu yapının örnekleri; kullanıcı temaları aynı yapıyla
// kaydedilir ve .wavetheme (JSON) olarak paylaşılır.

enum ThemeLayout: String, Codable, CaseIterable {
    case wave    // WaveCard kart düzeni
    case oneUI   // One UI 9 medya oynatıcı düzeni

    var title: String { self == .wave ? "WaveCard" : "One UI" }
    var baseSize: CGSize { self == .wave ? CGSize(width: 540, height: 310) : CGSize(width: 603, height: 250) }
}

enum WaveDrawStyle: String, Codable, CaseIterable {
    case line, filled, both
    var title: String {
        switch self {
        case .line: return L("Line", "Çizgi")
        case .filled: return L("Filled", "Dolu")
        case .both: return L("Both", "İkisi")
        }
    }
}

enum FlowDirection: String, Codable, CaseIterable {
    case right, left, still
    var title: String {
        switch self {
        case .right: return L("Right", "Sağa")
        case .left: return L("Left", "Sola")
        case .still: return L("In place", "Yerinde")
        }
    }
}

enum BackgroundStyle: String, Codable, CaseIterable {
    case mesh, artSharp, artBlurred, glass, solid, gradient
    var title: String {
        switch self {
        case .mesh: return L("Fluid", "Akışkan")
        case .artSharp: return L("Artwork", "Kapak")
        case .artBlurred: return L("Blurred", "Bulanık")
        case .glass: return L("Glass", "Cam")
        case .solid: return L("Solid", "Düz")
        case .gradient: return L("Gradient", "Gradyan")
        }
    }
    var usesArtwork: Bool { self == .artSharp || self == .artBlurred }
}

enum FontStyle: String, Codable, CaseIterable {
    case standard, rounded, serif, mono
    var title: String {
        switch self {
        case .standard: return L("System", "Sistem")
        case .rounded: return L("Rounded", "Yuvarlak")
        case .serif: return "Serif"
        case .mono: return "Mono"
        }
    }
    var design: Font.Design {
        switch self {
        case .standard: return .default
        case .rounded: return .rounded
        case .serif: return .serif
        case .mono: return .monospaced
        }
    }
    var nsDesign: NSFontDescriptor.SystemDesign {
        switch self {
        case .standard: return .default
        case .rounded: return .rounded
        case .serif: return .serif
        case .mono: return .monospaced
        }
    }
}

enum ButtonShape: String, Codable, CaseIterable {
    case circle, plain
    var title: String { self == .circle ? L("Circle", "Daire") : L("Plain", "Sade") }
}

enum CardScale: String, Codable, CaseIterable {
    case small, medium, large
    var title: String {
        switch self {
        case .small: return L("Small", "Küçük")
        case .medium: return L("Medium", "Orta")
        case .large: return L("Large", "Büyük")
        }
    }
    var factor: CGFloat {
        switch self {
        case .small: return 0.85
        case .medium: return 1
        case .large: return 1.18
        }
    }
}

/// Tutamak ölçeği: %100, kullanıcının belirlediği boyuttur
/// (eski ölçekte boyut ≈ %84, halka ≈ %143). Temalardaki değerler bu tabana göre çarpandır.
enum ThumbScale {
    static let size = 0.844
    static let ring = 1.43
}

/// Bir rengin kaynağı
enum ColorSource: Codable, Equatable {
    /// Her şarkıda kapaktan (doğrudan paletten)
    case album
    /// Her şarkıda kapağın baskın renginden türetilen uyumlu palet
    case albumHarmony(Harmony)
    /// Sabit renk
    case custom(RGB)

    var followsArtwork: Bool {
        if case .custom = self { return false }
        return true
    }
}

struct ThemeSpec: Codable, Equatable, Identifiable {
    var id: String
    var name: String
    var layout: ThemeLayout

    // Dalgalar
    var waveStyle: WaveDrawStyle
    var lineWidth: Double          // çarpan
    var waveHeight: Double         // çarpan
    var flowSpeed: Double          // çarpan
    var flowDirection: FlowDirection
    var visibleWaves: [Bool]       // Bass, Vokal, Tiz, Ritim
    var ghostWaves: Bool           // çalınmamış kısımda soluk dalgalar

    // Renkler
    var waveColors: [ColorSource]  // Bass, Vokal, Tiz, Ritim
    var thumbColor: ColorSource

    // Arka plan
    var background: BackgroundStyle
    var backgroundBlur: Double
    var backgroundDim: Double
    var backgroundColor1: RGB
    var backgroundColor2: RGB
    var grain: Double              // film greni 0...1

    // Kart
    var cardScale: CardScale
    var cornerRadius: Double       // orta boyda pt
    var borderOpacity: Double
    var shadow: Double

    // Tutamak
    var thumbSize: Double          // çarpan
    var thumbRing: Double          // çarpan (0 = halkasız)
    var glow: Double               // 0...1.6

    // Yazı
    var fontStyle: FontStyle
    var showArtist: Bool
    var showAppLogo: Bool
    var showLegend: Bool
    var showOutput: Bool

    // Butonlar
    var showShuffle: Bool
    var showAdd: Bool
    var buttonShape: ButtonShape

    // MARK: Türetilenler

    var isBuiltIn: Bool { ThemeSpec.builtIns.contains { $0.id == id } }

    /// Arayüzde görünen ad: hazır temalar seçili dile göre, kullanıcı temaları kendi adıyla
    var displayName: String {
        switch id {
        case "sunset": return L("Sunset", "Gün Batımı")
        case "ocean": return L("Ocean", "Okyanus")
        default: return name
        }
    }
    var cardSize: CGSize {
        let b = layout.baseSize, f = cardScale.factor
        return CGSize(width: b.width * f, height: b.height * f)
    }
    var scaledCornerRadius: CGFloat { CGFloat(cornerRadius) * cardScale.factor }

    /// Bant rengini çöz: kapak paleti (animasyonlu) ya da sabit renk
    func waveColor(_ i: Int, palette: [RGB]) -> RGB {
        guard i < waveColors.count else { return palette[min(i, palette.count - 1)] }
        switch waveColors[i] {
        case .album: return palette[min(i, palette.count - 1)]
        case .albumHarmony(let h): return h.colors(from: palette[0])[min(i, 3)]
        case .custom(let c): return c
        }
    }

    func resolvedThumbColor(palette: [RGB]) -> RGB {
        switch thumbColor {
        case .album: return palette[0]
        case .albumHarmony(let h): return h.colors(from: palette[0])[0]
        case .custom(let c): return c
        }
    }

    func font(_ size: CGFloat, _ weight: Font.Weight) -> Font {
        .system(size: size, weight: weight, design: fontStyle.design)
    }

    func nsFont(_ size: CGFloat, _ weight: NSFont.Weight) -> NSFont {
        let base = NSFont.systemFont(ofSize: size, weight: weight)
        guard let d = base.fontDescriptor.withDesign(fontStyle.nsDesign) else { return base }
        return NSFont(descriptor: d, size: size) ?? base
    }

    // MARK: Hazır temalar

    static let waveCard = ThemeSpec(
        id: "wave", name: "WaveCard", layout: .wave,
        waveStyle: .line, lineWidth: 1, waveHeight: 1, flowSpeed: 1, flowDirection: .right,
        visibleWaves: [true, true, true, true], ghostWaves: true,
        waveColors: [.album, .album, .album, .album], thumbColor: .album,
        background: .mesh, backgroundBlur: 18, backgroundDim: 0.32,
        backgroundColor1: RGB(0.10, 0.08, 0.16), backgroundColor2: RGB(0.02, 0.02, 0.05), grain: 0.5,
        cardScale: .small, cornerRadius: 34, borderOpacity: 0.1, shadow: 0.55,
        thumbSize: 1, thumbRing: 1, glow: 1,
        fontStyle: .standard, showArtist: true, showAppLogo: true, showLegend: false, showOutput: false,
        showShuffle: false, showAdd: false, buttonShape: .plain)

    /// One UI 9 medya oynatıcı. Ölçüler referans ekran görüntüsünden oranlandı
    /// (kart 1820×755 px → 603×250 pt, köşe 150 px → 50 pt).
    static let oneUI = ThemeSpec(
        id: "oneui", name: "One UI", layout: .oneUI,
        waveStyle: .filled, lineWidth: 1, waveHeight: 1, flowSpeed: 1, flowDirection: .right,
        visibleWaves: [true, true, true, true], ghostWaves: false,
        waveColors: [
            .album,
            .custom(RGB(0.94, 0.33, 0.86)),  // Vokal: magenta-pembe
            .custom(RGB(0.27, 0.42, 1.00)),  // Tiz: mavi
            .custom(RGB(0.50, 0.30, 1.00)),  // Ritim: mor
        ],
        thumbColor: .album,
        background: .artSharp, backgroundBlur: 0, backgroundDim: 0.45,
        backgroundColor1: RGB(0.08, 0.08, 0.12), backgroundColor2: RGB(0.0, 0.0, 0.0), grain: 0,
        cardScale: .small, cornerRadius: 50, borderOpacity: 0, shadow: 0.5,
        thumbSize: 1, thumbRing: 1, glow: 1,
        fontStyle: .standard, showArtist: true, showAppLogo: true, showLegend: false, showOutput: true,
        showShuffle: true, showAdd: true, buttonShape: .circle)

    // MARK: Ek hazır temalar (hepsi aynı yapının farklı ayarları)

    /// Siyah zemin, doygun neon çizgiler, güçlü parıltı
    static let neon: ThemeSpec = {
        var s = ThemeSpec.waveCard
        s.id = "neon"; s.name = "Neon"
        s.waveStyle = .line; s.lineWidth = 1.3; s.glow = 1.6
        s.background = .solid; s.backgroundColor1 = RGB(0.02, 0.02, 0.04); s.backgroundDim = 0
        s.waveColors = [.custom(RGB(0.1, 0.95, 1)), .custom(RGB(1, 0.2, 0.8)), .custom(RGB(1, 0.9, 0.2)), .custom(RGB(0.55, 0.3, 1))]
        s.thumbColor = .custom(RGB(0.1, 0.95, 1))
        s.cornerRadius = 24; s.borderOpacity = 0.16
        return s
    }()

    /// Cam zemin, ince gri çizgiler, parıltısız; sadece Bass ve Vokal
    static let minimal: ThemeSpec = {
        var s = ThemeSpec.waveCard
        s.id = "minimal"; s.name = "Minimal"
        s.waveStyle = .line; s.lineWidth = 0.7; s.glow = 0
        s.background = .glass; s.backgroundDim = 0.12
        s.visibleWaves = [true, true, false, false]
        s.waveColors = [.custom(RGB(0.96, 0.96, 0.98)), .custom(RGB(0.7, 0.7, 0.76)), .custom(RGB(0.55, 0.55, 0.6)), .custom(RGB(0.4, 0.4, 0.45))]
        s.thumbColor = .custom(RGB(1, 1, 1)); s.thumbRing = 0; s.thumbSize = 0.8
        s.fontStyle = .rounded; s.cornerRadius = 28; s.borderOpacity = 0.12; s.shadow = 0.3
        s.showAppLogo = false
        return s
    }()

    /// One UI düzeni, sıcak gün batımı gradyanı
    static let sunset: ThemeSpec = {
        var s = ThemeSpec.oneUI
        s.id = "sunset"; s.name = "Gün Batımı"
        s.background = .gradient; s.backgroundColor1 = RGB(0.38, 0.09, 0.2); s.backgroundColor2 = RGB(0.05, 0.02, 0.08); s.backgroundDim = 0
        s.waveColors = [.custom(RGB(1, 0.55, 0.2)), .custom(RGB(1, 0.3, 0.5)), .custom(RGB(1, 0.8, 0.3)), .custom(RGB(0.95, 0.25, 0.25))]
        s.thumbColor = .custom(RGB(1, 0.55, 0.2))
        s.grain = 0.4
        return s
    }()

    /// Derin mavi gradyan, hem dolu hem çizgi dalgalar, yuvarlak yazı
    static let ocean: ThemeSpec = {
        var s = ThemeSpec.waveCard
        s.id = "ocean"; s.name = "Okyanus"
        s.waveStyle = .both; s.glow = 0.8
        s.background = .gradient; s.backgroundColor1 = RGB(0.02, 0.14, 0.28); s.backgroundColor2 = RGB(0, 0.03, 0.08); s.backgroundDim = 0
        s.waveColors = [.custom(RGB(0.2, 0.85, 0.85)), .custom(RGB(0.25, 0.5, 1)), .custom(RGB(0.55, 0.95, 0.9)), .custom(RGB(0.35, 0.35, 0.95))]
        s.thumbColor = .custom(RGB(0.2, 0.85, 0.85))
        s.fontStyle = .rounded; s.flowSpeed = 0.8
        return s
    }()

    /// Fosfor yeşili eski monitör: mono yazı, keskin köşeler
    static let retro: ThemeSpec = {
        var s = ThemeSpec.waveCard
        s.id = "retro"; s.name = "Retro"
        s.waveStyle = .line; s.lineWidth = 1.1; s.glow = 1.2
        s.background = .solid; s.backgroundColor1 = RGB(0.02, 0.05, 0.03); s.backgroundDim = 0
        s.waveColors = [.custom(RGB(0.3, 1, 0.45)), .custom(RGB(0.2, 0.8, 0.35)), .custom(RGB(0.55, 1, 0.6)), .custom(RGB(0.15, 0.6, 0.3))]
        s.thumbColor = .custom(RGB(0.3, 1, 0.45)); s.thumbRing = 0
        s.fontStyle = .mono; s.cornerRadius = 12; s.borderOpacity = 0.22
        s.showAppLogo = false
        return s
    }()

    static let builtIns: [ThemeSpec] = [.waveCard, .oneUI, .neon, .minimal, .sunset, .ocean, .retro]

    // MARK: Kodlama (eksik alanlar hazır temadan tamamlanır → eski/yabancı dosyalar da açılır)

    static func decodeLenient(_ data: Data) throws -> ThemeSpec {
        let incoming = try JSONSerialization.jsonObject(with: data) as? [String: Any] ?? [:]
        let layout = (incoming["layout"] as? String).flatMap(ThemeLayout.init(rawValue:)) ?? .wave
        let base = layout == .oneUI ? ThemeSpec.oneUI : ThemeSpec.waveCard
        var merged = try JSONSerialization.jsonObject(with: JSONEncoder().encode(base)) as? [String: Any] ?? [:]
        merged.merge(incoming) { _, new in new }
        return try JSONDecoder().decode(ThemeSpec.self, from: JSONSerialization.data(withJSONObject: merged))
    }

    func encoded() -> Data {
        let enc = JSONEncoder()
        enc.outputFormatting = [.prettyPrinted, .sortedKeys]
        return (try? enc.encode(self)) ?? Data()
    }
}

// MARK: - Ses çıkış cihazı ("This phone" karşılığı)

/// Varsayılan ses çıkışının adını izler. Dahili hoparlörse L("This Mac", "Bu Mac") der.
final class AudioOutputInfo: ObservableObject {
    @Published var label = L("This Mac", "Bu Mac")

    init() {
        refresh()
        var addr = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDefaultSystemOutputDevice,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain)
        AudioObjectAddPropertyListenerBlock(AudioObjectID(kAudioObjectSystemObject), &addr, .main) { [weak self] _, _ in
            self?.refresh()
        }
    }

    func refresh() {
        var device = AudioDeviceID(kAudioObjectUnknown)
        var size = UInt32(MemoryLayout<AudioDeviceID>.size)
        var addr = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDefaultSystemOutputDevice,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain)
        guard AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &addr, 0, nil, &size, &device) == noErr else { return }

        var transport: UInt32 = 0
        size = UInt32(MemoryLayout<UInt32>.size)
        addr.mSelector = kAudioDevicePropertyTransportType
        AudioObjectGetPropertyData(device, &addr, 0, nil, &size, &transport)
        if transport == kAudioDeviceTransportTypeBuiltIn {
            label = L("This Mac", "Bu Mac")
            return
        }

        var name: Unmanaged<CFString>?
        size = UInt32(MemoryLayout<Unmanaged<CFString>?>.size)
        addr.mSelector = kAudioObjectPropertyName
        if AudioObjectGetPropertyData(device, &addr, 0, nil, &size, &name) == noErr, let name {
            label = name.takeRetainedValue() as String
        }
    }
}

// MARK: - Tek renk uygulama simgesi (başlığın yanındaki uygulama logosu)

enum AppGlyph {
    private static var cache: [String: NSImage] = [:]
    private static let side = 128

    /// Yüklü uygulamanın kendi simgesinden beyaz tek renkli glif üretir:
    /// parlak kısımlar beyaz, koyu kısımlar şeffaf olur.
    ///
    /// Simge doğrudan 128×128'lik bir bitmap'e çizilir ve parlaklık → saydamlık dönüşümü elle yapılır.
    /// (Önceden TIFF + Core Image kullanılıyordu: simgenin 1024 px'e kadar tüm boyutları kodlanıyor,
    /// 1024×1024'lük bir Core Image yüzeyi kalıcı olarak bellekte kalıyordu.)
    static func mono(for source: PlayerSource) -> NSImage? {
        guard let id = source.bundleID else { return nil }
        if let cached = cache[id] { return cached }
        guard let url = NSWorkspace.shared.urlForApplication(withBundleIdentifier: id) else { return nil }
        let icon = NSWorkspace.shared.icon(forFile: url.path)

        let n = side
        var px = [UInt8](repeating: 0, count: n * n * 4)
        let drawn = px.withUnsafeMutableBytes { buf -> Bool in
            guard let ctx = CGContext(data: buf.baseAddress, width: n, height: n, bitsPerComponent: 8,
                                      bytesPerRow: n * 4, space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
            NSGraphicsContext.saveGraphicsState()
            NSGraphicsContext.current = NSGraphicsContext(cgContext: ctx, flipped: false)
            icon.draw(in: NSRect(x: 0, y: 0, width: n, height: n), from: .zero, operation: .copy, fraction: 1)
            NSGraphicsContext.restoreGraphicsState()
            return true
        }
        guard drawn else { return nil }

        // Parlaklık → saydamlık: yeşil Spotify dairesi opak beyaz, siyah çizgiler şeffaf
        for i in 0..<(n * n) {
            let o = i * 4
            let r = Double(px[o]), g = Double(px[o + 1]), b = Double(px[o + 2])   // önceden çarpılmış
            let luminance = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255
            let alpha = min(1, max(0, luminance * 4 - 1.2))   // soluk kenar parlamaları elenir
            let a = UInt8(alpha * 255)
            px[o] = a; px[o + 1] = a; px[o + 2] = a; px[o + 3] = a      // beyaz × alfa (önceden çarpılmış)
        }

        let full: CGImage? = px.withUnsafeMutableBytes { buf in
            CGContext(data: buf.baseAddress, width: n, height: n, bitsPerComponent: 8, bytesPerRow: n * 4,
                      space: CGColorSpaceCreateDeviceRGB(),
                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)?.makeImage()
        }
        guard let full else { return nil }
        let cg = trimTransparent(full) ?? full
        let image = NSImage(cgImage: cg, size: NSSize(width: cg.width, height: cg.height))
        cache[id] = image
        return image
    }

    private static func trimTransparent(_ image: CGImage) -> CGImage? {
        let w = image.width, h = image.height
        var px = [UInt8](repeating: 0, count: w * h * 4)
        let ok = px.withUnsafeMutableBytes { buf -> Bool in
            guard let ctx = CGContext(data: buf.baseAddress, width: w, height: h, bitsPerComponent: 8,
                                      bytesPerRow: w * 4, space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
            ctx.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
            return true
        }
        guard ok else { return nil }
        var minX = w, minY = h, maxX = -1, maxY = -1
        for y in 0..<h {
            for x in 0..<w where px[(y * w + x) * 4 + 3] > 90 {
                minX = min(minX, x); maxX = max(maxX, x)
                minY = min(minY, y); maxY = max(maxY, y)
            }
        }
        guard maxX > minX, maxY > minY else { return nil }
        let side = max(maxX - minX, maxY - minY) + 1
        let cx = (minX + maxX) / 2, cy = (minY + maxY) / 2
        let rect = CGRect(x: cx - side / 2, y: cy - side / 2, width: side, height: side)
            .intersection(CGRect(x: 0, y: 0, width: w, height: h))
        return image.cropping(to: rect)
    }
}
