package com.voxen.app.service

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.voxen.app.MainActivity
import com.voxen.app.R
import com.voxen.app.VoxenApp
import com.voxen.app.engine.DictationPipeline
import com.voxen.app.service.overlay.FloatingBallController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Voxen 全局悬浮语音助手前台服务：
 * - 空闲态仅声明 FOREGROUND_SERVICE_TYPE_SPECIAL_USE（不触发系统绿色麦克风占用圆点，极低耗电）。
 * - 录音瞬间动态提升至 SPECIAL_USE | MICROPHONE，录音结束立刻降级。
 * - 订阅 InputAccessibilityService.focusState，输入框聚焦即刻浮现悬浮球、离开即刻隐藏（录音/处理中保持常驻不打断）。
 * - 适配小米 14 / HyperOS 3 多任务划卡保活（onTaskRemoved 精确闹钟自恢复）。
 */
class FloatingAssistantService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var haptics: Haptics
    private lateinit var pipeline: DictationPipeline
    private var ballController: FloatingBallController? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        if (!enterForeground(includeMicrophone = false)) {
            stopSelf()
            return
        }

        _isRunning.value = true
        QuickToggleTileService.requestRefresh(this)

        val container = (application as VoxenApp).container
        haptics = Haptics(this)
        val insertionEngine = TextInsertionEngine(this)

        pipeline = DictationPipeline(
            context = this,
            settingsRepository = container.settingsRepository,
            historyRepository = container.historyRepository,
            audioStore = container.audioStore,
            localSenseVoiceEngine = container.localSenseVoiceEngine,
            insertionEngine = insertionEngine,
            onPromoteMicForeground = { enterForeground(includeMicrophone = true) },
            onDemoteMicForeground = { enterForeground(includeMicrophone = false) },
            onHapticEvent = { kind ->
                if (!container.settingsRepository.settings.value.hapticFeedback) return@DictationPipeline
                when (kind) {
                    DictationPipeline.HapticKind.START -> haptics.recordStart()
                    DictationPipeline.HapticKind.STOP -> haptics.recordStop()
                    DictationPipeline.HapticKind.SUCCESS -> haptics.success()
                    DictationPipeline.HapticKind.ERROR -> haptics.error()
                    DictationPipeline.HapticKind.TICK -> haptics.tick()
                }
            },
        )
        activePipeline = pipeline

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先授予 Voxen「显示在其他应用上层」权限", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }

        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val controller = FloatingBallController(
            context = this,
            windowManager = wm,
            scope = scope,
            pipelineState = pipeline.uiState,
            modes = container.settingsRepository.settings
                .map { it.modes }
                .stateIn(scope, SharingStarted.Eagerly, container.settingsRepository.settings.value.modes),
            lastSuccessText = container.historyRepository.lastSuccessText,
            keepScreenOnWhileRecording = container.settingsRepository.settings
                .map { it.keepScreenOnWhileRecording }
                .stateIn(scope, SharingStarted.Eagerly, true),
            onTapOrb = { pipeline.onOrbTap() },
            onCancelRecording = { pipeline.cancelRecording() },
            onSelectMode = { mode ->
                if (container.settingsRepository.settings.value.hapticFeedback) haptics.tick()
                scope.launch {
                    container.settingsRepository.selectMode(mode.id)
                }
                Toast.makeText(this, "已切换：${mode.name}", Toast.LENGTH_SHORT).show()
            },
            onCopyText = { text -> pipeline.copySpecificText(text) },
            onCopyLast = { pipeline.copyLastTranscript() },
            onRetryRecord = { id -> pipeline.retryRecord(id) },
            onDismissBanner = { pipeline.dismissBanner() },
        )
        controller.create()
        ballController = controller

        // 实时联动无障碍输入状态与用户显隐偏好（对衍生流去重，避免 30fps 录音音量帧高频触发悬浮窗重绘）
        scope.launch {
            combine(
                InputAccessibilityService.focusState,
                pipeline.uiState.map { it.isBusy || it.banner != null }.distinctUntilChanged(),
                container.settingsRepository.settings.map { it.showOnlyWhenInputFocused }.distinctUntilChanged(),
            ) { focus, pinnedByActivity, onlyOnInput ->
                Triple(focus, pinnedByActivity, onlyOnInput)
            }.collect { (focus, pinnedByActivity, onlyOnInput) ->
                val shouldDisplay = when {
                    pinnedByActivity -> true
                    !onlyOnInput -> !focus.sensitiveField
                    !focus.serviceConnected -> true // 无障碍未连时退回常显，避免用户找不到悬浮球
                    else -> focus.shouldShowOrb
                }
                if (shouldDisplay) {
                    controller.show(focus.keyboardTopPx)
                } else {
                    controller.hide()
                }
            }
        }

        scope.launch {
            container.settingsRepository.setAssistantEnabled(true)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                val container = (application as VoxenApp).container
                scope.launch { container.settingsRepository.setAssistantEnabled(false) }
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RETRY_RECORD -> {
                val recordId = intent.getLongExtra(EXTRA_RECORD_ID, -1L)
                if (recordId > 0L && ::pipeline.isInitialized) {
                    pipeline.retryRecord(recordId)
                }
            }
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ballController?.onConfigurationChanged()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 小米 HyperOS 划掉多任务卡片时会连带清理前台服务；若用户仍开启助手则通过精确闹钟延迟拉起
        val wanted = (application as? VoxenApp)?.container?.settingsRepository?.settings?.value?.assistantEnabled == true
        if (!wanted) return

        val restartIntent = Intent(applicationContext, FloatingAssistantService::class.java)
        val pi = PendingIntent.getService(
            applicationContext,
            RESTART_REQ_CODE,
            restartIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val triggerAt = System.currentTimeMillis() + 1_200L
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        runCatching {
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        }
    }

    override fun onDestroy() {
        _isRunning.value = false
        if (activePipeline === (if (::pipeline.isInitialized) pipeline else null)) {
            activePipeline = null
        }
        QuickToggleTileService.requestRefresh(this)
        if (::pipeline.isInitialized) pipeline.shutdown()
        ballController?.destroy()
        ballController = null
        scope.cancel()
        super.onDestroy()
    }

    private fun enterForeground(includeMicrophone: Boolean): Boolean {
        val notification = buildNotification(recording = includeMicrophone)
        return runCatching {
            val type = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                    if (includeMicrophone) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    } else {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    }
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && includeMicrophone ->
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                else -> 0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            true
        }.getOrDefault(false)
    }

    private fun buildNotification(recording: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPi = PendingIntent.getActivity(this, 0, openIntent, piFlags)

        val stopIntent = Intent(this, FloatingAssistantService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags)

        val title = if (recording) "Voxen 正在聆听…" else "Voxen 语音助手运行中"
        val subtitle = when {
            recording -> "点击悬浮球即可结束录音并填入文本"
            !InputAccessibilityService.isConnected() -> "无障碍服务未连接，点击前往开启自动浮现"
            else -> "点击任意输入框时悬浮球将自动浮现"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openPi)
            .addAction(0, "暂停助手", stopPi)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Voxen 悬浮助手状态",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "用于保持全局语音悬浮球在后台稳定运行"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "voxen_assistant_channel"
        private const val NOTIFICATION_ID = 1001
        private const val RESTART_REQ_CODE = 1002

        const val ACTION_STOP = "com.voxen.app.ACTION_STOP"
        const val ACTION_RETRY_RECORD = "com.voxen.app.ACTION_RETRY_RECORD"
        const val EXTRA_RECORD_ID = "extra_record_id"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        @Volatile
        var activePipeline: DictationPipeline? = null
            private set

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, FloatingAssistantService::class.java)
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, FloatingAssistantService::class.java).apply {
                action = ACTION_STOP
            }
            context.applicationContext.startService(intent)
        }

        fun retryRecord(context: Context, recordId: Long) {
            val intent = Intent(context.applicationContext, FloatingAssistantService::class.java).apply {
                action = ACTION_RETRY_RECORD
                putExtra(EXTRA_RECORD_ID, recordId)
            }
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun restoreIfWanted(context: Context) {
            val app = context.applicationContext as? VoxenApp ?: return
            val wanted = app.container.settingsRepository.settings.value.assistantEnabled
            if (!wanted || _isRunning.value) return
            if (!Settings.canDrawOverlays(app)) return
            val micOk = ContextCompat.checkSelfPermission(
                app,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            if (!micOk) return
            runCatching { start(app) }
        }
    }
}
