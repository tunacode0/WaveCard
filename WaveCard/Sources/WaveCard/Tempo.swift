import Accelerate
import Combine
import Foundation
import os

// Şarkının temposu (BPM) — doğrudan çalan sesten ölçülür.
// Spotify'ın "audio-features" (tempo) uç noktası Kasım 2024'ten beri yeni uygulamalara kapalı (403),
// bu yüzden tempo yerel olarak hesaplanır; Spotify, Apple Music, YouTube, VLC… hepsinde çalışır.
//
// 1) IO thread (OnsetEnvelope): ses sabit 512 örneklik adımlara bölünür; her adımda bas (≈<150 Hz)
//    ve tüm bant enerjisinin dB artışı → "vuruş başlangıcı" zarfı (~94 Hz). Çok ucuz: tek kutuplu filtre.
// 2) Main thread (TempoEstimator, saniyede bir): son ~6 sn'lik zarfın öz-ilintisi; 120 BPM çevresine
//    hafif ön kabul (oktav hatalarına karşı) + 2× gecikme harmoniği. Güven düşükse BPM yok → varsayılan hız.

/// IO thread'de doldurulan başlangıç zarfı halkası
final class OnsetEnvelope {
    static let hop = 256                             // ≈ 5,3 ms @ 48 kHz → ~188 Hz zarf
    static let capacity = 2048                       // ≈ 11 sn
    private let ring = UnsafeMutablePointer<Float>.allocate(capacity: OnsetEnvelope.capacity)
    private var write = 0
    private var filled = 0
    private let lock = OSAllocatedUnfairLock()

    // Yalnızca IO thread
    private var lp1: Float = 0, lp2: Float = 0, hpLP: Float = 0
    private var sumLow: Float = 0, sumHigh: Float = 0, sumAll: Float = 0, count = 0
    /// Son 4 adımın dB'leri: başlangıç, bunların en büyüğüne göre ölçülür. Böylece sürekli
    /// tonların (pad, akor) dalgalanması "vuruş" sayılmaz; yalnızca gerçek ani yükselişler sayılır.
    private var lowHist = [Float](repeating: -100, count: 4)
    private var highHist = [Float](repeating: -100, count: 4)
    private var histIdx = 0
    private var pending = [Float](repeating: 0, count: 64)

    var sampleRate: Double = 48_000
    var rate: Double { sampleRate / Double(Self.hop) }

    init() { ring.initialize(repeating: 0, count: Self.capacity) }
    deinit { ring.deallocate() }

    /// IO thread: mono örnekler
    func feed(_ x: UnsafePointer<Float>, count n: Int) {
        let a = Float(1 - exp(-2 * Double.pi * 150 / sampleRate))     // bas: kick
        let h = Float(1 - exp(-2 * Double.pi * 3_000 / sampleRate))   // tiz: hi-hat / trampet
        var out = 0
        for i in 0..<n {
            let s = x[i]
            lp1 += a * (s - lp1)
            lp2 += a * (lp1 - lp2)
            hpLP += h * (s - hpLP)
            let hp = s - hpLP
            sumLow += lp2 * lp2
            sumHigh += hp * hp
            sumAll += s * s
            count += 1
            if count == Self.hop {
                let inv = 1 / Float(Self.hop)
                let lowDB = 10 * log10(sumLow * inv + 1e-10)
                let highDB = 10 * log10(sumHigh * inv + 1e-10)
                let allDB = 10 * log10(sumAll * inv + 1e-10)
                var v: Float = 0
                if allDB > -65 {
                    let dl = lowDB - (lowHist.max() ?? -100) - 1
                    let dh = highDB - (highHist.max() ?? -100) - 1
                    v = min(30, max(0, dl) + 0.5 * max(0, dh))
                }
                lowHist[histIdx] = lowDB; highHist[histIdx] = highDB
                histIdx = (histIdx + 1) & 3
                if out < pending.count { pending[out] = v; out += 1 }
                sumLow = 0; sumHigh = 0; sumAll = 0; count = 0
            }
        }
        guard out > 0 else { return }
        lock.lock()
        for i in 0..<out {
            ring[write] = pending[i]
            write = (write + 1) % Self.capacity
        }
        filled = min(Self.capacity, filled + out)
        lock.unlock()
    }

    /// Son `n` değeri (eskiden yeniye) kopyalar; mevcut sayıyı döndürür
    func copyLast(_ n: Int, into dst: inout [Float]) -> Int {
        lock.lock(); defer { lock.unlock() }
        let k = min(n, filled)
        if dst.count < k { dst = [Float](repeating: 0, count: k) }
        var idx = (write - k + Self.capacity) % Self.capacity
        for i in 0..<k { dst[i] = ring[idx]; idx = (idx + 1) % Self.capacity }
        return k
    }

    func clear() {
        lock.lock(); filled = 0; lock.unlock()
    }
}

/// Main thread: zarftan BPM tahmini (saniyede bir)
final class TempoEstimator {
    private let envelope: OnsetEnvelope
    private(set) var bpm: Double?
    private var lastRun = -Double.infinity
    private var history: [Double] = []
    private var buf = [Float]()
    private var acf = [Float]()

    static let minBPM = 55.0, maxBPM = 190.0

    init(envelope: OnsetEnvelope) { self.envelope = envelope }

    /// Şarkı değişince: eski tempo yeni şarkıya taşınmasın
    func reset() {
        envelope.clear()
        history.removeAll()
        publish(nil)
    }

    func update(now: Double) {
        guard now - lastRun >= 1 else { return }
        lastRun = now
        let est = estimate()
        if let est {
            history.append(est)
            if history.count > 5 { history.removeFirst() }
            let sorted = history.sorted()
            publish(sorted[sorted.count / 2])
        } else {
            // Birkaç saniye üst üste ritim bulunamazsa vazgeç (sessizlik, konuşma, ambient)
            if !history.isEmpty { history.removeFirst() }
            publish(history.isEmpty ? nil : history.sorted()[history.count / 2])
        }
    }

    private func publish(_ v: Double?) {
        bpm = v
        let shown = v.map { Int($0.rounded()) }
        if TempoInfo.shared.bpm != shown { TempoInfo.shared.bpm = shown }
    }

    /// Tek seferlik tahmin (test için de kullanılır)
    func estimate() -> Double? {
        let rate = envelope.rate
        let want = Int(6.5 * rate)
        let n = envelope.copyLast(want, into: &buf)
        guard n >= Int(4 * rate) else { return nil }
        var x = Array(buf[0..<n])
        var mean: Float = 0
        vDSP_meanv(x, 1, &mean, vDSP_Length(n))
        guard mean > 0.05 else { return nil }                 // neredeyse hiç vuruş yok
        var negMean = -mean
        vDSP_vsadd(x, 1, &negMean, &x, 1, vDSP_Length(n))

        let lagMin = max(2, Int(60 * rate / Self.maxBPM))
        let lagMax = Int(60 * rate / Self.minBPM) + 1
        let lagTop = min(n / 2, 2 * lagMax + 3)
        guard lagTop > lagMax else { return nil }
        if acf.count < lagTop + 1 { acf = [Float](repeating: 0, count: lagTop + 1) }
        x.withUnsafeBufferPointer { p in
            let b = p.baseAddress!
            for lag in 0...lagTop {
                var dot: Float = 0
                vDSP_dotpr(b, 1, b + lag, 1, &dot, vDSP_Length(n - lag))
                acf[lag] = dot / Float(n - lag)
            }
        }
        let r0 = acf[0]
        guard r0 > 1e-6 else { return nil }

        var best = -1, bestScore: Float = -.infinity
        for lag in lagMin...lagMax {
            let b = 60 * rate / Double(lag)
            let prior = Float(exp(-0.5 * pow(log2(b / 120) / 1.0, 2)))
            let local = acf[lag] + 0.5 * max(acf[lag - 1], acf[lag + 1])
            let h2 = 2 * lag + 1 <= lagTop ? max(acf[2 * lag - 1], acf[2 * lag], acf[2 * lag + 1]) : 0
            let score = (local + 0.25 * h2) * prior
            if score > bestScore { bestScore = score; best = lag }
        }
        guard best > lagMin, best < lagMax else { return nil }
        // Yarım tempo tuzağı (ör. 174 BPM'i 87 sanmak): yarı gecikme de neredeyse aynı güçteyse hızlıyı seç
        let halfLag = Double(best) / 2
        let hl = Int(halfLag.rounded(.down))
        if hl - 1 >= lagMin, 60 * rate / halfLag <= 185 {
            let atHalf = max(acf[hl], acf[hl + 1])
            if atHalf >= 0.8 * acf[best] {
                best = acf[hl] >= acf[hl + 1] ? hl : hl + 1
            }
        }
        // Periyodiklik güveni: en iyi gecikmenin enerjiye oranı
        let conf = acf[best] / r0
        guard conf > 0.12 else { return nil }
        // Parabolik incelik
        let y0 = acf[best - 1], y1 = acf[best], y2 = acf[best + 1]
        let denom = y0 - 2 * y1 + y2
        let delta = denom != 0 ? Double(0.5 * (y0 - y2) / denom) : 0
        var tempo = 60 * rate / (Double(best) + max(-0.5, min(0.5, delta)))
        while tempo < 60 { tempo *= 2 }
        while tempo > 180 { tempo /= 2 }
        return tempo
    }
}

/// Ayarlar'da gösterilen canlı BPM (yalnızca o satır gözlemler; kart yeniden çizilmez)
final class TempoInfo: ObservableObject {
    static let shared = TempoInfo()
    @Published var bpm: Int?
}
