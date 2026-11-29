package com.flipcover.flip_cover_hub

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
}
