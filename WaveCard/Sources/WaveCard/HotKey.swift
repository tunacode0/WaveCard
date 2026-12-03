import AppKit
import Carbon.HIToolbox
import Foundation

// MARK: - Tuş birleşimi

/// Bir klavye kısayolu (Carbon tuş kodu + değiştirici tuşlar). Kalıcı olarak saklanabilir.
struct KeyCombo: Codable, Equatable, Hashable {
    var keyCode: UInt32
    var modifiers: UInt32   // Carbon: cmdKey, shiftKey, optionKey, controlKey

    static let defaultToggle = KeyCombo(keyCode: UInt32(kVK_ANSI_W), modifiers: UInt32(controlKey | optionKey))

    private static let functionKeys: Set<Int> = [
        kVK_F1, kVK_F2, kVK_F3, kVK_F4, kVK_F5, kVK_F6, kVK_F7, kVK_F8, kVK_F9, kVK_F10,
        kVK_F11, kVK_F12, kVK_F13, kVK_F14, kVK_F15, kVK_F16, kVK_F17, kVK_F18, kVK_F19, kVK_F20,
    ]

    init(keyCode: UInt32, modifiers: UInt32) {
        self.keyCode = keyCode
        self.modifiers = modifiers
    }

    /// Bir tuş olayından kısayol üretir. Yazıyı bozmamak için ⌘, ⌃ ya da ⌥ şart
    /// (F1–F20 tek başına da kabul edilir).
    init?(event: NSEvent) {
        let flags = event.modifierFlags.intersection([.command, .option, .control, .shift])
        let code = Int(event.keyCode)
        let isFunctionKey = Self.functionKeys.contains(code)
        guard isFunctionKey || !flags.intersection([.command, .option, .control]).isEmpty else { return nil }
        var m: UInt32 = 0
        if flags.contains(.command) { m |= UInt32(cmdKey) }
        if flags.contains(.shift) { m |= UInt32(shiftKey) }
        if flags.contains(.option) { m |= UInt32(optionKey) }
        if flags.contains(.control) { m |= UInt32(controlKey) }
        self.init(keyCode: UInt32(code), modifiers: m)
    }

    /// Apple sırasıyla gösterim: ⌃⌥⇧⌘ + tuş
    var display: String {
        var s = ""
        if modifiers & UInt32(controlKey) != 0 { s += "⌃" }
        if modifiers & UInt32(optionKey) != 0 { s += "⌥" }
        if modifiers & UInt32(shiftKey) != 0 { s += "⇧" }
        if modifiers & UInt32(cmdKey) != 0 { s += "⌘" }
        return s + Self.keyName(keyCode)
    }

    static func keyName(_ code: UInt32) -> String {
        switch Int(code) {
        case kVK_Space: return L("Space", "Boşluk")
        case kVK_Return: return "↩"
        case kVK_Tab: return "⇥"
        case kVK_Delete: return "⌫"
        case kVK_ForwardDelete: return "⌦"
        case kVK_Escape: return "⎋"
        case kVK_LeftArrow: return "←"
        case kVK_RightArrow: return "→"
        case kVK_UpArrow: return "↑"
        case kVK_DownArrow: return "↓"
        case kVK_Home: return "↖"
        case kVK_End: return "↘"
        case kVK_PageUp: return "⇞"
        case kVK_PageDown: return "⇟"
        case kVK_F1: return "F1"
        case kVK_F2: return "F2"
        case kVK_F3: return "F3"
        case kVK_F4: return "F4"
        case kVK_F5: return "F5"
        case kVK_F6: return "F6"
        case kVK_F7: return "F7"
        case kVK_F8: return "F8"
        case kVK_F9: return "F9"
        case kVK_F10: return "F10"
        case kVK_F11: return "F11"
        case kVK_F12: return "F12"
        case kVK_F13: return "F13"
        case kVK_F14: return "F14"
        case kVK_F15: return "F15"
        case kVK_F16: return "F16"
        case kVK_F17: return "F17"
        case kVK_F18: return "F18"
        case kVK_F19: return "F19"
        case kVK_F20: return "F20"
        default: return layoutCharacter(code)
        }
    }

    /// Tuşun, kullanıcının klavye düzenindeki (ör. Türkçe Q) karşılığı
    private static func layoutCharacter(_ code: UInt32) -> String {
        guard let source = TISCopyCurrentKeyboardLayoutInputSource()?.takeRetainedValue(),
              let raw = TISGetInputSourceProperty(source, kTISPropertyUnicodeKeyLayoutData) else { return "?" }
        let data = Unmanaged<CFData>.fromOpaque(raw).takeUnretainedValue() as Data
        var deadKeys: UInt32 = 0
        var length = 0
        var chars = [UniChar](repeating: 0, count: 4)
        let status = data.withUnsafeBytes { buf -> OSStatus in
            guard let layout = buf.bindMemory(to: UCKeyboardLayout.self).baseAddress else { return -1 }
            return UCKeyTranslate(layout, UInt16(code), UInt16(kUCKeyActionDisplay), 0, UInt32(LMGetKbdType()),
                                  OptionBits(kUCKeyTranslateNoDeadKeysBit), &deadKeys, chars.count, &length, &chars)
        }
        guard status == noErr, length > 0 else { return "?" }
        return String(utf16CodeUnits: chars, count: length).uppercased(with: Lang.current.locale)
    }
}

/// Kullanıcının atayabileceği genel eylemler
enum ShortcutAction: String, CaseIterable, Identifiable, Codable {
    case toggleCard, playPause, nextTrack, previousTrack
    var id: String { rawValue }

    var title: String {
        switch self {
        case .toggleCard: return L("Show / hide card", "Kartı aç / kapat")
        case .playPause: return L("Play / Pause", "Oynat / Duraklat")
        case .nextTrack: return L("Next track", "Sonraki şarkı")
        case .previousTrack: return L("Previous track", "Önceki şarkı")
        }
    }
}

// MARK: - Sistem geneli kısayol

/// Sistem genelinde klavye kısayolu (Carbon RegisterEventHotKey — Erişilebilirlik izni gerektirmez).
/// Tüm kısayollar tek bir olay dinleyicisini paylaşır (her biri kendi dinleyicisini kursaydı,
/// bir tuşa basınca eylem birden çok kez çalışırdı).
final class HotKey {
    private var ref: EventHotKeyRef?
    private let id: UInt32

    nonisolated(unsafe) private static var actions: [UInt32: () -> Void] = [:]
    nonisolated(unsafe) private static var handlerInstalled = false

    private static func installHandlerOnce() -> Bool {
        guard !handlerInstalled else { return true }
        var spec = EventTypeSpec(eventClass: OSType(kEventClassKeyboard), eventKind: UInt32(kEventHotKeyPressed))
        let status = InstallEventHandler(GetApplicationEventTarget(), { _, event, _ -> OSStatus in
            var hotKeyID = EventHotKeyID()
            GetEventParameter(event, EventParamName(kEventParamDirectObject), EventParamType(typeEventHotKeyID),
                              nil, MemoryLayout<EventHotKeyID>.size, nil, &hotKeyID)
            let pressed = hotKeyID.id
            DispatchQueue.main.async { HotKey.actions[pressed]?() }
            return noErr
        }, 1, &spec, nil, nil)
        handlerInstalled = status == noErr
        return handlerInstalled
    }

    /// Kayıt başarısızsa (ör. birleşim başka bir uygulamada kullanılıyor) nil döner
    init?(combo: KeyCombo, id: UInt32, action: @escaping () -> Void) {
        self.id = id
        guard Self.installHandlerOnce() else { return nil }
        let hotKeyID = EventHotKeyID(signature: OSType(0x5743_4B59), id: id)   // 'WCKY'
        guard RegisterEventHotKey(combo.keyCode, combo.modifiers, hotKeyID, GetApplicationEventTarget(), 0, &ref) == noErr,
              ref != nil else { return nil }
        HotKey.actions[id] = action
    }

    deinit {
        if let ref { UnregisterEventHotKey(ref) }
        HotKey.actions[id] = nil
    }
}

// MARK: - Kısayol kayıt alanı (Ayarlar'da)

/// Tıkla → yeni kısayolu bas. ⎋ vazgeçer, ⌫ siler.
final class ShortcutRecorderView: NSView {
    var combo: KeyCombo? { didSet { refresh() } }
    var onChange: ((KeyCombo?) -> Void)?
    var onRecordingChange: ((Bool) -> Void)?
    private(set) var recording = false {
        didSet {
            guard recording != oldValue else { return }
            onRecordingChange?(recording)
            refresh()
        }
    }
    private let label = NSTextField(labelWithString: "")

    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        layer?.cornerRadius = 6
        layer?.borderWidth = 1
        label.alignment = .center
        label.font = .systemFont(ofSize: 12, weight: .medium)
        label.translatesAutoresizingMaskIntoConstraints = false
        addSubview(label)
        NSLayoutConstraint.activate([
            label.centerXAnchor.constraint(equalTo: centerXAnchor),
            label.centerYAnchor.constraint(equalTo: centerYAnchor),
            label.leadingAnchor.constraint(greaterThanOrEqualTo: leadingAnchor, constant: 6),
        ])
        refresh()
    }

    required init?(coder: NSCoder) { fatalError() }

    override var intrinsicContentSize: NSSize { NSSize(width: 132, height: 24) }
    override var acceptsFirstResponder: Bool { true }

    override func mouseDown(with event: NSEvent) {
        if recording {
            recording = false
        } else {
            recording = true
            window?.makeFirstResponder(self)
        }
    }

    override func keyDown(with event: NSEvent) {
        guard recording else { super.keyDown(with: event); return }
        let code = Int(event.keyCode)
        let bare = event.modifierFlags.intersection([.command, .option, .control, .shift]).isEmpty
        if code == kVK_Escape && bare {
            recording = false
        } else if (code == kVK_Delete || code == kVK_ForwardDelete) && bare {
            combo = nil
            onChange?(nil)
            recording = false
        } else if let c = KeyCombo(event: event) {
            combo = c
            onChange?(c)
            recording = false
        } else {
            NSSound.beep()   // değiştirici tuşsuz harf: yazıyı bozacağı için kabul edilmez
        }
    }

    /// ⌘'li birleşimler menü kısayolu olarak gelir; kayıttayken onları da yakala
    override func performKeyEquivalent(with event: NSEvent) -> Bool {
        if recording {
            keyDown(with: event)
            return true
        }
        return super.performKeyEquivalent(with: event)
    }

    override func resignFirstResponder() -> Bool {
        recording = false
        return true
    }

    private func refresh() {
        if recording {
            label.stringValue = L("Press shortcut…", "Kısayolu bas…")
            label.textColor = .controlAccentColor
            layer?.borderColor = NSColor.controlAccentColor.cgColor
            layer?.backgroundColor = NSColor.controlAccentColor.withAlphaComponent(0.1).cgColor
        } else {
            label.stringValue = combo?.display ?? L("Record shortcut", "Kısayol ata")
            label.textColor = combo == nil ? .secondaryLabelColor : .labelColor
            layer?.borderColor = NSColor.separatorColor.cgColor
            layer?.backgroundColor = NSColor.controlBackgroundColor.cgColor
        }
    }
}
