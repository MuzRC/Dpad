package com.muzrc.dpad.updater

data class UpdateInfo(
    val latestVersion: String,
    val versionCode: Int,
    val releaseNotes: String,
    val downloadUrl: String,
    val updatedAt: String = ""
)

enum class InstallLaunchResult {
    LAUNCHED,
    NEED_UNKNOWN_SOURCES_PERMISSION,
    INVALID_APK,
    FAILED
}

sealed class UpdateState {
    data object Idle : UpdateState()
    data object Checking : UpdateState()
    data class UpToDate(
        val currentVersion: String,
        val currentCode: Int
    ) : UpdateState()

    data class UpdateAvailable(
        val info: UpdateInfo
    ) : UpdateState()

    data class Downloading(
        val info: UpdateInfo,
        val progressPercent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : UpdateState()

    data class ReadyToInstall(
        val info: UpdateInfo,
        val apkPath: String
    ) : UpdateState()

    data class Installing(
        val info: UpdateInfo,
        val apkPath: String
    ) : UpdateState()

    data class Error(
        val message: String,
        val retryInfo: UpdateInfo? = null
    ) : UpdateState()
}
