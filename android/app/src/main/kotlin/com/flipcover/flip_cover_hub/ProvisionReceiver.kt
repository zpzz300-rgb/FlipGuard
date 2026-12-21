package com.flipcover.flip_cover_hub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * ADB/system-only provisioning receiver (requires WRITE_SECURE_SETTINGS permission, which only
 * system/ADB shell holds). Lets ShabhControl configure Telegram bot, Gemini key, camera label,
 * and DVR defaults automatically over USB on any newly connected phone.
 */
class ProvisionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        try {
            val cfg = mutableMapOf<String, Any?>()
            intent?.getStringExtra("tgToken")?.trim()?.takeIf { it.isNotEmpty() }?.let { cfg["tgToken"] = it }
            intent?.getStringExtra("tgChatId")?.trim()?.takeIf { it.isNotEmpty() }?.let { cfg["tgChatId"] = it }
            val b64Label = intent?.getStringExtra("camLabelB64")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                try { String(android.util.Base64.decode(it, android.util.Base64.DEFAULT), Charsets.UTF_8).trim() } catch (_: Throwable) { null }
            }
            val label = b64Label ?: intent?.getStringExtra("camLabel")?.trim()?.takeIf { it.isNotEmpty() }
            label?.let {
                cfg["camLabel"] = it
                CloudLink.prefs(context).edit().putString("place", it).remove("live_sent").apply()
                CloudLink.beatSoon()
            }
            intent?.getStringExtra("quality")?.trim()?.takeIf { it in listOf("SD", "HD", "FHD") }?.let { cfg["quality"] = it }
            if (intent?.hasExtra("faceShots") == true) cfg["faceShots"] = intent.getBooleanExtra("faceShots", true)
            else cfg["faceShots"] = true
            if (intent?.hasExtra("keepAdb") == true) cfg["keepAdb"] = intent.getBooleanExtra("keepAdb", true)
            else cfg["keepAdb"] = true
            cfg["liveEnabled"] = intent?.getBooleanExtra("liveEnabled", true) ?: true
            cfg["thermalGuard"] = true
            cfg["lowBatteryStop"] = true

            if (cfg.isNotEmpty()) {
                CctvPrefs.saveConfig(context, cfg)
                CctvPrefs.rescheduleAllAlarms(context)
            }
            intent?.getStringExtra("geminiKey")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                GeminiClient.setKey(context, it)
            }
            intent?.getStringExtra("pairCode")?.trim()?.takeIf { it.isNotEmpty() }?.let { code ->
                Thread({
                    try {
                        val res = CloudLink.pairNode(context.applicationContext, code)
                        Log.i("FlipGuard", "USB provision pairNode: $res")
                        CloudLink.beatSoon()
                    } catch (e: Throwable) {
                        Log.w("FlipGuard", "USB provision pairNode err: ${e.message}")
                    }
                }, "FlipGuard-Pair").start()
            }
            if (intent?.getBooleanExtra("onboardingDone", true) != false) {
                context.getSharedPreferences("flip_ui", Context.MODE_PRIVATE).edit().putBoolean("onboarded", true).apply()
            }
            AdbWifi.keepAlive(context)
            LanRemoteServer.ensureStarted(context)
            if (intent?.getBooleanExtra("startCctv", false) == true) {
                CctvPrefs.scheduleDeferredStart(context, 1500L)
            }
            Log.i("FlipGuard", "USB provision applied: keys=${cfg.keys}")
        } catch (e: Throwable) {
            Log.w("FlipGuard", "USB provision error: ${e.message}")
        }
    }
}
