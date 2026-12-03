import Foundation

// Tema üretimi: renk uyumu, kapaktan tema, "Şaşırt beni".

enum Harmony: String, CaseIterable, Identifiable, Codable {
    case analogous, complementary, triadic, monochrome
    var id: String { rawValue }

    var title: String {
        switch self {
        case .analogous: return L("Analogous", "Analog")
        case .complementary: return L("Complementary", "Tamamlayıcı")
        case .triadic: return L("Triadic", "Üçlü")
        case .monochrome: return L("Monochrome", "Monokrom")
        }
    }

    var symbol: String {
        switch self {
        case .analogous: return "circle.lefthalf.filled"
        case .complementary: return "circle.righthalf.filled"
        case .triadic: return "triangle"
        case .monochrome: return "circle.dotted"
        }
    }

    /// Bir temel renkten (okunaklı doygunluk/parlaklıkla) 4 renk
    func colors(from base: RGB) -> [RGB] {
        let hsv = Palette.hsv(base)
        return colors(baseHue: hsv.x, saturation: max(0.5, hsv.y), value: max(0.85, hsv.z))
    }

    /// Bass, Vokal, Tiz, Ritim için 4 renk (HSV renk çemberinde)
    func colors(baseHue h: Double, saturation s: Double, value v: Double) -> [RGB] {
        func c(_ dh: Double, _ ss: Double = 1, _ vv: Double = 1) -> RGB {
            var hue = (h + dh).truncatingRemainder(dividingBy: 1)
            if hue < 0 { hue += 1 }
            return Palette.rgb(RGB(hue, min(1, s * ss), min(1, v * vv)))
        }
        switch self {
        case .analogous:     return [c(0), c(0.07), c(-0.07), c(0.14, 0.9)]
        case .complementary: return [c(0), c(0.5), c(0.05, 0.8), c(0.55, 0.85)]
        case .triadic:       return [c(0), c(1.0 / 3), c(2.0 / 3), c(0.08, 0.85)]
        case .monochrome:    return [c(0), c(0, 0.55, 1), c(0, 0.3, 1), c(0, 0.8, 0.7)]
        }
    }
}

enum ThemeGenerator {
    static var names: [String] {
        Lang.current == .turkish
            ? ["Gece Yarısı", "Lav", "Kuzey Işıkları", "Mercan", "Sis", "Neon Sokak", "Lavanta",
               "Zümrüt", "Gün Doğumu", "Kozmik", "Kehribar", "Buzul", "Nar", "Gece Mavisi", "Safran"]
            : ["Midnight", "Lava", "Aurora", "Coral", "Mist", "Neon Street", "Lavender",
               "Emerald", "Sunrise", "Cosmic", "Amber", "Glacier", "Pomegranate", "Night Blue", "Saffron"]
    }

    static func darken(_ c: RGB, _ v: Double) -> RGB {
        var hsv = Palette.hsv(c)
        hsv.z = v
        hsv.y = min(1, hsv.y * 1.1)
        return Palette.rgb(hsv)
    }

    /// Kapağın renklerini temaya "dondurur": dalgalar, tutamak ve koyu gradyan zemin
    static func applyArtwork(_ s: inout ThemeSpec, palette: [RGB]) {
        let p = palette.count >= 4 ? palette : Palette.fallback
        s.waveColors = p.prefix(4).map { .custom($0) }
        s.thumbColor = .custom(p[0])
        s.background = .gradient
        s.backgroundColor1 = darken(p[0], 0.3)
        s.backgroundColor2 = darken(p[2], 0.07)
        s.backgroundDim = 0.05
    }

    /// Bass rengini temel alıp uyumlu bir dalga paleti kurar (sabit renkler)
    static func applyHarmony(_ s: inout ThemeSpec, harmony: Harmony, base: RGB) {
        let colors = harmony.colors(from: base)
        s.waveColors = colors.map { .custom($0) }
        s.thumbColor = .custom(colors[0])
    }

    /// Uyumlu palet, her şarkıda kapağın baskın renginden yeniden hesaplanır
    static func followHarmony(_ s: inout ThemeSpec, harmony: Harmony) {
        s.waveColors = Array(repeating: .albumHarmony(harmony), count: 4)
        s.thumbColor = .albumHarmony(harmony)
    }

    /// Tüm renkler her şarkıda kapaktan alınır
    static func followArtwork(_ s: inout ThemeSpec) {
        s.waveColors = [.album, .album, .album, .album]
        s.thumbColor = .album
    }

    /// Zevkli rastgelelik: renkler bir uyum şemasından, değerler okunaklı aralıklardan seçilir
    static func surprise(_ s: inout ThemeSpec) {
        let hue = Double.random(in: 0..<1)
        let harmony = Harmony.allCases.randomElement() ?? .analogous
        let colors = harmony.colors(baseHue: hue, saturation: .random(in: 0.55...0.85), value: .random(in: 0.88...1))
        s.waveColors = colors.map { .custom($0) }
        s.thumbColor = .custom(colors[0])

        s.waveStyle = WaveDrawStyle.allCases.randomElement() ?? .line
        s.background = [.mesh, .gradient, .gradient, .glass, .solid, .artBlurred].randomElement() ?? .gradient
        s.backgroundColor1 = Palette.rgb(RGB(hue, 0.6, 0.24))
        s.backgroundColor2 = Palette.rgb(RGB((hue + 0.08).truncatingRemainder(dividingBy: 1), 0.5, 0.06))
        s.backgroundDim = s.background == .glass ? 0.15 : .random(in: 0...0.3)
        s.backgroundBlur = .random(in: 14...30)

        s.lineWidth = .random(in: 0.8...1.8)
        s.waveHeight = .random(in: 0.75...1.2)
        s.glow = .random(in: 0.3...1.4)
        s.flowSpeed = .random(in: 0.7...1.5)
        s.flowDirection = [.right, .right, .left, .still].randomElement() ?? .right
        s.thumbSize = .random(in: 0.85...1.25)
        s.thumbRing = [0, 1, 1, 1.5].randomElement() ?? 1
        s.cornerRadius = .random(in: 16...min(56, Double(s.layout.baseSize.height / 2)))
        s.borderOpacity = .random(in: 0...0.15)
        s.fontStyle = [.standard, .standard, .rounded, .rounded, .serif, .mono].randomElement() ?? .standard
        s.buttonShape = Bool.random() ? .circle : .plain
    }

    // MARK: Panodan paylaşım

    static let shareprefix = "wavetheme:"

    static func shareCode(_ s: ThemeSpec) -> String {
        var compact = s
        compact.id = ""   // alıcıda yeni kimlik verilir
        let data = (try? JSONEncoder().encode(compact)) ?? Data()
        return shareprefix + data.base64EncodedString()
    }

    /// "wavetheme:…" kodu ya da düz JSON kabul eder
    static func decodeShare(_ text: String) -> Data? {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.hasPrefix(shareprefix) {
            return Data(base64Encoded: String(t.dropFirst(shareprefix.count)))
        }
        if t.hasPrefix("{") { return t.data(using: .utf8) }
        return nil
    }
}
