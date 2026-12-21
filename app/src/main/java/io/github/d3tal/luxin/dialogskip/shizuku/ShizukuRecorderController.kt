package io.github.d3tal.luxin.dialogskip.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import io.github.d3tal.luxin.dialogskip.BuildConfig
import io.github.d3tal.luxin.dialogskip.diagnostics.DiagnosticLogStore
import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetricsHelper
import io.github.d3tal.luxin.dialogskip.macro.MacroStep
import io.github.d3tal.luxin.dialogskip.macro.RecordedTouchParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages Shizuku binder availability, permission grants, UserService binding, and live
 * real-time multi-touch recording via `getevent`.
 */
object ShizukuRecorderController {

    private const val TAG = "SHIZUKU"
    private const val REQ_CODE = 4207

    enum class ShizukuStatus {
        UNAVAILABLE,
        NO_PERMISSION,
        READY,
        CONNECTING,
        RECORDING,
    }

    data class LiveRecordingInfo(
        val active: Boolean = false,
        val startedAtElapsedMs: Long = 0L,
        val completedGestures: Int = 0,
        val devicePath: String? = null,
    )

    private val listenersRegistered = AtomicBoolean(false)
    private val _status = MutableStateFlow(ShizukuStatus.UNAVAILABLE)
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()

    private val _liveInfo = MutableStateFlow(LiveRecordingInfo())
    val liveInfo: StateFlow<LiveRecordingInfo> = _liveInfo.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var remoteService: ITouchRecorderService? = null

    @Volatile
    private var assembler: RecordedTouchParser.LiveTouchAssembler? = null

    @Volatile
    private var pendingStartCallback: ((ok: Boolean, message: String?) -> Unit)? = null

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, TouchRecorderUserService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix("shizuku_recorder")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshStatus()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        remoteService = null
        assembler = null
        _liveInfo.value = LiveRecordingInfo()
        _status.value = ShizukuStatus.UNAVAILABLE
        DiagnosticLogStore.warn(TAG, "Shizuku binder disconnected")
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_CODE) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            DiagnosticLogStore.log(TAG, "Shizuku permission result: granted=$granted")
            refreshStatus()
        }
    }

    private val touchCallback = object : ITouchEventCallback.Stub() {
        override fun onDeviceInfo(devicePath: String?, minX: Int, maxX: Int, minY: Int, maxY: Int) {
            val ctx = appContext ?: return
            DiagnosticLogStore.log(TAG, "Recording touch device=$devicePath range=($minX..$maxX, $minY..$maxY)")
            assembler = RecordedTouchParser.LiveTouchAssembler(
                minX = minX,
                maxX = maxX,
                minY = minY,
                maxY = maxY,
                rotationProvider = { ScreenMetricsHelper.getScreenMetrics(ctx).rotation },
            )
            _liveInfo.value = LiveRecordingInfo(
                active = true,
                startedAtElapsedMs = SystemClock.elapsedRealtime(),
                completedGestures = 0,
                devicePath = devicePath,
            )
            _status.value = ShizukuStatus.RECORDING
            val cb = pendingStartCallback
            pendingStartCallback = null
            cb?.invoke(true, null)
        }

        override fun onEventLine(line: String?) {
            if (line.isNullOrBlank()) return
            val asm = assembler ?: return
            asm.feedLine(line)
            val cnt = asm.completedCount
            val cur = _liveInfo.value
            if (cur.active && cur.completedGestures != cnt) {
                _liveInfo.value = cur.copy(completedGestures = cnt)
            }
        }

        override fun onError(message: String?) {
            val err = message ?: "Ошибка чтения касаний"
            DiagnosticLogStore.error(TAG, "Recorder error: $err")
            _liveInfo.value = LiveRecordingInfo()
            refreshStatus()
            val cb = pendingStartCallback
            pendingStartCallback = null
            cb?.invoke(false, err)
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = ITouchRecorderService.Stub.asInterface(service)
            remoteService = stub
            val info = runCatching { stub?.pingInfo() }.getOrNull()
            DiagnosticLogStore.log(TAG, "Shizuku UserService connected ($info)")
            val cb = pendingStartCallback
            if (cb != null && stub != null) {
                runCatching {
                    stub.startRecording(touchCallback)
                }.onFailure { t ->
                    DiagnosticLogStore.error(TAG, "startRecording failed: ${t.message}")
                    pendingStartCallback = null
                    refreshStatus()
                    cb(false, t.message ?: "Ошибка запуска записи")
                }
            } else {
                refreshStatus()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            DiagnosticLogStore.warn(TAG, "Shizuku UserService disconnected")
            remoteService = null
            if (_status.value == ShizukuStatus.RECORDING || _status.value == ShizukuStatus.CONNECTING) {
                _liveInfo.value = LiveRecordingInfo()
                refreshStatus()
            }
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        if (listenersRegistered.compareAndSet(false, true)) {
            runCatching {
                Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
                Shizuku.addRequestPermissionResultListener(permissionResultListener)
            }.onFailure {
                DiagnosticLogStore.warn(TAG, "Shizuku init failed: ${it.message}")
            }
        }
        refreshStatus()
    }

    fun refreshStatus(): ShizukuStatus {
        val next = runCatching {
            when {
                !Shizuku.pingBinder() -> ShizukuStatus.UNAVAILABLE
                Shizuku.isPreV11() -> ShizukuStatus.UNAVAILABLE
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuStatus.NO_PERMISSION
                _liveInfo.value.active -> ShizukuStatus.RECORDING
                else -> ShizukuStatus.READY
            }
        }.getOrDefault(ShizukuStatus.UNAVAILABLE)
        _status.value = next
        return next
    }

    fun requestPermission(): Boolean {
        return runCatching {
            if (!Shizuku.pingBinder() || Shizuku.isPreV11()) return@runCatching false
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                refreshStatus()
                return@runCatching true
            }
            Shizuku.requestPermission(REQ_CODE)
            true
        }.getOrDefault(false)
    }

    fun startRecording(context: Context, onResult: (ok: Boolean, error: String?) -> Unit) {
        init(context)
        val cur = refreshStatus()
        if (cur == ShizukuStatus.UNAVAILABLE) {
            onResult(false, "Shizuku не запущен — запустите Shizuku и повторите")
            return
        }
        if (cur == ShizukuStatus.NO_PERMISSION) {
            requestPermission()
            onResult(false, "Разрешите доступ Luxin Tap в окне Shizuku и повторите")
            return
        }

        pendingStartCallback = onResult
        _status.value = ShizukuStatus.CONNECTING

        val existing = remoteService
        if (existing != null) {
            runCatching {
                existing.startRecording(touchCallback)
            }.onFailure { t ->
                remoteService = null
                DiagnosticLogStore.warn(TAG, "Existing UserService stale (${t.message}), rebinding...")
                bindAndStart(onResult)
            }
        } else {
            bindAndStart(onResult)
        }
    }

    private fun bindAndStart(onResult: (ok: Boolean, error: String?) -> Unit) {
        runCatching {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        }.onFailure { t ->
            DiagnosticLogStore.error(TAG, "bindUserService failed: ${t.message}")
            pendingStartCallback = null
            refreshStatus()
            onResult(false, "Не удалось подключиться к Shizuku: ${t.message}")
        }
    }

    fun stopRecordingAndCompile(labelPrefix: String = "Запись"): List<MacroStep> {
        pendingStartCallback = null
        runCatching { remoteService?.stopRecording() }
        val steps = assembler?.finishAndCompile(ignoreTopControlZone = true, labelPrefix = labelPrefix).orEmpty()
        assembler = null
        _liveInfo.value = LiveRecordingInfo()
        refreshStatus()
        DiagnosticLogStore.log(TAG, "Recording stopped -> compiled ${steps.size} step(s)")
        return steps
    }

    fun cancelRecording() {
        pendingStartCallback = null
        runCatching { remoteService?.stopRecording() }
        assembler = null
        _liveInfo.value = LiveRecordingInfo()
        refreshStatus()
    }

    fun unbindIfConnected() {
        cancelRecording()
        if (remoteService != null) {
            runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
            remoteService = null
        }
    }
}
