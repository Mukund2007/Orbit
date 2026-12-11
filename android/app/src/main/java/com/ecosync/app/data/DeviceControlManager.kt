package com.ecosync.app.data

import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.util.Base64
import com.ecosync.app.protocol.AppsListPayload
import com.ecosync.app.protocol.BinaryChunkCodec
import com.ecosync.app.protocol.DeviceControlPayload
import com.ecosync.app.protocol.DeviceStatePayload
import com.ecosync.app.protocol.PhoneAppInfoPayload
import com.ecosync.app.protocol.WallpaperSyncPayload
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.min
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

    fun readWallpaperSyncPayload(): WallpaperSyncPayload? {
        // 1. Try system WallpaperManager (lockscreen first, then home screen) when permitted
        val canReadSystemWallpaper = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
        if (canReadSystemWallpaper) {
            try {
                val wm = WallpaperManager.getInstance(appContext)
                for (flag in listOf(WallpaperManager.FLAG_LOCK, WallpaperManager.FLAG_SYSTEM)) {
                    wm.getWallpaperFile(flag)?.use { pfd ->
                        val bmp = decodeSampledBitmapFromFd(pfd.fileDescriptor)
                        if (bmp != null) {
                            return encodeBitmapToWallpaperPayload(bmp)
                        }
                    }
                }
                val drawable = wm.drawable
                if (drawable != null && drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
                    val w = min(drawable.intrinsicWidth, 360)
                    val h = (drawable.intrinsicHeight * (w.toFloat() / drawable.intrinsicWidth)).roundToInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    drawable.setBounds(0, 0, w, h)
                    drawable.draw(canvas)
                    return encodeBitmapToWallpaperPayload(bmp)
                }
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
        }

        // 2. Fallback to user-picked wallpaper stored locally in filesDir
        val customFile = File(appContext.filesDir, "custom_wallpaper.jpg")
        if (customFile.exists()) {
            val bytes = customFile.readBytes()
            if (bytes.isNotEmpty() && bytes.size <= 42_000) {
                return WallpaperSyncPayload(
                    imageBase64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
                    sha256 = BinaryChunkCodec.sha256Hex(bytes),
                )
            }
        }
        return null
    }

    fun saveAndEncodeCustomWallpaper(uri: Uri): WallpaperSyncPayload? {
        val raw = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
        val sample = computeInSampleSize(opts.outWidth, opts.outHeight, 360, 720)
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, decodeOpts) ?: return null
        val payload = encodeBitmapToWallpaperPayload(bmp) ?: return null
        val compressed = Base64.decode(payload.imageBase64, Base64.NO_WRAP)
        File(appContext.filesDir, "custom_wallpaper.jpg").writeBytes(compressed)
        return payload
    }

    private fun decodeSampledBitmapFromFd(fd: java.io.FileDescriptor): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFileDescriptor(fd, null, opts)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(opts.outWidth, opts.outHeight, 360, 720)
        }
        return BitmapFactory.decodeFileDescriptor(fd, null, decodeOpts)
    }

    private fun computeInSampleSize(width: Int, height: Int, reqW: Int, reqH: Int): Int {
        var inSampleSize = 1
        if (height > reqH || width > reqW) {
            val halfH = height / 2
            val halfW = width / 2
            while (halfH / inSampleSize >= reqH && halfW / inSampleSize >= reqW) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    private fun encodeBitmapToWallpaperPayload(bitmap: Bitmap): WallpaperSyncPayload? {
        val maxW = 360f
        val maxH = 720f
        val scale = min(maxW / bitmap.width.toFloat(), maxH / bitmap.height.toFloat()).coerceAtMost(1f)
        val targetW = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = if (targetW != bitmap.width || targetH != bitmap.height) {
            Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        } else {
            bitmap
        }

        for (quality in listOf(80, 65, 50, 35)) {
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            val bytes = out.toByteArray()
            if (bytes.size <= 40_000) {
                return WallpaperSyncPayload(
                    imageBase64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
                    sha256 = BinaryChunkCodec.sha256Hex(bytes),
                )
            }
        }
        return null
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

    fun readInstalledLauncherAppBatches(batchSize: Int = 10): List<AppsListPayload> {
        val pm = appContext.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }
        val seen = HashSet<String>()
        val items = mutableListOf<PhoneAppInfoPayload>()
        for (ri in activities) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (!seen.add(pkg)) continue
            val label = ri.loadLabel(pm)?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: pkg
            val iconB64 = try {
                encodeIconToBase64(ri.loadIcon(pm))
            } catch (_: Exception) {
                ""
            }
            items.add(PhoneAppInfoPayload(packageName = pkg, appName = label, iconBase64 = iconB64))
        }
        items.sortBy { it.appName.lowercase() }
        if (items.isEmpty()) return emptyList()
        return items.chunked(batchSize.coerceAtLeast(1)).mapIndexed { idx, chunk ->
            AppsListPayload(replace = idx == 0, apps = chunk)
        }
    }

    private fun encodeIconToBase64(drawable: Drawable): String {
        val size = 48
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
