import AppKit
import SwiftUI

/// Kartın altından açılan çalma listesi paneli.
struct PlaylistPanel: View {
    @ObservedObject var store: PlaylistStore
    @ObservedObject var auth: SpotifyAuth
    @ObservedObject var np: NowPlaying
    let engine: WaveEngine
    let spec: ThemeSpec
    let size: CGSize
    let openSettings: () -> Void

    /// Köşeler kartın yuvarlaklığıyla orantılı (One UI'da daha yuvarlak, WaveCard'da daha sıkı)
    private var cornerRadius: CGFloat { max(18, min(36, spec.scaledCornerRadius * 0.72)) }
    private var accent: Color { Color(rgb: spec.resolvedThumbColor(palette: np.palette)) }

    var body: some View {
        ZStack {
            background
            Group {
                switch store.phase {
                case .loaded:
                    if let c = store.content { loaded(c) }
                case .loading:
                    SkeletonList()
                case .needsSetup:
                    StatusMessage(
                        icon: "link", title: L("Spotify setup needed", "Spotify kurulumu gerekiyor"),
                        message: L("A one-time connection setup is needed to see the playlist. You’ll find the steps in Settings.", "Çalma listesini görebilmek için bir kerelik bağlantı kurulumu gerekiyor. Ayarlar'da adımları bulacaksın."),
                        button: L("Open Settings", "Ayarlar'ı Aç"), action: openSettings)
                case .needsAuth:
                    StatusMessage(
                        icon: "person.crop.circle.badge.checkmark", title: L("Connect to Spotify", "Spotify'a bağlan"),
                        message: authMessage,
                        button: L("Connect", "Bağlan"), tint: Color(red: 0.11, green: 0.73, blue: 0.33),
                        action: { auth.connect() })
                case .connecting:
                    StatusMessage(
                        icon: "safari", title: L("Waiting for approval in the browser", "Tarayıcıda onay bekleniyor"),
                        message: L("The list will appear here once you allow access on the Spotify page.", "Spotify sayfasında izin verdikten sonra liste burada görünecek."),
                        button: L("Cancel", "Vazgeç"), action: { auth.disconnect() }, showsProgress: true)
                case .failed(let m):
                    StatusMessage(
                        icon: "exclamationmark.triangle", title: L("Couldn’t load the list", "Liste yüklenemedi"),
                        message: m, button: L("Try Again", "Tekrar Dene"), action: { store.reload() })
                }
            }
            .transition(.opacity)
        }
        .animation(.easeInOut(duration: 0.25), value: store.phase)
        .frame(width: size.width, height: size.height)
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        .overlay(EdgeLight(radius: cornerRadius, opacity: 0.08))
        .environment(\.colorScheme, .dark)
    }

    private var authMessage: String {
        if case .failed(let m) = auth.status { return m }
        return L("Allow WaveCard to read your Spotify account to see the playing list. You only need to do this once.", "Şu an çalan listeyi görmek için WaveCard'ın Spotify hesabını okumasına izin ver. Bu sadece bir kez yapılır.")
    }

    /// Buzlu cam + kapak rengiyle hafif tonlama
    private var background: some View {
        ZStack {
            VisualEffectBlur(material: .hudWindow)
            Color.black.opacity(0.38)
            LinearGradient(colors: [Color(rgb: np.palette[0], opacity: 0.22), Color(rgb: np.palette[2], opacity: 0.08), .clear],
                           startPoint: .top, endPoint: .bottom)
                .animation(.easeInOut(duration: 0.8), value: np.palette[0])
        }
    }

    // MARK: Yüklü liste

    private func loaded(_ c: PlaylistContent) -> some View {
        VStack(spacing: 0) {
            header(c)
            if let note = c.note {
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "info.circle").font(.system(size: 11, weight: .semibold))
                    Text(note).font(.system(size: 11)).fixedSize(horizontal: false, vertical: true)
                }
                .foregroundStyle(.white.opacity(0.6))
                .padding(.horizontal, 18)
                .padding(.bottom, 10)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            Rectangle().fill(.white.opacity(0.08)).frame(height: 1)
            if c.rows.isEmpty {
                Spacer()
                Text(L("No songs in this list", "Bu listede şarkı yok")).font(.system(size: 13)).foregroundStyle(.white.opacity(0.5))
                Spacer()
            } else {
                rows(c)
            }
        }
    }

    private func header(_ c: PlaylistContent) -> some View {
        HStack(spacing: 12) {
            AsyncImage(url: c.imageURL) { image in
                image.resizable().aspectRatio(contentMode: .fill)
            } placeholder: {
                ZStack {
                    LinearGradient(colors: [accent.opacity(0.6), accent.opacity(0.2)], startPoint: .topLeading, endPoint: .bottomTrailing)
                    Image(systemName: c.title == L("Liked Songs", "Beğenilen Şarkılar") ? "heart.fill" : "music.note.list")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(.white)
                }
            }
            .frame(width: 46, height: 46)
            .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
            .shadow(color: .black.opacity(0.3), radius: 6, y: 2)

            VStack(alignment: .leading, spacing: 2) {
                Text(c.kindLabel.uppercased(with: Lang.current.locale))
                    .font(.system(size: 9.5, weight: .semibold))
                    .tracking(0.7)
                    .foregroundStyle(.white.opacity(0.45))
                Text(c.title)
                    .font(spec.font(16, .bold))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                Text(c.subtitle)
                    .font(spec.font(11.5, .regular))
                    .foregroundStyle(.white.opacity(0.55))
                    .lineLimit(1)
            }
            Spacer(minLength: 8)
            if c.contextURI != nil {
                Button(action: store.openInSpotify) {
                    Image(systemName: "arrow.up.right")
                        .font(.system(size: 12, weight: .bold))
                        .foregroundStyle(.white.opacity(0.85))
                        .frame(width: 30, height: 30)
                }
                .buttonStyle(ThemedButtonStyle(shape: .circle, baseOpacity: 0.1))
                .help(L("Open in Spotify", "Spotify'da aç"))
            }
        }
        .padding(.horizontal, 16)
        .padding(.top, 16)
        .padding(.bottom, 12)
    }

    private func rows(_ c: PlaylistContent) -> some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 1) {
                    ForEach(Array(c.rows.enumerated()), id: \.element.id) { i, row in
                        TrackRow(
                            row: row, index: i,
                            isCurrent: row.uri == np.trackURI,
                            isHovered: store.hoveredRowID == row.id,
                            isPlaying: np.isPlaying,
                            accent: accent, spec: spec, engine: engine,
                            onPlay: { store.play(row) },
                            onHover: { inside in
                                if inside { store.hoveredRowID = row.id }
                                else if store.hoveredRowID == row.id { store.hoveredRowID = nil }
                            })
                            .id(row.id)
                            .stagger(store.rowsRevealed, delay: min(Double(i), 14) * 0.022)
                            .onAppear { if i == c.rows.count - 1 { store.loadMore() } }
                    }
                    if store.loadingMore {
                        ProgressView().controlSize(.small).padding(10)
                    }
                }
                .padding(.horizontal, 8)
                .padding(.vertical, 6)
            }
            .scrollIndicators(.automatic)
            // Kenarlarda yumuşak solma: satırlar sert kesilmez
            .mask(
                VStack(spacing: 0) {
                    LinearGradient(colors: [.clear, .black], startPoint: .top, endPoint: .bottom).frame(height: 10)
                    Color.black
                    LinearGradient(colors: [.black, .clear], startPoint: .top, endPoint: .bottom).frame(height: 22)
                }
            )
            .onAppear { scrollToCurrent(c, proxy: proxy, animated: false) }
            .onChange(of: np.trackURI) { _, _ in scrollToCurrent(c, proxy: proxy, animated: true) }
        }
    }

    private func scrollToCurrent(_ c: PlaylistContent, proxy: ScrollViewProxy, animated: Bool) {
        guard let current = c.rows.first(where: { $0.uri == np.trackURI }) else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) {
            if animated {
                withAnimation(.spring(response: 0.5, dampingFraction: 0.9)) { proxy.scrollTo(current.id, anchor: .center) }
            } else {
                proxy.scrollTo(current.id, anchor: .center)
            }
        }
    }
}

// MARK: - Satır

private struct TrackRow: View {
    let row: SpotifyTrack
    let index: Int
    let isCurrent: Bool
    let isHovered: Bool
    let isPlaying: Bool
    let accent: Color
    let spec: ThemeSpec
    let engine: WaveEngine
    let onPlay: () -> Void
    let onHover: (Bool) -> Void

    var body: some View {
        Button(action: onPlay) {
            HStack(spacing: 10) {
                ZStack {
                    if isCurrent {
                        EqualizerBars(engine: engine, color: accent, active: isPlaying)
                    } else if isHovered {
                        Image(systemName: "play.fill")
                            .font(.system(size: 10, weight: .bold))
                            .foregroundStyle(.white)
                    } else {
                        Text("\(index + 1)")
                            .font(.system(size: 11, weight: .medium).monospacedDigit())
                            .foregroundStyle(.white.opacity(0.4))
                    }
                }
                .frame(width: 24)

                AsyncImage(url: row.imageURL) { image in
                    image.resizable().aspectRatio(contentMode: .fill)
                } placeholder: {
                    Color.white.opacity(0.08)
                }
                .frame(width: 36, height: 36)
                .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))

                VStack(alignment: .leading, spacing: 1) {
                    Text(row.title)
                        .font(spec.font(13, isCurrent ? .semibold : .medium))
                        .foregroundStyle(isCurrent ? accent : .white)
                        .lineLimit(1)
                    Text(row.artists)
                        .font(spec.font(11.5, .regular))
                        .foregroundStyle(.white.opacity(0.55))
                        .lineLimit(1)
                }
                Spacer(minLength: 8)
                Text(CardView.format(Double(row.durationMs) / 1000))
                    .font(.system(size: 11, weight: .medium).monospacedDigit())
                    .foregroundStyle(.white.opacity(0.42))
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 5)
            .background(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(isCurrent ? accent.opacity(0.16) : (isHovered ? Color.white.opacity(0.07) : Color.clear))
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle())
        .onHover(perform: onHover)
        .animation(.easeOut(duration: 0.15), value: isHovered)
        .animation(.spring(response: 0.35, dampingFraction: 0.85), value: isCurrent)
    }
}

private struct RowPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.985 : 1)
            .opacity(configuration.isPressed ? 0.85 : 1)
            .animation(.spring(response: 0.25, dampingFraction: 0.7), value: configuration.isPressed)
    }
}

/// Çalan şarkının yanında: Bass / Vokal / Tiz seviyesiyle oynayan üç çubuk
private struct EqualizerBars: View {
    let engine: WaveEngine
    let color: Color
    let active: Bool

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30, paused: !active)) { _ in
            HStack(alignment: .center, spacing: 2) {
                ForEach(0..<3, id: \.self) { i in
                    Capsule()
                        .fill(color)
                        .frame(width: 2.5, height: active ? 4 + 10 * CGFloat(min(1, engine.waves[i].level * 1.3)) : 4)
                }
            }
            .frame(height: 14)
        }
    }
}

// MARK: - Yükleniyor: nefes alan iskelet satırlar

private struct SkeletonList: View {
    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30)) { tl in
            let t = tl.date.timeIntervalSinceReferenceDate
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 12) {
                    block(46, 46, 9, t, 0)
                    VStack(alignment: .leading, spacing: 6) {
                        block(60, 8, 4, t, 0.1)
                        block(150, 12, 4, t, 0.15)
                        block(100, 9, 4, t, 0.2)
                    }
                    Spacer()
                }
                .padding(16)
                Rectangle().fill(.white.opacity(0.08)).frame(height: 1)
                VStack(spacing: 14) {
                    ForEach(0..<6, id: \.self) { i in
                        HStack(spacing: 10) {
                            block(14, 9, 3, t, Double(i) * 0.12).frame(width: 24)
                            block(36, 36, 6, t, Double(i) * 0.12)
                            VStack(alignment: .leading, spacing: 5) {
                                block(CGFloat(120 + (i * 37) % 90), 10, 4, t, Double(i) * 0.12)
                                block(CGFloat(70 + (i * 23) % 60), 8, 4, t, Double(i) * 0.12)
                            }
                            Spacer()
                            block(28, 8, 4, t, Double(i) * 0.12)
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
                Spacer(minLength: 0)
            }
        }
    }

    private func block(_ w: CGFloat, _ h: CGFloat, _ r: CGFloat, _ t: Double, _ delay: Double) -> some View {
        RoundedRectangle(cornerRadius: r, style: .continuous)
            .fill(.white.opacity(0.07 + 0.05 * (0.5 + 0.5 * sin(t * 3.2 - delay * 6))))
            .frame(width: w, height: h)
    }
}

// MARK: - Durum ekranı (bağlan / kurulum / hata)

private struct StatusMessage: View {
    let icon: String
    let title: String
    let message: String
    let button: String
    var tint: Color? = nil
    let action: () -> Void
    var showsProgress = false

    var body: some View {
        VStack(spacing: 12) {
            ZStack {
                Circle().fill(.white.opacity(0.08)).frame(width: 56, height: 56)
                if showsProgress {
                    ProgressView().controlSize(.regular)
                } else {
                    Image(systemName: icon)
                        .font(.system(size: 22, weight: .medium))
                        .foregroundStyle(.white.opacity(0.85))
                }
            }
            Text(title)
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(.white)
            Text(message)
                .font(.system(size: 12))
                .foregroundStyle(.white.opacity(0.6))
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: 340)
            Button(button, action: action)
                .buttonStyle(CapsuleCTAStyle(fill: tint ?? .white.opacity(0.16)))
                .padding(.top, 4)
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

/// Odak almayan panelde de rengini koruyan dolu kapsül buton
private struct CapsuleCTAStyle: ButtonStyle {
    let fill: Color
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 13, weight: .semibold))
            .foregroundStyle(.white)
            .padding(.horizontal, 22)
            .frame(height: 34)
            .background(Capsule().fill(fill))
            .overlay(Capsule().fill(.white.opacity(configuration.isPressed ? 0.15 : 0)))
            .scaleEffect(configuration.isPressed ? 0.96 : 1)
            .animation(.spring(response: 0.25, dampingFraction: 0.7), value: configuration.isPressed)
    }
}

// MARK: - Karttaki liste butonu

/// Kart düzenlerine verilen liste kancası (Stüdyo önizlemesinde yok)
struct PlaylistHook {
    let isOpen: Bool
    let toggle: () -> Void
}

struct PlaylistButton: View {
    let hook: PlaylistHook
    var size: CGFloat = 26
    var glyph: CGFloat = 13

    var body: some View {
        Button(action: hook.toggle) {
            Image(systemName: "music.note.list")
                .font(.system(size: glyph, weight: .semibold))
                .foregroundStyle(.white.opacity(hook.isOpen ? 1 : 0.8))
                .frame(width: size, height: size)
                .background(Circle().fill(.white.opacity(hook.isOpen ? 0.2 : 0)))
                .contentShape(Circle())
        }
        .buttonStyle(PlainPressStyle())
        .help(hook.isOpen ? L("Close list", "Listeyi kapat") : L("Show the playing list", "Çalan listeyi göster"))
        .animation(.spring(response: 0.3, dampingFraction: 0.8), value: hook.isOpen)
    }
}
