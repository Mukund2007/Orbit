import Foundation
import CoreGraphics
import AudioToolbox
import IOKit.ps

protocol SystemDeviceControlling: AnyObject {
    func currentState() -> DeviceStatePayload
    func setVolume(_ value: Double) -> Bool
    func setMuted(_ muted: Bool) -> Bool
    func setBrightness(_ value: Double) -> Bool
}

extension SystemDeviceControlling {
    func applyControl(_ control: DeviceControlPayload) -> (state: DeviceStatePayload, error: String?) {
        var error: String?
        switch control.target {
        case "volume":
            if let v = control.value {
                let clamped = min(max(v, 0.0), 1.0)
                if !setVolume(clamped) {
                    error = "Unable to set Mac volume"
                }
            }
        case "mute":
            if let m = control.boolValue {
                if !setMuted(m) {
                    error = "Unable to change Mac mute state"
                }
            }
        case "brightness":
            if let b = control.value {
                let clamped = min(max(b, 0.0), 1.0)
                if !setBrightness(clamped) {
                    error = "Mac display brightness control unavailable"
                }
            }
        default:
            error = "Unsupported target \(control.target)"
        }
        return (currentState(), error)
    }
}

final class MacSystemDeviceController: SystemDeviceControlling {
    private typealias GetBrightnessFn = @convention(c) (CGDirectDisplayID, UnsafeMutablePointer<Float>) -> Int32
    private typealias SetBrightnessFn = @convention(c) (CGDirectDisplayID, Float) -> Int32

    private let displayServicesHandle: UnsafeMutableRawPointer?
    private let getBrightnessFn: GetBrightnessFn?
    private let setBrightnessFn: SetBrightnessFn?

    init() {
        let handle = dlopen("/System/Library/PrivateFrameworks/DisplayServices.framework/DisplayServices", RTLD_LAZY)
        self.displayServicesHandle = handle
        if let handle {
            if let sym = dlsym(handle, "DisplayServicesGetBrightness") {
                self.getBrightnessFn = unsafeBitCast(sym, to: GetBrightnessFn.self)
            } else {
                self.getBrightnessFn = nil
            }
            if let sym = dlsym(handle, "DisplayServicesSetBrightness") {
                self.setBrightnessFn = unsafeBitCast(sym, to: SetBrightnessFn.self)
            } else {
                self.setBrightnessFn = nil
            }
        } else {
            self.getBrightnessFn = nil
            self.setBrightnessFn = nil
        }
    }

    func currentState() -> DeviceStatePayload {
        let battery = getBatteryInfo()
        return DeviceStatePayload(
            volume: getVolume() ?? 0.5,
            muted: isMuted() ?? false,
            brightness: getBrightness(),
            ringerMode: nil,
            batteryPercent: battery.percent,
            isCharging: battery.isCharging
        )
    }

    func getBatteryInfo() -> (percent: Int?, isCharging: Bool?) {
        guard let snapshot = IOPSCopyPowerSourcesInfo()?.takeRetainedValue(),
              let list = IOPSCopyPowerSourcesList(snapshot)?.takeRetainedValue() as? [CFTypeRef] else {
            return (nil, nil)
        }
        for ps in list {
            guard let desc = IOPSGetPowerSourceDescription(snapshot, ps)?.takeUnretainedValue() as? [String: Any] else {
                continue
            }
            if let current = desc[kIOPSCurrentCapacityKey] as? Int,
               let maxCap = desc[kIOPSMaxCapacityKey] as? Int, maxCap > 0 {
                let pct = min(max(Int((Double(current) / Double(maxCap)) * 100.0), 0), 100)
                let charging = (desc[kIOPSIsChargingKey] as? Bool) ?? false
                return (pct, charging)
            }
        }
        return (nil, nil)
    }

    func getVolume() -> Double? {
        guard let deviceId = defaultOutputDeviceId() else { return nil }
        var volume: Float32 = 0
        var size = UInt32(MemoryLayout<Float32>.size)
        var address = AudioObjectPropertyAddress(
            mSelector: kAudioHardwareServiceDeviceProperty_VirtualMainVolume,
            mScope: kAudioDevicePropertyScopeOutput,
            mElement: kAudioObjectPropertyElementMain
        )
        let status = AudioObjectGetPropertyData(deviceId, &address, 0, nil, &size, &volume)
        guard status == noErr else { return nil }
        return Double(min(max(volume, 0), 1))
    }

    func setVolume(_ value: Double) -> Bool {
        guard let deviceId = defaultOutputDeviceId() else { return false }
        var volume = Float32(min(max(value, 0.0), 1.0))
        let size = UInt32(MemoryLayout<Float32>.size)
        var address = AudioObjectPropertyAddress(
            mSelector: kAudioHardwareServiceDeviceProperty_VirtualMainVolume,
            mScope: kAudioDevicePropertyScopeOutput,
            mElement: kAudioObjectPropertyElementMain
        )
        let status = AudioObjectSetPropertyData(deviceId, &address, 0, nil, size, &volume)
        if status != noErr {
            EcoSyncLogger.log("Device", "CoreAudio setVolume failed status=\(status)")
        }
        return status == noErr
    }

    func isMuted() -> Bool? {
        guard let deviceId = defaultOutputDeviceId() else { return nil }
        var muted: UInt32 = 0
        var size = UInt32(MemoryLayout<UInt32>.size)
        var address = AudioObjectPropertyAddress(
            mSelector: kAudioDevicePropertyMute,
            mScope: kAudioDevicePropertyScopeOutput,
            mElement: kAudioObjectPropertyElementMain
        )
        let status = AudioObjectGetPropertyData(deviceId, &address, 0, nil, &size, &muted)
        guard status == noErr else { return nil }
        return muted != 0
    }

    func setMuted(_ muted: Bool) -> Bool {
        guard let deviceId = defaultOutputDeviceId() else { return false }
        var val: UInt32 = muted ? 1 : 0
        let size = UInt32(MemoryLayout<UInt32>.size)
        var address = AudioObjectPropertyAddress(
            mSelector: kAudioDevicePropertyMute,
            mScope: kAudioDevicePropertyScopeOutput,
            mElement: kAudioObjectPropertyElementMain
        )
        let status = AudioObjectSetPropertyData(deviceId, &address, 0, nil, size, &val)
        if status != noErr {
            EcoSyncLogger.log("Device", "CoreAudio setMuted failed status=\(status)")
        }
        return status == noErr
    }

    func getBrightness() -> Double? {
        guard let fn = getBrightnessFn else { return nil }
        var brightness: Float = 0
        let rc = fn(CGMainDisplayID(), &brightness)
        guard rc == 0 else { return nil }
        return Double(min(max(brightness, 0), 1))
    }

    func setBrightness(_ value: Double) -> Bool {
        guard let fn = setBrightnessFn else { return false }
        let clamped = Float(min(max(value, 0.0), 1.0))
        let rc = fn(CGMainDisplayID(), clamped)
        if rc != 0 {
            EcoSyncLogger.log("Device", "DisplayServicesSetBrightness failed rc=\(rc)")
        }
        return rc == 0
    }

    private func defaultOutputDeviceId() -> AudioObjectID? {
        var deviceId = AudioObjectID(0)
        var size = UInt32(MemoryLayout<AudioObjectID>.size)
        var address = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDefaultOutputDevice,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        let status = AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &address, 0, nil, &size, &deviceId)
        guard status == noErr, deviceId != kAudioObjectUnknown else { return nil }
        return deviceId
    }
}
