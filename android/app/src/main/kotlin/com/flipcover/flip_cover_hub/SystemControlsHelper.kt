package com.flipcover.flip_cover_hub

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import rikka.shizuku.Shizuku

class SystemControlsHelper(private val context: Context) {

    private var shellService: IShellService? = null
    private var isBound = false
    private var torchEnabled = false

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, ShellService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("shizuku_shell")
        .debuggable(false)
        .version(1)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service != null && service.pingBinder()) {
                shellService = IShellService.Stub.asInterface(service)
                isBound = true
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            isBound = false
        }
    }

    fun tryBindShizuku(): Boolean {
        return try {
            if (!Shizuku.pingBinder()) return false
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                if (!isBound) {
                    Shizuku.bindUserService(userServiceArgs, serviceConnection)
                }
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun requestShizukuPermission(requestCode: Int = 1001): String {
        return try {
            if (!Shizuku.pingBinder()) {
                "SHIZUKU_NOT_RUNNING"
            } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                tryBindShizuku()
                "GRANTED"
            } else if (Shizuku.shouldShowRequestPermissionRationale()) {
                "DENIED_PERMANENTLY"
            } else {
                Shizuku.requestPermission(requestCode)
                "REQUESTED"
            }
        } catch (e: Throwable) {
            "ERROR:${e.message}"
        }
    }

    fun execShell(cmd: String): String {
        val svc = shellService
        if (svc != null && isBound) {
            return try {
                svc.exec(cmd)
            } catch (e: Throwable) {
                "ERR:${e.message}"
            }
        }
        return "NO_SHIZUKU"
    }

    fun getStatus(): Map<String, Any?> {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

        val ringerMode = when (audioManager.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "silent"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            else -> "normal"
        }

        val dndActive = notificationManager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        val dndAccess = notificationManager.isNotificationPolicyAccessGranted
        val writeSettingsAccess = Settings.System.canWrite(context)

        val currentBrightness = try {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (_: Exception) {
            128
        }

        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

        val shizukuRunning = try { Shizuku.pingBinder() } catch (_: Throwable) { false }
        val shizukuGranted = if (shizukuRunning) {
            try { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED } catch (_: Throwable) { false }
        } else false

        if (shizukuGranted && !isBound) {
            tryBindShizuku()
        }

        val btEnabled = try {
            bluetoothManager.adapter?.isEnabled ?: false
        } catch (_: SecurityException) {
            false
        }

        val mobileDataEnabled = try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) tm.isDataEnabled else false
        } catch (_: Throwable) {
            false
        }

        val battIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val battTempC = (battIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0

        return mapOf(
            "wifiEnabled" to wifiManager.isWifiEnabled,
            "bluetoothEnabled" to btEnabled,
            "mobileDataEnabled" to mobileDataEnabled,
            "ringerMode" to ringerMode,
            "dndActive" to dndActive,
            "dndAccess" to dndAccess,
            "writeSettingsAccess" to writeSettingsAccess,
            "brightness" to (currentBrightness / 255.0),
            "mediaVolume" to (curVol.toDouble() / maxVol.toDouble()),
            "torchEnabled" to torchEnabled,
            "batteryLevel" to batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            "isCharging" to batteryManager.isCharging,
            "batteryTempC" to battTempC,
            "shizukuRunning" to shizukuRunning,
            "shizukuGranted" to shizukuGranted,
            "shizukuBound" to isBound
        )
    }

    fun setWifiEnabled(enable: Boolean): String {
        if (tryBindShizuku() && shellService != null) {
            val res = execShell(if (enable) "svc wifi enable" else "svc wifi disable")
            if (res.startsWith("OK:")) return "OK_SHIZUKU"
        }
        // Fallback for Android 10+: open quick Wi-Fi panel
        return try {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_WIFI)
            } else {
                Intent(Settings.ACTION_WIFI_SETTINGS)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            "OPENED_PANEL"
        } catch (e: Exception) {
            "ERR:${e.message}"
        }
    }

    fun setBluetoothEnabled(enable: Boolean): String {
        if (tryBindShizuku() && shellService != null) {
            val res = execShell(if (enable) "svc bluetooth enable" else "svc bluetooth disable")
            if (res.startsWith("OK:")) return "OK_SHIZUKU"
        }
        return try {
            val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "OPENED_SETTINGS"
        } catch (e: Exception) {
            "ERR:${e.message}"
        }
    }

    fun setMobileDataEnabled(enable: Boolean): String {
        if (tryBindShizuku() && shellService != null) {
            val res = execShell(if (enable) "svc data enable" else "svc data disable")
            if (res.startsWith("OK:")) return "OK_SHIZUKU"
        }
        return try {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            } else {
                Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            "OPENED_PANEL"
        } catch (e: Exception) {
            "ERR:${e.message}"
        }
    }

    fun setRingerMode(mode: String): String {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val target = when (mode) {
            "silent" -> AudioManager.RINGER_MODE_SILENT
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        if (target == AudioManager.RINGER_MODE_SILENT && !nm.isNotificationPolicyAccessGranted) {
            openDndSettings()
            return "NEED_DND_PERMISSION"
        }
        return try {
            audioManager.ringerMode = target
            "OK"
        } catch (e: SecurityException) {
            openDndSettings()
            "NEED_DND_PERMISSION"
        }
    }

    fun setDndEnabled(enable: Boolean): String {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            openDndSettings()
            return "NEED_DND_PERMISSION"
        }
        nm.setInterruptionFilter(
            if (enable) NotificationManager.INTERRUPTION_FILTER_PRIORITY
            else NotificationManager.INTERRUPTION_FILTER_ALL
        )
        return "OK"
    }

    fun openDndSettings() {
        val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun setBrightness(value: Double): String {
        if (!Settings.System.canWrite(context)) {
            val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return "NEED_WRITE_SETTINGS"
        }
        val clamped = (value.coerceIn(0.05, 1.0) * 255).toInt()
        Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        )
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, clamped)
        return "OK"
    }

    fun setMediaVolume(value: Double): String {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val target = (value.coerceIn(0.0, 1.0) * maxVol).toInt()
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        return "OK"
    }

    fun setTorchEnabled(enable: Boolean): String {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val backCameraId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK &&
                    (chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true)
            } ?: return "NO_FLASH"
            cm.setTorchMode(backCameraId, enable)
            torchEnabled = enable
            "OK"
        } catch (e: Exception) {
            "ERR:${e.message}"
        }
    }

    fun launchApp(packageName: String): Boolean {
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun openSystemSettings(action: String): Boolean {
        return try {
            val intent = Intent(action).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getRecentMedia(limit: Int = 20): List<Map<String, Any?>> {
        val result = mutableListOf<Map<String, Any?>>()
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.WIDTH,
            MediaStore.Files.FileColumns.HEIGHT,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.Files.FileColumns.DURATION,
            MediaStore.Files.FileColumns.DATA
        )
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE}=? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE}=?"
        val selectionArgs = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
        )
        val sortOrder = "${MediaStore.Files.FileColumns.DATE_ADDED} DESC"
        val queryUri = MediaStore.Files.getContentUri("external")

        try {
            context.contentResolver.query(queryUri, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val typeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val wCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.WIDTH)
                val hCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.HEIGHT)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DURATION)
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATA)

                var count = 0
                while (cursor.moveToNext() && count < limit) {
                    val id = cursor.getLong(idCol)
                    val mediaType = cursor.getInt(typeCol)
                    val isVideo = mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val contentUri = if (isVideo) {
                        ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    } else {
                        ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    }
                    result.add(
                        mapOf(
                            "uri" to contentUri.toString(),
                            "path" to cursor.getString(dataCol),
                            "name" to cursor.getString(nameCol),
                            "isVideo" to isVideo,
                            "width" to cursor.getInt(wCol),
                            "height" to cursor.getInt(hCol),
                            "durationMs" to cursor.getLong(durCol)
                        )
                    )
                    count++
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun openMediaUri(uriString: String, isVideo: Boolean): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(uriString), if (isVideo) "video/*" else "image/*")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun deleteMediaUri(uriString: String): Boolean {
        return try {
            context.contentResolver.delete(Uri.parse(uriString), null, null) > 0
        } catch (_: Exception) {
            false
        }
    }

    fun scheduleExactRecording(
        delaySeconds: Long,
        durationMin: Int,
        surveillance: Boolean,
        lowBitrate: Boolean
    ): Boolean {
        return try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, ScheduleAlarmReceiver::class.java).apply {
                putExtra("durationMin", durationMin)
                putExtra("surveillance", surveillance)
                putExtra("lowBitrate", lowBitrate)
            }
            val pi = PendingIntent.getBroadcast(
                context,
                9911,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val triggerAt = System.currentTimeMillis() + (delaySeconds.coerceAtLeast(5) * 1000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun cancelScheduledRecording() {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, ScheduleAlarmReceiver::class.java)
            val pi = PendingIntent.getBroadcast(
                context,
                9911,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.cancel(pi)
        } catch (_: Exception) {
        }
    }

    fun getAutomationPermissions(): Map<String, Boolean> {
        val overlay = Settings.canDrawOverlays(context)
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryIgnored = pm.isIgnoringBatteryOptimizations(context.packageName)
        val exactAlarm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()
        } else true
        val camera = ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val mic = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true

        return mapOf(
            "camera" to camera,
            "mic" to mic,
            "notifications" to notifications,
            "overlay" to overlay,
            "batteryIgnored" to batteryIgnored,
            "exactAlarm" to exactAlarm
        )
    }

    fun requestOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        context.startActivity(intent)
    }

    fun requestIgnoreBatteryOptimizations() {
        try {
            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}")
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(intent)
        } catch (_: Exception) {
            openSystemSettings(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        }
    }

    fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
        openAppDetailsSettings()
    }

    fun openAppDetailsSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun openAutoStartSettings() {
        val candidates = listOf(
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            ComponentName("com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
        )
        for (cn in candidates) {
            try {
                val i = Intent().apply {
                    component = cn
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(i)
                return
            } catch (_: Exception) {
            }
        }
        openAppDetailsSettings()
    }

    fun getStorageStats(): Map<String, Any> {
        val st = LoopStorageManager.getStats(context)
        return mapOf(
            "totalGb" to st.totalGb,
            "freeGb" to st.freeGb,
            "survGb" to st.survGb,
            "survCount" to st.survCount
        )
    }

    fun enforceSurveillanceQuota(maxSurvGb: Double, minFreeGb: Double): Int {
        return LoopStorageManager.enforceQuota(context, maxSurvGb, minFreeGb)
    }

    fun destroy() {
        try {
            if (isBound) {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
                isBound = false
            }
        } catch (_: Throwable) {
        }
    }
}
