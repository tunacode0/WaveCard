import AppKit
import SwiftUI

// Her iki kart düzeninin (WaveCard, One UI) ortak çizim parçaları.
// Tüm görsel kararlar ThemeSpec'ten okunur.

// MARK: - macOS buzlu cam (masaüstünü arkadan bulanıklaştırır)

struct VisualEffectBlur: NSViewRepresentable {
    var material: NSVisualEffectView.Material = .hudWindow
    func makeNSView(context: Context) -> NSVisualEffectView {
        let v = NSVisualEffectView()
        v.material = material
        v.blendingMode = .behindWindow
        v.state = .active
        return v
    }
    func updateNSView(_ v: NSVisualEffectView, context: Context) { v.material = material }
}

// MARK: - Arka plan

struct ThemeBackground: View {
    @ObservedObject var np: NowPlaying
    let spec: ThemeSpec
    let size: CGSize

    var body: some View {
        ZStack {
            base
            Color.black.opacity(spec.backgroundDim)
            if spec.background.usesArtwork {
                LinearGradient(colors: [.clear, .black.opacity(0.35)], startPoint: .center, endPoint: .bottom)
            }
            if spec.grain > 0.01 {
                // İnce film greni: gradyanlardaki bantlaşmayı kırar, yüzeye doku verir
                Image(nsImage: Grain.image)
                    .resizable(resizingMode: .tile)
                    .opacity(0.1 * spec.grain)
                    .blendMode(.overlay)
                    .allowsHitTesting(false)
            }
        }
        .frame(width: size.width, height: size.height)
        .clipped()
        .animation(.spring(response: 0.6, dampingFraction: 0.9), value: np.artworkVersion)
    }

    @ViewBuilder private var base: some View {
        switch spec.background {
        case .mesh:
            if #available(macOS 15.0, *) {
                AlbumMesh(palette: np.palette)
                    .animation(.easeInOut(duration: 1.2), value: np.palette)
            } else {
                LinearGradient(colors: np.palette.prefix(3).map { Color(rgb: $0 * 0.7) },
                               startPoint: .topLeading, endPoint: .bottomTrailing)
            }
        case .artSharp, .artBlurred:
            ZStack {
                Color.black
                Group {
                    if let art = np.artwork {
                        Image(nsImage: art)
                            .resizable()
                            .aspectRatio(contentMode: .fill)
                            .frame(width: size.width, height: size.height)
                            .clipped()
                            .blur(radius: spec.background == .artBlurred ? spec.backgroundBlur : 0)
                    } else {
                        LinearGradient(
                            colors: [Color(rgb: np.palette[0], opacity: 0.35), .black, Color(rgb: np.palette[2], opacity: 0.3)],
                            startPoint: .topLeading, endPoint: .bottomTrailing)
                    }
                }
                // Şarkı değişince kapak sağdan kayarak gelir (One UI 8.5+ davranışı)
                .id(np.artworkVersion)
                .transition(.asymmetric(
                    insertion: .move(edge: .trailing).combined(with: .opacity),
                    removal: .move(edge: .leading).combined(with: .opacity)))
            }
        case .glass:
            ZStack {
                VisualEffectBlur()
                Color(rgb: np.palette[0], opacity: 0.16)   // kapak rengiyle hafif tonlanmış cam
            }
        case .solid:
            Color(rgb: spec.backgroundColor1)
        case .gradient:
            LinearGradient(colors: [Color(rgb: spec.backgroundColor1), Color(rgb: spec.backgroundColor2)],
                           startPoint: .topLeading, endPoint: .bottomTrailing)
        }
    }
}

// MARK: - Akışkan arka plan: kapak renklerinden yavaşça dalgalanan mesh gradyan

/// Kartın kenarına üstten vuran ışık: üst kenar parlak, alta doğru söner
struct EdgeLight: View {
    let radius: CGFloat
    let opacity: Double

    var body: some View {
        RoundedRectangle(cornerRadius: radius, style: .continuous)
            .strokeBorder(
                LinearGradient(colors: [.white.opacity(min(1, opacity * 2.6)),
                                        .white.opacity(opacity * 0.6),
                                        .white.opacity(opacity * 0.3)],
                               startPoint: .top, endPoint: .bottom),
                lineWidth: 1)
            .allowsHitTesting(false)
    }
}

@available(macOS 15.0, *)
struct AlbumMesh: View {
    let palette: [RGB]
    @ObservedObject private var activity = Activity.shared

    var body: some View {
        TimelineView(activity.schedule(maxRate: 30)) { tl in
            MeshGradient(width: 3, height: 3,
                         points: Self.points(tl.date.timeIntervalSinceReferenceDate),
                         colors: colors)
        }
    }

    /// Renkler biraz koyulaştırılır ki üstündeki beyaz yazı her kapakta okunaklı kalsın
    private var colors: [Color] {
        let p = palette.count >= 4 ? palette : Palette.fallback
        let dark = RGB(0.03, 0.03, 0.05)
        func c(_ rgb: RGB, _ k: Double) -> Color { Color(rgb: dark + (rgb - dark) * k) }
        return [
            c(p[0], 0.85), c(p[1], 0.65), c(p[2], 0.75),
            c(p[3], 0.55), c(p[0], 0.45), c(p[1], 0.6),
            c(p[2], 0.5),  c(p[3], 0.7),  c(p[0], 0.4),
        ]
    }

    /// Köşeler sabit; kenar ve merkez noktaları farklı hızlarda yavaşça gezinir
    private static func points(_ t: Double) -> [SIMD2<Float>] {
        func w(_ base: Double, _ amp: Double, _ f: Double, _ ph: Double) -> Float {
            Float(base + amp * sin(t * f + ph))
        }
        return [
            SIMD2(0, 0), SIMD2(w(0.5, 0.18, 0.31, 0), 0), SIMD2(1, 0),
            SIMD2(0, w(0.5, 0.2, 0.27, 1)), SIMD2(w(0.5, 0.16, 0.23, 2), w(0.5, 0.16, 0.19, 3)), SIMD2(1, w(0.5, 0.2, 0.29, 4)),
            SIMD2(0, 1), SIMD2(w(0.5, 0.18, 0.21, 5), 1), SIMD2(1, 1),
        ]
    }
}

// MARK: - Dalgalar ve tutamak

enum WaveRenderer {
    static var bandNames: [String] {
        [L("Bass", "Bass"), L("Vocals", "Vokal"), L("Treble", "Tiz"), L("Rhythm", "Ritim")]
    }

    /// Seçilen stile göre dalgaları çizer: çizgi, dolu tepe ya da ikisi.
    /// `ghostTo` verilirse ve tema izin veriyorsa, `end`'den oraya kadar soluk, renksizleşmiş
    /// "henüz çalınmadı" dalgaları da çizilir (desen kesintisiz devam eder).
    static func drawWaves(_ ctx: inout GraphicsContext, engine: WaveEngine, spec: ThemeSpec,
                          from left: Double, to end: Double, baseline: Double,
                          lineAmp: Double, hillAmp: Double, refWidth: Double,
                          ghostTo: Double? = nil,
                          hillFreqs: [Double] = [1.25, 1.8, 2.6, 1.5]) {
        if let ghostEnd = ghostTo, spec.ghostWaves, ghostEnd - end > 6 {
            ctx.drawLayer { layer in
                layer.opacity = 0.3
                layer.addFilter(.saturation(0.3))
                drawCore(&layer, engine: engine, spec: spec, from: end, to: ghostEnd, baseline: baseline,
                         lineAmp: lineAmp * 0.85, hillAmp: hillAmp * 0.85, refWidth: refWidth,
                         hillFreqs: hillFreqs, allowGlow: false)
            }
        }
        drawCore(&ctx, engine: engine, spec: spec, from: left, to: end, baseline: baseline,
                 lineAmp: lineAmp, hillAmp: hillAmp, refWidth: refWidth,
                 hillFreqs: hillFreqs, allowGlow: true)
    }

    private static func drawCore(_ ctx: inout GraphicsContext, engine: WaveEngine, spec: ThemeSpec,
                                 from left: Double, to end: Double, baseline: Double,
                                 lineAmp: Double, hillAmp: Double, refWidth: Double,
                                 hillFreqs: [Double], allowGlow: Bool) {
        let white = RGB(1, 1, 1)
        let palette = engine.colors

        if spec.waveStyle != .line {
            // Dolu tepeler: ekranla karışır, üst üste binen yerler beyaza doğru açılır
            var screen = ctx
            screen.blendMode = .screen
            for i in [3, 2, 0, 1] where spec.visibleWaves[i] {
                let w = engine.renderWave(i)
                let path = engine.hillPath(for: w, index: i, freq: hillFreqs[i], from: left, to: end,
                                           baseline: baseline, maxAmp: hillAmp, refWidth: refWidth)
                let c = spec.waveColor(i, palette: palette)
                let gradient = Gradient(colors: [
                    Color(rgb: c, opacity: spec.waveStyle == .both ? 0.7 : 1.0),
                    Color(rgb: c + (white - c) * 0.22, opacity: spec.waveStyle == .both ? 0.6 : 0.95),
                ])
                screen.fill(path, with: .linearGradient(gradient,
                                                        startPoint: CGPoint(x: 0, y: baseline - hillAmp),
                                                        endPoint: CGPoint(x: 0, y: baseline)))
                screen.stroke(path, with: .color(Color(rgb: c + (white - c) * 0.4, opacity: 0.35)), lineWidth: 1)
            }
        }

        if spec.waveStyle != .filled {
            // Düz çizgiler + parıltı
            for i in engine.waves.indices.reversed() where spec.visibleWaves[i] {
                let w = engine.renderWave(i)
                let path = engine.path(for: w, from: left, to: end, baseline: baseline,
                                       maxAmp: lineAmp, refWidth: refWidth)
                let color = Color(rgb: spec.waveColor(i, palette: palette))
                let width = w.lineWidth * spec.lineWidth
                if allowGlow && spec.glow > 0.01 {
                    // Parıltı: her karede bulanıklaştırma (GPU'da ara görüntü) yerine
                    // giderek genişleyen, saydamlaşan üç çizgi — görünüş yakın, maliyet çok düşük
                    let strength = min(1, (0.3 + 0.5 * w.level) * spec.glow)
                    for (k, a) in [(5.2, 0.07), (3.4, 0.12), (2.1, 0.2)] {
                        ctx.stroke(path, with: .color(color.opacity(a * strength)),
                                   style: StrokeStyle(lineWidth: width * k, lineCap: .round, lineJoin: .round))
                    }
                }
                ctx.stroke(path, with: .color(color),
                           style: StrokeStyle(lineWidth: width, lineCap: .round, lineJoin: .round))
            }
        }
    }

    /// İmleç çizginin üstündeyken: ince dikey işaret
    static func drawHoverMarker(_ ctx: inout GraphicsContext, x: Double, y: Double, height: Double) {
        let rect = CGRect(x: x - 1, y: y - height / 2, width: 2, height: height)
        ctx.fill(Path(roundedRect: rect, cornerRadius: 1), with: .color(.white.opacity(0.85)))
    }

    /// Tutamak: renkli parlama + beyaz halka + renkli dolgu (halka 0 ise sadece dolgu)
    static func drawThumb(_ ctx: inout GraphicsContext, x: Double, y: Double, radius r: Double,
                          ring: Double, color: Color, glow: Double, pulse: Double,
                          blurK: Double, spreadK: Double) {
        if glow > 0.01 {
            // Yumuşak parlama: bulanıklaştırılmış daire yerine aynı izlenimi veren radyal geçiş
            let g = r * (spreadK + blurK * 1.6) * pulse
            let a = min(1, 0.9 * glow)
            let shading = GraphicsContext.Shading.radialGradient(
                Gradient(stops: [
                    .init(color: color.opacity(a), location: 0),
                    .init(color: color.opacity(a * 0.75), location: 0.32),
                    .init(color: color.opacity(a * 0.28), location: 0.62),
                    .init(color: color.opacity(0), location: 1),
                ]),
                center: CGPoint(x: x, y: y), startRadius: 0, endRadius: g)
            ctx.fill(Path(ellipseIn: CGRect(x: x - g, y: y - g, width: 2 * g, height: 2 * g)), with: shading)
        }
        if ring > 0.1 {
            ctx.fill(Path(ellipseIn: CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r)), with: .color(.white))
            let inner = max(1, r - ring)
            ctx.fill(Path(ellipseIn: CGRect(x: x - inner, y: y - inner, width: 2 * inner, height: 2 * inner)), with: .color(color))
        } else {
            ctx.fill(Path(ellipseIn: CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r)), with: .color(color))
        }
    }
}

// MARK: - Buton stilleri (basınca yumuşakça küçülür)

struct ThemedButtonStyle: ButtonStyle {
    var shape: ButtonShape
    var baseOpacity: Double = 0.10

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(Circle().fill(.white.opacity(shape == .circle
                                                     ? (configuration.isPressed ? baseOpacity * 2.2 : baseOpacity)
                                                     : (configuration.isPressed ? 0.12 : 0))))
            .contentShape(Circle())
            .scaleEffect(configuration.isPressed ? 0.9 : 1)
            .animation(.spring(response: 0.28, dampingFraction: 0.7), value: configuration.isPressed)
    }
}

struct PlainPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .opacity(configuration.isPressed ? 0.6 : 1)
            .scaleEffect(configuration.isPressed ? 0.88 : 1)
            .animation(.spring(response: 0.28, dampingFraction: 0.7), value: configuration.isPressed)
    }
}

// MARK: - Temaya göre doğru kart düzeni

struct ThemedCard: View {
    @ObservedObject var np: NowPlaying
    @ObservedObject var settings: AppSettings
    @ObservedObject var output: AudioOutputInfo
    let engine: WaveEngine
    let spec: ThemeSpec
    var shown = true
    var playlist: PlaylistHook? = nil

    var body: some View {
        switch spec.layout {
        case .wave:
            CardView(np: np, output: output, settings: settings, engine: engine, spec: spec, shown: shown, playlist: playlist)
        case .oneUI:
            OneUICardView(np: np, output: output, settings: settings, engine: engine, spec: spec, shown: shown, playlist: playlist)
        }
    }
}

// MARK: - Renk dönüşümü

extension RGB {
    init(_ color: Color) {
        let ns = NSColor(color).usingColorSpace(.sRGB) ?? .white
        self.init(Double(ns.redComponent), Double(ns.greenComponent), Double(ns.blueComponent))
    }
}
