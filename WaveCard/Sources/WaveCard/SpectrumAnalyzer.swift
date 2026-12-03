import Accelerate
import os
import QuartzCore
import CoreAudio
import Foundation

/// Bant seviyeleri (0...1, normalize edilmiş)
struct BandLevels {
    var bass: Float = 0
    var vocal: Float = 0
    var treble: Float = 0
    var rhythm: Float = 0
    var silent = true
}

/// Gelen sesi halka tampona yazar, istendiğinde FFT ile bant enerjilerini hesaplar.
final class SpectrumAnalyzer {
    static let fftSize = 2048
    private let n = SpectrumAnalyzer.fftSize
    private let log2n = vDSP_Length(11)

    var sampleRate: Double = 48_000 { didSet { onset.sampleRate = sampleRate } }
    /// Tempo (BPM) için vuruş başlangıcı zarfı (IO thread'de beslenir)
    let onset = OnsetEnvelope()

    // Halka tampon (IO thread yazar, render thread okur). Ham bellek: ses iş parçacığında
    // dizi kopyalama/ayırma yok; kilit çok kısa tutulur (unfair lock).
    private let ring: UnsafeMutablePointer<Float>
    private let scratch: UnsafeMutablePointer<Float>
    private let scratchCapacity = 8192
    private var writeIndex = 0
    private let lock = OSAllocatedUnfairLock()

    // FFT çalışma alanları (sadece render thread)
    private let fftSetup: FFTSetup
    private let window: [Float]
    private var frame: [Float]
    private var windowed: [Float]
    private var realp: [Float]
    private var imagp: [Float]
    private var mags: [Float]

    // Otomatik kazanç (her bant için kayan tepe, dB)
    private var peakDB: [Float] = [-20, -20, -20]
    private var slowBass: Float = 0
    private var slowMid: Float = 0
    private var slowHigh: Float = 0
    /// Zamana dayalı yumuşatma: analiz kaç kez çağrılırsa çağrılsın aynı hızda davranır
    private var lastAnalyze: CFTimeInterval = CACurrentMediaTime()
    private var dt: Float = 1.0 / 120

    /// Bant aralıkları (Hz)
    static let bassRange: ClosedRange<Double> = 25...160
    static let vocalRange: ClosedRange<Double> = 300...3_400
    static let trebleRange: ClosedRange<Double> = 5_000...15_000

    init() {
        ring = .allocate(capacity: SpectrumAnalyzer.fftSize)
        ring.initialize(repeating: 0, count: SpectrumAnalyzer.fftSize)
        scratch = .allocate(capacity: scratchCapacity)
        scratch.initialize(repeating: 0, count: scratchCapacity)
        fftSetup = vDSP_create_fftsetup(log2n, FFTRadix(kFFTRadix2))!
        window = vDSP.window(ofType: Float.self, usingSequence: .hanningDenormalized, count: n, isHalfWindow: false)
        frame = [Float](repeating: 0, count: n)
        windowed = [Float](repeating: 0, count: n)
        realp = [Float](repeating: 0, count: n / 2)
        imagp = [Float](repeating: 0, count: n / 2)
        mags = [Float](repeating: 0, count: n / 2)
    }

    deinit {
        vDSP_destroy_fftsetup(fftSetup)
        ring.deallocate()
        scratch.deallocate()
    }

    /// IO thread: tüm kanalları vDSP ile mono'ya indirip halka tampona yazar.
    func ingest(_ abl: UnsafeMutableAudioBufferListPointer) {
        guard abl.count > 0 else { return }
        var totalChannels = 0
        var frames = Int.max
        for b in abl {
            let ch = max(1, Int(b.mNumberChannels))
            totalChannels += ch
            frames = min(frames, Int(b.mDataByteSize) / (4 * ch))
        }
        guard frames > 0, frames != .max, totalChannels > 0 else { return }

        // Analiz yalnızca son n örneğe bakar
        let skip = max(0, frames - n)
        let count = min(frames - skip, scratchCapacity)
        var zero: Float = 0
        var wrote = false
        for b in abl {
            guard let p = b.mData?.assumingMemoryBound(to: Float.self) else { continue }
            let ch = max(1, Int(b.mNumberChannels))
            for c in 0..<ch {
                let src = p + skip * ch + c
                if !wrote {
                    vDSP_vsadd(src, ch, &zero, scratch, 1, vDSP_Length(count))   // adımlı kopya
                    wrote = true
                } else {
                    vDSP_vadd(src, ch, scratch, 1, scratch, 1, vDSP_Length(count))
                }
            }
        }
        guard wrote else { return }
        var scale = 1 / Float(totalChannels)
        vDSP_vsmul(scratch, 1, &scale, scratch, 1, vDSP_Length(count))
        onset.feed(scratch, count: count)

        lock.lock()
        let head = min(count, n - writeIndex)
        (ring + writeIndex).update(from: scratch, count: head)
        if count > head { ring.update(from: scratch + head, count: count - head) }
        writeIndex = (writeIndex + count) & (n - 1)
        lock.unlock()
    }

    /// Render thread: son 2048 örnekten bant seviyelerini hesaplar.
    func analyze() -> BandLevels {
        let nowT = CACurrentMediaTime()
        dt = Float(min(0.1, max(0, nowT - lastAnalyze)))
        lastAnalyze = nowT
        // Halkayı sıraya dizerek iki parça hâlinde kopyala
        lock.lock()
        let w = writeIndex
        frame.withUnsafeMutableBufferPointer { f in
            guard let base = f.baseAddress else { return }
            base.update(from: ring + w, count: n - w)
            (base + (n - w)).update(from: ring, count: w)
        }
        lock.unlock()

        var rms: Float = 0
        vDSP_rmsqv(frame, 1, &rms, vDSP_Length(n))
        if rms < 0.0004 {
            // Sessizlik: tepe değerleri yavaşça düşür
            for i in 0..<3 { peakDB[i] -= 6 * dt }
            let fade = exp(-dt / 0.08)
            slowBass *= fade; slowMid *= fade; slowHigh *= fade
            return BandLevels()
        }

        vDSP_vmul(frame, 1, window, 1, &windowed, 1, vDSP_Length(n))

        let half = n / 2
        realp.withUnsafeMutableBufferPointer { rp in
            imagp.withUnsafeMutableBufferPointer { ip in
                var split = DSPSplitComplex(realp: rp.baseAddress!, imagp: ip.baseAddress!)
                windowed.withUnsafeBufferPointer { wp in
                    wp.baseAddress!.withMemoryRebound(to: DSPComplex.self, capacity: half) { cp in
                        vDSP_ctoz(cp, 2, &split, 1, vDSP_Length(half))
                    }
                }
                vDSP_fft_zrip(fftSetup, &split, 1, log2n, FFTDirection(FFT_FORWARD))
                mags.withUnsafeMutableBufferPointer { mp in
                    vDSP_zvmags(&split, 1, mp.baseAddress!, 1, vDSP_Length(half))
                }
            }
        }
        mags[0] = 0 // DC + Nyquist paketini at

        let bass = normalized(power: bandPower(Self.bassRange), band: 0)
        let vocal = normalized(power: bandPower(Self.vocalRange), band: 1)
        let treble = normalized(power: bandPower(Self.trebleRange), band: 2)

        // Ritim: ani enerji artışı (spectral flux benzeri, bass ağırlıklı)
        let flux = max(0, bass - slowBass) * 1.6 + max(0, vocal - slowMid) * 0.5 + max(0, treble - slowHigh) * 0.5
        let follow = 1 - exp(-dt / 0.065)
        slowBass += (bass - slowBass) * follow
        slowMid += (vocal - slowMid) * follow
        slowHigh += (treble - slowHigh) * follow
        let rhythm = min(1, flux * 2.2)

        return BandLevels(bass: bass, vocal: vocal, treble: treble, rhythm: rhythm, silent: false)
    }

    private func bandPower(_ range: ClosedRange<Double>) -> Float {
        let binHz = sampleRate / Double(n)
        let lo = max(1, Int(range.lowerBound / binHz))
        let hi = min(n / 2 - 1, Int(range.upperBound / binHz))
        guard hi >= lo else { return 0 }
        var sum: Float = 0
        mags.withUnsafeBufferPointer { p in
            vDSP_sve(p.baseAddress! + lo, 1, &sum, vDSP_Length(hi - lo + 1))
        }
        return sum / Float(hi - lo + 1)
    }

    /// Kayan tepeye göre 0...1 aralığına sıkıştırır (her bant kendi dinamiğinde tepki verir).
    private func normalized(power: Float, band: Int) -> Float {
        let db = 10 * log10(power + 1e-12)
        if db > peakDB[band] {
            peakDB[band] = db
        } else {
            peakDB[band] -= 4.8 * dt // ~5 dB/sn düşüş
        }
        let range: Float = 28
        let v = (db - (peakDB[band] - range)) / range
        let clamped = min(1, max(0, v))
        return clamped * clamped // dinamiği belirginleştir
    }
}
