package com.example.nexushawk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.AlarmManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

class NexusHawkService : Service() {
    private var explicitStop = false
    private lateinit var cameraCore: CameraCore
    private lateinit var eventStore: EventStore
    private lateinit var maskStore: MotionMaskStore
    private lateinit var webServer: NexusWebServer
    private lateinit var webRtcManager: WebRtcManager
    private lateinit var storageGc: StorageGc
    private lateinit var videoConfigManager: VideoConfigManager
    private lateinit var motionSettingsStore: MotionSettingsStore
    private var dashboardPort = DEFAULT_DASHBOARD_PORT
    @Volatile private var storageGcStats = StorageGcResult(0, 0, 0, 0)
    private var lastStorageGcMs = 0L
    private lateinit var wakeLock: PowerManager.WakeLock
    private val coldRestartScheduled = AtomicBoolean(false)
    private val shutdownStarted = AtomicBoolean(false)
    private val statusHandler = Handler()
    private val statusLogger = object : Runnable {
        override fun run() {
            if (cameraCore.recoverIfStalled(15_000)) {
                Log.w(TAG, "Pipeline watchdog detected stalled frames")
                eventStore.logSystemEvent("pipeline_stall", cameraCore.stats())
                scheduleColdRestart()
            }
            val stats = cameraCore.stats()
            val now = SystemClock.elapsedRealtime()
            if (now - lastStorageGcMs >= STORAGE_GC_INTERVAL_MS) {
                storageGcStats = storageGc.run(cameraCore.currentRecordingPath())
                if (storageGcStats.deletedFiles > 0) eventStore.logSystemEvent("storage_gc", storageGcStats.toString())
                lastStorageGcMs = now
            }
            Log.i(TAG, "Pipeline stats: $stats")
            sendBroadcast(Intent(ACTION_PIPELINE_STATS).setPackage(packageName).putExtra(EXTRA_PIPELINE_STATS, stats))
            statusHandler.postDelayed(this, 10_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NexusHawk:Monitoring").apply {
                setReferenceCounted(false)
                acquire()
            }
        setRunning(true)
        preferences().edit().putBoolean(KEY_MONITORING_ENABLED, true).apply()
        eventStore = EventStore(this)
        cameraCore = CameraCore(this)
        cameraCore.setSystemEventSink(eventStore::logSystemEvent)
        videoConfigManager = VideoConfigManager(this)
        motionSettingsStore = MotionSettingsStore(this)
        storageGc = StorageGc(this, eventStore)
        maskStore = MotionMaskStore(this)
        val initialConfig = videoConfigManager.load()
        cameraCore.setMotionMasks(maskStore.load(initialConfig.facing))
        cameraCore.setMotionSettings(motionSettingsStore.load())
        webRtcManager = WebRtcManager(this)
        cameraCore.setFrameSink(webRtcManager::wantsFrames, webRtcManager::onFrame)
        dashboardPort = preferences().getInt(KEY_DASHBOARD_PORT, DEFAULT_DASHBOARD_PORT).coerceIn(1, 65_535)
        webServer = createWebServer(dashboardPort)
        webServer.start()
        startSelectedCamera()
        statusHandler.postDelayed(statusLogger, 10_000)
        Log.i(TAG, "Foreground service started")
        eventStore.logSystemEvent("service_started", "bootOrRestart=true")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Log.i(TAG, "Foreground service stop requested")
            explicitStop = true
            preferences().edit().putBoolean(KEY_MONITORING_ENABLED, false).apply()
            setRunning(false)
            beginShutdown { stopSelf(startId) }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SELECT_CAMERA) {
            val facing = intent.getIntExtra(EXTRA_CAMERA_FACING, CameraCharacteristics.LENS_FACING_BACK)
            preferences().edit().putInt(KEY_CAMERA_FACING, facing).apply()
            if (checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                cameraCore.setMotionMasks(maskStore.load(facing))
                cameraCore.start(facing)
            }
        }
        if (intent?.action == ACTION_APPLY_VIDEO_CONFIG) {
            val config = VideoConfig(
                intent.getIntExtra(EXTRA_CAMERA_FACING, CameraCharacteristics.LENS_FACING_BACK),
                intent.getIntExtra(EXTRA_VIDEO_WIDTH, 640), intent.getIntExtra(EXTRA_VIDEO_HEIGHT, 480),
                intent.getIntExtra(EXTRA_VIDEO_FPS, 15), intent.getStringExtra(EXTRA_VIDEO_ENCODER) ?: "OMX.qcom.video.encoder.avc"
            )
            Thread({
                runCatching { applyVideoConfig(config) }
                    .onSuccess { publishVideoConfigStatus(getString(R.string.video_config_applied)) }
                    .onFailure { Log.e(TAG, "Native video configuration apply failed", it); publishVideoConfigStatus(getString(R.string.video_config_failed)) }
            }, "NexusHawkConfig").start()
        }
        if (intent?.action == ACTION_APPLY_DASHBOARD_PORT) {
            val requestedPort = intent.getIntExtra(EXTRA_DASHBOARD_PORT, dashboardPort)
            if (requestedPort in 1..65_535 && requestedPort != dashboardPort) {
                webServer.stop()
                dashboardPort = requestedPort
                preferences().edit().putInt(KEY_DASHBOARD_PORT, dashboardPort).apply()
                webServer = createWebServer(dashboardPort)
                webServer.start()
                eventStore.logSystemEvent("dashboard_port_applied", dashboardPort.toString())
            }
        }
        return START_STICKY
    }

    private fun createWebServer(port: Int) = NexusWebServer(this, eventStore, maskStore,
        { cameraCore.config().facing }, { "${cameraCore.stats()} ${webRtcManager.stats()} $storageGcStats" },
        cameraCore::setMotionMasks, webRtcManager::answer, { videoConfigManager.json(cameraCore.config()) },
        ::applyVideoConfig, { motionSettingsStore.json() }, ::applyMotionSettings, port)

    override fun onDestroy() {
        statusHandler.removeCallbacks(statusLogger)
        setRunning(false)
        stopForeground(true)
        beginShutdown()
        Log.i(TAG, "Foreground service stopped")
        super.onDestroy()
    }

    private fun beginShutdown(after: (() -> Unit)? = null) {
        if (!shutdownStarted.compareAndSet(false, true)) {
            after?.invoke()
            return
        }
        Thread({
            statusHandler.removeCallbacks(statusLogger)
            if (::webServer.isInitialized) webServer.stop()
            if (::cameraCore.isInitialized) {
                cameraCore.setFrameSink(null, null)
                cameraCore.release()
            }
            if (::webRtcManager.isInitialized) webRtcManager.close()
            if (::eventStore.isInitialized) eventStore.close()
            if (::wakeLock.isInitialized && wakeLock.isHeld) wakeLock.release()
            after?.invoke()
        }, "NexusHawkShutdown").start()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!explicitStop && preferences().getBoolean(KEY_MONITORING_ENABLED, false)) {
            scheduleServiceRestart(this, 2_000)
            Log.w(TAG, "Task removed; monitoring restart scheduled")
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val openPendingIntent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopPendingIntent = PendingIntent.getService(this, 1, Intent(this, NexusHawkService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        return builder.setSmallIcon(R.drawable.ic_stat_videocam)
            .setContentTitle(getString(R.string.app_name)).setContentText(getString(R.string.notification_running))
            .setContentIntent(openPendingIntent).setOngoing(true).setCategory(Notification.CATEGORY_SERVICE)
            .addAction(android.R.drawable.ic_media_pause, getString(R.string.stop_service), stopPendingIntent).build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.service_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                    description = getString(R.string.service_channel_description)
                    setShowBadge(false)
                })
        }
    }

    private fun setRunning(running: Boolean) {
        preferences().edit().putBoolean(KEY_RUNNING, running).apply()
        sendBroadcast(Intent(ACTION_STATUS_CHANGED).setPackage(packageName).putExtra(EXTRA_RUNNING, running))
    }

    private fun startSelectedCamera() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "Camera permission is not granted; camera pipeline not started")
            return
        }
        cameraCore.start(videoConfigManager.load())
    }

    @Synchronized private fun applyVideoConfig(config: VideoConfig): String {
        require(videoConfigManager.isValid(config)) { "Unsupported video configuration: $config" }
        val previous = cameraCore.config()
        val previousMasks = maskStore.load(previous.facing)
        return try {
            cameraCore.setMotionMasks(maskStore.load(config.facing))
            val generation = cameraCore.start(config)
            check(cameraCore.awaitRunning(config, generation, VIDEO_CONFIG_TIMEOUT_MS)) { "Video pipeline did not become active: $config" }
            videoConfigManager.save(config)
            eventStore.logSystemEvent("video_config_applied", config.toString())
            Log.i(TAG, "Video configuration applied: $config")
            videoConfigManager.json(config)
        } catch (error: Throwable) {
            Log.e(TAG, "Video configuration failed; restoring $previous", error)
            eventStore.logSystemEvent("video_config_failed", "$config: ${error.message}")
            cameraCore.setMotionMasks(previousMasks)
            val restoreGeneration = cameraCore.start(previous)
            if (!cameraCore.awaitRunning(previous, restoreGeneration, VIDEO_CONFIG_TIMEOUT_MS)) Log.e(TAG, "Previous video configuration also failed to recover: $previous")
            throw error
        }
    }

    @Synchronized private fun applyMotionSettings(settings: MotionSettings): String {
        val saved = motionSettingsStore.save(settings)
        cameraCore.setMotionSettings(saved)
        eventStore.logSystemEvent("motion_settings_applied", saved.toString())
        return motionSettingsStore.json(saved)
    }

    private fun preferences() = getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private fun publishVideoConfigStatus(message: String) {
        sendBroadcast(Intent(ACTION_VIDEO_CONFIG_STATUS).setPackage(packageName).putExtra(EXTRA_VIDEO_CONFIG_MESSAGE, message))
    }

    private fun scheduleColdRestart() {
        if (!coldRestartScheduled.compareAndSet(false, true)) return
        val restartIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, NexusHawkService::class.java),
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarm = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarm.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 3_000, restartIntent)
        Log.e(TAG, "Pipeline remained stalled; scheduling cold process restart")
        statusHandler.postDelayed({ Process.killProcess(Process.myPid()) }, 500)
    }

    companion object {
        const val ACTION_STATUS_CHANGED = "com.example.nexushawk.action.STATUS_CHANGED"
        const val ACTION_SELECT_CAMERA = "com.example.nexushawk.action.SELECT_CAMERA"
        const val ACTION_PIPELINE_STATS = "com.example.nexushawk.action.PIPELINE_STATS"
        const val ACTION_APPLY_VIDEO_CONFIG = "com.example.nexushawk.action.APPLY_VIDEO_CONFIG"
        const val ACTION_VIDEO_CONFIG_STATUS = "com.example.nexushawk.action.VIDEO_CONFIG_STATUS"
        const val EXTRA_RUNNING = "running"
        const val EXTRA_CAMERA_FACING = "camera_facing"
        const val EXTRA_PIPELINE_STATS = "pipeline_stats"
        const val EXTRA_VIDEO_WIDTH = "video_width"
        const val EXTRA_VIDEO_HEIGHT = "video_height"
        const val EXTRA_VIDEO_FPS = "video_fps"
        const val EXTRA_VIDEO_ENCODER = "video_encoder"
        const val EXTRA_VIDEO_CONFIG_MESSAGE = "video_config_message"
        const val PREFERENCES = "nexus_hawk_service"
        const val KEY_RUNNING = "running"
        const val KEY_MONITORING_ENABLED = "monitoring_enabled"
        const val KEY_DASHBOARD_PORT = "dashboard_port"
        const val DEFAULT_DASHBOARD_PORT = 8080
        const val KEY_CAMERA_FACING = "camera_facing"
        const val ACTION_STOP = "com.example.nexushawk.action.STOP"
        const val ACTION_APPLY_DASHBOARD_PORT = "com.example.nexushawk.action.APPLY_DASHBOARD_PORT"
        const val EXTRA_DASHBOARD_PORT = "dashboard_port"
        private const val CHANNEL_ID = "nexus_hawk_monitor"
        private const val NOTIFICATION_ID = 1001
        private const val VIDEO_CONFIG_TIMEOUT_MS = 12_000L
        private const val STORAGE_GC_INTERVAL_MS = 60_000L
        private const val TAG = "NexusHawk"
    }
}
