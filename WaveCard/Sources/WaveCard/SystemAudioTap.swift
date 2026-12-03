import CoreAudio
import AudioToolbox
import Foundation

enum TapError: LocalizedError {
    case osStatus(String, OSStatus)
    var errorDescription: String? {
        switch self {
        case let .osStatus(step, code): return L("\(step) failed (\(code))", "\(step) başarısız (\(code))")
        }
    }
}

/// Tüm sistem sesini Core Audio Process Tap ile dinler (macOS 14.2+).
/// Ses hiçbir yere kaydedilmez, sadece analizöre aktarılır.
final class SystemAudioTap {
    private let analyzer: SpectrumAnalyzer
    private var tapID = AudioObjectID(kAudioObjectUnknown)
    private var aggregateID = AudioObjectID(kAudioObjectUnknown)
    private var procID: AudioDeviceIOProcID?
    private let ioQueue = DispatchQueue(label: "wavecard.tap.io", qos: .userInteractive)
    private var listenerInstalled = false

    init(analyzer: SpectrumAnalyzer) {
        self.analyzer = analyzer
    }

    deinit { stop() }

    func start() throws {
        stop()

        // 1) Global stereo tap (hiçbir süreci hariç tutmadan)
        let desc = CATapDescription(stereoGlobalTapButExcludeProcesses: [])
        desc.uuid = UUID()
        desc.name = "WaveCard Tap"
        desc.muteBehavior = .unmuted
        desc.isPrivate = true

        var status = AudioHardwareCreateProcessTap(desc, &tapID)
        guard status == noErr else { throw TapError.osStatus(L("Creating process tap", "Process tap oluşturma"), status) }

        // 2) Tap formatı
        var asbd = AudioStreamBasicDescription()
        var size = UInt32(MemoryLayout<AudioStreamBasicDescription>.size)
        var addr = AudioObjectPropertyAddress(
            mSelector: kAudioTapPropertyFormat,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain)
        status = AudioObjectGetPropertyData(tapID, &addr, 0, nil, &size, &asbd)
        guard status == noErr else { throw TapError.osStatus(L("Reading tap format", "Tap formatı okuma"), status) }
        analyzer.sampleRate = asbd.mSampleRate > 0 ? asbd.mSampleRate : 48_000
        let isFloat = (asbd.mFormatFlags & kAudioFormatFlagIsFloat) != 0 && asbd.mBitsPerChannel == 32

        // 3) Varsayılan çıkış cihazı UID'si
        let outputUID = try Self.defaultOutputUID()

        // 4) Tap'i içeren özel aggregate cihaz
        let aggDesc: [String: Any] = [
            kAudioAggregateDeviceNameKey: "WaveCard Aggregate",
            kAudioAggregateDeviceUIDKey: UUID().uuidString,
            kAudioAggregateDeviceMainSubDeviceKey: outputUID,
            kAudioAggregateDeviceIsPrivateKey: true,
            kAudioAggregateDeviceIsStackedKey: false,
            kAudioAggregateDeviceTapAutoStartKey: true,
            kAudioAggregateDeviceSubDeviceListKey: [[kAudioSubDeviceUIDKey: outputUID]],
            kAudioAggregateDeviceTapListKey: [[
                kAudioSubTapDriftCompensationKey: true,
                kAudioSubTapUIDKey: desc.uuid.uuidString,
            ]],
        ]
        status = AudioHardwareCreateAggregateDevice(aggDesc as CFDictionary, &aggregateID)
        guard status == noErr else { throw TapError.osStatus(L("Creating aggregate device", "Aggregate cihaz oluşturma"), status) }

        // 5) IO callback
        let analyzer = self.analyzer
        status = AudioDeviceCreateIOProcIDWithBlock(&procID, aggregateID, ioQueue) { _, inInputData, _, _, _ in
            guard isFloat else { return }
            let abl = UnsafeMutableAudioBufferListPointer(UnsafeMutablePointer(mutating: inInputData))
            analyzer.ingest(abl)
        }
        guard status == noErr, procID != nil else { throw TapError.osStatus(L("Creating IO proc", "IO proc oluşturma"), status) }

        status = AudioDeviceStart(aggregateID, procID)
        guard status == noErr else { throw TapError.osStatus(L("Starting device", "Cihaz başlatma"), status) }

        installOutputChangeListener()
    }

    func stop() {
        if aggregateID != kAudioObjectUnknown {
            if let procID {
                AudioDeviceStop(aggregateID, procID)
                AudioDeviceDestroyIOProcID(aggregateID, procID)
            }
            AudioHardwareDestroyAggregateDevice(aggregateID)
        }
        if tapID != kAudioObjectUnknown {
            AudioHardwareDestroyProcessTap(tapID)
        }
        procID = nil
        aggregateID = AudioObjectID(kAudioObjectUnknown)
        tapID = AudioObjectID(kAudioObjectUnknown)
    }

    /// Kulaklık takılınca vs. varsayılan çıkış değişirse tap'i yeniden kur.
    private func installOutputChangeListener() {
        guard !listenerInstalled else { return }
        listenerInstalled = true
        var addr = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDefaultSystemOutputDevice,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain)
        AudioObjectAddPropertyListenerBlock(AudioObjectID(kAudioObjectSystemObject), &addr, .main) { [weak self] _, _ in
            guard let self else { return }
            try? self.start()
        }
    }

    private static func defaultOutputUID() throws -> String {
        var deviceID = AudioDeviceID(kAudioObjectUnknown)
        var size = UInt32(MemoryLayout<AudioDeviceID>.size)
        var addr = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDefaultSystemOutputDevice,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain)
        var status = AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &addr, 0, nil, &size, &deviceID)
        guard status == noErr else { throw TapError.osStatus(L("Default output device", "Varsayılan çıkış cihazı"), status) }

        var uid: Unmanaged<CFString>?
        size = UInt32(MemoryLayout<Unmanaged<CFString>?>.size)
        addr.mSelector = kAudioDevicePropertyDeviceUID
        status = AudioObjectGetPropertyData(deviceID, &addr, 0, nil, &size, &uid)
        guard status == noErr, let uid else { throw TapError.osStatus(L("Device UID", "Cihaz UID"), status) }
        return uid.takeRetainedValue() as String
    }
}
