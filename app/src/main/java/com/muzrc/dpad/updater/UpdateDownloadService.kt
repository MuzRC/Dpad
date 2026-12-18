package com.muzrc.dpad.updater

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.muzrc.dpad.BuildConfig
import com.muzrc.dpad.MainActivity
import com.muzrc.dpad.R
import com.muzrc.dpad.service.DpadAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

class UpdateDownloadService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private lateinit var notificationManager: NotificationManager

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureNotificationChannels()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL_DOWNLOAD -> {
                downloadJob?.cancel()
                downloadJob = null
                releaseLocks()
                UpdateManager.updateState(UpdateState.Idle)
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_DOWNLOAD -> {
                val versionName = intent.getStringExtra(EXTRA_VERSION_NAME).orEmpty()
                val versionCode = intent.getIntExtra(EXTRA_VERSION_CODE, 0)
                val releaseNotes = intent.getStringExtra(EXTRA_RELEASE_NOTES).orEmpty()
                val downloadUrl = intent.getStringExtra(EXTRA_DOWNLOAD_URL).orEmpty()

                if (versionName.isBlank() || downloadUrl.isBlank()) {
                    stopSelf()
                    return START_NOT_STICKY
                }

                val info = UpdateInfo(
                    latestVersion = versionName,
                    versionCode = versionCode,
                    releaseNotes = releaseNotes,
                    downloadUrl = downloadUrl
                )

                startForegroundProgress(
                    buildProgressNotification(
                        versionName = info.latestVersion,
                        percent = 0,
                        downloadedBytes = 0L,
                        totalBytes = -1L
                    )
                )

                if (downloadJob?.isActive != true) {
                    beginDownload(info)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        downloadJob?.cancel()
        releaseLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun beginDownload(info: UpdateInfo) {
        acquireLocks()
        UpdateManager.updateState(UpdateState.Downloading(info, 0, 0L, -1L))

        downloadJob = serviceScope.launch {
            val updatesDir = UpdateManager.getUpdatesDir(this@UpdateDownloadService)
            val finalFileName = UpdateManager.buildApkFileName(info.latestVersion)
            val finalFile = File(updatesDir, finalFileName)
            val partFile = File(updatesDir, "$finalFileName.part")

            try {
                UpdateManager.cleanupOldApks(this@UpdateDownloadService, keepFileName = finalFileName)

                if (finalFile.exists() && UpdateManager.isValidApk(this@UpdateDownloadService, finalFile)) {
                    handleDownloadCompleted(info, finalFile)
                    return@launch
                }

                if (partFile.exists()) {
                    partFile.delete()
                }

                val conn = openConnectionFollowingRedirects(info.downloadUrl)
                try {
                    val responseCode = conn.responseCode
                    if (responseCode !in 200..299) {
                        throw IllegalStateException("Pelayan memulangkan ralat HTTP $responseCode")
                    }

                    val totalBytes = conn.contentLengthLong
                    var downloadedBytes = 0L
                    var lastNotifyTime = 0L
                    var lastPercent = -1

                    conn.inputStream.use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (isActive) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloadedBytes += read

                                val percent = if (totalBytes > 0L) {
                                    ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                } else {
                                    -1
                                }

                                val now = System.currentTimeMillis()
                                val shouldEmit = (now - lastNotifyTime >= 400L) ||
                                    (percent >= 0 && percent != lastPercent && (percent - lastPercent >= 2 || percent == 100))

                                if (shouldEmit) {
                                    lastNotifyTime = now
                                    lastPercent = percent
                                    UpdateManager.updateState(
                                        UpdateState.Downloading(
                                            info = info,
                                            progressPercent = percent.coerceAtLeast(0),
                                            downloadedBytes = downloadedBytes,
                                            totalBytes = totalBytes
                                        )
                                    )
                                    notificationManager.notify(
                                        NOTIF_PROGRESS_ID,
                                        buildProgressNotification(
                                            versionName = info.latestVersion,
                                            percent = percent,
                                            downloadedBytes = downloadedBytes,
                                            totalBytes = totalBytes
                                        )
                                    )
                                }
                            }
                            output.flush()
                        }
                    }

                    if (!isActive) {
                        runCatching { partFile.delete() }
                        return@launch
                    }

                    if (totalBytes > 0L && downloadedBytes < totalBytes) {
                        throw IllegalStateException("Muat turun terputus sebelum selesai.")
                    }
                } finally {
                    conn.disconnect()
                }

                if (finalFile.exists()) {
                    finalFile.delete()
                }
                if (!partFile.renameTo(finalFile)) {
                    throw IllegalStateException("Gagal menyimpan fail APK kemaskini.")
                }

                if (!UpdateManager.isValidApk(this@UpdateDownloadService, finalFile)) {
                    runCatching { finalFile.delete() }
                    throw IllegalStateException("Fail APK yang dimuat turun tidak sah atau tidak sepadan.")
                }

                handleDownloadCompleted(info, finalFile)
            } catch (_: CancellationException) {
                runCatching { partFile.delete() }
                UpdateManager.updateState(UpdateState.UpdateAvailable(info))
            } catch (e: Exception) {
                runCatching { partFile.delete() }
                val message = e.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "Muat turun gagal. Sila cuba lagi."
                UpdateManager.updateState(UpdateState.Error(message, retryInfo = info))
                postFailureNotification(message)
            } finally {
                releaseLocks()
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private fun handleDownloadCompleted(info: UpdateInfo, apkFile: File) {
        if (DpadAccessibilityService.isOverlayCurrentlyVisible) {
            DpadAccessibilityService.setOverlayEnabled(false)
        }

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        val isScreenOn = powerManager.isInteractive
        val isForeground = UpdateManager.isMainActivityInForeground

        UpdateManager.savePendingDownload(
            context = this,
            info = info,
            apkFile = apkFile,
            autoInstallPending = !isForeground || !isScreenOn
        )

        UpdateManager.updateState(UpdateState.ReadyToInstall(info, apkFile.absolutePath))

        postReadyNotification(info)

        if (isScreenOn && !isForeground && UpdateManager.canRequestPackageInstalls(this)) {
            UpdateManager.launchApkInstallerSafely(this, apkFile, info)
        }
    }

    private fun openConnectionFollowingRedirects(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        var redirects = 0
        while (redirects <= MAX_REDIRECTS) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 30_000
                useCaches = false
                setRequestProperty("User-Agent", "Dpad-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Pautan muat turun gagal dialihkan.")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                redirects++
            } else {
                return conn
            }
        }
        throw IllegalStateException("Terlalu banyak lencongan pautan muat turun.")
    }

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "Dpad:UpdateDownloadWakeLock"
                ).apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld != true) {
                wakeLock?.acquire(15 * 60 * 1000L)
            }
        }

        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null && wifiLock == null) {
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(lockMode, "Dpad:UpdateDownloadWifiLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld != true) {
                wifiLock?.acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null

        runCatching {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        }
        wifiLock = null
    }

    private fun startForegroundProgress(notification: Notification) {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_PROGRESS_ID, notification, fgsType)
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun ensureNotificationChannels() {
        val progressChannel = NotificationChannel(
            CHANNEL_PROGRESS,
            getString(R.string.notif_channel_progress_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_progress_desc)
            setShowBadge(false)
        }

        val readyChannel = NotificationChannel(
            CHANNEL_READY,
            getString(R.string.notif_channel_ready_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.notif_channel_ready_desc)
        }

        notificationManager.createNotificationChannel(progressChannel)
        notificationManager.createNotificationChannel(readyChannel)
    }

    private fun buildProgressNotification(
        versionName: String,
        percent: Int,
        downloadedBytes: Long,
        totalBytes: Long
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val openPending = PendingIntent.getActivity(
            this,
            2001,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(this, UpdateDownloadService::class.java).apply {
            action = ACTION_CANCEL_DOWNLOAD
        }
        val cancelPending = PendingIntent.getService(
            this,
            2002,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val sizeText = if (totalBytes > 0L) {
            "${UpdateManager.formatBytes(downloadedBytes)} / ${UpdateManager.formatBytes(totalBytes)}"
        } else {
            UpdateManager.formatBytes(downloadedBytes)
        }

        val bodyText = if (percent >= 0 && totalBytes > 0L) {
            getString(R.string.notif_downloading_body_percent, percent, sizeText)
        } else {
            getString(R.string.notif_downloading_body_indeterminate, sizeText)
        }

        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_tile_dpad)
            .setContentTitle(getString(R.string.notif_downloading_title, versionName))
            .setContentText(bodyText)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, percent.coerceAtLeast(0), totalBytes <= 0L)
            .addAction(0, getString(R.string.btn_cancel), cancelPending)
            .build()
    }

    private fun postReadyNotification(info: UpdateInfo) {
        val installActivityIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(MainActivity.EXTRA_AUTO_INSTALL, true)
        }
        val pending = PendingIntent.getActivity(
            this,
            2003,
            installActivityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, CHANNEL_READY)
            .setSmallIcon(R.drawable.ic_tile_dpad)
            .setContentTitle(getString(R.string.notif_ready_title, info.latestVersion))
            .setContentText(getString(R.string.notif_ready_body))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        notificationManager.notify(NOTIF_READY_ID, notif)
    }

    private fun postFailureNotification(message: String) {
        val notif = NotificationCompat.Builder(this, CHANNEL_READY)
            .setSmallIcon(R.drawable.ic_tile_dpad)
            .setContentTitle(getString(R.string.notif_failed_title))
            .setContentText(message)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIF_READY_ID, notif)
    }

    companion object {
        const val ACTION_START_DOWNLOAD = "com.muzrc.dpad.action.START_UPDATE_DOWNLOAD"
        const val ACTION_CANCEL_DOWNLOAD = "com.muzrc.dpad.action.CANCEL_UPDATE_DOWNLOAD"

        const val EXTRA_VERSION_NAME = "extra_version_name"
        const val EXTRA_VERSION_CODE = "extra_version_code"
        const val EXTRA_RELEASE_NOTES = "extra_release_notes"
        const val EXTRA_DOWNLOAD_URL = "extra_download_url"

        private const val CHANNEL_PROGRESS = "dpad_update_progress"
        private const val CHANNEL_READY = "dpad_update_ready"
        private const val NOTIF_PROGRESS_ID = 4101
        private const val NOTIF_READY_ID = 4102
        private const val MAX_REDIRECTS = 5
    }
}
