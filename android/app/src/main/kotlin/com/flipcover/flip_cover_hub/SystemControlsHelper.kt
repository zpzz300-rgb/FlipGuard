package com.flipcover.flip_cover_hub

import android.app.Activity
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Size
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SystemControlsHelper(private val context: Context) {

    @Volatile
    private var shellService: IShellService? = null
    @Volatile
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

    /**
     * Binding the Shizuku shell is asynchronous, so the first call after app start used to
     * find no shell and fall back to the manual installer. Waits up to [timeoutMs].
     * Call from a background thread only (the bind callback arrives on the main thread).
     */
    fun awaitShell(timeoutMs: Long): IShellService? {
        if (!tryBindShizuku()) return null
        val deadline = System.currentTimeMillis() + timeoutMs
        while (shellService == null && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(150L)
            } catch (_: InterruptedException) {
                return null
            }
        }
        return shellService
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
        val maxRing = audioManager.getStreamMaxVolume(AudioManager.STREAM_RING).coerceAtLeast(1)
        val curRing = audioManager.getStreamVolume(AudioManager.STREAM_RING)
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val callState = try {
            @Suppress("DEPRECATION")
            when (tm.callState) {
                TelephonyManager.CALL_STATE_RINGING -> "RINGING"
                TelephonyManager.CALL_STATE_OFFHOOK -> "OFFHOOK"
                else -> "IDLE"
            }
        } catch (_: Exception) {
            "IDLE"
        }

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
        val battVoltMv = battIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val powerSave = pm.isPowerSaveMode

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
            "ringVolume" to (curRing.toDouble() / maxRing.toDouble()),
            "callState" to callState,
            "speakerOn" to audioManager.isSpeakerphoneOn,
            "torchEnabled" to torchEnabled,
            "batteryLevel" to batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            "isCharging" to batteryManager.isCharging,
            "batteryTempC" to battTempC,
            "batteryVoltageMv" to battVoltMv,
            "powerSaveMode" to powerSave,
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

    fun setBrightness(value: Double, activity: Activity? = null): String {
        val clampedFloat = value.coerceIn(0.05, 1.0).toFloat()
        activity?.runOnUiThread {
            try {
                val lp = activity.window.attributes
                lp.screenBrightness = clampedFloat
                activity.window.attributes = lp
            } catch (_: Exception) {
            }
        }
        if (Settings.System.canWrite(context)) {
            val clamped = (clampedFloat * 255).toInt()
            try {
                Settings.System.putInt(
                    context.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
                Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, clamped)
            } catch (_: Exception) {
            }
            return "OK"
        }
        return "OK_WINDOW_ONLY"
    }

    fun openWriteSettingsScreen() {
        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun setMediaVolume(value: Double): String {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val target = (value.coerceIn(0.0, 1.0) * maxVol).toInt()
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
        return "OK"
    }

    fun setRingVolume(value: Double): String {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_RING)
        val target = (value.coerceIn(0.0, 1.0) * maxVol).toInt()
        audioManager.setStreamVolume(AudioManager.STREAM_RING, target, AudioManager.FLAG_SHOW_UI)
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

    /**
     * [kind]: "video" = videos only (the recordings), "app" = photos/videos FlipGuard made
     * (FLIP_* names, Pictures/FlipGuard), "all" = everything on the phone.
     */
    fun getRecentMedia(limit: Int = 20, kind: String = "all"): List<Map<String, Any?>> {
        val result = mutableListOf<Map<String, Any?>>()
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.WIDTH,
            MediaStore.Files.FileColumns.HEIGHT,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.Files.FileColumns.DURATION,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.MediaColumns.DATE_TAKEN
        )
        val typeCol = MediaStore.Files.FileColumns.MEDIA_TYPE
        val img = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString()
        val vid = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
        val (selection, selectionArgs) = when (kind) {
            "video" -> "$typeCol=?" to arrayOf(vid)
            "faces" -> "$typeCol=? AND (${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?)" to
                arrayOf(img, "FACE_%", "${FaceCollector.RELATIVE_DIR}/%")
            "app" -> "($typeCol=? OR $typeCol=?) AND (${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? OR " +
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?)" to arrayOf(img, vid, "FLIP%", "Pictures/FlipGuard%")
            else -> "$typeCol=? OR $typeCol=?" to arrayOf(img, vid)
        }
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
                val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_ADDED)
                val takenCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)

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
                            "durationMs" to cursor.getLong(durCol),
                            // When it was recorded (start time), for the gallery labels.
                            "dateMs" to ((if (takenCol >= 0) cursor.getLong(takenCol) else 0L)
                                .takeIf { it > 0L } ?: (cursor.getLong(addedCol) * 1000L))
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

    fun getMediaThumbnail(uriString: String): ByteArray? {
        return try {
            val uri = Uri.parse(uriString)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val bmp = context.contentResolver.loadThumbnail(uri, Size(240, 240), null)
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 75, out)
                bmp.recycle()
                out.toByteArray()
            } else null
        } catch (_: Exception) {
            null
        }
    }

    fun readMediaBytes(uriString: String): ByteArray? {
        return try {
            context.contentResolver.openInputStream(Uri.parse(uriString))?.use { it.readBytes() }
        } catch (_: Exception) {
            null
        }
    }

    fun openHotspotSettings(): String {
        if (tryBindShizuku() && shellService != null) {
            execShell("am start -n com.android.settings/.TetherSettings")
        }
        val candidates = listOf(
            ComponentName("com.android.settings", "com.samsung.android.settings.wifi.mobileap.WifiApSettings"),
            ComponentName("com.android.settings", "com.android.settings.TetherSettings")
        )
        for (cn in candidates) {
            try {
                val i = Intent().apply {
                    component = cn
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(i)
                return "OPENED"
            } catch (_: Exception) {
            }
        }
        openSystemSettings(Settings.ACTION_WIRELESS_SETTINGS)
        return "OPENED"
    }

    fun setHotspotViaShizuku(enable: Boolean): String {
        if (tryBindShizuku() && shellService != null) {
            val res = execShell(if (enable) "cmd connectivity start-tethering wifi" else "cmd connectivity stop-tethering wifi")
            if (res.startsWith("OK:")) return "OK_SHIZUKU"
        }
        return openHotspotSettings()
    }

    fun getSimStatus(): Map<String, Any?> {
        val sims = mutableListOf<Map<String, Any?>>()
        var defaultDataSubId = -1
        var defaultVoiceSubId = -1
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                defaultDataSubId = SubscriptionManager.getDefaultDataSubscriptionId()
                defaultVoiceSubId = SubscriptionManager.getDefaultVoiceSubscriptionId()
            }
            val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
            val list = sm.activeSubscriptionInfoList ?: emptyList()
            for (info in list) {
                sims.add(
                    mapOf(
                        "subId" to info.subscriptionId,
                        "slot" to info.simSlotIndex,
                        "carrier" to (info.carrierName?.toString() ?: "SIM ${info.simSlotIndex + 1}"),
                        "number" to (info.number ?: "")
                    )
                )
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
        return mapOf(
            "sims" to sims,
            "defaultDataSubId" to defaultDataSubId,
            "defaultVoiceSubId" to defaultVoiceSubId
        )
    }

    fun switchSimData(subId: Int): String {
        if (tryBindShizuku() && shellService != null) {
            val res = execShell("settings put global multi_sim_data_call $subId; cmd phone set-default-data-sub-id $subId")
            if (res.startsWith("OK:")) return "OK_SHIZUKU"
        }
        return openSimManager()
    }

    fun switchSimVoice(subId: Int): String {
        if (tryBindShizuku() && shellService != null) {
            val res = execShell("settings put global multi_sim_voice_call $subId")
            if (res.startsWith("OK:")) return "OK_SHIZUKU"
        }
        return openSimManager()
    }

    fun openSimManager(): String {
        val candidates = listOf(
            ComponentName("com.samsung.android.app.telephonyui", "com.samsung.android.app.telephonyui.netsettings.ui.simcardmanager.SimCardMgrActivity"),
            ComponentName("com.android.settings", "com.samsung.android.settings.simcardmanager.SimCardMgrActivity"),
            ComponentName("com.android.settings", "com.android.settings.Settings\$SimCardsActivity")
        )
        for (cn in candidates) {
            try {
                val i = Intent().apply {
                    component = cn
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(i)
                return "OPENED"
            } catch (_: Exception) {
            }
        }
        openSystemSettings(Settings.ACTION_NETWORK_OPERATOR_SETTINGS)
        return "OPENED"
    }

    fun dialNumber(number: String, slotIndex: Int? = null): Boolean {
        val clean = number.trim()
        if (clean.isEmpty()) return false
        return try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            val hasCallPerm = ContextCompat.checkSelfPermission(context, android.Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
            if (hasCallPerm) {
                val uri = Uri.fromParts("tel", clean, null)
                val extras = Bundle()
                if (slotIndex != null) {
                    try {
                        val accounts = tm.callCapablePhoneAccounts
                        if (slotIndex in accounts.indices) {
                            extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, accounts[slotIndex])
                        }
                    } catch (_: SecurityException) {
                    }
                }
                tm.placeCall(uri, extras)
                return true
            }
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(clean)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun acceptIncomingCall(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
                @Suppress("DEPRECATION")
                tm.acceptRingingCall()
                true
            } else false
        } catch (_: Exception) {
            false
        }
    }

    fun endActiveCall(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
                @Suppress("DEPRECATION")
                tm.endCall()
                true
            } else false
        } catch (_: Exception) {
            false
        }
    }

    fun setSpeakerphone(enable: Boolean): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.isSpeakerphoneOn = enable
            am.isSpeakerphoneOn
        } catch (_: Exception) {
            false
        }
    }

    fun getContacts(query: String = "", limit: Int = 35): List<Map<String, String>> {
        val list = mutableListOf<Map<String, String>>()
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return list
        }
        try {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            val sel = if (query.isNotBlank()) "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?" else null
            val args = if (query.isNotBlank()) arrayOf("%$query%", "%$query%") else null
            val sort = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            val seen = HashSet<String>()
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                sel,
                args,
                sort
            )?.use { c ->
                val nameCol = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (c.moveToNext() && list.size < limit) {
                    val name = c.getString(nameCol) ?: ""
                    val num = c.getString(numCol) ?: ""
                    if (num.isNotEmpty() && seen.add("$name:$num")) {
                        list.add(mapOf("name" to name, "number" to num))
                    }
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun getRecentCalls(limit: Int = 20): List<Map<String, Any>> {
        val list = mutableListOf<Map<String, Any>>()
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            return list
        }
        try {
            val projection = arrayOf(
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.NUMBER,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE
            )
            val sort = "${CallLog.Calls.DATE} DESC"
            context.contentResolver.query(CallLog.Calls.CONTENT_URI, projection, null, null, sort)?.use { c ->
                val nameCol = c.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
                val numCol = c.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
                val typeCol = c.getColumnIndexOrThrow(CallLog.Calls.TYPE)
                while (c.moveToNext() && list.size < limit) {
                    list.add(
                        mapOf(
                            "name" to (c.getString(nameCol) ?: ""),
                            "number" to (c.getString(numCol) ?: ""),
                            "type" to c.getInt(typeCol)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun openUrl(url: String): Boolean {
        return try {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(i)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun setPowerSaveMode(enable: Boolean): String {
        if (tryBindShizuku() && shellService != null) {
            val v = if (enable) 1 else 0
            val res = execShell("settings put global low_power $v")
            if (res.startsWith("OK:")) return "OK_SHIZUKU"
        }
        openSystemSettings(Settings.ACTION_BATTERY_SAVER_SETTINGS)
        return "OPENED_SETTINGS"
    }

    fun getLaunchableApps(): List<Map<String, String>> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, 0)
        val seen = HashSet<String>()
        val list = mutableListOf<Map<String, String>>()
        for (ri in resolved) {
            val pkg = ri.activityInfo.packageName
            if (pkg == context.packageName || !seen.add(pkg)) continue
            val isSys = (ri.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val label = ri.loadLabel(pm).toString()
            if (!isSys || pkg.contains("whatsapp") || pkg.contains("camera") || pkg.contains("dialer") || pkg.contains("messaging") || pkg.contains("chrome") || pkg.contains("settings") || pkg.contains("gallery")) {
                list.add(mapOf("label" to label, "package" to pkg))
            }
        }
        list.sortBy { it["label"] }
        return list
    }

    fun cleanupTempFiles(): Double {
        var freedBytes = 0L
        try {
            // FlipGuard_update.apk is kept on purpose: it may be an update downloaded in the
            // background and waiting to be installed. UpdateManager removes it after updating.
            val files = listOf(
                File(context.cacheDir, "FlipGuard_update.part"),
                File(context.cacheDir, "clip_tmp.mp4")
            )
            for (f in files) {
                if (f.exists()) {
                    freedBytes += f.length()
                    f.delete()
                }
            }
        } catch (_: Exception) {
        }
        return freedBytes / (1024.0 * 1024.0)
    }

    fun clearAllAppCache(): Double {
        var freedBytes = 0L
        fun delDir(dir: File?) {
            if (dir == null || !dir.exists()) return
            dir.listFiles()?.forEach { f ->
                if (f.isDirectory) {
                    delDir(f)
                } else {
                    freedBytes += f.length()
                    f.delete()
                }
            }
        }
        try {
            delDir(context.cacheDir)
            delDir(context.externalCacheDir)
        } catch (_: Exception) {
        }
        return freedBytes / (1024.0 * 1024.0)
    }

    /**
     * Downloads the latest GitHub release (SHA-256 verified, reused if already downloaded
     * in the background) and installs it: silently through Shizuku when available,
     * otherwise with the system installer. Must run on a background thread.
     */
    fun downloadAndInstallApk(onProgress: (Int) -> Unit): String {
        return try {
            UpdateManager.checkNow(context)
            val outFile = UpdateManager.downloadLatest(context, onProgress)
                ?: return "ERR:فشل التحميل أو فشل التحقق من سلامة الملف"

            // Silent install would kill any running recording, so only do it when idle.
            if (!UpdateManager.isBusyRecording() && UpdateManager.trySilentInstall(this, outFile)) {
                return "OK_SILENT"
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivity(permIntent)
                return "NEED_INSTALL_PERMISSION"
            }

            val apkUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(installIntent)
            "INSTALLING"
        } catch (e: Exception) {
            "ERR:${e.message}"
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

    fun saveVideoSnapshot(uriString: String, positionMs: Long): String {
        return try {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(context, Uri.parse(uriString))
            val bmp = retriever.getFrameAtTime(positionMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(positionMs * 1000L)
            retriever.release()
            if (bmp == null) return "ERR:No frame"
            val name = "FLIP_SNAP_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/Camera")
                }
            }
            val outUri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
                ?: return "ERR:Insert failed"
            context.contentResolver.openOutputStream(outUri)?.use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            bmp.recycle()
            "OK:$name.jpg"
        } catch (e: Exception) {
            "ERR:${e.message}"
        }
    }

    fun clipVideoSegment(uriString: String, startMs: Long, endMs: Long): String {
        if (endMs <= startMs + 300) return "ERR:Short clip"
        val tempFile = File(context.cacheDir, "clip_tmp.mp4")
        try {
            val pfd = context.contentResolver.openFileDescriptor(Uri.parse(uriString), "r")
                ?: return "ERR:Open failed"
            val extractor = MediaExtractor()
            extractor.setDataSource(pfd.fileDescriptor)
            val muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val indexMap = HashMap<Int, Int>()
            var bufferSize = 1024 * 1024
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    indexMap[i] = muxer.addTrack(format)
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        bufferSize = maxOf(bufferSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                }
            }
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, Uri.parse(uriString))
                val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                muxer.setOrientationHint(rot)
            } catch (_: Exception) {
            } finally {
                retriever.release()
            }

            muxer.start()
            val buf = ByteBuffer.allocate(bufferSize)
            val info = MediaCodec.BufferInfo()
            extractor.seekTo(startMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            // Start exactly at the key frame we seeked to. The old code dropped samples more
            // than 0.5s before the requested start, which could drop that key frame and make
            // the first seconds of the clip green/corrupted.
            val baseUs = extractor.sampleTime.coerceAtLeast(0L)
            val endUs = endMs * 1000L
            while (true) {
                val trackIdx = extractor.sampleTrackIndex
                if (trackIdx < 0) break
                val sampleTime = extractor.sampleTime
                if (sampleTime > endUs) break
                if (sampleTime >= baseUs) {
                    val sampleSize = extractor.readSampleData(buf, 0)
                    if (sampleSize < 0) break
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = sampleTime - baseUs
                    @Suppress("DEPRECATION")
                    info.flags = extractor.sampleFlags
                    indexMap[trackIdx]?.let { muxIdx ->
                        muxer.writeSampleData(muxIdx, buf, info)
                    }
                }
                extractor.advance()
            }
            muxer.stop()
            muxer.release()
            extractor.release()
            pfd.close()

            val name = "FLIP_CLIP_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "DCIM/Camera")
                }
            }
            val outUri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
                ?: return "ERR:Save failed"
            context.contentResolver.openOutputStream(outUri)?.use { out ->
                tempFile.inputStream().use { inp -> inp.copyTo(out) }
            }
            tempFile.delete()
            return "OK:$name.mp4"
        } catch (e: Exception) {
            tempFile.delete()
            return "ERR:${e.message}"
        }
    }

    fun getRunningApps(): List<Map<String, String>> {
        val pm = context.packageManager
        val list = mutableListOf<Map<String, String>>()
        val seen = HashSet<String>()

        // 1. If Shizuku is active, get real active processes via ps
        if (tryBindShizuku() && shellService != null) {
            val out = execShell("ps -A -o NAME")
            if (out.startsWith("OK:")) {
                val lines = out.removePrefix("OK:").lines()
                for (line in lines) {
                    val pkg = line.trim().substringBefore(":")
                    if (pkg.contains(".") && pkg != context.packageName && seen.add(pkg)) {
                        try {
                            val appInfo = pm.getApplicationInfo(pkg, 0)
                            val isCoreSys = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                                !pkg.contains("whatsapp") && !pkg.contains("chrome") && !pkg.contains("youtube") &&
                                !pkg.contains("facebook") && !pkg.contains("instagram") && !pkg.contains("tiktok") &&
                                !pkg.contains("camera") && !pkg.contains("gallery") && !pkg.contains("dialer")
                            if (!isCoreSys) {
                                list.add(
                                    mapOf(
                                        "label" to pm.getApplicationLabel(appInfo).toString(),
                                        "package" to pkg,
                                        "mode" to "shizuku"
                                    )
                                )
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }

        // 2. Supplement with launchable user apps so user can force-stop anything
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        for (ri in pm.queryIntentActivities(intent, 0)) {
            val pkg = ri.activityInfo.packageName
            if (pkg == context.packageName || !seen.add(pkg)) continue
            val isSys = (ri.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (!isSys || pkg.contains("whatsapp") || pkg.contains("chrome") || pkg.contains("camera")) {
                list.add(
                    mapOf(
                        "label" to ri.loadLabel(pm).toString(),
                        "package" to pkg,
                        "mode" to if (tryBindShizuku()) "shizuku" else "standard"
                    )
                )
            }
        }
        return list.sortedBy { it["label"] }
    }

    fun forceStopApp(packageName: String): String {
        if (packageName.isBlank() || packageName == context.packageName) return "INVALID"
        // The name is passed to a privileged shell: only allow real package-name characters.
        if (!Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$").matches(packageName)) return "INVALID"
        if (tryBindShizuku() && shellService != null) {
            val res = execShell("am force-stop $packageName")
            if (res.startsWith("OK:")) return "OK_FORCE_STOPPED"
        }
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.killBackgroundProcesses(packageName)
            "KILLED_BG"
        } catch (_: Exception) {
            "OPENED_INFO"
        }
    }

    /** Renders [text] as a QR code PNG (used for the "share the app" screen). */
    fun generateQrPng(text: String, size: Int = 512): ByteArray? {
        return try {
            val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
                text,
                com.google.zxing.BarcodeFormat.QR_CODE,
                size,
                size,
                mapOf(com.google.zxing.EncodeHintType.MARGIN to 2)
            )
            val pixels = IntArray(size * size)
            for (y in 0 until size) {
                for (x in 0 until size) {
                    pixels[y * size + x] = if (matrix[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
                }
            }
            val bmp = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    /** Opens the Android share sheet with the download link. */
    fun shareText(text: String): Boolean {
        return try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            context.startActivity(Intent.createChooser(send, "مشاركة FlipGuard").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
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
