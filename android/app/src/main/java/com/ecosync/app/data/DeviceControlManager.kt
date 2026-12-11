package com.ecosync.app.data

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import com.ecosync.app.protocol.DeviceControlPayload
import com.ecosync.app.protocol.DeviceStatePayload
import kotlin.math.roundToInt

object DeviceControlMapper {
    fun volumeIndexToNormalized(index: Int, maxIndex: Int): Double {
        if (maxIndex <= 0) return 0.0
        return (index.toDouble() / maxIndex.toDouble()).coerceIn(0.0, 1.0)
    }

    fun normalizedToVolumeIndex(normalized: Double, maxIndex: Int): Int {
        if (maxIndex <= 0) return 0
        return (normalized.coerceIn(0.0, 1.0) * maxIndex).roundToInt().coerceIn(0, maxIndex)
    }

    fun ringerModeToString(mode: Int): String = when (mode) {
        AudioManager.RINGER_MODE_SILENT -> "silent"
        AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
        else -> "normal"
    }

    fun stringToRingerMode(raw: String?): Int? = when (raw?.lowercase()) {
        "normal" -> AudioManager.RINGER_MODE_NORMAL
        "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
        "silent" -> AudioManager.RINGER_MODE_SILENT
        else -> null
    }
}

class DeviceControlManager(private val appContext: Context) {
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun currentState(): DeviceStatePayload {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val muted = audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
        val (batteryPercent, isCharging) = readBatteryInfo()
        return DeviceStatePayload(
            volume = DeviceControlMapper.volumeIndexToNormalized(curVol, maxVol),
            muted = muted,
            brightness = null,
            ringerMode = DeviceControlMapper.ringerModeToString(audioManager.ringerMode),
            batteryPercent = batteryPercent,
            isCharging = isCharging,
        )
    }

    private fun readBatteryInfo(): Pair<Int?, Boolean?> {
        val sticky = try {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) {
            null
        } ?: return null to null
        val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val pct = if (level >= 0 && scale > 0) {
            ((level * 100f) / scale.toFloat()).roundToInt().coerceIn(0, 100)
        } else {
            null
        }
        val status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return pct to charging
    }

    fun applyControl(control: DeviceControlPayload): Pair<DeviceStatePayload, String?> {
        var error: String? = null
        when (control.target) {
            "volume" -> {
                val targetVal = control.value
                if (targetVal != null) {
                    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val idx = DeviceControlMapper.normalizedToVolumeIndex(targetVal, maxVol)
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0)
                }
            }

            "mute" -> {
                val mute = control.boolValue
                if (mute != null) {
                    audioManager.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                        0,
                    )
                }
            }

            "ringer_mode" -> {
                val mode = DeviceControlMapper.stringToRingerMode(control.stringValue)
                if (mode != null) {
                    try {
                        audioManager.ringerMode = mode
                    } catch (_: SecurityException) {
                        error = "Allow Do Not Disturb access on phone for Silent mode"
                    }
                } else {
                    error = "Unsupported ringer mode"
                }
            }

            else -> {
                error = "Unsupported target ${control.target}"
            }
        }
        return currentState() to error
    }
}
