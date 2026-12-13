import Foundation
import AppKit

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
final class NSSystemSoundLoader: SystemSoundLoading {
    func loadSound(atPath path: String) -> SoundInstanceControlling? {
        guard FileManager.default.isReadableFile(atPath: path),
              let sound = NSSound(contentsOfFile: path, byReference: true) else {
            return nil
        }
        return NSSoundAdapter(sound: sound)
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
    func toggleTestRing(timeoutSeconds: TimeInterval = 5.0) -> Bool {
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

    private func startLoopingRing(isTest: Bool, timeoutSeconds: TimeInterval) -> Bool {
        ringTimeoutTask?.cancel()
        activeRingSound?.stop()
        activeRingSound = nil

        guard let sound = loadFirstAvailable(from: ringCandidates) else {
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
        guard let sound = loadFirstAvailable(from: notificationCandidates) else {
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
