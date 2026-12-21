package io.github.d3tal.luxin.dialogskip.shizuku

import android.os.Process
import io.github.d3tal.luxin.dialogskip.macro.RecordedTouchParser
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Privileged Shizuku UserService (runs in shell UID 2000 or root UID 0 via `app_process`).
 * Discovers the hardware touchscreen node via `getevent -lp` and streams live `getevent -lt`
 * multi-touch lines back to the main app over oneway Binder IPC.
 */
class TouchRecorderUserService : ITouchRecorderService.Stub() {

    private val recording = AtomicBoolean(false)

    @Volatile
    private var geteventProcess: java.lang.Process? = null

    @Volatile
    private var readerThread: Thread? = null

    override fun pingInfo(): String = "uid=${Process.myUid()} pid=${Process.myPid()}"

    override fun startRecording(callback: ITouchEventCallback?) {
        if (callback == null) return
        stopRecording()
        recording.set(true)

        val t = Thread({
            try {
                val probeProc = Runtime.getRuntime().exec(arrayOf("getevent", "-lp"))
                val probeText = probeProc.inputStream.bufferedReader().use { it.readText() }
                probeProc.waitFor()

                val device = RecordedTouchParser.pickBestTouchDevice(probeText)
                if (device == null) {
                    callback.onError("Не найден тачскрин в getevent -lp")
                    recording.set(false)
                    return@Thread
                }

                callback.onDeviceInfo(device.path, device.minX, device.maxX, device.minY, device.maxY)

                val proc = Runtime.getRuntime().exec(arrayOf("getevent", "-lt", device.path))
                geteventProcess = proc
                val reader = BufferedReader(InputStreamReader(proc.inputStream))
                while (recording.get()) {
                    val line = reader.readLine() ?: break
                    // Filter server-side so only relevant multi-touch & frame sync events cross Binder
                    if (line.contains("ABS_MT_") || line.contains("SYN_REPORT") || line.contains("0035") || line.contains("0036") || line.contains("0039") || line.contains("002f")) {
                        try {
                            callback.onEventLine(line)
                        } catch (_: Throwable) {
                            break
                        }
                    }
                }
            } catch (t: Throwable) {
                if (recording.get()) {
                    runCatching { callback.onError(t.message ?: t.javaClass.simpleName) }
                }
            } finally {
                stopInternal()
            }
        }, "ShizukuTouchReader").apply { isDaemon = true }

        readerThread = t
        t.start()
    }

    override fun stopRecording() {
        stopInternal()
    }

    override fun destroy() {
        stopInternal()
        kotlin.system.exitProcess(0)
    }

    private fun stopInternal() {
        recording.set(false)
        val p = geteventProcess
        geteventProcess = null
        if (p != null) {
            runCatching { p.destroy() }
            runCatching { p.destroyForcibly() }
        }
        readerThread = null
    }
}
