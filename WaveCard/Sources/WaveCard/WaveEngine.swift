import Foundation
import SwiftUI

typealias RGB = SIMD3<Double>

/// Her dalganın durumu: faz, seviye ve görsel parametreler.
struct Wave {
    let name: String
    let spatialFreq: Double   // ekran boyunca kaç tepe
    let baseSpeed: Double     // sessizken faz hızı (rad/sn)
    let speedGain: Double     // seviye arttıkça ek hız
    let lineWidth: CGFloat
    let attack: Double        // yükselme zaman sabiti (sn)
    let release: Double       // düşme zaman sabiti (sn)
    var phase: Double = 0
    var level: Double = 0
}

/// Ses analizini dalga fazlarına ve renklere dönüştürür. Sadece main thread'de kullanılır.
final class WaveEngine {
    private let analyzer: SpectrumAnalyzer
    let settings: AppSettings
    private var lastTime: Double?

    var waves: [Wave] = [
        Wave(name: "Bass",  spatialFreq: 1.15, baseSpeed: 0.5, speedGain: 6.5,  lineWidth: 4.0, attack: 0.03, release: 0.30),
        Wave(name: "Vokal", spatialFreq: 2.10, baseSpeed: 0.7, speedGain: 5.5,  lineWidth: 2.8, attack: 0.05, release: 0.25),
        Wave(name: "Tiz",   spatialFreq: 4.30, baseSpeed: 1.0, speedGain: 13.0, lineWidth: 1.6, attack: 0.02, release: 0.15),
        Wave(name: "Ritim", spatialFreq: 1.60, baseSpeed: 0.6, speedGain: 9.0,  lineWidth: 2.2, attack: 0.01, release: 0.22),
    ]

    /// Şarkının temposu (sesten ölçülür); dalga hızı BPM'e göre ayarlanır
    let tempo: TempoEstimator
    /// Uygulanan hız çarpanı (BPM ya da elle); ani sıçramasın diye yumuşatılır
    private var tempoMul = 1.0

    /// Tema Stüdyosu açıkken: ses yoksa sahte bir ritimle dalgaları canlı tut
    var demoMode = false
    /// Son karede demo sinyali mi kullanıldı (Stüdyo alt yazısı için)
    private(set) var usingDemo = false

    private(set) var colors: [RGB] = Palette.fallback
    private var targetColors: [RGB] = Palette.fallback

    init(analyzer: SpectrumAnalyzer, settings: AppSettings) {
        self.analyzer = analyzer
        self.settings = settings
        self.tempo = TempoEstimator(envelope: analyzer.onset)
        for i in waves.indices { waves[i].phase = Double(i) * 1.3 }
    }

    // MARK: Açılış animasyonu

    private var revealStart: Double = -.infinity

    /// Kart her açıldığında çağrılır: dalgalar sıfırdan büyür, tutamak soldan kayar.
    func beginReveal() {
        revealStart = Date().timeIntervalSinceReferenceDate
    }

    /// 0...1, ease-out cubic (kart yayı oturduktan hemen sonra başlar)
    func reveal(now: Double) -> Double {
        let t = min(1, max(0, (now - revealStart - 0.12) / 0.85))
        return 1 - pow(1 - t, 3)
    }

    /// 120 BPM'lik sahte şarkı: davul (bass + ritim), dalgalanan vokal, ara vuruşlarda hi-hat (tiz)
    static func demoLevels(_ t: Double) -> BandLevels {
        let beat = t * 2.0
        let kick = exp(-(beat - floor(beat)) * 5.5)
        let offBeat = beat + 0.5
        let hat = exp(-(offBeat - floor(offBeat)) * 9)
        let swell = 0.5 + 0.5 * sin(t * 0.35)
        func clamp(_ x: Double) -> Float { Float(min(1, max(0, x))) }
        return BandLevels(
            bass: clamp(0.22 + 0.62 * kick * (0.7 + 0.3 * swell)),
            vocal: clamp(0.3 + 0.22 * sin(t * 1.7) + 0.14 * sin(t * 4.3 + 1) + 0.15 * swell),
            treble: clamp(0.18 + 0.48 * hat + 0.08 * sin(t * 7)),
            rhythm: clamp(kick * 0.85),
            silent: false)
    }

    /// Çizim için dalga: faz, temanın akış yönüne göre çevrilir
    func renderWave(_ i: Int) -> Wave {
        var w = waves[i]
        switch settings.theme.flowDirection {
        case .right: break
        case .left: w.phase = -w.phase
        case .still: w.phase = 1.1 * sin(w.phase * 0.45) + Double(i) * 1.3
        }
        return w
    }

    /// Anlık seviyeler (menü çubuğu simgesi için)
    var levels: [Double] { waves.map(\.level) }

    /// Renkleri geçişsiz ayarla (önizleme/test için)
    func debugSetColors(_ c: [RGB]) {
        guard c.count >= waves.count else { return }
        colors = c
        targetColors = c
    }

    func setTargetColors(_ c: [RGB]) {
        guard c.count >= waves.count else { return }
        targetColors = c
    }

    func step(now: Double) {
        let dt = min(0.05, max(0, now - (lastTime ?? now)))
        if lastTime != nil && dt < 0.004 { return }   // aynı karede ikinci çağrı (Stüdyo + kart): tekrar analiz etme
        lastTime = now
        guard dt > 0 else { return }

        var b = analyzer.analyze()
        usingDemo = b.silent && demoMode
        if usingDemo { b = Self.demoLevels(now) }
        let gain = settings.sensitivity
        // Hız: tempo eşitleme açıksa BPM / 120 (120 BPM = varsayılan hız), BPM yoksa varsayılan;
        // kapalıysa kullanıcının seçtiği hız
        tempo.update(now: now)
        let target: Double
        if settings.tempoSync {
            if !usingDemo, let bpm = tempo.bpm { target = min(1.7, max(0.55, bpm / 120)) } else { target = 1 }
        } else {
            target = settings.waveSpeed
        }
        tempoMul += (target - tempoMul) * (1 - exp(-dt / 1.0))
        let speedMul = settings.theme.flowSpeed * tempoMul
        let targets = [b.bass, b.vocal, b.treble, b.rhythm].map { min(1, Double($0) * gain) }

        for i in waves.indices {
            var w = waves[i]
            let tau = targets[i] > w.level ? w.attack : w.release
            w.level += (targets[i] - w.level) * (1 - exp(-dt / tau))
            w.phase += (w.baseSpeed + w.speedGain * w.level) * speedMul * dt
            if w.phase > 1_000 { w.phase -= 2 * .pi * 100 }
            waves[i] = w
        }

        // Kapak değişince renkler ~0.6 sn'de yumuşakça geçer
        let k = 1 - exp(-dt / 0.6)
        for i in colors.indices where i < targetColors.count {
            colors[i] += (targetColors[i] - colors[i]) * k
        }
    }

    /// Samsung tarzı: dalga, ilerleme çizgisinin (baseline) ÜSTÜNDE, x0'dan x1'e (tutamağa) kadar uzanır.
    /// İki uçta çizgiye yumuşakça iner. Dalga boyu piksel cinsinden sabit olduğu için
    /// şarkı ilerledikçe dalgalar sıkışmaz, alan büyüdükçe yeni tepeler görünür.
    func path(for w: Wave, from x0: Double, to x1: Double, baseline: Double, maxAmp: Double, refWidth: Double) -> Path {
        var path = Path()
        let span = x1 - x0
        guard span > 2 else { return path }
        let amp = maxAmp * (0.10 + 0.90 * w.level)
        let steps = max(8, Int(span / 2))
        let twoPi = 2 * Double.pi
        for s in 0...steps {
            let t = Double(s) / Double(steps)        // 0...1 dalga alanı içinde
            let x = x0 + t * span
            let u = x / refWidth                      // mutlak konum (dalga boyu sabit)
            let env = pow(sin(.pi * t), 1.2)
            let shape = 0.5
                // "u - faz": faz arttıkça tepeler sağa kayar (iki bileşen de sağa akar)
                + 0.35 * sin(twoPi * w.spatialFreq * u - w.phase)
                + 0.15 * sin(twoPi * w.spatialFreq * 2.13 * u - 1.37 * w.phase)
            let y = baseline - amp * env * max(0, shape)
            let p = CGPoint(x: x, y: y)
            if s == 0 { path.move(to: p) } else { path.addLine(to: p) }
        }
        return path
    }
}

extension WaveEngine {
    /// One UI tarzı dolu tepe: çizginin üstünde, ayrık ve yumuşak tümsekler.
    /// Tepeler (faz arttıkça) sağa akar; yükseklik bandın seviyesiyle büyür.
    func hillPath(for w: Wave, index: Int, freq: Double, from x0: Double, to x1: Double,
                  baseline: Double, maxAmp: Double, refWidth: Double) -> Path {
        var path = Path()
        let span = x1 - x0
        guard span > 2 else { return path }
        let amp = maxAmp * (0.30 + 0.70 * w.level)
        let steps = max(8, Int(span / 2))
        let twoPi = 2 * Double.pi
        let offset = Double(index) * 1.3
        path.move(to: CGPoint(x: x0, y: baseline))
        for s in 0...steps {
            let t = Double(s) / Double(steps)
            let x = x0 + t * span
            let u = x / refWidth
            let env = pow(sin(.pi * t), 0.5)
            let raw = 0.78 * sin(twoPi * freq * u - w.phase + offset)
                    + 0.22 * sin(twoPi * freq * 1.9 * u - 1.3 * w.phase + offset)
            let hill = pow(max(0, raw), 1.35)
            path.addLine(to: CGPoint(x: x, y: baseline - amp * env * hill))
        }
        path.addLine(to: CGPoint(x: x1, y: baseline))
        path.closeSubpath()
        return path
    }
}

extension Color {
    init(rgb: RGB, opacity: Double = 1) {
        self.init(.sRGB, red: rgb.x, green: rgb.y, blue: rgb.z, opacity: opacity)
    }
}
