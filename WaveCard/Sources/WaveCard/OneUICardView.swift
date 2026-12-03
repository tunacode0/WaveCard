import AppKit
import SwiftUI

/// One UI 9 medya oynatıcı düzeni.
///
/// Tüm ölçüler referans ekran görüntüsünden piksel olarak alındı (kart: 1820×755 px)
/// ve `k = kartYüksekliği / 755` ile pt'ye ölçekleniyor. Böylece oranlar birebir korunur.
enum OneUIMetrics {
    static let refHeight: CGFloat = 755
    static let inset: CGFloat = 138          // içerik sol/sağ boşluğu
    static let headerY: CGFloat = 113        // "This phone" satırı merkezi
    static let headerFont: CGFloat = 60
    static let outputIconFromRight: CGFloat = 182
    static let outputIconSize: CGFloat = 76
    static let titleY: CGFloat = 240
    static let titleFont: CGFloat = 72
    static let appIcon: CGFloat = 80
    static let appIconGap: CGFloat = 40
    static let marqueeGap: CGFloat = 120
    static let lineY: CGFloat = 375
    static let playedLine: CGFloat = 11
    static let restLine: CGFloat = 10
    static let restGap: CGFloat = 28         // tutamak ile kalan çizgi arası
    static let thumbRadius: CGFloat = 41
    static let thumbRing: CGFloat = 7
    static let hillMax: CGFloat = 118        // dalga tepesi en fazla
    static let timeY: CGFloat = 458
    static let timeFont: CGFloat = 50
    static let controlsY: CGFloat = 600
    static let circle: CGFloat = 212
    static let circleStep: CGFloat = 306     // önceki/oynat/sonraki merkezleri arası
    static let outerStep: CGFloat = 566      // karıştır ve + butonlarının merkeze uzaklığı
    static let transportGlyph: CGFloat = 66
    static let shuffleGlyph: CGFloat = 84
    static let addGlyph: CGFloat = 92
}

struct OneUICardView: View {
    @ObservedObject var np: NowPlaying
    @ObservedObject var output: AudioOutputInfo
    @ObservedObject var settings: AppSettings
    let engine: WaveEngine
    let spec: ThemeSpec
    var shown = true
    var playlist: PlaylistHook? = nil

    private typealias M = OneUIMetrics
    private var W: CGFloat { spec.cardSize.width }
    private var H: CGFloat { spec.cardSize.height }
    private var k: CGFloat { H / M.refHeight }
    private var contentWidth: CGFloat { W - 2 * M.inset * k }

    var body: some View {
        ZStack(alignment: .topLeading) {
            ThemeBackground(np: np, spec: spec, size: CGSize(width: W, height: H))
            OneUIProgressCanvas(np: np, engine: engine, spec: spec)
                .frame(width: W, height: H)
                .allowsHitTesting(false)
            header.stagger(shown, delay: 0.05)
            titleRow.stagger(shown, delay: 0.10)
            times
            scrubArea
            controls.stagger(shown, delay: 0.18)
        }
        .frame(width: W, height: H)
        .clipShape(RoundedRectangle(cornerRadius: spec.scaledCornerRadius, style: .continuous))
        .overlay(EdgeLight(radius: spec.scaledCornerRadius, opacity: spec.borderOpacity))
        .environment(\.colorScheme, .dark)
    }

    // MARK: Üst satır: çıkış cihazı + çıkış simgesi

    private var header: some View {
        ZStack {
            Text(spec.showOutput ? output.label : np.sourceName)
                .font(spec.font(M.headerFont * k, .semibold))
                .foregroundStyle(.white.opacity(0.95))
                .lineLimit(1)
                .frame(width: contentWidth - 60, alignment: .leading)
                .position(x: M.inset * k + (contentWidth - 60) / 2, y: M.headerY * k)

            Button(action: Self.openSoundSettings) {
                OutputGlyph()
                    .frame(width: M.outputIconSize * k, height: M.outputIconSize * k)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PlainPressStyle())
            .help(L("Audio output", "Ses çıkışı"))
            .position(x: W - M.outputIconFromRight * k, y: M.headerY * k)

            if let hook = playlist, np.source == .spotify {
                PlaylistButton(hook: hook, size: 100 * k, glyph: 50 * k)
                    .position(x: W - (M.outputIconFromRight + 120) * k, y: M.headerY * k)
                    .transition(.scale.combined(with: .opacity))
            }
        }
    }

    static func openSoundSettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.Sound-Settings.extension") {
            NSWorkspace.shared.open(url)
        }
    }

    // MARK: Başlık: uygulama logosu + şarkı adı, sığmazsa kayar

    private var titleRow: some View {
        MarqueeTitle(
            title: np.title,
            subtitle: spec.showArtist && !np.artist.isEmpty && np.artist != np.sourceName ? np.artist : nil,
            icon: spec.showAppLogo ? (AppGlyph.mono(for: np.source)
                ?? NSImage(systemSymbolName: np.source == .youtube ? "play.rectangle.fill" : "waveform",
                           accessibilityDescription: nil)) : nil,
            spec: spec,
            fontSize: M.titleFont * k,
            iconSize: M.appIcon * k,
            gap: M.appIconGap * k,
            loopGap: M.marqueeGap * k,
            width: contentWidth,
            startDate: np.titleChangedAt)
            .frame(width: contentWidth, height: M.titleFont * k * 1.5)
            .position(x: W / 2, y: M.titleY * k)
    }

    // MARK: Süreler

    private var times: some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { tl in
            HStack {
                if np.duration > 0 {
                    Text(CardView.format(np.scrubFraction.map { $0 * np.duration } ?? np.livePosition(at: tl.date)))
                    Spacer()
                    Text(CardView.format(np.duration))
                } else if np.youtubeNeedsJS != nil {
                    BrowserPermissionHint(font: spec.font(M.timeFont * k * 0.82, .medium), action: np.showYouTubeHelp)
                    Spacer()
                } else {
                    Text(L("Live", "Canlı"))
                    Spacer()
                }
            }
            .font(spec.font(M.timeFont * k, .regular).monospacedDigit())
            .foregroundStyle(.white.opacity(0.62))
            .frame(width: contentWidth)
            .position(x: W / 2, y: M.timeY * k)
        }
    }

    /// Çizgi çevresindeki şerit: tıkla/sürükle → o noktaya atla; üstünde gezin → süre önizlemesi
    private var scrubArea: some View {
        ZStack(alignment: .topLeading) {
            Color.clear
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { v in
                            guard np.canSeek else { return }
                            np.scrubFraction = min(1, max(0, v.location.x / contentWidth))
                        }
                        .onEnded { v in
                            guard np.canSeek else { return }
                            np.seek(to: min(1, max(0, v.location.x / contentWidth)) * np.duration)
                            np.scrubFraction = nil
                        })
                .onContinuousHover { phase in
                    switch phase {
                    case .active(let p) where np.canSeek:
                        np.hoverFraction = min(1, max(0, p.x / contentWidth))
                    default:
                        if np.hoverFraction != nil { np.hoverFraction = nil }
                    }
                }
            if let f = np.scrubFraction ?? np.hoverFraction, np.canSeek {
                TimeBubble(text: CardView.format(f * np.duration), font: spec.font(42 * k, .semibold).monospacedDigit())
                    .position(x: min(max(26, f * contentWidth), contentWidth - 26), y: -8)
                    .transition(.opacity)
            }
        }
        .frame(width: contentWidth, height: 44)
        .position(x: W / 2, y: M.lineY * k)
    }

    // MARK: Kontroller: karıştır · ◀◀ · ▶/❚❚ · ▶▶ · +

    private var controls: some View {
        let y = M.controlsY * k
        let cx = W / 2
        let disabled = np.source == .system
        return ZStack {
            if spec.showShuffle {
                Button(action: np.toggleShuffle) {
                    Image(systemName: "shuffle")
                        .font(.system(size: M.shuffleGlyph * k * 0.9, weight: .medium))
                        .foregroundStyle(np.shuffleOn ? Color(rgb: spec.resolvedThumbColor(palette: engine.colors)) : .white)
                        .frame(width: M.shuffleGlyph * k * 1.3, height: M.shuffleGlyph * k * 1.3)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PlainPressStyle())
                .opacity(np.canShuffle ? 1 : 0.35)
                .disabled(!np.canShuffle)
                .help(L("Shuffle", "Karıştır"))
                .position(x: cx - M.outerStep * k, y: y)
            }

            transport("backward.end.fill", action: np.previous)
                .position(x: cx - M.circleStep * k, y: y)
            transport(np.isPlaying ? "pause.fill" : "play.fill", action: np.playPause)
                .position(x: cx, y: y)
            transport("forward.end.fill", action: np.next)
                .position(x: cx + M.circleStep * k, y: y)

            if spec.showAdd {
                Button(action: np.addAction) {
                    Image(systemName: np.favorite ? "checkmark.circle" : "plus.circle")
                        .font(.system(size: M.addGlyph * k * 0.98, weight: .regular))
                        .foregroundStyle(.white)
                        .contentTransition(.symbolEffect(.replace))
                        .frame(width: M.addGlyph * k * 1.3, height: M.addGlyph * k * 1.3)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PlainPressStyle())
                .help(np.source == .music ? L("Add to Favorites", "Favorilere ekle") : L("Open the app", "Uygulamayı aç"))
                .position(x: cx + M.outerStep * k, y: y)
            }
        }
        .opacity(disabled ? 0.4 : 1)
        .disabled(disabled)
    }

    private func transport(_ symbol: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: M.transportGlyph * k * 0.9, weight: .semibold))
                .foregroundStyle(.white)
                .contentTransition(.symbolEffect(.replace))
                .frame(width: M.circle * k, height: M.circle * k)
        }
        .buttonStyle(ThemedButtonStyle(shape: spec.buttonShape))
    }
}

// MARK: - Çıkış cihazı simgesi (üçgen + onu saran yay)

struct OutputGlyph: View {
    var body: some View {
        Canvas { ctx, size in
            let s = min(size.width, size.height)
            let ox = (size.width - s) / 2, oy = (size.height - s) / 2
            func p(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: ox + x * s, y: oy + y * s) }

            var tri = Path()
            tri.move(to: p(0.05, 0.21))
            tri.addLine(to: p(0.05, 0.79))
            tri.addLine(to: p(0.50, 0.50))
            tri.closeSubpath()
            ctx.fill(tri, with: .color(.white))

            var arc = Path()
            let c = (x: 0.53, y: 0.50), r = 0.40
            for (i, a) in stride(from: -108.0, through: 120.0, by: 4).enumerated() {
                let rad = a * .pi / 180
                let pt = p(c.x + r * cos(rad), c.y + r * sin(rad))
                if i == 0 { arc.move(to: pt) } else { arc.addLine(to: pt) }
            }
            ctx.stroke(arc, with: .color(.white),
                       style: StrokeStyle(lineWidth: s * 0.12, lineCap: .round, lineJoin: .round))
        }
    }
}

// MARK: - Kayan başlık (Android marquee gibi: 1.5 sn bekler, sonra sürekli kayar)

struct MarqueeTitle: View {
    let title: String
    let subtitle: String?
    let icon: NSImage?
    let spec: ThemeSpec
    let fontSize: CGFloat
    let iconSize: CGFloat
    let gap: CGFloat
    let loopGap: CGFloat
    let width: CGFloat
    let startDate: Date
    var alignLeading = false
    var weight: Font.Weight = .semibold
    @ObservedObject private var activity = Activity.shared

    private var unitWidth: CGFloat {
        let font = spec.nsFont(fontSize, weight == .bold ? .bold : .semibold)
        var text = title
        if let subtitle { text += "  ·  " + subtitle }
        let textW = ceil((text as NSString).size(withAttributes: [.font: font]).width)
        return (icon == nil ? 0 : iconSize + gap) + textW
    }

    var body: some View {
        let measured = unitWidth   // bir kez ölç (her karede metin ölçümü yapma)
        if measured <= width {
            unit.frame(width: width, alignment: alignLeading ? .leading : .center)   // sığıyorsa sabit
        } else {
            TimelineView(activity.schedule(maxRate: 60)) { tl in
                let cycle = Double(measured + loopGap)
                let t = max(0, tl.date.timeIntervalSince(startDate) - 1.5)
                let offset = CGFloat((t * 34).truncatingRemainder(dividingBy: cycle))
                HStack(spacing: loopGap) { unit; unit }
                    .fixedSize()
                    .offset(x: -offset)
                    .frame(width: width, alignment: .leading)
                    .clipped()
            }
        }
    }

    private var unit: some View {
        HStack(spacing: gap) {
            if let icon {
                Image(nsImage: icon)
                    .renderingMode(icon.isTemplate ? .template : .original)   // sistem simgeleri beyaza boyansın
                    .resizable()
                    .interpolation(.high)
                    .aspectRatio(contentMode: .fit)
                    .foregroundStyle(.white)
                    .frame(width: iconSize, height: iconSize)
            }
            titleText
                .lineLimit(1)
                .fixedSize()
        }
    }

    private var titleText: Text {
        let main = Text(title).font(spec.font(fontSize, weight)).foregroundColor(.white)
        guard let subtitle else { return main }
        return main + Text("  ·  " + subtitle).font(spec.font(fontSize, .regular)).foregroundColor(.white.opacity(0.6))
    }
}

// MARK: - Çizgi, dalgalar ve tutamak

struct OneUIProgressCanvas: View {
    @ObservedObject var np: NowPlaying
    let engine: WaveEngine
    let spec: ThemeSpec
    @ObservedObject private var activity = Activity.shared

    var body: some View {
        TimelineView(activity.schedule) { tl in
            Canvas { ctx, size in
                draw(&ctx, size: size, date: tl.date)
            }
        }
    }

    private func draw(_ ctx: inout GraphicsContext, size: CGSize, date: Date) {
        typealias M = OneUIMetrics
        let now = date.timeIntervalSinceReferenceDate
        engine.step(now: now)

        let k = Double(size.height / M.refHeight)
        let left = Double(M.inset) * k
        let right = Double(size.width) - Double(M.inset) * k
        let width = right - left
        let lineY = Double(M.lineY) * k
        let hasTrack = np.duration > 0
        let scrubbing = np.scrubFraction != nil
        let frac = np.scrubFraction ?? (hasTrack ? np.livePosition(at: date) / np.duration : 1)
        let reveal = engine.reveal(now: now)
        let thumbX = left + width * min(1, max(0, frac)) * reveal
        let r = Double(M.thumbRadius) * k * spec.thumbSize * ThumbScale.size * (scrubbing ? 1.15 : 1)

        // Kalan kısım: gri, tutamaktan sonra küçük bir boşlukla başlar
        if hasTrack {
            let start = thumbX + r + Double(M.restGap) * k
            if start < right {
                var rest = Path()
                rest.move(to: CGPoint(x: start, y: lineY))
                rest.addLine(to: CGPoint(x: right, y: lineY))
                ctx.stroke(rest, with: .color(.white.opacity(0.42 * reveal)),
                           style: StrokeStyle(lineWidth: Double(M.restLine) * k, lineCap: .round))
            }
        }

        // Dalgalar (temaya göre dolu tepeler / çizgiler)
        let amp = Double(M.hillMax) * k * reveal * spec.waveHeight
        WaveRenderer.drawWaves(&ctx, engine: engine, spec: spec,
                               from: left, to: hasTrack ? thumbX : right, baseline: lineY,
                               lineAmp: amp * 0.9, hillAmp: amp, refWidth: width,
                               ghostTo: hasTrack ? right : nil)

        // Çalınan kısım: beyaz, soldan hafif saydam başlar, yumuşak parıltılı
        var played = Path()
        played.move(to: CGPoint(x: left, y: lineY))
        played.addLine(to: CGPoint(x: thumbX, y: lineY))
        let lineGradient = GraphicsContext.Shading.linearGradient(
            Gradient(colors: [.white.opacity(0.5), .white]),
            startPoint: CGPoint(x: left, y: lineY),
            endPoint: CGPoint(x: max(left + 1, thumbX), y: lineY))
        // Hafif parıltı: bulanıklaştırma yerine geniş, saydam bir çizgi
        var glowCtx = ctx
        glowCtx.opacity = 0.22
        glowCtx.stroke(played, with: lineGradient,
                       style: StrokeStyle(lineWidth: Double(M.playedLine) * k * 2.4, lineCap: .round))
        ctx.stroke(played, with: lineGradient,
                   style: StrokeStyle(lineWidth: Double(M.playedLine) * k, lineCap: .round))

        // Tutamak: renkli dolgu, beyaz halka, güçlü renkli parlama
        guard hasTrack else { return }
        if let hover = np.hoverFraction, !scrubbing {
            WaveRenderer.drawHoverMarker(&ctx, x: left + width * hover, y: lineY, height: 34 * k)
        }
        WaveRenderer.drawThumb(&ctx, x: thumbX, y: lineY, radius: r,
                               ring: Double(M.thumbRing) * k * spec.thumbRing * ThumbScale.ring,
                               color: Color(rgb: spec.resolvedThumbColor(palette: engine.colors)),
                               glow: spec.glow, pulse: 1 + 0.35 * engine.waves[0].level,
                               blurK: 0.54, spreadK: 1.45)
    }
}
