package com.flipcover.flip_cover_hub

import android.os.ParcelFileDescriptor
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

class ShellService : IShellService.Stub() {
    override fun destroy() {
        exitProcess(0)
    }

    override fun exec(command: String): String {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            val out = BufferedReader(InputStreamReader(process.inputStream)).readText()
            val err = BufferedReader(InputStreamReader(process.errorStream)).readText()
            val code = process.waitFor()
            if (code == 0) {
                "OK:$out"
            } else {
                "ERR($code):$err$out"
            }
        } catch (e: Exception) {
            "ERR:${e.message}"
        }
    }

    override fun installApk(pfd: ParcelFileDescriptor, size: Long): String {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("pm", "install", "-r", "-S", size.toString()))
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                process.outputStream.use { out ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            }
            val out = BufferedReader(InputStreamReader(process.inputStream)).readText()
            val err = BufferedReader(InputStreamReader(process.errorStream)).readText()
            val code = process.waitFor()
            if (code == 0 || out.contains("Success", true)) {
                "OK_SILENT:$out"
            } else {
                "ERR($code):$err$out"
            }
        } catch (e: Exception) {
            "ERR:${e.message}"
        }
    }
}
