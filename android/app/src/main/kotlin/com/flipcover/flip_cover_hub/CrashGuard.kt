package com.flipcover.flip_cover_hub

/**
 * ML Kit's face finder logs usage on a thread of its own and that thread can die with a
 * NullPointerException (seen on the Flip). It is not our code, so it must not take the
 * whole watch down: swallow only that one case, pass everything else on.
 */
object CrashGuard {
    private var installed = false

    @Synchronized
    fun install() {
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            val fromMlKit = e is NullPointerException &&
                e.stackTrace.any { it.className.contains("mlkit_vision_face_bundled") }
            if (fromMlKit) {
                android.util.Log.w("CrashGuard", "ignored ML Kit logging crash on ${t.name}")
            } else {
                previous?.uncaughtException(t, e)
            }
        }
    }
}
