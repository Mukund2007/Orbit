import Foundation
import AppKit
import AVFoundation

struct SystemSoundOption: Identifiable, Hashable, Equatable {
    let id: String
    let title: String
    let path: String
}

enum SoundCatalog {
    static let defaultSelectionId = "default"
    static let systemRingtonesDirectory = "/System/Library/PrivateFrameworks/ToneLibrary.framework/Versions/A/Resources/Ringtones"
    static let systemSoundsDirectory = "/System/Library/Sounds"
    static let supportedExtensions: Set<String> = ["m4r", "aiff", "caf", "wav", "m4a"]

    static func discoverNotificationSounds(
        soundsDir: String = systemSoundsDirectory,
        fileManager: FileManager = .default
    ) -> [SystemSoundOption] {
        discoverDirectory(at: soundsDir, fileManager: fileManager)
    }

    static func discoverRingtones(
        ringtonesDir: String = systemRingtonesDirectory,
        soundsDir: String = systemSoundsDirectory,
        fileManager: FileManager = .default
    ) -> (ringtones: [SystemSoundOption], systemSounds: [SystemSoundOption]) {
        let ringtones = discoverDirectory(at: ringtonesDir, fileManager: fileManager)
        let sounds = discoverDirectory(at: soundsDir, fileManager: fileManager)
        return (ringtones, sounds)
    }

    static func preferredDefaultRingtonePath(
        ringtones: [SystemSoundOption],
        systemSounds: [SystemSoundOption]
    ) -> String {
        if let reflection = ringtones.first(where: { $0.path.hasSuffix("/Reflection.m4r") }) {
            return reflection.path
        }
        if let opening = ringtones.first(where: { $0.path.hasSuffix("/Opening.m4r") }) {
            return opening.path
        }
        if let firstRingtone = ringtones.first {
            return firstRingtone.path
        }
        if let ping = systemSounds.first(where: { $0.path.hasSuffix("/Ping.aiff") }) {
            return ping.path
        }
        return defaultSelectionId
    }

    static func formatDisplayName(forFilename filename: String) -> String {
        let stem = URL(fileURLWithPath: filename).deletingPathExtension().lastPathComponent
        if stem.hasSuffix("-EncoreInfinitum") {
            let base = String(stem.dropLast("-EncoreInfinitum".count))
            return "\(base) (Encore)"
        }
        return stem
    }

    private static func discoverDirectory(at directoryPath: String, fileManager: FileManager) -> [SystemSoundOption] {
        guard let entries = try? fileManager.contentsOfDirectory(atPath: directoryPath) else {
            return []
        }
        return entries
            .filter { file in
                let ext = URL(fileURLWithPath: file).pathExtension.lowercased()
                guard supportedExtensions.contains(ext) else { return false }
                let fullPath = (directoryPath as NSString).appendingPathComponent(file)
                return fileManager.isReadableFile(atPath: fullPath)
            }
            .map { file in
                let fullPath = (directoryPath as NSString).appendingPathComponent(file)
                return SystemSoundOption(
                    id: fullPath,
                    title: formatDisplayName(forFilename: file),
                    path: fullPath
                )
            }
            .sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
    }
}

@MainActor
protocol SoundInstanceControlling: AnyObject {
    var loops: Bool { get set }
    var isPlaying: Bool { get }
    func play() -> Bool
    func stop()
}

@MainActor
protocol SystemSoundLoading: AnyObject {
    func loadSound(atPath path: String) -> SoundInstanceControlling?
}

@MainActor
private final class NSSoundAdapter: SoundInstanceControlling {
    private let sound: NSSound

    init(sound: NSSound) {
        self.sound = sound
    }

    var loops: Bool {
        get { sound.loops }
        set { sound.loops = newValue }
    }

    var isPlaying: Bool {
        sound.isPlaying
    }

    func play() -> Bool {
        sound.play()
    }

    func stop() {
        sound.stop()
    }
}

@MainActor
private final class AVAudioSoundAdapter: SoundInstanceControlling {
    private let player: AVAudioPlayer

    init(player: AVAudioPlayer) {
        self.player = player
    }

    var loops: Bool {
        get { player.numberOfLoops < 0 }
        set { player.numberOfLoops = newValue ? -1 : 0 }
    }

    var isPlaying: Bool {
        player.isPlaying
    }

    func play() -> Bool {
        player.currentTime = 0
        player.prepareToPlay()
        return player.play()
    }

    func stop() {
        player.stop()
        player.currentTime = 0
    }
}

@MainActor
final class NSSystemSoundLoader: SystemSoundLoading {
    func loadSound(atPath path: String) -> SoundInstanceControlling? {
        guard FileManager.default.isReadableFile(atPath: path) else {
            return nil
        }
        if let sound = NSSound(contentsOfFile: path, byReference: true) {
            return NSSoundAdapter(sound: sound)
        }
        if let player = try? AVAudioPlayer(contentsOf: URL(fileURLWithPath: path)) {
            return AVAudioSoundAdapter(player: player)
        }
        return nil
    }
}

/// Manages macOS system-sound playback for incoming calls (looping) and floating notification popups
/// (short, non-looping, rate-limited) through output audio rather than alert-volume NSSound.beep().
@MainActor
final class SoundAlertController {
    static let defaultRingCandidates = [
        "/System/Library/Sounds/Ping.aiff",
        "/System/Library/Sounds/Glass.aiff",
    ]
    static let defaultNotificationCandidates = [
        "/System/Library/Sounds/Tink.aiff",
        "/System/Library/Sounds/Pop.aiff",
        "/System/Library/Sounds/Glass.aiff",
    ]

    private let loader: SystemSoundLoading
    private let nowProvider: () -> Date
    private let ringCandidates: [String]
    private let notificationCandidates: [String]
    private let ringTimeoutSeconds: TimeInterval
    private let notificationCooldownSeconds: TimeInterval

    var selectedRingtonePath: String = SoundCatalog.defaultSelectionId {
        didSet {
            guard selectedRingtonePath != oldValue, isRinging else { return }
            let wasTest = isTestRinging
            let timeout = wasTest ? min(8.0, ringTimeoutSeconds) : ringTimeoutSeconds
            _ = startLoopingRing(isTest: wasTest, timeoutSeconds: timeout)
        }
    }
    var selectedNotificationSoundPath: String = SoundCatalog.defaultSelectionId

    private var activeRingSound: SoundInstanceControlling?
    private var activeNotifSound: SoundInstanceControlling?
    private var ringTimeoutTask: Task<Void, Never>?
    private var lastNotifSoundAt: Date?
    private var ringGeneration: UInt64 = 0

    private(set) var isRinging: Bool = false
    private(set) var isTestRinging: Bool = false
    var onStateChange: (() -> Void)?

    init(
        loader: SystemSoundLoading? = nil,
        nowProvider: @escaping () -> Date = Date.init,
        ringCandidates: [String] = SoundAlertController.defaultRingCandidates,
        notificationCandidates: [String] = SoundAlertController.defaultNotificationCandidates,
        ringTimeoutSeconds: TimeInterval = 30.0,
        notificationCooldownSeconds: TimeInterval = 3.0
    ) {
        self.loader = loader ?? NSSystemSoundLoader()
        self.nowProvider = nowProvider
        self.ringCandidates = ringCandidates
        self.notificationCandidates = notificationCandidates
        self.ringTimeoutSeconds = ringTimeoutSeconds
        self.notificationCooldownSeconds = notificationCooldownSeconds
    }

    func syncCallRingState(callState: String?, ringEnabled: Bool, callAlertMode: String) {
        let shouldRing = (callState == "ringing") && ringEnabled && (callAlertMode != "off")
        if shouldRing {
            if !isRinging || isTestRinging {
                startLoopingRing(isTest: false, timeoutSeconds: ringTimeoutSeconds)
            }
        } else if isRinging && !isTestRinging {
            stopRing()
        } else if callState != nil && callState != "ringing" && isRinging {
            stopRing()
        }
    }

    func stopRing() {
        ringTimeoutTask?.cancel()
        ringTimeoutTask = nil
        activeRingSound?.stop()
        activeRingSound = nil
        ringGeneration &+= 1
        let changed = isRinging || isTestRinging
        isRinging = false
        isTestRinging = false
        if changed {
            onStateChange?()
        }
    }

    @discardableResult
    func toggleTestRing(timeoutSeconds: TimeInterval = 8.0) -> Bool {
        if isTestRinging {
            stopRing()
            return false
        }
        return startLoopingRing(isTest: true, timeoutSeconds: min(timeoutSeconds, ringTimeoutSeconds))
    }

    @discardableResult
    func playNotificationSound(enabled: Bool, isMutedPackage: Bool, showFloatingHud: Bool) -> Bool {
        guard enabled, !isMutedPackage, showFloatingHud else { return false }
        let now = nowProvider()
        if let last = lastNotifSoundAt, now.timeIntervalSince(last) < notificationCooldownSeconds {
            return false
        }
        return playOneShotNotificationSound(recordedAt: now)
    }

    @discardableResult
    func playTestNotificationSound() -> Bool {
        playOneShotNotificationSound(recordedAt: nil)
    }

    private func resolvedRingCandidates() -> [String] {
        guard !selectedRingtonePath.isEmpty,
              selectedRingtonePath != SoundCatalog.defaultSelectionId else {
            return ringCandidates
        }
        return [selectedRingtonePath] + ringCandidates.filter { $0 != selectedRingtonePath }
    }

    private func resolvedNotificationCandidates() -> [String] {
        guard !selectedNotificationSoundPath.isEmpty,
              selectedNotificationSoundPath != SoundCatalog.defaultSelectionId else {
            return notificationCandidates
        }
        return [selectedNotificationSoundPath] + notificationCandidates.filter { $0 != selectedNotificationSoundPath }
    }

    private func startLoopingRing(isTest: Bool, timeoutSeconds: TimeInterval) -> Bool {
        ringTimeoutTask?.cancel()
        activeRingSound?.stop()
        activeRingSound = nil

        guard let sound = loadFirstAvailable(from: resolvedRingCandidates()) else {
            EcoSyncLogger.log("Sound", "No readable system ring sound found")
            isRinging = false
            isTestRinging = false
            onStateChange?()
            return false
        }

        sound.loops = true
        guard sound.play() else {
            EcoSyncLogger.log("Sound", "Failed to start system ring sound playback")
            isRinging = false
            isTestRinging = false
            onStateChange?()
            return false
        }

        ringGeneration &+= 1
        let gen = ringGeneration
        activeRingSound = sound
        isRinging = true
        isTestRinging = isTest
        onStateChange?()

        let delayNs = UInt64(max(0.01, timeoutSeconds) * 1_000_000_000)
        ringTimeoutTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: delayNs)
            guard !Task.isCancelled, let self, self.ringGeneration == gen else { return }
            self.stopRing()
        }
        return true
    }

    private func playOneShotNotificationSound(recordedAt: Date?) -> Bool {
        guard let sound = loadFirstAvailable(from: resolvedNotificationCandidates()) else {
            EcoSyncLogger.log("Sound", "No readable system notification sound found")
            return false
        }
        activeNotifSound?.stop()
        sound.loops = false
        guard sound.play() else {
            EcoSyncLogger.log("Sound", "Failed to start system notification sound playback")
            return false
        }
        activeNotifSound = sound
        if let recordedAt {
            lastNotifSoundAt = recordedAt
        }
        return true
    }

    private func loadFirstAvailable(from paths: [String]) -> SoundInstanceControlling? {
        for path in paths {
            if let sound = loader.loadSound(atPath: path) {
                return sound
            }
        }
        return nil
    }
}
