import AppKit
import Foundation

// Tarayıcıdaki YouTube / YouTube Music sekmesini okur ve kontrol eder (AppleScript).
//
// • Başlık ve küçük resim: ek ayar gerekmez (sekme başlığı + video kimliği).
// • Süre, konum, oynatma durumu, sarma, oynat/duraklat, sonraki/önceki, ses: sekmede küçük bir
//   JavaScript çalışır. Tarayıcıda bir kez "Apple Etkinliklerinden JavaScript'e izin ver" açılmalıdır.

struct BrowserInfo: Equatable {
    let bundleID: String
    let name: String       // AppleScript'teki uygulama adı
    let chromium: Bool
}

/// Bulunan YouTube sekmesinin adresi (komutları doğru sekmeye göndermek için)
struct YouTubeTarget: Equatable {
    let browser: BrowserInfo
    let windowID: String
    let tabRef: String     // Chromium: sekme kimliği · Safari: sekme sırası
}

struct YouTubeTab {
    let target: YouTubeTarget
    let url: String
    let tabTitle: String
    let info: [String: Any]?   // nil → JavaScript kapalı / okunamadı

    var jsEnabled: Bool { info != nil }
    var isMusic: Bool { url.contains("music.youtube.com") }
    var paused: Bool { (info?["p"] as? Bool) ?? true }
    var isAd: Bool { (info?["ad"] as? Bool) ?? false }

    var videoID: String? {
        guard let comps = URLComponents(string: url) else { return nil }
        if let v = comps.queryItems?.first(where: { $0.name == "v" })?.value, !v.isEmpty { return v }
        let parts = comps.path.split(separator: "/")
        if let i = parts.firstIndex(of: "shorts"), i + 1 < parts.count { return String(parts[i + 1]) }
        return nil
    }

    var title: String {
        if let t = info?["ti"] as? String, !t.isEmpty { return t }
        // "(3) Şarkı Adı - YouTube" → "Şarkı Adı"
        var t = tabTitle
        if t.hasPrefix("("), let close = t.firstIndex(of: ")") {
            t = String(t[t.index(after: close)...]).trimmingCharacters(in: .whitespaces)
        }
        for suffix in [" - YouTube Music", " - YouTube"] where t.hasSuffix(suffix) {
            t = String(t.dropLast(suffix.count))
        }
        return t
    }

    var artist: String {
        if let a = info?["ar"] as? String, !a.isEmpty { return a }
        return isMusic ? "YouTube Music" : "YouTube"
    }

    var artworkURL: String {
        if let a = info?["art"] as? String, !a.isEmpty { return a }
        if let id = videoID { return "https://i.ytimg.com/vi/\(id)/hqdefault.jpg" }
        return ""
    }

    var position: Double { (info?["t"] as? Double) ?? 0 }
    var duration: Double { (info?["d"] as? Double) ?? 0 }
    var volume: Double? {
        guard let v = info?["vol"] as? Double, v >= 0 else { return nil }
        return v * 100
    }
}

enum YouTubeBridge {
    static let browsers: [BrowserInfo] = [
        BrowserInfo(bundleID: "com.google.Chrome", name: "Google Chrome", chromium: true),
        BrowserInfo(bundleID: "com.brave.Browser", name: "Brave Browser", chromium: true),
        BrowserInfo(bundleID: "com.microsoft.edgemac", name: "Microsoft Edge", chromium: true),
        BrowserInfo(bundleID: "com.vivaldi.Vivaldi", name: "Vivaldi", chromium: true),
        BrowserInfo(bundleID: "com.apple.Safari", name: "Safari", chromium: false),
    ]

    static func runningBrowsers() -> [BrowserInfo] {
        browsers.filter { !NSRunningApplication.runningApplications(withBundleIdentifier: $0.bundleID).isEmpty }
    }

    /// Sekmede çalışan okuma betiği. Yalnızca tek tırnak kullanır (AppleScript dizesine gömülür).
    /// navigator.mediaSession: YouTube ve YouTube Music burada başlık/sanatçı/kapak yayınlar.
    static let readJS = "(function(){var v=document.querySelector('video');var m=navigator.mediaSession&&navigator.mediaSession.metadata;var a='';if(m&&m.artwork&&m.artwork.length){a=m.artwork[m.artwork.length-1].src}return JSON.stringify({p:v?v.paused:true,t:v?v.currentTime:0,d:(v&&isFinite(v.duration))?v.duration:0,vol:v?v.volume:-1,ti:m?m.title:'',ar:m?m.artist:'',art:a,ad:!!document.querySelector('.ad-showing')})})()"

    private static let urlTest = "(u contains \"youtube.com/watch\" or u contains \"music.youtube.com\" or u contains \"youtube.com/shorts\")"

    /// Tarayıcının tüm pencerelerindeki YouTube sekmelerini tarar
    static func scanScript(for b: BrowserInfo) -> String {
        if b.chromium {
            return """
            tell application "\(b.name)"
                set out to {}
                repeat with w in windows
                    set wid to (id of w) as text
                    set urls to URL of every tab of w
                    repeat with i from 1 to count of urls
                        set u to item i of urls
                        if u is missing value then set u to ""
                        if \(urlTest) then
                            set t to tab i of w
                            set info to ""
                            try
                                set info to execute t javascript "\(readJS)"
                                if info is missing value then set info to ""
                            on error number n
                                set info to "ERR:" & n
                            end try
                            set end of out to {wid, (id of t) as text, u, (title of t), info}
                        end if
                    end repeat
                end repeat
                return out
            end tell
            """
        } else {
            return """
            tell application "Safari"
                set out to {}
                repeat with w in windows
                    set wid to (id of w) as text
                    set ts to tabs of w
                    repeat with i from 1 to count of ts
                        set t to item i of ts
                        set u to URL of t
                        if u is missing value then set u to ""
                        if \(urlTest) then
                            set info to ""
                            try
                                set info to do JavaScript "\(readJS)" in t
                                if info is missing value then set info to ""
                            on error number n
                                set info to "ERR:" & n
                            end try
                            set end of out to {wid, i as text, u, (name of t), info}
                        end if
                    end repeat
                end repeat
                return out
            end tell
            """
        }
    }

    static func parse(_ d: NSAppleEventDescriptor?, browser: BrowserInfo) -> [YouTubeTab] {
        guard let d, d.numberOfItems > 0 else { return [] }
        var tabs: [YouTubeTab] = []
        for i in 1...d.numberOfItems {
            guard let item = d.atIndex(i), item.numberOfItems >= 5 else { continue }
            func s(_ k: Int) -> String { item.atIndex(k)?.stringValue ?? "" }
            let raw = s(5)
            var info: [String: Any]?
            if !raw.isEmpty, !raw.hasPrefix("ERR:"), let data = raw.data(using: .utf8) {
                info = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
            }
            tabs.append(YouTubeTab(
                target: YouTubeTarget(browser: browser, windowID: s(1), tabRef: s(2)),
                url: s(3), tabTitle: s(4), info: info))
        }
        return tabs
    }

    /// Belirli sekmede JavaScript çalıştıran AppleScript
    static func commandScript(_ js: String, target: YouTubeTarget) -> String {
        if target.browser.chromium {
            return "tell application \"\(target.browser.name)\" to execute (tab id \(target.tabRef) of window id \(target.windowID)) javascript \"\(js)\""
        } else {
            return "tell application \"Safari\" to do JavaScript \"\(js)\" in tab \(target.tabRef) of window id \(target.windowID)"
        }
    }

    // MARK: Komutlar (YouTube ve YouTube Music oynatıcı düğmeleri, yoksa video öğesi)

    static let playPauseJS = "(function(){var b=document.querySelector('.ytp-play-button')||document.querySelector('#play-pause-button');if(b){b.click();return 'ok'}var v=document.querySelector('video');if(v){if(v.paused){v.play()}else{v.pause()}}return 'ok'})()"
    static let nextJS = "(function(){var b=document.querySelector('.ytp-next-button')||document.querySelector('.next-button');if(b){b.click()}return 'ok'})()"
    static let previousJS = "(function(){var p=document.querySelector('.previous-button');if(p){p.click();return 'ok'}var v=document.querySelector('video');if(v&&v.currentTime>3){v.currentTime=0}else{history.back()}return 'ok'})()"

    static func seekJS(_ seconds: Double) -> String {
        "(function(){var v=document.querySelector('video');if(v){v.currentTime=\(String(format: "%.2f", seconds))}return 'ok'})()"
    }

    static func volumeJS(_ percent: Double) -> String {
        "(function(){var v=document.querySelector('video');if(v){v.volume=\(String(format: "%.3f", min(1, max(0, percent / 100))))}return 'ok'})()"
    }

    /// Tarayıcıya göre "JavaScript'e izin ver" menüsünün yeri.
    /// Türkçe Chrome'daki ad, Chrome'un kendi tr dil dosyasından alındı (Chrome 158).
    /// Menü adı tarayıcının kendi diline bağlıdır; bu yüzden iki karşılık da tutulur.
    static func menuPath(for b: BrowserInfo, language: AppLanguage = Lang.current) -> String {
        let tr = language == .turkish
        switch b.bundleID {
        case "com.apple.Safari":
            return tr ? "Geliştir › Apple Events'ten JavaScript'e izin ver"
                      : "Develop › Allow JavaScript from Apple Events"
        case "com.microsoft.edgemac":
            return tr ? "Araçlar › Geliştirici › Apple Events'ten JavaScript'e izin ver"
                      : "Tools › Developer › Allow JavaScript from Apple Events"
        default:
            return tr ? "Görünüm › Geliştirici › Apple Events'ten JavaScript'e izin ver"
                      : "View › Developer › Allow JavaScript from Apple Events"
        }
    }

    /// Diğer dildeki menü adı (tarayıcı farklı dildeyse)
    static func otherMenuPath(for b: BrowserInfo) -> String {
        menuPath(for: b, language: Lang.current == .turkish ? .english : .turkish)
    }

    static func enableJSHint(for b: BrowserInfo) -> String {
        L("For time & controls in \(b.name): \(menuPath(for: b))", "Süre ve kontrol için \(b.name): \(menuPath(for: b))")
    }
}
