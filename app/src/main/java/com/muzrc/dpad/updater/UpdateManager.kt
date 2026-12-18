package com.muzrc.dpad.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.muzrc.dpad.BuildConfig
import com.muzrc.dpad.service.DpadAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

object UpdateManager {

    private const val PREFS_NAME = "dpad_updater_prefs"
    private const val KEY_PENDING_PATH = "pending_apk_path"
    private const val KEY_PENDING_VERSION = "pending_version"
    private const val KEY_PENDING_CODE = "pending_code"
    private const val KEY_PENDING_NOTES = "pending_notes"
    private const val KEY_PENDING_URL = "pending_url"
    private const val KEY_AUTO_INSTALL_PENDING = "auto_install_pending"

    private const val UPDATES_SUBDIR = "updates"
    private const val MIN_VALID_APK_BYTES = 50_000L

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    @Volatile
    var isMainActivityInForeground: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())

    fun updateState(newState: UpdateState) {
        _state.value = newState
    }

    fun getUpdatesDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, UPDATES_SUBDIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun cleanupOldApks(context: Context, keepFileName: String? = null) {
        val dir = getUpdatesDir(context)
        dir.listFiles()?.forEach { file ->
            if (file.name != keepFileName) {
                runCatching { file.delete() }
            }
        }
    }

    fun savePendingDownload(
        context: Context,
        info: UpdateInfo,
        apkFile: File,
        autoInstallPending: Boolean
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_PENDING_PATH, apkFile.absolutePath)
            .putString(KEY_PENDING_VERSION, info.latestVersion)
            .putInt(KEY_PENDING_CODE, info.versionCode)
            .putString(KEY_PENDING_NOTES, info.releaseNotes)
            .putString(KEY_PENDING_URL, info.downloadUrl)
            .putBoolean(KEY_AUTO_INSTALL_PENDING, autoInstallPending)
            .apply()
    }

    fun setAutoInstallPending(context: Context, pending: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_AUTO_INSTALL_PENDING, pending).apply()
    }

    fun isAutoInstallPending(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_AUTO_INSTALL_PENDING, false)
    }

    fun clearPendingDownload(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
    }

    fun restorePendingUpdateIfValid(context: Context): Pair<UpdateInfo, File>? {
        val currentState = _state.value
        if (currentState is UpdateState.Downloading) return null

        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val path = prefs.getString(KEY_PENDING_PATH, null) ?: return null
        val version = prefs.getString(KEY_PENDING_VERSION, null) ?: return null
        val code = prefs.getInt(KEY_PENDING_CODE, 0)
        val notes = prefs.getString(KEY_PENDING_NOTES, "") ?: ""
        val url = prefs.getString(KEY_PENDING_URL, "") ?: ""

        val file = File(path)
        val isNewer = code > BuildConfig.VERSION_CODE || isNewerSemver(version, BuildConfig.VERSION_NAME)

        if (!isNewer) {
            cleanupOldApks(context)
            clearPendingDownload(context)
            if (currentState is UpdateState.ReadyToInstall || currentState is UpdateState.Installing) {
                _state.value = UpdateState.UpToDate(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
            }
            return null
        }

        if (!file.exists() || !isValidApk(context, file)) {
            clearPendingDownload(context)
            return null
        }

        val info = UpdateInfo(
            latestVersion = version,
            versionCode = code,
            releaseNotes = notes,
            downloadUrl = url
        )
        if (_state.value !is UpdateState.ReadyToInstall && _state.value !is UpdateState.Installing) {
            _state.value = UpdateState.ReadyToInstall(info, file.absolutePath)
        }
        return info to file
    }

    suspend fun checkForUpdate(context: Context) {
        if (_state.value is UpdateState.Downloading) return
        _state.value = UpdateState.Checking

        val appCtx = context.applicationContext
        val result = withContext(Dispatchers.IO) {
            runCatching {
                fetchVersionJson() ?: fetchLatestGitHubRelease()
            }
        }

        result.onSuccess { info ->
            if (info == null) {
                _state.value = UpdateState.Error("Tiada keluaran (release) ditemui di GitHub.")
                return
            }

            val hasNewer = info.versionCode > BuildConfig.VERSION_CODE ||
                isNewerSemver(info.latestVersion, BuildConfig.VERSION_NAME)

            if (!hasNewer) {
                cleanupOldApks(appCtx)
                clearPendingDownload(appCtx)
                _state.value = UpdateState.UpToDate(
                    BuildConfig.VERSION_NAME,
                    BuildConfig.VERSION_CODE
                )
                return
            }

            val expectedFile = File(getUpdatesDir(appCtx), buildApkFileName(info.latestVersion))
            if (expectedFile.exists() && isValidApk(appCtx, expectedFile)) {
                savePendingDownload(appCtx, info, expectedFile, autoInstallPending = false)
                _state.value = UpdateState.ReadyToInstall(info, expectedFile.absolutePath)
            } else {
                _state.value = UpdateState.UpdateAvailable(info)
            }
        }.onFailure { err ->
            val msg = err.localizedMessage?.takeIf { it.isNotBlank() }
                ?: "Ralat sambungan internet ke GitHub."
            _state.value = UpdateState.Error(msg)
        }
    }

    fun startBackgroundDownload(context: Context, info: UpdateInfo) {
        val intent = Intent(context.applicationContext, UpdateDownloadService::class.java).apply {
            action = UpdateDownloadService.ACTION_START_DOWNLOAD
            putExtra(UpdateDownloadService.EXTRA_VERSION_NAME, info.latestVersion)
            putExtra(UpdateDownloadService.EXTRA_VERSION_CODE, info.versionCode)
            putExtra(UpdateDownloadService.EXTRA_RELEASE_NOTES, info.releaseNotes)
            putExtra(UpdateDownloadService.EXTRA_DOWNLOAD_URL, info.downloadUrl)
        }
        ContextCompat.startForegroundService(context.applicationContext, intent)
    }

    fun cancelDownload(context: Context) {
        val intent = Intent(context.applicationContext, UpdateDownloadService::class.java).apply {
            action = UpdateDownloadService.ACTION_CANCEL_DOWNLOAD
        }
        context.applicationContext.startService(intent)
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun launchApkInstallerSafely(
        context: Context,
        apkFile: File,
        info: UpdateInfo
    ): InstallLaunchResult {
        val appCtx = context.applicationContext

        if (!apkFile.exists() || !isValidApk(appCtx, apkFile)) {
            runCatching { apkFile.delete() }
            clearPendingDownload(appCtx)
            _state.value = UpdateState.Error(
                "Fail APK tidak sah atau rosak. Sila muat turun semula.",
                retryInfo = info
            )
            return InstallLaunchResult.INVALID_APK
        }

        if (!canRequestPackageInstalls(appCtx)) {
            savePendingDownload(appCtx, info, apkFile, autoInstallPending = true)
            return InstallLaunchResult.NEED_UNKNOWN_SOURCES_PERMISSION
        }

        // ANTI-FREEZE PENTING: Sorok overlay terapung sebelum buka PackageInstaller
        // supaya Android tidak menyekat sentuhan butang "Pasang" (tapjacking protection)
        val wasOverlayVisible = DpadAccessibilityService.isOverlayCurrentlyVisible
        if (wasOverlayVisible) {
            DpadAccessibilityService.setOverlayEnabled(false)
        }

        setAutoInstallPending(appCtx, false)

        return runCatching {
            val uri = FileProvider.getUriForFile(
                appCtx,
                "${appCtx.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            val resolvers = queryActivitiesCompat(appCtx.packageManager, installIntent)
            for (resolveInfo in resolvers) {
                val targetPkg = resolveInfo.activityInfo?.packageName ?: continue
                runCatching {
                    appCtx.grantUriPermission(
                        targetPkg,
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }

            _state.value = UpdateState.Installing(info, apkFile.absolutePath)

            val launchRunnable = Runnable {
                runCatching {
                    context.startActivity(installIntent)
                }.onFailure {
                    _state.value = UpdateState.ReadyToInstall(info, apkFile.absolutePath)
                }
            }

            if (wasOverlayVisible) {
                mainHandler.postDelayed(launchRunnable, 200L)
            } else {
                mainHandler.post(launchRunnable)
            }

            InstallLaunchResult.LAUNCHED
        }.getOrElse {
            _state.value = UpdateState.ReadyToInstall(info, apkFile.absolutePath)
            InstallLaunchResult.FAILED
        }
    }

    fun isValidApk(context: Context, file: File): Boolean {
        if (!file.exists() || file.length() < MIN_VALID_APK_BYTES) return false
        return runCatching {
            val pm = context.packageManager
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    file.absolutePath,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(file.absolutePath, 0)
            }
            pkgInfo != null && pkgInfo.packageName == context.packageName
        }.getOrDefault(false)
    }

    fun buildApkFileName(versionName: String): String {
        val safeVer = versionName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return "Dpad-v$safeVer-signed.apk"
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.2f MB", mb)
    }

    private fun fetchVersionJson(): UpdateInfo? {
        val repo = BuildConfig.GITHUB_REPO
        val urlStr = "https://raw.githubusercontent.com/$repo/main/version.json?t=${System.currentTimeMillis()}"
        val body = httpGetString(urlStr) ?: return null
        val json = JSONObject(body)
        val latestVersion = json.optString("latestVersion", "").trim().removePrefix("v")
        val versionCode = json.optInt("versionCode", 0)
        val releaseNotes = json.optString("releaseNotes", "").trim()
        val downloadUrl = json.optString("downloadUrl", "").trim()
        val updatedAt = json.optString("updatedAt", "").trim()
        if (latestVersion.isEmpty() || downloadUrl.isEmpty()) return null
        return UpdateInfo(
            latestVersion = latestVersion,
            versionCode = versionCode,
            releaseNotes = releaseNotes,
            downloadUrl = downloadUrl,
            updatedAt = updatedAt
        )
    }

    private fun fetchLatestGitHubRelease(): UpdateInfo? {
        val repo = BuildConfig.GITHUB_REPO
        val urlStr = "https://api.github.com/repos/$repo/releases/latest"
        val body = httpGetString(urlStr) ?: return null
        val json = JSONObject(body)
        val tagName = json.optString("tag_name", "").trim().removePrefix("v")
        val notes = json.optString("body", "").trim()
        val assets = json.optJSONArray("assets") ?: return null
        var apkUrl = ""
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            val dl = asset.optString("browser_download_url", "")
            if (name.endsWith(".apk", ignoreCase = true) && dl.isNotBlank()) {
                apkUrl = dl
                break
            }
        }
        if (tagName.isEmpty() || apkUrl.isEmpty()) return null
        return UpdateInfo(
            latestVersion = tagName,
            versionCode = estimateCodeFromVersion(tagName),
            releaseNotes = notes,
            downloadUrl = apkUrl
        )
    }

    private fun httpGetString(urlStr: String): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 15_000
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("Pragma", "no-cache")
            setRequestProperty("User-Agent", "Dpad-Android/${BuildConfig.VERSION_NAME}")
        }
        return try {
            val code = conn.responseCode
            if (code in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                null
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun isNewerSemver(remote: String, local: String): Boolean {
        val rParts = remote.removePrefix("v").split(".").mapNotNull { it.toIntOrNull() }
        val lParts = local.removePrefix("v").split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val l = lParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        return false
    }

    private fun estimateCodeFromVersion(ver: String): Int {
        val parts = ver.removePrefix("v").split(".").mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            3 -> parts[0] * 100 + parts[1] * 10 + parts[2]
            2 -> parts[0] * 100 + parts[1]
            1 -> parts[0]
            else -> 0
        }
    }

    private fun queryActivitiesCompat(pm: PackageManager, intent: Intent) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
}
