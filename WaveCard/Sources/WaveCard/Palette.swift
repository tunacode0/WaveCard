import AppKit
import ImageIO

/// Albüm kapağından canlı renk paleti çıkarır (küçük k-means).
enum Palette {
    /// Kapak yokken: One UI'daki pembe / mor / mavi / kırmızı tonları
    static let fallback: [RGB] = [
        RGB(1.00, 0.30, 0.62),
        RGB(0.62, 0.36, 1.00),
        RGB(0.28, 0.58, 1.00),
        RGB(1.00, 0.36, 0.36),
    ]

    static func extract(from image: NSImage, count: Int = 4) -> [RGB] {
        guard let cg = image.cgImage(forProposedRect: nil, context: nil, hints: nil) else { return fallback }
        let side = 40
        var bytes = [UInt8](repeating: 0, count: side * side * 4)
        let ok = bytes.withUnsafeMutableBytes { buf -> Bool in
            guard let ctx = CGContext(
                data: buf.baseAddress, width: side, height: side, bitsPerComponent: 8,
                bytesPerRow: side * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
            ctx.interpolationQuality = .medium
            ctx.draw(cg, in: CGRect(x: 0, y: 0, width: side, height: side))
            return true
        }
        guard ok else { return fallback }

        var all: [RGB] = []
        all.reserveCapacity(side * side)
        for i in stride(from: 0, to: bytes.count, by: 4) {
            all.append(RGB(Double(bytes[i]), Double(bytes[i + 1]), Double(bytes[i + 2])) / 255)
        }
        // Gri / çok karanlık pikselleri ele
        var pixels = all.filter { let h = hsv($0); return h.y > 0.22 && h.z > 0.22 }
        if pixels.count < 30 { pixels = all }

        // k-means
        let k = 6
        let sortedByHue = pixels.sorted { hsv($0).x < hsv($1).x }
        var centers = (0..<k).map { sortedByHue[min(sortedByHue.count - 1, $0 * sortedByHue.count / k)] }
        var counts = [Int](repeating: 0, count: k)
        for _ in 0..<10 {
            var sums = [RGB](repeating: .zero, count: k)
            counts = [Int](repeating: 0, count: k)
            for p in pixels {
                var best = 0
                var bestD = Double.infinity
                for c in 0..<k {
                    let d = p - centers[c]
                    let dist = (d * d).sum()
                    if dist < bestD { bestD = dist; best = c }
                }
                sums[best] += p
                counts[best] += 1
            }
            for c in 0..<k where counts[c] > 0 { centers[c] = sums[c] / Double(counts[c]) }
        }

        // Baskınlık × canlılık skoruna göre sırala, birbirine çok benzeyenleri ele
        let ranked = (0..<k).filter { counts[$0] > 0 }.sorted { a, b in
            score(centers[a], counts[a]) > score(centers[b], counts[b])
        }
        var chosen: [RGB] = []
        for idx in ranked {
            let c = vivid(centers[idx])
            if chosen.allSatisfy({ hueDistance($0, c) > 0.06 || ((($0 - c) * ($0 - c)).sum() > 0.08) }) {
                chosen.append(c)
            }
            if chosen.count == count { break }
        }
        // Yetmezse ilk rengin ton kaydırmalarıyla tamamla
        let shifts: [Double] = [0.08, -0.08, 0.5, 0.16, -0.16]
        var si = 0
        while chosen.count < count, let base = chosen.first ?? fallback.first {
            var h = hsv(base)
            h.x = (h.x + shifts[si % shifts.count]).truncatingRemainder(dividingBy: 1)
            if h.x < 0 { h.x += 1 }
            chosen.append(rgb(h))
            si += 1
        }
        return chosen
    }

    private static func score(_ c: RGB, _ n: Int) -> Double {
        let h = hsv(c)
        return Double(n) * (0.25 + h.y) * (0.35 + h.z)
    }

    /// Koyu arka planda parlasın diye doygunluk ve parlaklığı yükselt
    private static func vivid(_ c: RGB) -> RGB {
        var h = hsv(c)
        h.y = min(1, max(h.y, 0.55))
        h.z = max(h.z, 0.88)
        return rgb(h)
    }

    private static func hueDistance(_ a: RGB, _ b: RGB) -> Double {
        let d = abs(hsv(a).x - hsv(b).x)
        return min(d, 1 - d)
    }

    static func hsv(_ c: RGB) -> RGB {
        let mx = max(c.x, c.y, c.z), mn = min(c.x, c.y, c.z)
        let d = mx - mn
        var h = 0.0
        if d > 0 {
            if mx == c.x { h = ((c.y - c.z) / d).truncatingRemainder(dividingBy: 6) }
            else if mx == c.y { h = (c.z - c.x) / d + 2 }
            else { h = (c.x - c.y) / d + 4 }
            h /= 6
            if h < 0 { h += 1 }
        }
        return RGB(h, mx == 0 ? 0 : d / mx, mx)
    }

    static func rgb(_ hsv: RGB) -> RGB {
        let h = hsv.x * 6, s = hsv.y, v = hsv.z
        let i = Int(floor(h)) % 6
        let f = h - floor(h)
        let p = v * (1 - s), q = v * (1 - s * f), t = v * (1 - s * (1 - f))
        switch i {
        case 0: return RGB(v, t, p)
        case 1: return RGB(q, v, p)
        case 2: return RGB(p, v, t)
        case 3: return RGB(p, q, v)
        case 4: return RGB(t, p, v)
        default: return RGB(v, p, q)
        }
    }
}

extension Palette {
    /// Kapağı olmayan şarkılar için: şarkı adından her seferinde aynı çıkan, kendine özgü uyumlu palet.
    /// Böylece "kapağı takip et" kapaksız şarkılarda da şarkıdan şarkıya değişir.
    static func forTrack(_ key: String) -> [RGB] {
        var h: UInt64 = 0xcbf2_9ce4_8422_2325          // FNV-1a (oturumdan bağımsız, kararlı)
        for byte in key.utf8 {
            h ^= UInt64(byte)
            h &*= 0x0000_0100_0000_01b3
        }
        let hue = Double(h % 3600) / 3600
        let schemes: [Harmony] = [.analogous, .triadic, .complementary]
        return schemes[Int((h >> 20) % 3)].colors(baseHue: hue, saturation: 0.72, value: 0.95)
    }
}

/// Kapakları belleğe en fazla 512 px olarak alır.
/// (Apple Music kapakları 3000 px'e çıkabilir: tam çözünürlükte ~36 MB yer kaplar.)
enum ImageLoader {
    static func downsampled(_ data: Data, maxPixel: Int = 512) -> NSImage? {
        guard !data.isEmpty else { return nil }
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return NSImage(data: data) }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixel,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
            return NSImage(data: data)
        }
        return NSImage(cgImage: cg, size: NSSize(width: cg.width, height: cg.height))
    }
}
