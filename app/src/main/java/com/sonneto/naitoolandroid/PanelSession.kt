package com.sonneto.naitoolandroid

import android.app.Application
import kotlinx.coroutines.*
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

internal class PanelLink(
    val input: InputStream,
    val output: OutputStream,
    val alive: () -> Boolean,
    val disconnect: () -> Unit
) : Closeable {
    override fun close() {
        // EOF also restores the display if the UI or process disappears.
        runCatching { output.close() }
        runCatching { disconnect() }
        runCatching { input.close() }
    }

    companion object {
        fun root(app: Application): PanelLink {
            val script = app.resources.openRawResource(R.raw.panel_session)
                .bufferedReader().use { it.readText() }.replace("\r", "")
            return start(script)
        }

        fun shade(app: Application): PanelLink {
            val apk = app.applicationInfo.sourceDir
            require(apk.startsWith("/") && !apk.contains('\''))
            return start("export CLASSPATH='$apk'; exec /system/bin/app_process /system/bin " +
                "com.sonneto.naitoolandroid.ShadeGuard")
        }

        private fun start(script: String): PanelLink {
            val process = ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
            return PanelLink(process.inputStream, process.outputStream, { process.isAlive }) {
                // Never kill a guard that could still be restoring the panel.
                process.waitFor(8, TimeUnit.SECONDS)
            }
        }
    }
}

internal enum class PanelResult(val message: String) {
    DONE(""),
    DENIED("未取得 Root 权限，请在授权管理器中检查本应用"),
    UNSUPPORTED("系统缺少主屏供电控制命令，无法伪息屏"),
    INTERRUPTED("伪息屏已中断，按电源键锁屏后再唤醒可恢复显示"),
    FAILED("无法关闭主屏，已退出伪息屏")
}

// One fixed command, then a bounded heartbeat. No prompt, token or user input reaches su.
internal class PanelSession(private val link: PanelLink) {
    private suspend fun exchange(command: String?, timeout: Long): String? = withContext(Dispatchers.IO) {
        if (command != null) {
            link.output.write((command + "\n").toByteArray())
            link.output.flush()
        }
        val line = StringBuilder()
        withTimeoutOrNull(timeout) {
            var reply: String? = null
            while (reply == null) {
                ensureActive()
                if (link.input.available() == 0) {
                    if (!link.alive()) break
                    delay(50)
                    continue
                }
                val c = link.input.read()
                if (c == -1) break
                if (c == 10) {
                    val token = line.toString().trim()
                    if (token in replies) reply = token
                    line.clear()
                } else if (line.length < 128) line.append(c.toChar())
            }
            reply
        }
    }

    suspend fun run(
        preview: Boolean,
        active: () -> Boolean,
        focused: () -> Boolean,
        dark: () -> Unit
    ): PanelResult {
        var sentOff = false
        try {
            when (exchange(null, 30000)) {
                "unsupported" -> return PanelResult.UNSUPPORTED
                "ready" -> Unit
                else -> return PanelResult.DENIED
            }
            // The root authorisation prompt can temporarily own window focus.
            withTimeoutOrNull(3500) { while (active() && !focused()) delay(100) }
            if (!active() || !focused()) return PanelResult.DONE
            sentOff = true
            when (exchange("off", 4500)) {
                "dark" -> dark()
                "failed" -> return PanelResult.FAILED
                else -> return PanelResult.INTERRUPTED
            }
            val start = System.nanoTime()
            var nextPulse = start + PULSE
            while (active() && focused()) {
                val now = System.nanoTime()
                if (preview && now - start >= 5_000_000_000L) break
                if (now >= nextPulse) {
                    if (exchange("hold", 2000) != "held") return PanelResult.INTERRUPTED
                    nextPulse = now + PULSE
                }
                delay(150)
            }
            return if (exchange("restore", 7000) == "restored") PanelResult.DONE
                else PanelResult.INTERRUPTED
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return if (sentOff) PanelResult.INTERRUPTED else PanelResult.DENIED
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { link.close() }
        }
    }

    private companion object {
        const val PULSE = 1_500_000_000L
        val replies = setOf("unsupported", "ready", "dark", "held", "restored", "failed")
    }
}
