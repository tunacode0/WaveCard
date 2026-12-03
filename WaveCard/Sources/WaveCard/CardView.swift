import SwiftUI

/// WaveCard düzeni. Taban boyutta (540×310) çizilir, temanın boyutuna göre ölçeklenir.
///
/// Hiyerarşi: kapak + başlık bilgiyi taşır, dalga canlılığı, tek dolu buton (oynat) eylemi.
/// Geri kalan her şey ikincil: soluk, küçük, sade.
struct CardView: View {
    @ObservedObject var np: NowPlaying
    @ObservedObject var output: AudioOutputInfo
    @ObservedObject var settings: AppSettings
    let engine: WaveEngine
    let spec: ThemeSpec
    var shown = true
    var playlist: PlaylistHook? = nil

    static let size = ThemeLayout.wave.baseSize
    private static let pad: CGFloat = 24
    private static let art: CGFloat = 68

    var body: some View {
        let f = spec.cardScale.factor
        ZStack {
            ThemeBackground(np: np, spec: spec, size: Self.size)
            VStack(alignment: .leading, spacing: 0) {
                header
                    .stagger(shown, delay: 0.04)
                trackInfo
                    .padding(.top, 14)
                    .stagger(shown, delay: 0.09)
                Spacer(minLength: 0)
                progress
                controls
                    .padding(.top, 6)
                    .stagger(shown, delay: 0.16)
            }
            .padding(.horizontal, Self.pad)
            .padding(.top, 20)
            .padding(.bottom, 16)
        }
        .frame(width: Self.size.width, height: Self.size.height)
        .clipShape(RoundedRectangle(cornerRadius: spec.cornerRadius, style: .continuous))
        .overlay(EdgeLight(radius: spec.cornerRadius, opacity: spec.borderOpacity))
        .environment(\.colorScheme, .dark)
        .scaleEffect(f)
        .frame(width: Self.size.width * f, height: Self.size.height * f)
    }

    // MARK: Üst satır: kaynak (solda) · ses çıkışı (sağda)

    private var header: some View {
        HStack(spacing: 7) {
            if spec.showAppLogo {
                Group {
                    if let glyph = AppGlyph.mono(for: np.source) {
                        Image(nsImage: glyph).resizable()
                    } else {
                        Image(systemName: np.source == .youtube ? "play.rectangle.fill" : "waveform")
                            .resizable().scaledToFit()
                    }
                }
                .frame(width: 14, height: 14)
                .opacity(0.8)
            }
            Text(np.sourceName)
                .font(spec.font(12.5, .semibold))
                .foregroundStyle(.white.opacity(0.7))
                .lineLimit(1)
            Spacer()
            if spec.showOutput {
                Text(output.label)
                    .font(spec.font(12, .medium))
                    .foregroundStyle(.white.opacity(0.55))
                    .lineLimit(1)
            }
            if let hook = playlist, np.source == .spotify {
                PlaylistButton(hook: hook)
                    .transition(.scale.combined(with: .opacity))
            }
            Button(action: OneUICardView.openSoundSettings) {
                OutputGlyph()
                    .frame(width: 17, height: 17)
                    .opacity(0.8)
                    .frame(width: 26, height: 22)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PlainPressStyle())
            .help(L("Audio output: \(output.label)", "Ses çıkışı: \(output.label)"))
        }
        .frame(height: 22)
    }

    // MARK: Kapak + başlık + sanatçı

    private var trackInfo: some View {
        HStack(spacing: 14) {
            artwork
            VStack(alignment: .leading, spacing: 3) {
                MarqueeTitle(
                    title: np.title, subtitle: nil, icon: nil, spec: spec,
                    fontSize: 20, iconSize: 0, gap: 0, loopGap: 48,
                    width: Self.size.width - 2 * Self.pad - Self.art - 14,
                    startDate: np.titleChangedAt, alignLeading: true, weight: .bold)
                    .frame(height: 26)
                if let message = np.statusMessage {
                    Text(message)
                        .font(spec.font(13, .medium))
                        .foregroundStyle(.orange.opacity(0.95))
                        .lineLimit(1)
                } else if spec.showArtist {
                    Text(np.artist.isEmpty ? " " : np.artist)
                        .font(spec.font(14, .regular))
                        .foregroundStyle(.white.opacity(0.62))
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
    }

    /// Kapak: kendi renginde yumuşak bir ışık saçar; bass vurdukça çok hafif "nefes alır"
    private var artwork: some View {
        ArtworkView(np: np, engine: engine, size: Self.art)
    }

    // MARK: Dalgalar + çizgi + süreler

    private var progress: some View {
        VStack(spacing: 5) {
            // Canvas yerleşimde 88pt yer kaplar ama her yöne `overflow` kadar taşarak çizer;
            // böylece tutamağın parlaması alt/yan kenarda kesilmez.
            ProgressWaveCanvas(np: np, engine: engine, spec: spec)
                .frame(height: 88 + ProgressWaveCanvas.overflow)
                .padding(.horizontal, -(8 + ProgressWaveCanvas.overflow))
                .padding(.bottom, -ProgressWaveCanvas.overflow)
                .overlay(alignment: .bottom) { scrubArea }
                .zIndex(-1)
            TimelineView(.periodic(from: .now, by: 0.5)) { tl in
                let pos = np.scrubFraction.map { $0 * np.duration } ?? np.livePosition(at: tl.date)
                HStack {
                    if np.duration > 0 {
                        Text(Self.format(pos))
                        Spacer()
                        Text("-" + Self.format(max(0, np.duration - pos)))   // kalan süre
                    } else if np.youtubeNeedsJS != nil {
                        BrowserPermissionHint(font: spec.font(11, .medium), action: np.showYouTubeHelp)
                        Spacer()
                    } else {
                        HStack(spacing: 5) {
                            Circle().fill(.white.opacity(0.7)).frame(width: 5, height: 5)
                            Text(L("Live", "Canlı"))
                        }
                        Spacer()
                    }
                }
                .font(spec.font(11.5, .medium).monospacedDigit())
                .foregroundStyle(.white.opacity(0.55))
            }
        }
    }

    /// Çizginin çevresindeki 40pt'lik şerit: tıkla/sürükle → o noktaya git; üstünde gezin → süre önizlemesi
    private var scrubArea: some View {
        GeometryReader { geo in
            ZStack(alignment: .topLeading) {
                Color.clear
                    .contentShape(Rectangle())
                    .gesture(
                        DragGesture(minimumDistance: 0)
                            .onChanged { v in
                                guard np.canSeek else { return }
                                np.scrubFraction = min(1, max(0, v.location.x / geo.size.width))
                            }
                            .onEnded { v in
                                guard np.canSeek else { return }
                                let f = min(1, max(0, v.location.x / geo.size.width))
                                np.seek(to: f * np.duration)
                                np.scrubFraction = nil
                            }
                    )
                    .onContinuousHover { phase in
                        switch phase {
                        case .active(let p) where np.canSeek:
                            np.hoverFraction = min(1, max(0, p.x / geo.size.width))
                        default:
                            if np.hoverFraction != nil { np.hoverFraction = nil }
                        }
                    }
                if let f = np.scrubFraction ?? np.hoverFraction, np.canSeek {
                    TimeBubble(text: Self.format(f * np.duration), font: spec.font(11, .semibold).monospacedDigit())
                        .position(x: min(max(24, f * geo.size.width), geo.size.width - 24), y: 4)
                        .transition(.opacity)
                }
            }
        }
        .frame(height: 40)
    }

    // MARK: Kontroller: tek birincil eylem (oynat), gerisi ikincil

    private var controls: some View {
        HStack(spacing: 30) {
            Spacer()
            if spec.showShuffle {
                Button(action: np.toggleShuffle) {
                    Image(systemName: "shuffle")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(np.shuffleOn ? Color(rgb: spec.resolvedThumbColor(palette: engine.colors)) : .white.opacity(0.75))
                        .frame(width: 32, height: 32)
                }
                .buttonStyle(PlainPressStyle())
                .opacity(np.canShuffle ? 1 : 0.35)
                .disabled(!np.canShuffle)
            }
            ControlButton(symbol: "backward.fill", size: 38, shape: spec.buttonShape, action: np.previous)
            PrimaryPlayButton(isPlaying: np.isPlaying, action: np.playPause)
            ControlButton(symbol: "forward.fill", size: 38, shape: spec.buttonShape, action: np.next)
            if spec.showAdd {
                Button(action: np.addAction) {
                    Image(systemName: np.favorite ? "checkmark.circle" : "plus.circle")
                        .font(.system(size: 17, weight: .regular))
                        .foregroundStyle(.white.opacity(0.85))
                        .contentTransition(.symbolEffect(.replace))
                        .frame(width: 32, height: 32)
                }
                .buttonStyle(PlainPressStyle())
            }
            Spacer()
        }
        .opacity(np.source == .system ? 0.35 : 1)
        .disabled(np.source == .system)
    }

    static func format(_ t: Double) -> String {
        guard t.isFinite else { return "00:00" }
        let s = Int(t.rounded(.down))
        return String(format: "%02d:%02d", s / 60, s % 60)
    }
}

/// Birincil eylem: dolu beyaz daire, koyu simge
private struct PrimaryPlayButton: View {
    let isPlaying: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: isPlaying ? "pause.fill" : "play.fill")
                .font(.system(size: 18, weight: .bold))
                .foregroundStyle(.black.opacity(0.85))
                .contentTransition(.symbolEffect(.replace))
                .offset(x: isPlaying ? 0 : 1.5)   // ▶ optik olarak ortalansın
                .frame(width: 48, height: 48)
                .background(Circle().fill(.white))
                .shadow(color: .black.opacity(0.25), radius: 8, y: 3)
        }
        .buttonStyle(PlainPressStyle())
    }
}

private struct ControlButton: View {
    let symbol: String
    var size: CGFloat = 42
    let shape: ButtonShape
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: size * 0.42, weight: .semibold))
                .foregroundStyle(.white.opacity(0.92))
                .contentTransition(.symbolEffect(.replace))
                .frame(width: size, height: size)
        }
        .buttonStyle(ThemedButtonStyle(shape: shape))
    }
}

/// Çizgi + çalınan kısmın üstünde dalgalar + renkli tutamak. Hepsi aynı karede çizilir.
struct ProgressWaveCanvas: View {
    /// Parlamanın taşabileceği ek çizim payı (her yönde)
    static let overflow: CGFloat = 44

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
        .allowsHitTesting(false)
    }

    private func draw(_ ctx: inout GraphicsContext, size: CGSize, date: Date) {
        let now = date.timeIntervalSinceReferenceDate
        engine.step(now: now)

        let inset = 8 + Double(Self.overflow)   // tutamak + parlama kenarda kesilmesin
        let left = inset
        let right = Double(size.width) - inset
        let width = right - left
        let baseline = Double(size.height) - Double(Self.overflow) - 12
        let hasTrack = np.duration > 0
        let scrubbing = np.scrubFraction != nil
        let frac = np.scrubFraction ?? (hasTrack ? np.livePosition(at: date) / np.duration : 1)
        // Açılışta tutamak soldan bulunduğu yere kayar, dalgalar yükselir
        let reveal = engine.reveal(now: now)
        let thumbX = left + width * min(1, max(0, frac)) * reveal

        // Kalan kısım (soluk çizgi)
        if hasTrack {
            var rest = Path()
            rest.move(to: CGPoint(x: thumbX + 14, y: baseline))
            rest.addLine(to: CGPoint(x: right, y: baseline))
            ctx.stroke(rest, with: .color(.white.opacity(0.22 * reveal)),
                       style: StrokeStyle(lineWidth: 4, lineCap: .round))
        }

        // Dalgalar: sadece baştan tutamağa kadar, çizginin üstünde
        let amp = (baseline - 4) * reveal * spec.waveHeight
        WaveRenderer.drawWaves(&ctx, engine: engine, spec: spec,
                               from: left, to: hasTrack ? thumbX : right, baseline: baseline,
                               lineAmp: amp, hillAmp: amp * 0.8, refWidth: width,
                               ghostTo: hasTrack ? right : nil)

        // Çalınan kısım: kapak renginden beyaza akan çizgi
        let accent = Color(rgb: spec.resolvedThumbColor(palette: engine.colors))
        var played = Path()
        played.move(to: CGPoint(x: left, y: baseline))
        played.addLine(to: CGPoint(x: thumbX, y: baseline))
        ctx.stroke(played,
                   with: .linearGradient(Gradient(colors: [accent.opacity(0.55), .white]),
                                         startPoint: CGPoint(x: left, y: baseline),
                                         endPoint: CGPoint(x: max(left + 1, thumbX), y: baseline)),
                   style: StrokeStyle(lineWidth: 4.5, lineCap: .round))

        guard hasTrack else { return }
        if let hover = np.hoverFraction, !scrubbing {
            WaveRenderer.drawHoverMarker(&ctx, x: left + width * hover, y: baseline, height: 12)
        }
        let r = 10 * spec.thumbSize * ThumbScale.size * (scrubbing ? 1.3 : 1)   // sürüklerken tutamak büyür
        WaveRenderer.drawThumb(&ctx, x: thumbX, y: baseline, radius: r, ring: 2.8 * spec.thumbRing * ThumbScale.ring,
                               color: Color(rgb: spec.resolvedThumbColor(palette: engine.colors)),
                               glow: spec.glow, pulse: 1 + 0.6 * engine.waves[0].level,
                               blurK: 0.9, spreadK: 1.6)
    }
}

// MARK: - Kademeli giriş (Apple tarzı: öğeler sırayla, hafif aşağıdan gelir)

private struct Stagger: ViewModifier {
    let shown: Bool
    let delay: Double
    func body(content: Content) -> some View {
        content
            .opacity(shown ? 1 : 0)
            .offset(y: shown ? 0 : 10)
            .animation(shown
                       ? .spring(response: 0.5, dampingFraction: 0.85).delay(delay)
                       : .easeOut(duration: 0.15),
                       value: shown)
    }
}

extension View {
    func stagger(_ shown: Bool, delay: Double) -> some View {
        modifier(Stagger(shown: shown, delay: delay))
    }
}


// MARK: - Kapak

private struct ArtworkView: View {
    @ObservedObject var np: NowPlaying
    let engine: WaveEngine
    let size: CGFloat
    @ObservedObject private var activity = Activity.shared

    var body: some View {
        TimelineView(activity.schedule(maxRate: 60)) { _ in
            let pulse = 1 + 0.03 * engine.waves[0].level
            ZStack {
                // Ortam ışığı: kapağın bulanık kopyası arkada, kendi renginde parlar
                if let art = np.artwork {
                    Image(nsImage: art)
                        .resizable()
                        .aspectRatio(contentMode: .fill)
                        .frame(width: size, height: size)
                        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        .blur(radius: 14)
                        .opacity(0.75)
                        .scaleEffect(1.06 + 0.04 * engine.waves[0].level)
                        .offset(y: 5)
                }
                Group {
                    if let art = np.artwork {
                        Image(nsImage: art).resizable().aspectRatio(contentMode: .fill)
                    } else {
                        ZStack {
                            LinearGradient(colors: [Color(rgb: np.palette[0], opacity: 0.6), Color(rgb: np.palette[2], opacity: 0.35)],
                                           startPoint: .topLeading, endPoint: .bottomTrailing)
                            Image(systemName: "waveform")
                                .font(.system(size: 24, weight: .semibold))
                                .foregroundStyle(.white.opacity(0.85))
                        }
                    }
                }
                .frame(width: size, height: size)
                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                .overlay(EdgeLight(radius: 14, opacity: 0.07))
                .shadow(color: .black.opacity(0.3), radius: 6, y: 3)
            }
            .scaleEffect(pulse)
        }
        .frame(width: size, height: size)
    }
}

/// YouTube'da tarayıcı izni yokken L("Live", "Canlı") yerine: tıklanınca adım adım yardım açılır
struct BrowserPermissionHint: View {
    let font: Font
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 5) {
                Image(systemName: "info.circle.fill")
                Text(L("Browser permission needed for time & controls", "Süre ve kontrol için tarayıcı izni gerekli"))
                    .lineLimit(1)
            }
            .font(font)
            .foregroundStyle(.white.opacity(0.85))
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(Capsule().fill(.white.opacity(0.14)))
            .contentShape(Capsule())
        }
        .buttonStyle(PlainPressStyle())
        .help(L("Show how to enable it", "Nasıl açılacağını göster"))
    }
}

/// Çizginin üstünde, imlecin/tutamağın olduğu yerin süresini gösteren küçük baloncuk
struct TimeBubble: View {
    let text: String
    let font: Font

    var body: some View {
        Text(text)
            .font(font)
            .foregroundStyle(.white)
            .padding(.horizontal, 7)
            .padding(.vertical, 3)
            .background(Capsule().fill(.black.opacity(0.55)))
            .overlay(Capsule().strokeBorder(.white.opacity(0.15), lineWidth: 0.5))
            .fixedSize()
            .allowsHitTesting(false)
    }
}
